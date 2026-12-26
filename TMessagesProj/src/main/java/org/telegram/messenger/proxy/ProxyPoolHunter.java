package org.telegram.messenger.proxy;

import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.ai.ChatGPTAssistantPermissions;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.messenger.MessagesController;

import java.util.Set;

/**
 * Bounded, incremental scanner for chats explicitly selected by the user.
 * Reads message text only; never downloads media or accesses unselected chats.
 */
public final class ProxyPoolHunter {
    public interface Listener {
        void onFinished(int chatsScanned, int messagesRead, int proxiesAdded);
    }

    private static final String PREFS = "yaser_proxy_hunter_cursor";
    private static final int PAGE_SIZE = 100;
    private final Context context;
    private final ProxyPoolController controller;
    private final ChatGPTAssistantPermissions permissions;
    private final SharedPreferences cursors;

    public ProxyPoolHunter(Context context, ProxyPoolController controller) {
        this.context = context.getApplicationContext();
        this.controller = controller;
        permissions = new ChatGPTAssistantPermissions(this.context);
        cursors = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public void scanSelectedChats(Listener listener) {
        if (!permissions.isGranted(ChatGPTAssistantPermissions.Capability.PROXY_HUNTER)
                || !permissions.isGranted(ChatGPTAssistantPermissions.Capability.SELECTED_CHATS)) {
            if (listener != null) listener.onFinished(0, 0, 0);
            return;
        }
        Set<Long> selected = permissions.getProxyHunterDialogIds();
        if (selected.isEmpty()) {
            if (listener != null) listener.onFinished(0, 0, 0);
            return;
        }
        long[] dialogIds = new long[selected.size()];
        int index = 0;
        for (Long id : selected) dialogIds[index++] = id;
        scanNext(dialogIds, 0, 0, 0, listener);
    }

    private void scanNext(long[] dialogs, int index, int messagesRead, int proxiesAdded, Listener listener) {
        if (index >= dialogs.length) {
            if (listener != null) listener.onFinished(dialogs.length, messagesRead, proxiesAdded);
            return;
        }
        long dialogId = dialogs[index];
        int account = UserConfig.selectedAccount;
        TLRPC.InputPeer peer = MessagesController.getInstance(account).getInputPeer(dialogId);
        if (peer == null) {
            scanNext(dialogs, index + 1, messagesRead, proxiesAdded, listener);
            return;
        }

        String cursorKey = "last_message_id_" + dialogId;
        int lastSeenId = cursors.getInt(cursorKey, 0);
        TLRPC.TL_messages_getHistory request = new TLRPC.TL_messages_getHistory();
        request.peer = peer;
        request.offset_id = 0;
        request.offset_date = 0;
        request.add_offset = 0;
        request.limit = PAGE_SIZE;
        request.max_id = 0;
        request.min_id = lastSeenId;
        request.hash = 0;

        ConnectionsManager.getInstance(account).sendRequest(request, (response, error) -> {
            if (error != null || !(response instanceof TLRPC.messages_Messages)) {
                AndroidUtilities.runOnUIThread(() ->
                        scanNext(dialogs, index + 1, messagesRead, proxiesAdded, listener));
                return;
            }
            TLRPC.messages_Messages result = (TLRPC.messages_Messages) response;
            int highestId = lastSeenId;
            int read = 0;
            int added = 0;
            for (TLRPC.Message message : result.messages) {
                if (message == null || message.id <= 0) continue;
                highestId = Math.max(highestId, message.id);
                read++;
                String text = message.message;
                if (text != null && !text.isEmpty()) {
                    added += controller.ingestAuthorizedMessageText(dialogId, text,
                            "Telegram dialog " + dialogId);
                }
            }
            if (highestId > lastSeenId) {
                cursors.edit().putInt(cursorKey, highestId).apply();
            }
            final int finalRead = read;
            final int finalAdded = added;
            AndroidUtilities.runOnUIThread(() ->
                    scanNext(dialogs, index + 1, messagesRead + finalRead,
                            proxiesAdded + finalAdded, listener));
        });
    }
}
