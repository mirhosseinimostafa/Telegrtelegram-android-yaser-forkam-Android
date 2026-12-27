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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** User-owned API-key transport for general-purpose assistant chat. */
public final class ChatGPTApiClient {
    public interface Callback {
        void onSuccess(String answer);
        void onError(String message);
        default void onProgress(String partialAnswer) {}
    }

    public static final class Model {
        public final String id;
        public Model(String id) { this.id = id; }
        @Override public String toString() { return id; }
    }

    public interface ModelsCallback {
        void onSuccess(List<Model> models);
        void onError(String message);
    }

    private static final String API_PROFILE = "openai_api";
    private static final String API_URL = "https://api.openai.com/v1/chat/completions";
    private static final String MODELS_URL = "https://api.openai.com/v1/models";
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

    public void fetchAvailableModels(ModelsCallback callback) {
        executor.execute(() -> {
            try {
                String apiKey = readApiKey();
                List<Model> models = fetchModels(apiKey);
                if (callback != null) callback.onSuccess(models);
            } catch (Exception e) {
                if (callback != null) callback.onError(e.getMessage() == null
                        ? "دریافت مدل‌های API ناموفق بود" : e.getMessage());
            }
        });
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
        send(conversationId, prompt, null, callback);
    }

    public void send(String conversationId, String prompt, String selectedModel, Callback callback) {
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
                String apiKey = readApiKey();
                String model = selectedModel == null || selectedModel.trim().isEmpty()
                        ? DEFAULT_MODEL : selectedModel.trim();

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
                    request.put("model", model);
                    request.put("stream", true);
                    request.put("messages", messages);
                    request.put("tools", buildTools());
                    request.put("tool_choice", "auto");

                    JSONObject response = postStreamingChatCompletion(apiKey, request, callback);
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

    private String readApiKey() throws Exception {
        String raw = secureStore.getCredential(API_PROFILE);
        if (raw == null) throw new IllegalStateException("ابتدا کلید API شخصی را وارد کن");
        String apiKey = new JSONObject(raw).optString("key", "");
        if (apiKey.isEmpty()) throw new IllegalStateException("کلید API ذخیره نشده است");
        return apiKey;
    }

    private static List<Model> fetchModels(String apiKey) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(MODELS_URL).openConnection();
        try {
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(20000);
            connection.setReadTimeout(30000);
            connection.setRequestProperty("Authorization", "Bearer " + apiKey);
            int status = connection.getResponseCode();
            JSONObject response = new JSONObject(readAll(status >= 200 && status < 300
                    ? connection.getInputStream() : connection.getErrorStream()));
            if (status < 200 || status >= 300) {
                JSONObject error = response.optJSONObject("error");
                throw new IllegalStateException(error == null ? "دریافت مدل‌های API ناموفق بود"
                        : error.optString("message", "دریافت مدل‌ها ناموفق بود"));
            }
            JSONArray data = response.optJSONArray("data");
            ArrayList<Model> result = new ArrayList<>();
            if (data != null) {
                for (int i = 0; i < data.length(); i++) {
                    JSONObject item = data.optJSONObject(i);
                    if (item == null) continue;
                    String id = item.optString("id", "");
                    if (id.startsWith("gpt-") || id.matches("o[0-9].*") || id.startsWith("chatgpt-")) {
                        result.add(new Model(id));
                    }
                }
            }
            if (result.isEmpty()) throw new IllegalStateException("مدل سازگار با گفتگوی متنی در حساب API پیدا نشد");
            return Collections.unmodifiableList(result);
        } finally {
            connection.disconnect();
        }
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

    /** Streams text and assembles fragmented tool-call arguments before returning a normal chat message. */
    private static JSONObject postStreamingChatCompletion(String apiKey, JSONObject request,
                                                           Callback callback) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(API_URL).openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(20000);
            connection.setReadTimeout(120000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Authorization", "Bearer " + apiKey);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Accept", "text/event-stream");
            byte[] body = request.toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(body.length);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(body);
            }

            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                JSONObject errorResponse = new JSONObject(readAll(connection.getErrorStream()));
                String message = errorResponse.optJSONObject("error") != null
                        ? errorResponse.getJSONObject("error").optString("message", "خطای API")
                        : "خطای ارتباط با سرویس (" + status + ")";
                throw new IllegalStateException(message);
            }

            StringBuilder content = new StringBuilder();
            TreeMap<Integer, JSONObject> toolCalls = new TreeMap<>();
            boolean done = false;
            String finishReason = "";
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    connection.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.startsWith("data:")) continue;
                    String data = line.substring(5).trim();
                    if (data.isEmpty()) continue;
                    if ("[DONE]".equals(data)) {
                        done = true;
                        break;
                    }
                    JSONObject event = new JSONObject(data);
                    if (event.has("error")) {
                        JSONObject error = event.optJSONObject("error");
                        throw new IllegalStateException(error == null ? "خطای جریان Chat Completions"
                                : error.optString("message", "خطای جریان Chat Completions"));
                    }
                    JSONArray choices = event.optJSONArray("choices");
                    if (choices == null || choices.length() == 0) continue;
                    JSONObject choice = choices.optJSONObject(0);
                    if (choice == null) continue;
                    String reason = choice.optString("finish_reason", "");
                    if (!reason.isEmpty() && !"null".equals(reason)) finishReason = reason;
                    JSONObject delta = choice.optJSONObject("delta");
                    if (delta == null) continue;
                    String textDelta = delta.optString("content", "");
                    if (!textDelta.isEmpty()) {
                        content.append(textDelta);
                        if (callback != null) {
                            String partial = content.toString();
                            AndroidUtilities.runOnUIThread(() -> callback.onProgress(partial));
                        }
                    }
                    JSONArray callDeltas = delta.optJSONArray("tool_calls");
                    if (callDeltas != null) {
                        for (int i = 0; i < callDeltas.length(); i++) {
                            JSONObject fragment = callDeltas.optJSONObject(i);
                            if (fragment == null) continue;
                            int index = fragment.optInt("index", i);
                            JSONObject assembled = toolCalls.get(index);
                            if (assembled == null) {
                                assembled = new JSONObject();
                                assembled.put("type", "function");
                                assembled.put("function", new JSONObject());
                                toolCalls.put(index, assembled);
                            }
                            String id = fragment.optString("id", "");
                            if (!id.isEmpty()) assembled.put("id", id);
                            JSONObject fragmentFunction = fragment.optJSONObject("function");
                            if (fragmentFunction != null) {
                                JSONObject function = assembled.getJSONObject("function");
                                String name = fragmentFunction.optString("name", "");
                                if (!name.isEmpty()) function.put("name",
                                        function.optString("name", "") + name);
                                String arguments = fragmentFunction.optString("arguments", "");
                                if (!arguments.isEmpty()) function.put("arguments",
                                        function.optString("arguments", "") + arguments);
                            }
                        }
                    }
                }
            }
            if (!done || finishReason.isEmpty()) {
                throw new IllegalStateException("جریان Chat Completions بدون پایان معتبر متوقف شد");
            }

            JSONObject message = new JSONObject();
            message.put("role", "assistant");
            message.put("content", content.toString());
            if (!toolCalls.isEmpty()) {
                JSONArray assembledCalls = new JSONArray();
                for (Map.Entry<Integer, JSONObject> entry : toolCalls.entrySet()) {
                    JSONObject call = entry.getValue();
                    if (call.optString("id", "").isEmpty()) {
                        throw new IllegalStateException("شناسه فراخوانی ابزار در جریان ناقص است");
                    }
                    assembledCalls.put(call);
                }
                message.put("tool_calls", assembledCalls);
            }
            JSONObject choice = new JSONObject();
            choice.put("message", message);
            choice.put("finish_reason", finishReason);
            JSONArray choices = new JSONArray();
            choices.put(choice);
            JSONObject result = new JSONObject();
            result.put("choices", choices);
            return result;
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
