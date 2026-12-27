package org.telegram.messenger.ai;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import org.telegram.messenger.AndroidUtilities;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import fi.iki.elonen.NanoHTTPD;

/**
 * Sign in with ChatGPT for this open-source Android client.
 *
 * Uses loopback Authorization Code + PKCE, dynamic registration, OIDC/JWKS
 * validation, and encrypted local token storage. This only authenticates the
 * ChatGPT identity. Plan inference is enabled only when the required scopes
 * were actually granted and must be used only for app-relevant Telegram tasks.
 */
public final class ChatGPTSignInWithChatGPT {
    public interface Callback {
        void onSuccess(Profile profile);
        void onError(String message);
    }

    public static final class Profile {
        public final String clientId;
        public final String subject;
        public final String email;
        public final boolean planUsageGranted;

        private Profile(String clientId, String subject, String email, boolean planUsageGranted) {
            this.clientId = clientId;
            this.subject = subject;
            this.email = email;
            this.planUsageGranted = planUsageGranted;
        }
    }

    private static final String ISSUER = "https://auth.openai.com";
    private static final String AUTHORIZE_URL = ISSUER + "/api/accounts/authorize";
    private static final String TOKEN_URL = ISSUER + "/api/accounts/oauth/token";
    private static final String JWKS_URL = ISSUER + "/.well-known/jwks.json";
    private static final String RESOURCE = "https://api.openai.com/v1";
    private static final String PROFILE_PREFIX = "siwc_";
    private static final String SCOPES = "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct";
    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();

    private final Context appContext;
    private final ChatGPTSecureStore secureStore;

    public ChatGPTSignInWithChatGPT(Context context) {
        appContext = context.getApplicationContext();
        secureStore = new ChatGPTSecureStore(appContext);
    }

    public void signIn(Activity activity, Callback callback) {
        if (activity == null) {
            if (callback != null) callback.onError("صفحه ورود در دسترس نیست");
            return;
        }
        EXECUTOR.execute(() -> beginSignIn(activity, callback));
    }

    private void beginSignIn(Activity activity, Callback callback) {
        NanoHTTPD server = null;
        try {
            String activeClientId = secureStore.getCredential("siwc_active");
            String pendingClientId = secureStore.getCredential("siwc_pending_client_id");
            String lastClientId = secureStore.getCredential("siwc_last_client_id");
            final String existingClientId = activeClientId != null ? activeClientId
                    : pendingClientId != null ? pendingClientId : lastClientId;
            JSONObject existingRecord = null;
            if (existingClientId != null) {
                try {
                    existingRecord = getRecord(existingClientId);
                } catch (Exception ignored) {
                    // A pending dynamic registration has an issued ID but no token record yet.
                }
            }
            String expectedSubject = existingRecord == null ? "" : existingRecord.optString("subject", "");
            String state = randomToken(32);
            String nonce = randomToken(32);
            String verifier = randomToken(48);
            String challenge = base64Url(MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII)));

            server = new NanoHTTPD("127.0.0.1", 0) {
                @Override
                public Response serve(IHTTPSession session) {
                    if (!"/auth/callback".equals(session.getUri())) {
                        return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found");
                    }
                    Map<String, String> params = session.getParms();
                    String returnedState = params.get("state");
                    if (returnedState == null || !constantTimeEquals(state, returnedState)) {
                        return newFixedLengthResponse(Response.Status.BAD_REQUEST, "text/plain",
                                "Invalid sign-in state. You can close this page.");
                    }
                    String error = params.get("error");
                    if (error != null) {
                        EXECUTOR.execute(() -> {
                            stopQuietly(this);
                            if (callback != null) callback.onError(
                                    "ورود توسط سرویس لغو شد: " + safeMessage(params.get("error_description")));
                        });
                        return newFixedLengthResponse(Response.Status.OK, "text/html",
                                "<html><meta charset='utf-8'><body>ورود لغو شد. می‌توانید به برنامه برگردید.</body></html>");
                    }
                    String code = params.get("code");
                    String callbackClientId = params.get("client_id");
                    String clientId = existingClientId == null ? callbackClientId : existingClientId;
                    if (code == null || code.isEmpty() || clientId == null
                            || !clientId.matches("[A-Za-z0-9._-]{1,155}")
                            || "dynamic_agent_client".equals(clientId)
                            || callbackClientId != null && !clientId.equals(callbackClientId)) {
                        return newFixedLengthResponse(Response.Status.BAD_REQUEST, "text/plain",
                                "Incomplete registration callback. Return to the app and retry.");
                    }
                    String callbackRedirectUri = "http://127.0.0.1:" + getListeningPort() + "/auth/callback";
                    try {
                        if (secureStore.getCredential("siwc_active") == null) {
                            // Persist the issued registration before exchanging the one-time code.
                            secureStore.putCredential("siwc_pending_client_id", clientId);
                        }
                    } catch (Exception e) {
                        EXECUTOR.execute(() -> {
                            stopQuietly(this);
                            if (callback != null) callback.onError(
                                    "ذخیره شناسه ثبت‌نام ورود ناموفق بود: " + safeMessage(e.getMessage()));
                        });
                        return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain",
                                "Could not safely persist sign-in registration. Return to the app and retry.");
                    }
                    EXECUTOR.execute(() -> {
                        stopQuietly(this);
                        exchangeAndStore(code, clientId, verifier, nonce, expectedSubject,
                                callbackRedirectUri, callback);
                    });
                    return newFixedLengthResponse(Response.Status.OK, "text/html",
                            "<html><meta charset='utf-8'><body>ورود انجام شد. به برنامه برگردید.</body></html>");
                }
            };
            server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false);
            int port = server.getListeningPort();
            String redirectUri = "http://127.0.0.1:" + port + "/auth/callback";
            String appName = appContext.getApplicationInfo().loadLabel(
                    appContext.getPackageManager()).toString();

            String authClientId = existingClientId == null ? "dynamic_agent_client" : existingClientId;
            Uri.Builder uri = Uri.parse(AUTHORIZE_URL).buildUpon()
                    .appendQueryParameter("client_id", authClientId);
            if (existingClientId == null) {
                uri.appendQueryParameter("agent_name_hint", appName);
            } else if (existingRecord != null) {
                String idTokenHint = existingRecord.optString("id_token", "");
                String loginHint = existingRecord.optString("email", "");
                if (!idTokenHint.isEmpty()) uri.appendQueryParameter("id_token_hint", idTokenHint);
                if (!loginHint.isEmpty()) uri.appendQueryParameter("login_hint", loginHint);
            }
            uri.appendQueryParameter("ext_agent_host_id", secureStore.getOrCreateHostId())
                    .appendQueryParameter("response_type", "code")
                    .appendQueryParameter("redirect_uri", redirectUri)
                    .appendQueryParameter("scope", SCOPES)
                    .appendQueryParameter("resource", RESOURCE)
                    .appendQueryParameter("state", state)
                    .appendQueryParameter("nonce", nonce)
                    .appendQueryParameter("code_challenge", challenge)
                    .appendQueryParameter("code_challenge_method", "S256");

            final NanoHTTPD activeServer = server;
            activity.runOnUiThread(() -> {
                try {
                    activity.startActivity(new Intent(Intent.ACTION_VIEW, uri.build()));
                } catch (Exception e) {
                    stopQuietly(activeServer);
                    if (callback != null) callback.onError("مرورگر برای ورود باز نشد");
                }
            });
        } catch (Exception e) {
            stopQuietly(server);
            if (callback != null) callback.onError("شروع ورود امن ناموفق بود: " + safeMessage(e.getMessage()));
        }
    }

    private void exchangeAndStore(String code, String clientId, String verifier,
                                  String nonce, String expectedSubject, String redirectUri, Callback callback) {
        HttpURLConnection connection = null;
        try {
            String form = form("grant_type", "authorization_code")
                    + "&" + form("client_id", clientId)
                    + "&" + form("code", code)
                    + "&" + form("code_verifier", verifier)
                    + "&" + form("redirect_uri", redirectUri)
                    + "&" + form("resource", RESOURCE);
            connection = (HttpURLConnection) new URL(TOKEN_URL).openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(20000);
            connection.setReadTimeout(30000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            byte[] body = form.getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(body.length);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(body);
            }
            int status = connection.getResponseCode();
            JSONObject tokens = new JSONObject(readAll(status >= 200 && status < 300
                    ? connection.getInputStream() : connection.getErrorStream()));
            if (status < 200 || status >= 300) {
                JSONObject error = tokens.optJSONObject("error");
                throw new IllegalStateException(error == null
                        ? "خطای تبادل توکن (" + status + ")"
                        : error.optString("message", error.optString("error_description", "خطای تبادل توکن")));
            }

            String idToken = tokens.optString("id_token", "");
            if (idToken.isEmpty()) throw new IllegalStateException("توکن هویت دریافت نشد");
            if (!"Bearer".equalsIgnoreCase(tokens.optString("token_type", "Bearer"))) {
                throw new IllegalStateException("نوع توکن دریافتی پشتیبانی نمی‌شود");
            }
            JSONObject claims = verifyIdToken(idToken, clientId, nonce);
            String subject = claims.optString("sub", "");
            if (subject.isEmpty()) throw new IllegalStateException("شناسه حساب در توکن معتبر نیست");
            if (expectedSubject != null && !expectedSubject.isEmpty() && !expectedSubject.equals(subject)) {
                throw new IllegalStateException("حساب بازگشتی با حساب انتخاب‌شده مطابقت ندارد");
            }

            JSONObject previousRecord = null;
            try {
                previousRecord = getRecord(clientId);
            } catch (Exception ignored) {
            }
            String scope = tokens.has("scope") ? tokens.optString("scope", "")
                    : previousRecord == null ? "" : previousRecord.optString("scope", "");
            String accessToken = tokens.optString("access_token", "");
            if (accessToken.isEmpty()) throw new IllegalStateException("توکن دسترسی دریافت نشد");
            String refreshToken = tokens.optString("refresh_token", "");
            if (refreshToken.isEmpty() && previousRecord != null) {
                refreshToken = previousRecord.optString("refresh_token", "");
            }
            Set<String> granted = new HashSet<>(Arrays.asList(scope.trim().split("\\s+")));
            boolean planUsage = granted.contains("chatgpt.tokens.use.direct")
                    && granted.contains("resource.invoke");

            JSONObject record = new JSONObject();
            record.put("kind", "chatgpt_siwc");
            record.put("issuer", ISSUER);
            record.put("client_id", clientId);
            record.put("ext_agent_host_id", secureStore.getOrCreateHostId());
            record.put("subject", subject);
            record.put("email", claims.optString("email", ""));
            record.put("id_token", idToken);
            record.put("access_token", accessToken);
            record.put("refresh_token", refreshToken);
            record.put("token_type", tokens.optString("token_type", "Bearer"));
            record.put("expires_at", System.currentTimeMillis() + tokens.optLong("expires_in", 3600L) * 1000L);
            record.put("scope", scope);
            secureStore.putCredential(PROFILE_PREFIX + clientId, record.toString());
            secureStore.putCredential("siwc_active", clientId);
            secureStore.removeCredential("siwc_pending_client_id");

            Profile profile = new Profile(clientId, subject, claims.optString("email", ""), planUsage);
            if (callback != null) callback.onSuccess(profile);
        } catch (Exception e) {
            if (callback != null) callback.onError("ورود ChatGPT کامل نشد: " + safeMessage(e.getMessage()));
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    /** Refreshes rotating credentials before expiry and returns a usable access token. Call on a worker thread. */
    public String getValidAccessToken(String clientId) throws Exception {
        JSONObject record = getRecord(clientId);
        long expiresAt = record.optLong("expires_at", 0L);
        String accessToken = record.optString("access_token", "");
        if (!accessToken.isEmpty() && expiresAt > System.currentTimeMillis() + 60_000L) {
            return accessToken;
        }
        String refreshToken = record.optString("refresh_token", "");
        if (refreshToken.isEmpty()) throw new IllegalStateException("توکن تازه‌سازی در دسترس نیست؛ دوباره وارد ChatGPT شو");
        String body = form("grant_type", "refresh_token")
                + "&" + form("client_id", clientId)
                + "&" + form("refresh_token", refreshToken)
                + "&" + form("resource", RESOURCE);
        HttpURLConnection connection = (HttpURLConnection) new URL(TOKEN_URL).openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(20000);
            connection.setReadTimeout(30000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(bytes);
            }
            int status = connection.getResponseCode();
            JSONObject refreshed = new JSONObject(readAll(status >= 200 && status < 300
                    ? connection.getInputStream() : connection.getErrorStream()));
            if (status < 200 || status >= 300) {
                throw new IllegalStateException("تمدید نشست ChatGPT ناموفق بود؛ دوباره وارد شو");
            }
            String newAccessToken = refreshed.optString("access_token", "");
            if (newAccessToken.isEmpty()) throw new IllegalStateException("توکن تازه دریافت نشد");
            record.put("access_token", newAccessToken);
            String rotatedRefresh = refreshed.optString("refresh_token", "");
            if (!rotatedRefresh.isEmpty()) record.put("refresh_token", rotatedRefresh);
            record.put("expires_at", System.currentTimeMillis()
                    + refreshed.optLong("expires_in", 3600L) * 1000L);
            if (refreshed.has("scope")) record.put("scope", refreshed.optString("scope", ""));
            Set<String> refreshedScopes = new HashSet<>(Arrays.asList(
                    record.optString("scope", "").trim().split("\\s+")));
            if (!refreshedScopes.contains("chatgpt.tokens.use.direct")
                    || !refreshedScopes.contains("resource.invoke")) {
                throw new IllegalStateException("مجوز استفاده از پلن در نشست تازه‌شده وجود ندارد");
            }
            secureStore.putCredential(PROFILE_PREFIX + clientId, record.toString());
            return newAccessToken;
        } finally {
            connection.disconnect();
        }
    }

    /** Returns true only when a locally stored, scope-authorized plan token exists. */
    public boolean hasPlanUsageAuthorization(String clientId) {
        try {
            JSONObject record = getRecord(clientId);
            Set<String> scopes = new HashSet<>(Arrays.asList(record.optString("scope", "").split("\\s+")));
            return !record.optString("access_token", "").isEmpty()
                    && scopes.contains("chatgpt.tokens.use.direct")
                    && scopes.contains("resource.invoke");
        } catch (Exception ignored) {
            return false;
        }
    }

    public Profile getProfile(String clientId) {
        try {
            JSONObject record = getRecord(clientId);
            Set<String> scopes = new HashSet<>(Arrays.asList(record.optString("scope", "").split("\\s+")));
            return new Profile(clientId, record.optString("subject", ""),
                    record.optString("email", ""),
                    !record.optString("access_token", "").isEmpty()
                            && scopes.contains("chatgpt.tokens.use.direct") && scopes.contains("resource.invoke"));
        } catch (Exception ignored) {
            return null;
        }
    }

    public Profile getActiveProfile() {
        try {
            String clientId = secureStore.getCredential("siwc_active");
            return clientId == null ? null : getProfile(clientId);
        } catch (Exception ignored) {
            return null;
        }
    }

    public interface DisconnectCallback {
        void onComplete(boolean remoteRevoked);
    }

    public void disconnectActive() {
        disconnectActive(null);
    }

    /** Revokes the renewable session through the published OIDC discovery endpoint, then clears local tokens. */
    public void disconnectActive(DisconnectCallback callback) {
        EXECUTOR.execute(() -> {
            boolean remoteRevoked = false;
            String clientId = null;
            try {
                clientId = secureStore.getCredential("siwc_active");
                if (clientId != null) {
                    JSONObject record = getRecord(clientId);
                    String refreshToken = record.optString("refresh_token", "");
                    if (!refreshToken.isEmpty()) {
                        remoteRevoked = revokeRefreshToken(clientId, refreshToken);
                    }
                    disconnect(clientId);
                }
            } catch (Exception ignored) {
            } finally {
                secureStore.removeCredential("siwc_active");
                secureStore.removeCredential("siwc_pending_client_id");
                if (callback != null) {
                    final boolean result = remoteRevoked;
                    AndroidUtilities.runOnUIThread(() -> callback.onComplete(result));
                }
            }
        });
    }

    private static boolean revokeRefreshToken(String clientId, String refreshToken) {
        for (int attempt = 0; attempt < 3; attempt++) {
            HttpURLConnection connection = null;
            try {
                JSONObject discovery = getJson(ISSUER + "/.well-known/openid-configuration");
                String endpoint = discovery.optString("revocation_endpoint", "");
                if (endpoint.isEmpty()) return false;
                String body = form("token", refreshToken)
                        + "&" + form("token_type_hint", "refresh_token")
                        + "&" + form("client_id", clientId);
                connection = (HttpURLConnection) new URL(endpoint).openConnection();
                connection.setRequestMethod("POST");
                connection.setConnectTimeout(12000);
                connection.setReadTimeout(15000);
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(bytes);
                }
                int status = connection.getResponseCode();
                if (status == 200) return true;
                if (status < 500) return false;
            } catch (Exception ignored) {
                // Retry transient network and server failures while the refresh token remains available.
            } finally {
                if (connection != null) connection.disconnect();
            }
            if (attempt < 2) {
                try {
                    Thread.sleep(attempt == 0 ? 500L : 1500L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return false;
    }

    /** Clears renewable credentials but retains the issued registration for safe reauthorization. */
    public void disconnect(String clientId) {
        if (clientId == null || !clientId.matches("[A-Za-z0-9._-]{1,160}")) return;
        try {
            JSONObject record = getRecord(clientId);
            record.put("access_token", "");
            record.put("refresh_token", "");
            record.put("expires_at", 0L);
            secureStore.putCredential(PROFILE_PREFIX + clientId, record.toString());
            secureStore.putCredential("siwc_last_client_id", clientId);
        } catch (Exception ignored) {
            secureStore.removeCredential(PROFILE_PREFIX + clientId);
        }
    }

    private JSONObject getRecord(String clientId) throws Exception {
        if (clientId == null || !clientId.matches("[A-Za-z0-9._-]{1,160}")) {
            throw new IllegalArgumentException("Invalid account");
        }
        String raw = secureStore.getCredential(PROFILE_PREFIX + clientId);
        if (raw == null) throw new IllegalStateException("ChatGPT is not connected");
        return new JSONObject(raw);
    }

    private JSONObject verifyIdToken(String token, String clientId, String expectedNonce) throws Exception {
        String[] parts = token.split("\\.");
        if (parts.length != 3) throw new IllegalArgumentException("ساختار ID token نامعتبر است");
        JSONObject header = new JSONObject(new String(android.util.Base64.decode(
                parts[0], android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING),
                StandardCharsets.UTF_8));
        if (!"RS256".equals(header.optString("alg"))) {
            throw new IllegalArgumentException("الگوریتم امضای ID token پشتیبانی نمی‌شود");
        }
        String kid = header.optString("kid", "");
        JSONObject jwks = getJson(JWKS_URL);
        JSONArray keys = jwks.optJSONArray("keys");
        if (keys == null) throw new IllegalStateException("کلیدهای امضای OpenAI دریافت نشد");
        JSONObject jwk = null;
        for (int i = 0; i < keys.length(); i++) {
            JSONObject candidate = keys.optJSONObject(i);
            if (candidate != null && kid.equals(candidate.optString("kid"))
                    && "RSA".equals(candidate.optString("kty"))) {
                jwk = candidate;
                break;
            }
        }
        if (jwk == null) throw new IllegalArgumentException("کلید امضای ID token پیدا نشد");
        if (jwk.has("use") && !"sig".equals(jwk.optString("use"))) {
            throw new IllegalArgumentException("کلید JWKS برای امضا مجاز نیست");
        }
        if (jwk.has("alg") && !"RS256".equals(jwk.optString("alg"))) {
            throw new IllegalArgumentException("الگوریتم کلید JWKS معتبر نیست");
        }
        BigInteger modulus = new BigInteger(1, decodeUrl(jwk.getString("n")));
        BigInteger exponent = new BigInteger(1, decodeUrl(jwk.getString("e")));
        RSAPublicKey publicKey = (RSAPublicKey) KeyFactory.getInstance("RSA")
                .generatePublic(new RSAPublicKeySpec(modulus, exponent));
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initVerify(publicKey);
        signature.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        if (!signature.verify(decodeUrl(parts[2]))) {
            throw new IllegalArgumentException("امضای ID token معتبر نیست");
        }

        JSONObject claims = new JSONObject(new String(decodeUrl(parts[1]), StandardCharsets.UTF_8));
        if (!ISSUER.equals(claims.optString("iss"))) throw new IllegalArgumentException("ناشر ID token معتبر نیست");
        boolean audienceMatches = clientId.equals(claims.optString("aud"));
        JSONArray audiences = claims.optJSONArray("aud");
        if (!audienceMatches && audiences != null) {
            for (int i = 0; i < audiences.length(); i++) {
                if (clientId.equals(audiences.optString(i))) audienceMatches = true;
            }
        }
        if (!audienceMatches) throw new IllegalArgumentException("مخاطب ID token معتبر نیست");
        if (audiences != null && audiences.length() > 1
                && !clientId.equals(claims.optString("azp", ""))) {
            throw new IllegalArgumentException("authorized party در ID token معتبر نیست");
        }
        long nowSeconds = System.currentTimeMillis() / 1000L;
        if (claims.optLong("exp", 0L) <= nowSeconds) {
            throw new IllegalArgumentException("ID token منقضی شده است");
        }
        if (claims.has("nbf") && claims.optLong("nbf", 0L) > nowSeconds + 60L) {
            throw new IllegalArgumentException("ID token هنوز معتبر نشده است");
        }
        if (claims.has("iat") && claims.optLong("iat", 0L) > nowSeconds + 300L) {
            throw new IllegalArgumentException("زمان صدور ID token معتبر نیست");
        }
        if (!constantTimeEquals(expectedNonce, claims.optString("nonce", ""))) {
            throw new IllegalArgumentException("nonce در ID token مطابقت ندارد");
        }
        return claims;
    }

    private static JSONObject getJson(String url) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(20000);
            if (connection.getResponseCode() != 200) throw new IllegalStateException("دریافت JWKS ناموفق بود");
            return new JSONObject(readAll(connection.getInputStream()));
        } finally {
            connection.disconnect();
        }
    }

    private static String readAll(InputStream stream) throws Exception {
        if (stream == null) return "";
        StringBuilder result = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) result.append(line);
        }
        return result.toString();
    }

    private static String randomToken(int bytes) {
        byte[] value = new byte[bytes];
        new SecureRandom().nextBytes(value);
        return base64Url(value);
    }

    private static String base64Url(byte[] value) {
        return android.util.Base64.encodeToString(value,
                android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING);
    }

    private static byte[] decodeUrl(String value) {
        return android.util.Base64.decode(value,
                android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING);
    }

    private static String form(String key, String value) throws Exception {
        return URLEncoder.encode(key, "UTF-8") + "=" + URLEncoder.encode(value, "UTF-8");
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static String safeMessage(String message) {
        if (message == null || message.trim().isEmpty()) return "خطای نامشخص";
        String value = message.trim();
        return value.length() > 180 ? value.substring(0, 180) : value;
    }

    private static void stopQuietly(NanoHTTPD server) {
        if (server != null) {
            try {
                server.stop();
            } catch (Exception ignored) {
            }
        }
    }
}
