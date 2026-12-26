package org.telegram.messenger.ai;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * User-owned OpenAI API-key transport for general-purpose assistant chat.
 * API billing is separate from a ChatGPT subscription. Keys are stored only
 * in ChatGPTSecureStore; this class never logs credentials or message bodies.
 */
public final class ChatGPTApiClient {
    public interface Callback {
        void onSuccess(String answer);
        void onError(String message);
    }

    private static final String API_PROFILE = "openai_api";
    private static final String API_URL = "https://api.openai.com/v1/chat/completions";
    private static final String DEFAULT_MODEL = "gpt-4.1-mini";

    private final ChatGPTSecureStore secureStore;
    private final ChatGPTConversationStore history;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    public ChatGPTApiClient(Context context) {
        secureStore = new ChatGPTSecureStore(context);
        history = new ChatGPTConversationStore(context);
    }

    public void saveApiKey(String apiKey) throws Exception {
        if (apiKey == null || !apiKey.trim().startsWith("sk-") || apiKey.trim().length() < 20) {
            throw new IllegalArgumentException("کلید API معتبر نیست");
        }
        JSONObject record = new JSONObject();
        record.put("kind", "openai_api_key");
        record.put("key", apiKey.trim());
        secureStore.putCredential(API_PROFILE, record.toString());
    }

    public boolean hasApiKey() {
        try {
            String raw = secureStore.getCredential(API_PROFILE);
            if (raw == null) return false;
            return !new JSONObject(raw).optString("key", "").isEmpty();
        } catch (Exception ignored) {
            return false;
        }
    }

    public void removeApiKey() {
        secureStore.removeCredential(API_PROFILE);
    }

    public String createConversation() {
        return history.createConversation("گفتگوی دستیار");
    }

    public List<ChatGPTConversationStore.Message> getMessages(String conversationId, int limit) {
        return history.getMessages(conversationId, limit);
    }

    public List<ChatGPTConversationStore.Conversation> listConversations(int limit) {
        return history.listConversations(limit);
    }

    public void saveAssistantMessage(String conversationId, String content) {
        history.appendMessage(conversationId, ChatGPTConversationStore.ROLE_ASSISTANT, content);
    }

    public void send(String conversationId, String prompt, Callback callback) {
        if (conversationId == null || prompt == null || prompt.trim().isEmpty()) {
            if (callback != null) callback.onError("پیام خالی است");
            return;
        }
        final String cleanPrompt = prompt.trim();
        try {
            history.appendMessage(conversationId, ChatGPTConversationStore.ROLE_USER, cleanPrompt);
        } catch (Exception e) {
            if (callback != null) callback.onError("ذخیره پیام ناموفق بود");
            return;
        }

        executor.execute(() -> {
            HttpURLConnection connection = null;
            try {
                String raw = secureStore.getCredential(API_PROFILE);
                if (raw == null) throw new IllegalStateException("ابتدا کلید API شخصی را وارد کن");
                String apiKey = new JSONObject(raw).optString("key", "");
                if (apiKey.isEmpty()) throw new IllegalStateException("کلید API ذخیره نشده است");

                JSONObject request = new JSONObject();
                request.put("model", DEFAULT_MODEL);
                request.put("stream", false);
                JSONArray messages = new JSONArray();
                for (ChatGPTConversationStore.Message message : history.getMessages(conversationId, 40)) {
                    JSONObject item = new JSONObject();
                    item.put("role", message.role.equals(ChatGPTConversationStore.ROLE_ASSISTANT)
                            ? "assistant" : "user");
                    item.put("content", message.content);
                    messages.put(item);
                }
                request.put("messages", messages);

                connection = (HttpURLConnection) new URL(API_URL).openConnection();
                connection.setRequestMethod("POST");
                connection.setConnectTimeout(20000);
                connection.setReadTimeout(60000);
                connection.setDoOutput(true);
                connection.setRequestProperty("Authorization", "Bearer " + apiKey);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] body = request.toString().getBytes(StandardCharsets.UTF_8);
                connection.setFixedLengthStreamingMode(body.length);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(body);
                }

                int status = connection.getResponseCode();
                InputStream stream = status >= 200 && status < 300
                        ? connection.getInputStream() : connection.getErrorStream();
                StringBuilder responseText = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) responseText.append(line);
                }
                JSONObject response = new JSONObject(responseText.toString());
                if (status < 200 || status >= 300) {
                    String message = response.optJSONObject("error") != null
                            ? response.getJSONObject("error").optString("message", "خطای API")
                            : "خطای ارتباط با سرویس (" + status + ")";
                    throw new IllegalStateException(message);
                }
                JSONArray choices = response.optJSONArray("choices");
                if (choices == null || choices.length() == 0) throw new IllegalStateException("پاسخ خالی از سرویس دریافت شد");
                String answer = choices.getJSONObject(0).getJSONObject("message").optString("content", "");
                if (answer.trim().isEmpty()) throw new IllegalStateException("متن پاسخ خالی است");
                history.appendMessage(conversationId, ChatGPTConversationStore.ROLE_ASSISTANT, answer);
                AndroidUtilities.runOnUIThread(() -> {
                    if (callback != null) callback.onSuccess(answer);
                });
            } catch (Exception e) {
                String message = e.getMessage() == null ? "خطای نامشخص در ارتباط" : e.getMessage();
                AndroidUtilities.runOnUIThread(() -> {
                    if (callback != null) callback.onError(message);
                });
            } finally {
                if (connection != null) connection.disconnect();
            }
        });
    }
}
