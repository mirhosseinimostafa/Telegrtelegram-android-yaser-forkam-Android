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

/**
 * App-scoped ChatGPT-plan requests for selected Telegram content only.
 * General-purpose chat remains on the separately billed user API-key path.
 */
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
    }

    private static final String API_URL = "https://api.openai.com/v1/responses";
    private static final String MODEL = "gpt-4.1-mini";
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
            HttpURLConnection connection = null;
            try {
                String accessToken = signIn.getValidAccessToken(clientId);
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
                    taskInstruction += "\\nAdditional user instruction: " + userInstruction.trim();
                }
                String input = taskInstruction + "\\n\\nSelected Telegram content (user-approved):\\n"
                        + selectedMessages;

                JSONObject request = new JSONObject();
                request.put("model", MODEL);
                request.put("input", input);
                request.put("store", false);

                connection = (HttpURLConnection) new URL(API_URL).openConnection();
                connection.setRequestMethod("POST");
                connection.setConnectTimeout(20000);
                connection.setReadTimeout(60000);
                connection.setDoOutput(true);
                connection.setRequestProperty("Authorization", "Bearer " + accessToken);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] body = request.toString().getBytes(StandardCharsets.UTF_8);
                connection.setFixedLengthStreamingMode(body.length);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(body);
                }

                int status = connection.getResponseCode();
                JSONObject response = new JSONObject(readAll(status >= 200 && status < 300
                        ? connection.getInputStream() : connection.getErrorStream()));
                if (status < 200 || status >= 300) {
                    JSONObject error = response.optJSONObject("error");
                    throw new IllegalStateException(error == null
                            ? "خطای Responses API (" + status + ")"
                            : error.optString("message", "درخواست ChatGPT ناموفق بود"));
                }
                String outputText = response.optString("output_text", "");
                if (outputText.isEmpty()) {
                    JSONArray output = response.optJSONArray("output");
                    if (output != null) {
                        StringBuilder text = new StringBuilder();
                        for (int i = 0; i < output.length(); i++) {
                            JSONObject item = output.optJSONObject(i);
                            JSONArray content = item == null ? null : item.optJSONArray("content");
                            if (content == null) continue;
                            for (int j = 0; j < content.length(); j++) {
                                JSONObject part = content.optJSONObject(j);
                                if (part != null && "output_text".equals(part.optString("type"))) {
                                    text.append(part.optString("text", ""));
                                }
                            }
                        }
                        outputText = text.toString();
                    }
                }
                if (outputText.trim().isEmpty()) throw new IllegalStateException("پاسخ خالی دریافت شد");
                if (callback != null) callback.onSuccess(outputText);
            } catch (Exception e) {
                if (callback != null) callback.onError(e.getMessage() == null
                        ? "خطای نامشخص در درخواست ChatGPT" : e.getMessage());
            } finally {
                if (connection != null) connection.disconnect();
            }
        });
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
