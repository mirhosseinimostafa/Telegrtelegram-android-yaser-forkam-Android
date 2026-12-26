package org.telegram.messenger.proxy;

import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.ai.ChatGPTAssistantPermissions;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.Set;

/**
 * Bounded incremental scanner for chats explicitly selected for proxy hunting.
 * It reads message text only, persists pagination cursors, and never downloads
 * attachments or visits chats outside the separate proxy-hunter allowlist.
 */
public final class ProxyPoolHunter {
    public interface Listener {
        void onFinished(int chatsScanned, int messagesRead, int proxiesAdded);
    }

    private static final String PREFS = "yaser_proxy_hunter_cursor";
    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES_PER_CHAT_PER_SCAN = 5;

    private final ProxyPoolController controller;
    private final ChatGPTAssistantPermissions permissions;
    private final SharedPreferences cursors;

    public ProxyPoolHunter(Context context, ProxyPoolController controller) {
        Context appContext = context.getApplicationContext();
        this.controller = controller;
        permissions = new ChatGPTAssistantPermissions(appContext);
        cursors = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public void scanSelectedChats(Listener listener) {
        if (!permissions.isGranted(ChatGPTAssistantPermissions.Capability.PROXY_HUNTER)) {
            if (listener != null) listener.onFinished(0, 0, 0);
            return;
        }
        Set<Long> selected = permissions.getProxyHunterDialogIds();
        if (selected.isEmpty()) {
            if (listener != null) listener.onFinished(0, 0, 0);
            return;
        }
        scanNext(new ArrayList<>(selected), 0, 0, 0, listener);
    }

    private void scanNext(ArrayList<Long> dialogs, int index, int messagesRead,
                          int proxiesAdded, Listener listener) {
        if (index >= dialogs.size()) {
            if (listener != null) listener.onFinished(dialogs.size(), messagesRead, proxiesAdded);
            return;
        }
        long dialogId = dialogs.get(index);
        int account = UserConfig.selectedAccount;
        if (DialogObject.isEncryptedDialog(dialogId)) {
            scanNext(dialogs, index + 1, messagesRead, proxiesAdded, listener);
            return;
        }
        MessagesController messagesController = MessagesController.getInstance(account);
        if (dialogId < 0) {
            TLRPC.Chat chat = messagesController.getChat(-dialogId);
            if (chat != null && chat.noforwards) {
                scanNext(dialogs, index + 1, messagesRead, proxiesAdded, listener);
                return;
            }
        }
        TLRPC.InputPeer peer = messagesController.getInputPeer(dialogId);
        if (peer == null || !permissions.canScanDialog(dialogId)) {
            scanNext(dialogs, index + 1, messagesRead, proxiesAdded, listener);
            return;
        }

        String key = Long.toString(dialogId);
        int completedCursor = cursors.getInt("complete_" + key, 0);
        int offsetCursor = cursors.getInt("offset_" + key, 0);
        int highestSeen = cursors.getInt("highest_" + key, completedCursor);
        fetchPage(dialogs, index, dialogId, peer, completedCursor, offsetCursor,
                highestSeen, 0, 0, 0, messagesRead, proxiesAdded, listener);
    }

    private void fetchPage(ArrayList<Long> dialogs, int dialogIndex, long dialogId,
                           TLRPC.InputPeer peer, int completedCursor, int offsetCursor,
                           int highestSeen, int page, int chatRead, int chatAdded,
                           int messagesRead, int proxiesAdded, Listener listener) {
        if (!permissions.canScanDialog(dialogId)) {
            scanNext(dialogs, dialogIndex + 1, messagesRead + chatRead,
                    proxiesAdded + chatAdded, listener);
            return;
        }

        int account = UserConfig.selectedAccount;
        TLRPC.TL_messages_getHistory request = new TLRPC.TL_messages_getHistory();
        request.peer = peer;
        request.offset_id = offsetCursor;
        request.offset_date = 0;
        request.add_offset = 0;
        request.limit = PAGE_SIZE;
        request.max_id = offsetCursor;
        request.min_id = completedCursor;
        request.hash = 0;

        ConnectionsManager.getInstance(account).sendRequest(request, (response, error) -> {
            if (error != null || !(response instanceof TLRPC.messages_Messages)) {
                AndroidUtilities.runOnUIThread(() ->
                        scanNext(dialogs, dialogIndex + 1, messagesRead + chatRead,
                                proxiesAdded + chatAdded, listener));
                return;
            }
            TLRPC.messages_Messages result = (TLRPC.messages_Messages) response;
            int pageHighest = highestSeen;
            int pageOldest = Integer.MAX_VALUE;
            int readNow = 0;
            int addedNow = 0;
            for (TLRPC.Message message : result.messages) {
                if (message == null || message.id <= completedCursor) continue;
                pageHighest = Math.max(pageHighest, message.id);
                pageOldest = Math.min(pageOldest, message.id);
                readNow++;
                if (message.noforwards) continue;
                if (message.message != null && !message.message.isEmpty()) {
                    addedNow += controller.ingestAuthorizedMessageText(dialogId,
                            message.message, "Telegram dialog " + dialogId);
                }
            }

            int totalRead = chatRead + readNow;
            int totalAdded = chatAdded + addedNow;
            boolean hasOlderPage = result.messages.size() >= PAGE_SIZE
                    && pageOldest != Integer.MAX_VALUE && pageOldest > completedCursor;

            if (hasOlderPage && page + 1 < MAX_PAGES_PER_CHAT_PER_SCAN) {
                cursors.edit()
                        .putInt("offset_" + dialogId, pageOldest)
                        .putInt("highest_" + dialogId, pageHighest)
                        .apply();
                fetchPage(dialogs, dialogIndex, dialogId, peer, completedCursor,
                        pageOldest, pageHighest, page + 1, totalRead, totalAdded,
                        messagesRead, proxiesAdded, listener);
                return;
            }

            if (hasOlderPage) {
                // Continue from this older offset on the next foreground scan.
                cursors.edit()
                        .putInt("offset_" + dialogId, pageOldest)
                        .putInt("highest_" + dialogId, pageHighest)
                        .apply();
            } else {
                cursors.edit()
                        .putInt("complete_" + dialogId, pageHighest)
                        .remove("offset_" + dialogId)
                        .remove("highest_" + dialogId)
                        .apply();
            }

            AndroidUtilities.runOnUIThread(() ->
                    scanNext(dialogs, dialogIndex + 1, messagesRead + totalRead,
                            proxiesAdded + totalAdded, listener));
        });
    }
}
