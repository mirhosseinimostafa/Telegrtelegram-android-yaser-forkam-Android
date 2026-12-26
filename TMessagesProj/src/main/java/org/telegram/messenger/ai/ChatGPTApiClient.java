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
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * User-owned OpenAI API-key transport for general-purpose assistant chat.
 * API billing is separate from a ChatGPT subscription. Only narrow,
 * allowlisted in-app tools are exposed; arbitrary device execution is absent.
 */
public final class ChatGPTApiClient {
    public interface Callback {
        void onSuccess(String answer);
        void onError(String message);
    }

    private static final String API_PROFILE = "openai_api";
    private static final String API_URL = "https://api.openai.com/v1/chat/completions";
    private static final String DEFAULT_MODEL = "gpt-4.1-mini";
    private static final int MAX_TOOL_ROUNDS = 3;

    private final ChatGPTSecureStore secureStore;
    private final ChatGPTConversationStore history;
    private final ChatGPTToolRouter toolRouter;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    public ChatGPTApiClient(Context context) {
        Context appContext = context.getApplicationContext();
        secureStore = new ChatGPTSecureStore(appContext);
        history = new ChatGPTConversationStore(appContext);
        toolRouter = new ChatGPTToolRouter(appContext);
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
            return raw != null && !new JSONObject(raw).optString("key", "").isEmpty();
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
            try {
                String raw = secureStore.getCredential(API_PROFILE);
                if (raw == null) throw new IllegalStateException("ابتدا کلید API شخصی را وارد کن");
                String apiKey = new JSONObject(raw).optString("key", "");
                if (apiKey.isEmpty()) throw new IllegalStateException("کلید API ذخیره نشده است");

                JSONArray messages = new JSONArray();
                JSONObject system = new JSONObject();
                system.put("role", "system");
                system.put("content", "You are the assistant inside this Telegram client. You may use only the narrow tools explicitly provided. Never claim a tool action succeeded unless its returned result confirms it. Do not claim access to unselected chats, files, ChatGPT history, or device functions.");
                messages.put(system);
                for (ChatGPTConversationStore.Message message : history.getMessages(conversationId, 40)) {
                    JSONObject item = new JSONObject();
                    item.put("role", ChatGPTConversationStore.ROLE_ASSISTANT.equals(message.role)
                            ? "assistant" : "user");
                    item.put("content", message.content);
                    messages.put(item);
                }

                String answer = null;
                for (int round = 0; round <= MAX_TOOL_ROUNDS; round++) {
                    JSONObject request = new JSONObject();
                    request.put("model", DEFAULT_MODEL);
                    request.put("stream", false);
                    request.put("messages", messages);
                    request.put("tools", buildTools());
                    request.put("tool_choice", "auto");

                    JSONObject response = postChatCompletion(apiKey, request);
                    JSONArray choices = response.optJSONArray("choices");
                    if (choices == null || choices.length() == 0) {
                        throw new IllegalStateException("پاسخ خالی از سرویس دریافت شد");
                    }
                    JSONObject assistantMessage = choices.getJSONObject(0).getJSONObject("message");
                    JSONArray calls = assistantMessage.optJSONArray("tool_calls");
                    if (calls == null || calls.length() == 0) {
                        answer = assistantMessage.optString("content", "");
                        break;
                    }
                    if (round == MAX_TOOL_ROUNDS) {
                        throw new IllegalStateException("تعداد مراحل ابزارها از حد مجاز گذشت");
                    }

                    messages.put(assistantMessage);
                    for (int i = 0; i < calls.length(); i++) {
                        JSONObject call = calls.getJSONObject(i);
                        String callId = call.optString("id", "");
                        JSONObject function = call.optJSONObject("function");
                        String name = function == null ? "" : function.optString("name", "");
                        String arguments = function == null ? "{}" : function.optString("arguments", "{}");
                        String toolResult;
                        if ("scan_selected_proxy_chats".equals(name)
                                && !isExplicitProxyScanRequest(cleanPrompt)) {
                            toolResult = "{\"error\":\"Scanning requires an explicit user request mentioning proxy search.\"}";
                        } else {
                            toolResult = toolRouter.execute(name, arguments);
                        }
                        JSONObject toolMessage = new JSONObject();
                        toolMessage.put("role", "tool");
                        toolMessage.put("tool_call_id", callId);
                        toolMessage.put("content", toolResult);
                        messages.put(toolMessage);
                    }
                }

                if (answer == null || answer.trim().isEmpty()) {
                    throw new IllegalStateException("متن پاسخ خالی است");
                }
                history.appendMessage(conversationId, ChatGPTConversationStore.ROLE_ASSISTANT, answer);
                final String finalAnswer = answer;
                AndroidUtilities.runOnUIThread(() -> {
                    if (callback != null) callback.onSuccess(finalAnswer);
                });
            } catch (Exception e) {
                String message = e.getMessage() == null ? "خطای نامشخص در ارتباط" : e.getMessage();
                AndroidUtilities.runOnUIThread(() -> {
                    if (callback != null) callback.onError(message);
                });
            }
        });
    }

    private static JSONArray buildTools() throws Exception {
        JSONArray tools = new JSONArray();
        tools.put(toolDefinition("get_proxy_pool_status",
                "Get counts and status of the automatic proxy pool and the user's proxy-hunter permission."));
        tools.put(toolDefinition("scan_selected_proxy_chats",
                "Scan only Telegram chats the user explicitly selected for proxy hunting. Use only when the user explicitly asks to search for proxies."));
        tools.put(toolDefinition("get_telegram_storage_status",
                "Inspect only the status and entry counts of standard Telegram media folders after the user grants local-file access."));
        tools.put(toolDefinition("get_app_settings_status",
                "Read a limited summary of app settings after the user grants app-settings access."));
        return tools;
    }

    private static JSONObject toolDefinition(String name, String description) throws Exception {
        JSONObject parameters = new JSONObject();
        parameters.put("type", "object");
        parameters.put("properties", new JSONObject());
        parameters.put("additionalProperties", false);
        JSONObject function = new JSONObject();
        function.put("name", name);
        function.put("description", description);
        function.put("parameters", parameters);
        JSONObject tool = new JSONObject();
        tool.put("type", "function");
        tool.put("function", function);
        return tool;
    }

    private static boolean isExplicitProxyScanRequest(String prompt) {
        String value = prompt == null ? "" : prompt.toLowerCase(Locale.ROOT);
        boolean mentionsProxy = value.contains("پروکسی") || value.contains("proxy");
        boolean asksToSearch = value.contains("جستجو") || value.contains("بگرد")
                || value.contains("شکار") || value.contains("پیدا")
                || value.contains("اسکن") || value.contains("search") || value.contains("scan");
        return mentionsProxy && asksToSearch;
    }

    private static JSONObject postChatCompletion(String apiKey, JSONObject request) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(API_URL).openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(20000);
            connection.setReadTimeout(120000);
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
            JSONObject response = new JSONObject(readAll(stream));
            if (status < 200 || status >= 300) {
                String message = response.optJSONObject("error") != null
                        ? response.getJSONObject("error").optString("message", "خطای API")
                        : "خطای ارتباط با سرویس (" + status + ")";
                throw new IllegalStateException(message);
            }
            return response;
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
}
