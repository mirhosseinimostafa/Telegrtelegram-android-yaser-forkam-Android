package org.telegram.messenger.ai;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** App-scoped ChatGPT-plan requests for user-selected Telegram content only. */
public final class ChatGPTPlanTaskClient {
    public enum Task {
        SUMMARIZE_SELECTED_MESSAGES,
        TRANSLATE_SELECTED_MESSAGES,
        EXPLAIN_SELECTED_MESSAGES,
        DRAFT_REPLY_TO_SELECTED_MESSAGES
    }

    public interface Callback {
        void onSuccess(String result);
        void onError(String message);
        default void onProgress(String partialText) {}
    }

    private static final String API_BASE = "https://api.openai.com/v1";
    private final ChatGPTSignInWithChatGPT signIn;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    public ChatGPTPlanTaskClient(Context context) {
        signIn = new ChatGPTSignInWithChatGPT(context.getApplicationContext());
    }

    public void runTelegramTask(String clientId, Task task, String selectedMessages,
                                String userInstruction, Callback callback) {
        if (task == null || selectedMessages == null || selectedMessages.trim().isEmpty()) {
            if (callback != null) callback.onError("محتوای انتخاب‌شده خالی است");
            return;
        }
        if (!signIn.hasPlanUsageAuthorization(clientId)) {
            if (callback != null) callback.onError("این حساب مجوز استفاده از سهمیه ChatGPT را نداده است");
            return;
        }
        executor.execute(() -> {
            try {
                String accessToken = signIn.getValidAccessToken(clientId);
                String model = fetchFirstAvailableModel(accessToken);
                String taskInstruction;
                switch (task) {
                    case SUMMARIZE_SELECTED_MESSAGES:
                        taskInstruction = "Summarize the following user-selected Telegram messages. Extract key points and action items.";
                        break;
                    case TRANSLATE_SELECTED_MESSAGES:
                        taskInstruction = "Translate the following user-selected Telegram messages into Persian. Preserve names, links and meaning.";
                        break;
                    case EXPLAIN_SELECTED_MESSAGES:
                        taskInstruction = "Explain the meaning and context of the following user-selected Telegram messages.";
                        break;
                    case DRAFT_REPLY_TO_SELECTED_MESSAGES:
                        taskInstruction = "Draft a concise, appropriate reply to the following user-selected Telegram messages.";
                        break;
                    default:
                        throw new IllegalArgumentException("Unsupported Telegram task");
                }
                if (userInstruction != null && !userInstruction.trim().isEmpty()) {
                    taskInstruction += "\nAdditional user instruction: " + userInstruction.trim();
                }
                String input = taskInstruction + "\n\nSelected Telegram content (user-approved):\n"
                        + selectedMessages;

                JSONObject request = new JSONObject();
                request.put("model", model);
                request.put("input", input);
                request.put("store", false);
                request.put("stream", true);

                HttpURLConnection connection = (HttpURLConnection) new URL(API_BASE + "/responses").openConnection();
                try {
                    connection.setRequestMethod("POST");
                    connection.setConnectTimeout(20000);
                    connection.setReadTimeout(90000);
                    connection.setDoOutput(true);
                    connection.setRequestProperty("Authorization", "Bearer " + accessToken);
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    connection.setRequestProperty("Accept", "text/event-stream");
                    byte[] body = request.toString().getBytes(StandardCharsets.UTF_8);
                    connection.setFixedLengthStreamingMode(body.length);
                    try (OutputStream output = connection.getOutputStream()) {
                        output.write(body);
                    }

                    int status = connection.getResponseCode();
                    if (status < 200 || status >= 300) {
                        String errorBody = readAll(connection.getErrorStream());
                        JSONObject errorResponse = new JSONObject(errorBody);
                        JSONObject error = errorResponse.optJSONObject("error");
                        throw new IllegalStateException(error == null
                                ? "خطای Responses API (" + status + ")"
                                : error.optString("message", "درخواست ChatGPT ناموفق بود"));
                    }
                    String outputText = readResponseStream(connection.getInputStream(), callback);
                    if (outputText.trim().isEmpty()) throw new IllegalStateException("پاسخ خالی دریافت شد");
                    if (callback != null) callback.onSuccess(outputText);
                } finally {
                    connection.disconnect();
                }
            } catch (Exception e) {
                if (callback != null) callback.onError(e.getMessage() == null
                        ? "خطای نامشخص در درخواست ChatGPT" : e.getMessage());
            }
        });
    }

    /** Uses the model catalog granted to this connected ChatGPT account; never guesses a model ID. */
    private static String fetchFirstAvailableModel(String accessToken) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(API_BASE + "/models").openConnection();
        try {
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(20000);
            connection.setReadTimeout(30000);
            connection.setRequestProperty("Authorization", "Bearer " + accessToken);
            int status = connection.getResponseCode();
            JSONObject response = new JSONObject(readAll(status >= 200 && status < 300
                    ? connection.getInputStream() : connection.getErrorStream()));
            if (status < 200 || status >= 300) {
                JSONObject error = response.optJSONObject("error");
                throw new IllegalStateException(error == null ? "دریافت فهرست مدل‌های مجاز ناموفق بود"
                        : error.optString("message", "دریافت مدل‌ها ناموفق بود"));
            }
            JSONArray models = response.optJSONArray("models");
            if (models == null) models = response.optJSONArray("data");
            if (models != null) {
                for (int i = 0; i < models.length(); i++) {
                    JSONObject item = models.optJSONObject(i);
                    if (item == null) continue;
                    String slug = item.optString("slug", item.optString("id", ""));
                    if (!slug.isEmpty() && (!item.has("visibility")
                            || "list".equalsIgnoreCase(item.optString("visibility")))) {
                        return slug;
                    }
                }
            }
            throw new IllegalStateException("برای این حساب مدل قابل استفاده‌ای در فهرست مجاز پیدا نشد");
        } finally {
            connection.disconnect();
        }
    }

    /** Consumes SSE deltas and accepts the result only after response.completed. */
    private static String readResponseStream(InputStream stream, Callback callback) throws Exception {
        StringBuilder output = new StringBuilder();
        boolean completed = false;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.startsWith("data:")) continue;
                String data = line.substring(5).trim();
                if (data.isEmpty() || "[DONE]".equals(data)) continue;
                JSONObject event = new JSONObject(data);
                String type = event.optString("type", "");
                if ("response.output_text.delta".equals(type)) {
                    String delta = event.optString("delta", "");
                    if (!delta.isEmpty()) {
                        output.append(delta);
                        if (callback != null) callback.onProgress(output.toString());
                    }
                } else if ("response.failed".equals(type) || "error".equals(type)) {
                    JSONObject error = event.optJSONObject("error");
                    throw new IllegalStateException(error == null
                            ? "تولید پاسخ در Responses API ناموفق شد"
                            : error.optString("message", "تولید پاسخ ناموفق شد"));
                } else if ("response.completed".equals(type)) {
                    completed = true;
                }
            }
        }
        if (!completed) throw new IllegalStateException("جریان پاسخ بدون رویداد response.completed پایان یافت");
        return output.toString();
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
