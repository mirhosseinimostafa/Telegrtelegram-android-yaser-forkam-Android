package org.telegram.messenger.ai;

import android.content.Context;

import org.json.JSONObject;
import org.telegram.messenger.proxy.ProxyPoolController;
import org.telegram.messenger.proxy.ProxyPoolRepository;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Narrow allowlisted tools exposed to the assistant; no arbitrary app execution. */
public final class ChatGPTToolRouter {
    private final ProxyPoolController proxyController;

    public ChatGPTToolRouter(Context context) {
        proxyController = ProxyPoolController.getInstance(context.getApplicationContext());
    }

    public String execute(String name, String arguments) {
        try {
            JSONObject args = arguments == null || arguments.trim().isEmpty()
                    ? new JSONObject() : new JSONObject(arguments);
            if ("get_proxy_pool_status".equals(name)) {
                int total = proxyController.getRepository().getEntries().size();
                int healthy = proxyController.getRepository().getAvailableEntries().size();
                JSONObject result = new JSONObject();
                result.put("automatic_pool_size", total);
                result.put("healthy_candidates", healthy);
                result.put("capacity", proxyController.getRepository().getCapacity());
                result.put("automatic_management_enabled", proxyController.isAutoEnabled());
                result.put("proxy_hunter_enabled", proxyController.isHunterEnabled());
                result.put("selected_proxy_hunter_chats", proxyController.getSelectedChats().size());
                return result.toString();
            }
            if ("scan_selected_proxy_chats".equals(name)) {
                if (!proxyController.isHunterEnabled()) {
                    return "{\"error\":\"Proxy hunting is disabled or no chats were authorized by the user.\"}";
                }
                CountDownLatch latch = new CountDownLatch(1);
                AtomicReference<String> result = new AtomicReference<>(
                        "{\"error\":\"Scan timed out; it may continue on the next foreground cycle.\"}");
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
                if (!latch.await(90, TimeUnit.SECONDS)) {
                    return result.get();
                }
                return result.get();
            }
            return "{\"error\":\"Tool is not allowlisted.\"}";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "{\"error\":\"Tool execution was interrupted.\"}";
        } catch (Exception e) {
            return "{\"error\":\"Tool failed safely.\"}";
        }
    }
}
