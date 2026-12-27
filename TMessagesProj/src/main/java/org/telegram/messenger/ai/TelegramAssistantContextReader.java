package org.telegram.messenger.ai;

import android.content.Context;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import java.util.ArrayList;
import java.util.Set;

/** Explicit reader for recent text from assistant-approved chats. */
public final class TelegramAssistantContextReader {
    public interface Callback {
        void onLoaded(String contextText, int messagesRead, String warning);
        void onError(String message);
    }
    private static final int PER_CHAT_LIMIT = 15;
    private static final int MAX_TOTAL_CHARS = 12000;
    private final ChatGPTAssistantPermissions permissions;

    public TelegramAssistantContextReader(Context context) {
        permissions = new ChatGPTAssistantPermissions(context.getApplicationContext());
    }

    public void readRecentSelectedChats(Callback callback) {
        if (!permissions.isGranted(ChatGPTAssistantPermissions.Capability.SELECTED_CHATS)) {
            if (callback != null) callback.onError("دسترسی خواندن چت‌ها فعال نیست");
            return;
        }
        Set<Long> selected = permissions.getSelectedDialogIds();
        if (selected.isEmpty()) {
            if (callback != null) callback.onError("هیچ گفت‌وگوی مجازی انتخاب نشده است");
            return;
        }
        readNext(new ArrayList<>(selected), 0, new StringBuilder(), 0, 0, callback);
    }

    private void readNext(ArrayList<Long> dialogs, int index, StringBuilder output,
                          int count, int skipped, Callback callback) {
        if (!permissions.isGranted(ChatGPTAssistantPermissions.Capability.SELECTED_CHATS)) {
            if (callback != null) callback.onError("مجوز خواندن چت‌ها هنگام پردازش لغو شد؛ هیچ محتوای دیگری خوانده نشد");
            return;
        }
        if (index >= dialogs.size() || output.length() >= MAX_TOTAL_CHARS) {
            if (callback != null) callback.onLoaded(output.toString(), count,
                    skipped > 0 ? "محتوای محافظت‌شده، محرمانه یا بدون متن نادیده گرفته شد." : "");
            return;
        }
        long dialogId = dialogs.get(index);
        if (!permissions.canReadDialog(dialogId)) {
            readNext(dialogs, index + 1, output, count, skipped + 1, callback);
            return;
        }
        if (DialogObject.isEncryptedDialog(dialogId)) {
            readNext(dialogs, index + 1, output, count, skipped + 1, callback);
            return;
        }
        int account = UserConfig.selectedAccount;
        MessagesController messages = MessagesController.getInstance(account);
        if (dialogId < 0) {
            TLRPC.Chat chat = messages.getChat(-dialogId);
            if (chat != null && chat.noforwards) {
                readNext(dialogs, index + 1, output, count, skipped + 1, callback);
                return;
            }
        }
        TLRPC.InputPeer peer = messages.getInputPeer(dialogId);
        if (peer == null) {
            readNext(dialogs, index + 1, output, count, skipped + 1, callback);
            return;
        }
        TLRPC.TL_messages_getHistory request = new TLRPC.TL_messages_getHistory();
        request.peer = peer;
        request.offset_id = 0;
        request.offset_date = 0;
        request.add_offset = 0;
        request.limit = PER_CHAT_LIMIT;
        request.max_id = 0;
        request.min_id = 0;
        request.hash = 0;
        ConnectionsManager.getInstance(account).sendRequest(request, (response, error) -> {
            // Permission may be revoked while the network request is in flight.
            if (!permissions.canReadDialog(dialogId)) {
                AndroidUtilities.runOnUIThread(() -> {
                    if (callback != null) callback.onError("مجوز این گفت‌وگو لغو شد؛ محتوای دریافتی به دستیار تحویل داده نشد");
                });
                return;
            }
            if (error != null || !(response instanceof TLRPC.messages_Messages)) {
                AndroidUtilities.runOnUIThread(() ->
                        readNext(dialogs, index + 1, output, count, skipped + 1, callback));
                return;
            }
            TLRPC.messages_Messages result = (TLRPC.messages_Messages) response;
            StringBuilder chatText = new StringBuilder();
            int read = 0;
            int ignored = 0;
            for (int i = result.messages.size() - 1; i >= 0; i--) {
                TLRPC.Message message = result.messages.get(i);
                if (message == null || message.noforwards || message.message == null
                        || message.message.trim().isEmpty()) {
                    ignored++;
                    continue;
                }
                int remaining = MAX_TOTAL_CHARS - output.length() - chatText.length();
                if (remaining <= 0) break;
                String line = message.message.trim();
                if (line.length() > remaining) line = line.substring(0, remaining);
                chatText.append(line).append("\n");
                read++;
            }
            if (chatText.length() > 0) {
                output.append("[گفت‌وگو ").append(dialogId).append("]\n")
                        .append(chatText).append("\n");
            }
            final int finalRead = read;
            final int finalIgnored = ignored;
            AndroidUtilities.runOnUIThread(() ->
                    readNext(dialogs, index + 1, output, count + finalRead,
                            skipped + finalIgnored, callback));
        });
    }
}
