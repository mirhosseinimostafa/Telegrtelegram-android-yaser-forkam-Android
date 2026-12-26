package org.telegram.messenger.ai;

import android.content.Context;
import android.os.Build;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.proxy.ProxyPoolController;

import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Narrow allowlisted tools exposed to the assistant; no arbitrary app execution. */
public final class ChatGPTToolRouter {
    private final Context context;
    private final ProxyPoolController proxyController;
    private final ChatGPTAssistantPermissions permissions;

    public ChatGPTToolRouter(Context context) {
        this.context = context.getApplicationContext();
        proxyController = ProxyPoolController.getInstance(this.context);
        permissions = new ChatGPTAssistantPermissions(this.context);
    }

    public String execute(String name, String arguments) {
        try {
            if (arguments != null && !arguments.trim().isEmpty()) new JSONObject(arguments);
            if ("get_proxy_pool_status".equals(name)) {
                if (!permissions.isGranted(ChatGPTAssistantPermissions.Capability.PROXY_MANAGER)) {
                    return error("Proxy-manager status access has not been granted.");
                }
                JSONObject result = new JSONObject();
                result.put("automatic_pool_size", proxyController.getRepository().getEntries().size());
                result.put("healthy_candidates", proxyController.getRepository().getAvailableEntries().size());
                result.put("capacity", proxyController.getRepository().getCapacity());
                result.put("automatic_management_enabled", proxyController.isAutoEnabled());
                result.put("proxy_hunter_enabled", proxyController.isHunterEnabled());
                result.put("selected_proxy_hunter_chats", proxyController.getSelectedChats().size());
                return result.toString();
            }
            if ("scan_selected_proxy_chats".equals(name)) {
                if (!proxyController.isHunterEnabled()) {
                    return error("Proxy hunting is disabled or no chats were authorized by the user.");
                }
                CountDownLatch latch = new CountDownLatch(1);
                AtomicReference<String> result = new AtomicReference<>(
                        error("Scan timed out; it may continue on the next foreground cycle."));
                proxyController.scanSelectedChats((chats, messages, added) -> {
                    try {
                        JSONObject summary = new JSONObject();
                        summary.put("chats_scanned", chats);
                        summary.put("messages_read", messages);
                        summary.put("new_proxy_candidates", added);
                        summary.put("pool_size", proxyController.getRepository().getEntries().size());
                        result.set(summary.toString());
                    } catch (Exception ignored) {
                    } finally {
                        latch.countDown();
                    }
                });
                latch.await(90, TimeUnit.SECONDS);
                return result.get();
            }
            if ("get_telegram_storage_status".equals(name)) {
                if (!permissions.isGranted(ChatGPTAssistantPermissions.Capability.LOCAL_FILES)) {
                    return error("Local Telegram-file access has not been granted.");
                }
                JSONObject result = new JSONObject();
                result.put("all_files_access", Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager());
                JSONArray folders = new JSONArray();
                addFolder(folders, "Pictures/Telegram");
                addFolder(folders, "Movies/Telegram");
                addFolder(folders, "Music/Telegram");
                addFolder(folders, "Documents/Telegram");
                addFolder(folders, "Download/Telegram");
                result.put("folders", folders);
                return result.toString();
            }
            if ("get_app_settings_status".equals(name)) {
                if (!permissions.isGranted(ChatGPTAssistantPermissions.Capability.APP_SETTINGS)) {
                    return error("App-settings access has not been granted.");
                }
                JSONObject result = new JSONObject();
                result.put("application_name", context.getApplicationInfo()
                        .loadLabel(context.getPackageManager()).toString());
                result.put("automatic_proxy_management", proxyController.isAutoEnabled());
                result.put("proxy_hunter", proxyController.isHunterEnabled());
                result.put("authorized_proxy_hunter_chats", proxyController.getSelectedChats().size());
                result.put("authorized_assistant_chats",
                        permissions.getSelectedDialogIds().size());
                return result.toString();
            }
            return error("Tool is not allowlisted.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return error("Tool execution was interrupted.");
        } catch (Exception e) {
            return error("Tool failed safely.");
        }
    }

    private void addFolder(JSONArray folders, String relativePath) throws Exception {
        File root = Environment.getExternalStorageDirectory();
        File folder = new File(root, relativePath);
        JSONObject item = new JSONObject();
        item.put("path", folder.getAbsolutePath());
        item.put("exists", folder.isDirectory());
        item.put("entries", folder.isDirectory() && folder.list() != null
                ? Math.min(folder.list().length, 500) : 0);
        folders.put(item);
    }

    private static String error(String message) {
        try {
            JSONObject result = new JSONObject();
            result.put("error", message);
            return result.toString();
        } catch (Exception ignored) {
            return "{\"error\":\"Tool failed safely.\"}";
        }
    }
}
