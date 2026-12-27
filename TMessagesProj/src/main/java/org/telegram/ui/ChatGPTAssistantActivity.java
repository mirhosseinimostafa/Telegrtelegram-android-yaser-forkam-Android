package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.os.Bundle;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.messenger.ai.ChatGPTApiClient;
import org.telegram.messenger.ai.ChatGPTSignInWithChatGPT;
import org.telegram.messenger.ai.ChatGPTAssistantPermissions;
import org.telegram.messenger.ai.TelegramAssistantContextReader;
import org.telegram.messenger.ai.ChatGPTPlanTaskClient;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.ai.ChatGPTConversationStore;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.DialogsActivity;

import java.util.List;
import java.util.HashSet;

/**
 * Local ChatGPT-style assistant UI. General chat uses the user's own API key
 * and clearly separate API billing; no ChatGPT subscription/session is read.
 */
public class ChatGPTAssistantActivity extends BaseFragment {
    private ChatGPTApiClient client;
    private String conversationId;
    private LinearLayout messagesContainer;
    private ScrollView messagesScroll;
    private EditText promptInput;
    private Button sendButton;
    private Button saveKeyButton;
    private EditText apiKeyInput;
    private ChatGPTSignInWithChatGPT signInClient;
    private TextView chatGptAccountStatus;
    private ChatGPTAssistantPermissions assistantPermissions;
    private TelegramAssistantContextReader contextReader;
    private TextView telegramContextStatus;
    private ChatGPTPlanTaskClient planTaskClient;
    private String selectedPlanModel = "";
    private String selectedApiModel = "";
    private String lastTelegramContext = "";

    @Override
    protected boolean useSimpleActionBar() {
        return true;
    }

    @Override
    public View createView(Context context) {
        simpleActionBar.setBackButtonImage(R.drawable.ic_ab_back);
        simpleActionBar.setTitle("دستیار هوشمند");
        simpleActionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) finishFragment();
            }
        });

        client = new ChatGPTApiClient(context);
        signInClient = new ChatGPTSignInWithChatGPT(context);
        assistantPermissions = new ChatGPTAssistantPermissions(context);
        contextReader = new TelegramAssistantContextReader(context);
        planTaskClient = new ChatGPTPlanTaskClient(context);
        conversationId = client.createConversation();

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(10), dp(14), dp(12));
        root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite, resourceProvider));

        LinearLayout controlsContainer = new LinearLayout(context);
        controlsContainer.setOrientation(LinearLayout.VERTICAL);
        ScrollView controlsScroll = new ScrollView(context);

        TextView billingNote = new TextView(context);
        billingNote.setText("حالت گفتگوی عمومی با کلید API شخصی کار می‌کند؛ هزینه API جدا از اشتراک ChatGPT محاسبه می‌شود.");
        billingNote.setTextSize(12);
        billingNote.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText, resourceProvider));
        controlsContainer.addView(billingNote, new LinearLayout.LayoutParams(-1, -2));

        chatGptAccountStatus = new TextView(context);
        chatGptAccountStatus.setTextSize(13);
        chatGptAccountStatus.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourceProvider));
        controlsContainer.addView(chatGptAccountStatus, new LinearLayout.LayoutParams(-1, -2));

        Button signInButton = new Button(context);
        signInButton.setText("ورود رسمی با حساب ChatGPT");
        controlsContainer.addView(signInButton, new LinearLayout.LayoutParams(-1, dp(44)));
        signInButton.setOnClickListener(v -> {
            signInButton.setEnabled(false);
            signInClient.signIn(getParentActivity(), new ChatGPTSignInWithChatGPT.Callback() {
                @Override
                public void onSuccess(ChatGPTSignInWithChatGPT.Profile profile) {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (fragmentView == null) return;
                        signInButton.setEnabled(true);
                        selectedPlanModel = "";
                        updateChatGptAccountStatus();
                        String message = profile.planUsageGranted
                                ? "حساب شناسایی شد و مجوز استفاده از پلن در توکن وجود دارد؛ خلاصه‌سازی پیام‌های انتخاب‌شده با این مجوز فعال است."
                                : "حساب شناسایی شد؛ مجوز استفاده از پلن در توکن اعطا نشده است.";
                        Toast.makeText(getParentActivity(), message, Toast.LENGTH_LONG).show();
                    });
                }

                @Override
                public void onError(String message) {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (fragmentView == null) return;
                        signInButton.setEnabled(true);
                        Toast.makeText(getParentActivity(), message, Toast.LENGTH_LONG).show();
                    });
                }
            });
        });

        Button disconnectButton = new Button(context);
        disconnectButton.setText("قطع اتصال حساب ChatGPT");
        controlsContainer.addView(disconnectButton, new LinearLayout.LayoutParams(-1, dp(40)));
        disconnectButton.setOnClickListener(v -> {
            disconnectButton.setEnabled(false);
            signInClient.disconnectActive(remoteRevoked -> AndroidUtilities.runOnUIThread(() -> {
                if (fragmentView == null) return;
                disconnectButton.setEnabled(true);
                updateChatGptAccountStatus();
                Toast.makeText(getParentActivity(), remoteRevoked
                        ? "نشست ChatGPT از سمت OpenAI لغو و اطلاعات محلی پاک شد"
                        : "اطلاعات محلی پاک شد؛ لغو نشست از سمت OpenAI تأیید نشد. در تنظیمات ChatGPT نیز اتصال را قطع کن.",
                        Toast.LENGTH_LONG).show();
            }));
        });
        updateChatGptAccountStatus();

        apiKeyInput = new EditText(context);
        apiKeyInput.setSingleLine(true);
        apiKeyInput.setTextSize(14);
        apiKeyInput.setHint("کلید API شخصی OpenAI (با sk-)");
        apiKeyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout.LayoutParams keyParams = new LinearLayout.LayoutParams(-1, dp(48));
        keyParams.topMargin = dp(8);
        controlsContainer.addView(apiKeyInput, keyParams);

        saveKeyButton = new Button(context);
        saveKeyButton.setText("ذخیره امن کلید API");
        controlsContainer.addView(saveKeyButton, new LinearLayout.LayoutParams(-1, dp(44)));
        saveKeyButton.setOnClickListener(v -> {
            try {
                client.saveApiKey(apiKeyInput.getText().toString());
                selectedApiModel = "";
                apiKeyInput.setText("");
                Toast.makeText(getParentActivity(), "کلید به‌صورت رمزگذاری‌شده ذخیره شد", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(getParentActivity(), e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });

        Button chooseApiModel = new Button(context);
        chooseApiModel.setText("انتخاب مدل گفتگوی عمومی با API");
        controlsContainer.addView(chooseApiModel, new LinearLayout.LayoutParams(-1, dp(40)));
        chooseApiModel.setOnClickListener(v -> {
            if (!client.hasApiKey()) {
                Toast.makeText(getParentActivity(), "ابتدا کلید API شخصی را ذخیره کن", Toast.LENGTH_LONG).show();
                return;
            }
            chooseApiModel.setEnabled(false);
            chooseApiModel.setText("در حال دریافت مدل‌های API...");
            client.fetchAvailableModels(new ChatGPTApiClient.ModelsCallback() {
                @Override
                public void onSuccess(List<ChatGPTApiClient.Model> models) {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (fragmentView == null) return;
                        chooseApiModel.setEnabled(true);
                        String[] labels = new String[models.size()];
                        int selected = 0;
                        for (int i = 0; i < models.size(); i++) {
                            labels[i] = models.get(i).id;
                            if (models.get(i).id.equals(selectedApiModel)) selected = i;
                        }
                        new org.telegram.ui.ActionBar.AlertDialog.Builder(getParentActivity())
                                .setTitle("مدل‌های در دسترس API")
                                .setItems(labels, (dialog, which) -> {
                                    if (which >= 0 && which < models.size()) {
                                        selectedApiModel = models.get(which).id;
                                        chooseApiModel.setText("مدل عمومی: " + selectedApiModel);
                                    }
                                }).show();
                        if (selectedApiModel.isEmpty() && !models.isEmpty()) {
                            selectedApiModel = models.get(selected).id;
                            chooseApiModel.setText("مدل عمومی: " + selectedApiModel);
                        }
                    });
                }

                @Override
                public void onError(String message) {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (fragmentView == null) return;
                        chooseApiModel.setEnabled(true);
                        chooseApiModel.setText("انتخاب مدل گفتگوی عمومی با API");
                        Toast.makeText(getParentActivity(), message, Toast.LENGTH_LONG).show();
                    });
                }
            });
        });

        Button removeApiKeyButton = new Button(context);
        removeApiKeyButton.setText("حذف کلید API ذخیره‌شده");
        controlsContainer.addView(removeApiKeyButton, new LinearLayout.LayoutParams(-1, dp(40)));
        removeApiKeyButton.setOnClickListener(v -> {
            client.removeApiKey();
            selectedApiModel = "";
            Toast.makeText(getParentActivity(), "کلید API از حافظه امن حذف شد", Toast.LENGTH_SHORT).show();
        });

        Button chooseAssistantChats = new Button(context);
        chooseAssistantChats.setText("انتخاب چت‌هایی که دستیار اجازه خواندنشان را دارد");
        controlsContainer.addView(chooseAssistantChats, new LinearLayout.LayoutParams(-1, dp(44)));
        chooseAssistantChats.setOnClickListener(v -> openAssistantChatPicker());

        Button loadTelegramContext = new Button(context);
        loadTelegramContext.setText("افزودن ۱۵ پیام اخیر چت‌های مجاز به متن درخواست");
        controlsContainer.addView(loadTelegramContext, new LinearLayout.LayoutParams(-1, dp(44)));
        loadTelegramContext.setOnClickListener(v -> {
            loadTelegramContext.setEnabled(false);
            contextReader.readRecentSelectedChats(new TelegramAssistantContextReader.Callback() {
                @Override
                public void onLoaded(String contextText, int messagesRead, String warning) {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (fragmentView == null) return;
                        loadTelegramContext.setEnabled(true);
                        if (contextText == null || contextText.isEmpty()) {
                            Toast.makeText(getParentActivity(), "پیام متنی قابل افزودنی پیدا نشد", Toast.LENGTH_LONG).show();
                            return;
                        }
                        lastTelegramContext = contextText;
                        String current = promptInput.getText().toString().trim();
                        String combined = current.isEmpty() ? contextText
                                : current + "\n\n--- متن چت‌های انتخاب‌شده (برای بازبینی) ---\n" + contextText;
                        promptInput.setText(combined);
                        Toast.makeText(getParentActivity(), messagesRead + " پیام به کادر درخواست اضافه شد. قبل از ارسال بازبینی کن. " + warning,
                                Toast.LENGTH_LONG).show();
                    });
                }

                @Override
                public void onError(String message) {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (fragmentView == null) return;
                        loadTelegramContext.setEnabled(true);
                        Toast.makeText(getParentActivity(), message, Toast.LENGTH_LONG).show();
                    });
                }
            });
        });

        Button choosePlanModel = new Button(context);
        choosePlanModel.setText("انتخاب مدل مجاز حساب ChatGPT");
        controlsContainer.addView(choosePlanModel, new LinearLayout.LayoutParams(-1, dp(40)));
        choosePlanModel.setOnClickListener(v -> {
            ChatGPTSignInWithChatGPT.Profile profile = signInClient.getActiveProfile();
            if (profile == null || !profile.planUsageGranted) {
                Toast.makeText(getParentActivity(), "ابتدا با حساب دارای مجوز استفاده از پلن وارد شو", Toast.LENGTH_LONG).show();
                return;
            }
            choosePlanModel.setEnabled(false);
            choosePlanModel.setText("در حال دریافت فهرست مدل‌ها...");
            planTaskClient.fetchAvailableModels(profile.clientId, new ChatGPTPlanTaskClient.ModelsCallback() {
                @Override
                public void onSuccess(List<ChatGPTPlanTaskClient.Model> models) {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (fragmentView == null) return;
                        choosePlanModel.setEnabled(true);
                        String[] labels = new String[models.size()];
                        int selected = 0;
                        for (int i = 0; i < models.size(); i++) {
                            labels[i] = models.get(i).displayName;
                            if (models.get(i).slug.equals(selectedPlanModel)) selected = i;
                        }
                        new org.telegram.ui.ActionBar.AlertDialog.Builder(getParentActivity())
                                .setTitle("مدل‌های مجاز حساب")
                                .setItems(labels, (dialog, which) -> {
                                    if (which >= 0 && which < models.size()) {
                                        selectedPlanModel = models.get(which).slug;
                                        choosePlanModel.setText("مدل انتخاب‌شده: " + models.get(which).displayName);
                                    }
                                }).show();
                        if (selectedPlanModel.isEmpty() && !models.isEmpty()) {
                            selectedPlanModel = models.get(selected).slug;
                            choosePlanModel.setText("مدل انتخاب‌شده: " + models.get(selected).displayName);
                        }
                    });
                }

                @Override
                public void onError(String message) {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (fragmentView == null) return;
                        choosePlanModel.setEnabled(true);
                        choosePlanModel.setText("انتخاب مدل مجاز حساب ChatGPT");
                        Toast.makeText(getParentActivity(), message, Toast.LENGTH_LONG).show();
                    });
                }
            });
        });

        Button summarizeWithPlan = new Button(context);
        summarizeWithPlan.setText("خلاصه‌سازی پیام‌های انتخاب‌شده با سهمیه ChatGPT");
        controlsContainer.addView(summarizeWithPlan, new LinearLayout.LayoutParams(-1, dp(44)));
        summarizeWithPlan.setOnClickListener(v -> {
            ChatGPTSignInWithChatGPT.Profile profile = signInClient.getActiveProfile();
            if (profile == null || !profile.planUsageGranted) {
                Toast.makeText(getParentActivity(), "حساب متصل با مجوز استفاده از پلن در دسترس نیست", Toast.LENGTH_LONG).show();
                return;
            }
            if (lastTelegramContext.isEmpty()) {
                Toast.makeText(getParentActivity(), "ابتدا پیام‌های چت‌های مجاز را بارگذاری کن", Toast.LENGTH_LONG).show();
                return;
            }
            summarizeWithPlan.setEnabled(false);
            summarizeWithPlan.setText("در حال خلاصه‌سازی...");
            TextView streamProgress = new TextView(getParentActivity());
            streamProgress.setTextSize(13);
            streamProgress.setPadding(dp(12), dp(10), dp(12), dp(10));
            streamProgress.setText("خلاصه ChatGPT\nدر حال آماده‌سازی...");
            messagesContainer.addView(streamProgress, new LinearLayout.LayoutParams(-1, -2));
            planTaskClient.runTelegramTask(profile.clientId, selectedPlanModel,
                    ChatGPTPlanTaskClient.Task.SUMMARIZE_SELECTED_MESSAGES,
                    lastTelegramContext, "", new ChatGPTPlanTaskClient.Callback() {
                        @Override
                        public void onSuccess(String result) {
                            AndroidUtilities.runOnUIThread(() -> {
                                if (fragmentView == null) return;
                                summarizeWithPlan.setEnabled(true);
                                summarizeWithPlan.setText("خلاصه‌سازی پیام‌های انتخاب‌شده با سهمیه ChatGPT");
                                messagesContainer.removeView(streamProgress);
                                client.saveAssistantMessage(conversationId, result);
                                addMessage("خلاصه ChatGPT", result, false);
                            });
                        }

                        @Override
                        public void onProgress(String partialText) {
                            AndroidUtilities.runOnUIThread(() -> {
                                if (fragmentView == null) return;
                                streamProgress.setText("خلاصه ChatGPT\n" + partialText);
                                messagesScroll.post(() -> messagesScroll.fullScroll(View.FOCUS_DOWN));
                            });
                        }

                        @Override
                        public void onError(String message) {
                            AndroidUtilities.runOnUIThread(() -> {
                                if (fragmentView == null) return;
                                summarizeWithPlan.setEnabled(true);
                                summarizeWithPlan.setText("خلاصه‌سازی پیام‌های انتخاب‌شده با سهمیه ChatGPT");
                                messagesContainer.removeView(streamProgress);
                                Toast.makeText(getParentActivity(), message, Toast.LENGTH_LONG).show();
                            });
                        }
                    });
        });

        Button grantProxyStatus = new Button(context);
        grantProxyStatus.setText("اجازه مشاهده وضعیت مدیر پروکسی برای دستیار");
        controlsContainer.addView(grantProxyStatus, new LinearLayout.LayoutParams(-1, dp(40)));
        grantProxyStatus.setOnClickListener(v -> new org.telegram.ui.ActionBar.AlertDialog.Builder(getParentActivity())
                .setTitle("مجوز مدیر پروکسی")
                .setMessage("دستیار می‌تواند فقط تعداد پروکسی‌های سالم، ظرفیت مخزن و وضعیت روشن/خاموش را بخواند؛ تغییر اتصال نیازمند اقدام جداگانه شماست.")
                .setNegativeButton("انصراف", null)
                .setPositiveButton("اجازه می‌دهم", (dialog, which) ->
                        assistantPermissions.setGranted(ChatGPTAssistantPermissions.Capability.PROXY_MANAGER, true))
                .show());

        Button grantStorageStatus = new Button(context);
        grantStorageStatus.setText("اجازه بررسی وضعیت پوشه‌های فایل تلگرام");
        controlsContainer.addView(grantStorageStatus, new LinearLayout.LayoutParams(-1, dp(40)));
        grantStorageStatus.setOnClickListener(v -> {
            if (android.os.Build.VERSION.SDK_INT >= 30 && !android.os.Environment.isExternalStorageManager()) {
                try {
                    getParentActivity().startActivity(new android.content.Intent(
                            android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            android.net.Uri.parse("package:" + getParentActivity().getPackageName())));
                } catch (Exception e) {
                    getParentActivity().startActivity(new android.content.Intent(
                            android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                }
                Toast.makeText(getParentActivity(), "پس از فعال‌کردن مجوز، دوباره این گزینه را بزن", Toast.LENGTH_LONG).show();
                return;
            }
            new org.telegram.ui.ActionBar.AlertDialog.Builder(getParentActivity())
                    .setTitle("مجوز فایل‌های تلگرام")
                    .setMessage("دستیار فقط وضعیت و تعداد موارد پوشه‌های رسانه استاندارد تلگرام را می‌خواند؛ محتوای فایل‌ها بدون انتخاب و تأیید جداگانه ارسال نمی‌شود.")
                    .setNegativeButton("انصراف", null)
                    .setPositiveButton("اجازه می‌دهم", (dialog, which) ->
                            assistantPermissions.setGranted(ChatGPTAssistantPermissions.Capability.LOCAL_FILES, true))
                    .show();
        });

        Button grantAppSettings = new Button(context);
        grantAppSettings.setText("اجازه مشاهده خلاصه تنظیمات برنامه");
        controlsContainer.addView(grantAppSettings, new LinearLayout.LayoutParams(-1, dp(40)));
        grantAppSettings.setOnClickListener(v -> new org.telegram.ui.ActionBar.AlertDialog.Builder(getParentActivity())
                .setTitle("مجوز تنظیمات برنامه")
                .setMessage("دستیار فقط خلاصه‌ای از وضعیت ابزارهای داخلی را می‌خواند و اجازه تغییر تنظیمات بدون تأیید شما ندارد.")
                .setNegativeButton("انصراف", null)
                .setPositiveButton("اجازه می‌دهم", (dialog, which) ->
                        assistantPermissions.setGranted(ChatGPTAssistantPermissions.Capability.APP_SETTINGS, true))
                .show());

        Button revokeAssistantChats = new Button(context);
        revokeAssistantChats.setText("لغو دسترسی دستیار به همه چت‌ها");
        controlsContainer.addView(revokeAssistantChats, new LinearLayout.LayoutParams(-1, dp(40)));
        revokeAssistantChats.setOnClickListener(v -> {
            assistantPermissions.setGranted(ChatGPTAssistantPermissions.Capability.SELECTED_CHATS, false);
            lastTelegramContext = "";
            if (promptInput != null) promptInput.setText("");
            updateTelegramContextStatus();
            Toast.makeText(getParentActivity(), "دسترسی خواندن چت‌ها لغو شد", Toast.LENGTH_SHORT).show();
        });

        Button revokeAll = new Button(context);
        revokeAll.setText("قطع همه دسترسی‌ها و حذف کلیدها");
        controlsContainer.addView(revokeAll, new LinearLayout.LayoutParams(-1, dp(42)));
        revokeAll.setOnClickListener(v -> new org.telegram.ui.ActionBar.AlertDialog.Builder(getParentActivity())
                .setTitle("قطع همه دسترسی‌ها")
                .setMessage("ورود ChatGPT، کلید API و مجوزهای دسترسی دستیار به چت‌ها لغو می‌شوند. تاریخچه محلی گفتگوها حذف نمی‌شود.")
                .setNegativeButton("انصراف", null)
                .setPositiveButton("قطع کن", (dialog, which) -> {
                    signInClient.disconnectActive(remoteRevoked -> AndroidUtilities.runOnUIThread(() -> {
                        if (fragmentView == null) return;
                        updateChatGptAccountStatus();
                        updateTelegramContextStatus();
                        Toast.makeText(getParentActivity(), remoteRevoked
                                ? "دسترسی‌ها قطع و نشست ChatGPT از OpenAI لغو شد"
                                : "دسترسی‌ها و توکن‌های محلی پاک شدند؛ لغو نشست از OpenAI تأیید نشد",
                                Toast.LENGTH_LONG).show();
                    }));
                    client.removeApiKey();
                    assistantPermissions.revokeAll();
                    lastTelegramContext = "";
                    if (promptInput != null) promptInput.setText("");
                    updateTelegramContextStatus();
                }).show());

        telegramContextStatus = new TextView(context);
        telegramContextStatus.setTextSize(12);
        telegramContextStatus.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText, resourceProvider));
        controlsContainer.addView(telegramContextStatus, new LinearLayout.LayoutParams(-1, -2));
        updateTelegramContextStatus();

        controlsScroll.addView(controlsContainer, new ScrollView.LayoutParams(-1, -2));
        root.addView(controlsScroll, new LinearLayout.LayoutParams(-1, dp(220)));

        messagesScroll = new ScrollView(context);
        messagesContainer = new LinearLayout(context);
        messagesContainer.setOrientation(LinearLayout.VERTICAL);
        messagesContainer.setPadding(0, dp(8), 0, dp(8));
        messagesScroll.addView(messagesContainer, new ScrollView.LayoutParams(-1, -2));
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(-1, 0, 1f);
        scrollParams.topMargin = dp(8);
        root.addView(messagesScroll, scrollParams);

        promptInput = new EditText(context);
        promptInput.setTextSize(15);
        promptInput.setHint("پیامت را بنویس...");
        promptInput.setGravity(Gravity.TOP | Gravity.RIGHT);
        promptInput.setMinLines(2);
        promptInput.setMaxLines(5);
        promptInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        root.addView(promptInput, new LinearLayout.LayoutParams(-1, dp(88)));

        sendButton = new Button(context);
        sendButton.setText("ارسال پیام");
        LinearLayout.LayoutParams sendParams = new LinearLayout.LayoutParams(-1, dp(46));
        sendParams.topMargin = dp(6);
        root.addView(sendButton, sendParams);
        sendButton.setOnClickListener(v -> sendMessage());

        TextView newChat = new TextView(context);
        newChat.setText("گفتگوی جدید");
        newChat.setTextSize(13);
        newChat.setGravity(Gravity.CENTER);
        newChat.setPadding(0, dp(10), 0, dp(4));
        root.addView(newChat, new LinearLayout.LayoutParams(-1, -2));
        newChat.setOnClickListener(v -> {
            conversationId = client.createConversation();
            messagesContainer.removeAllViews();
        });

        TextView previousChats = new TextView(context);
        previousChats.setText("گفتگوهای قبلی");
        previousChats.setTextSize(13);
        previousChats.setGravity(Gravity.CENTER);
        previousChats.setPadding(0, dp(8), 0, dp(4));
        root.addView(previousChats, new LinearLayout.LayoutParams(-1, -2));
        previousChats.setOnClickListener(v -> showPreviousConversations());

        fragmentView = root;
        return fragmentView;
    }

    private void openAssistantChatPicker() {
        Bundle args = new Bundle();
        args.putBoolean("onlySelect", true);
        args.putInt("dialogsType", DialogsActivity.DIALOGS_TYPE_FORWARD);
        args.putInt("messagesCount", 1);
        args.putBoolean("canSelectTopics", false);
        DialogsActivity picker = new DialogsActivity(args);
        picker.allowChannels = true;
        picker.allowGroups = true;
        picker.allowMegagroups = true;
        picker.allowUsers = true;
        picker.setDelegate((fragment, dids, message, param, notify, scheduleDate, scheduleRepeatPeriod, topicsFragment) -> {
            HashSet<Long> selected = new HashSet<>();
            for (MessagesStorage.TopicKey key : dids) {
                if (key != null && key.dialogId != 0) selected.add(key.dialogId);
            }
            if (selected.isEmpty()) return true;
            if (selected.size() > 10) {
                Toast.makeText(getParentActivity(), "حداکثر ۱۰ گفت‌وگو برای دستیار انتخاب کن", Toast.LENGTH_LONG).show();
                fragment.finishFragment();
                return true;
            }
            new org.telegram.ui.ActionBar.AlertDialog.Builder(getParentActivity())
                    .setTitle("اجازه دسترسی به چت‌ها")
                    .setMessage("دستیار فقط ۱۵ پیام اخیر از هر گفت‌وگوی انتخاب‌شده را می‌خواند. پیام‌های محرمانه و محتوای محافظت‌شده نادیده گرفته می‌شوند. متن قبل از ارسال به هوش مصنوعی در کادر پیام نمایش داده می‌شود و بدون فشردن دکمه ارسال، آپلود نمی‌شود.")
                    .setNegativeButton("انصراف", null)
                    .setPositiveButton("اجازه می‌دهم", (dialog, which) -> {
                        // A changed allowlist invalidates text loaded under the previous selection.
                        if (!lastTelegramContext.isEmpty()) {
                            String currentPrompt = promptInput == null ? "" : promptInput.getText().toString();
                            String marker = "\n\n--- متن چت‌های انتخاب‌شده (برای بازبینی) ---\n";
                            int markerIndex = currentPrompt.indexOf(marker);
                            if (markerIndex >= 0) {
                                promptInput.setText(currentPrompt.substring(0, markerIndex).trim());
                            } else if (currentPrompt.startsWith(lastTelegramContext)) {
                                promptInput.setText(currentPrompt.substring(lastTelegramContext.length()).trim());
                            }
                            lastTelegramContext = "";
                        }
                        assistantPermissions.setSelectedDialogIds(selected);
                        assistantPermissions.setGranted(ChatGPTAssistantPermissions.Capability.SELECTED_CHATS, true);
                        updateTelegramContextStatus();
                    }).show();
            return true;
        });
        presentFragment(picker);
    }

    private void updateTelegramContextStatus() {
        if (telegramContextStatus == null || assistantPermissions == null) return;
        int count = assistantPermissions.getSelectedDialogIds().size();
        telegramContextStatus.setText("دسترسی خواندن چت‌ها: "
                + (assistantPermissions.isGranted(ChatGPTAssistantPermissions.Capability.SELECTED_CHATS)
                ? "فعال برای " + count + " گفت‌وگو" : "خاموش"));
    }

    private void showPreviousConversations() {
        List<ChatGPTConversationStore.Conversation> conversations = client.listConversations(50);
        if (conversations.isEmpty()) {
            Toast.makeText(getParentActivity(), "گفتگوی ذخیره‌شده‌ای وجود ندارد", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] titles = new String[conversations.size()];
        for (int i = 0; i < conversations.size(); i++) {
            titles[i] = conversations.get(i).title;
        }
        new org.telegram.ui.ActionBar.AlertDialog.Builder(getParentActivity())
                .setTitle("انتخاب گفت‌وگو")
                .setItems(titles, (dialog, which) -> {
                    if (which < 0 || which >= conversations.size()) return;
                    conversationId = conversations.get(which).id;
                    messagesContainer.removeAllViews();
                    for (ChatGPTConversationStore.Message message : client.getMessages(conversationId, 200)) {
                        String title = ChatGPTConversationStore.ROLE_USER.equals(message.role) ? "شما"
                                : ChatGPTConversationStore.ROLE_ASSISTANT.equals(message.role) ? "دستیار" : "ابزار";
                        addMessage(title, message.content, ChatGPTConversationStore.ROLE_USER.equals(message.role));
                    }
                }).show();
    }

    private void updateChatGptAccountStatus() {
        if (chatGptAccountStatus == null || signInClient == null) return;
        ChatGPTSignInWithChatGPT.Profile profile = signInClient.getActiveProfile();
        if (profile == null) {
            chatGptAccountStatus.setText("حساب ChatGPT: متصل نیست");
        } else {
            chatGptAccountStatus.setText("حساب ChatGPT: " + (profile.email.isEmpty() ? "متصل" : profile.email)
                    + "\nمجوز استفاده از پلن: " + (profile.planUsageGranted ? "در توکن موجود است" : "اعطا نشده"));
        }
    }

    private void sendMessage() {
        if (client == null) return;
        String prompt = promptInput.getText().toString().trim();
        if (prompt.isEmpty()) return;
        if (!client.hasApiKey()) {
            Toast.makeText(getParentActivity(), "ابتدا کلید API شخصی را ذخیره کن", Toast.LENGTH_LONG).show();
            return;
        }
        promptInput.setText("");
        addMessage("شما", prompt, true);
        sendButton.setEnabled(false);
        sendButton.setText("در حال دریافت پاسخ...");
        TextView progressView = new TextView(getParentActivity());
        progressView.setTextSize(14);
        progressView.setPadding(dp(12), dp(10), dp(12), dp(10));
        progressView.setText("دستیار\nدر حال آماده‌سازی پاسخ...");
        messagesContainer.addView(progressView, new LinearLayout.LayoutParams(-1, -2));
        client.send(conversationId, prompt, selectedApiModel, new ChatGPTApiClient.Callback() {
            @Override
            public void onSuccess(String answer) {
                if (fragmentView == null) return;
                messagesContainer.removeView(progressView);
                addMessage("دستیار", answer, false);
                sendButton.setEnabled(true);
                sendButton.setText("ارسال پیام");
            }

            @Override
            public void onProgress(String partialAnswer) {
                AndroidUtilities.runOnUIThread(() -> {
                    if (fragmentView == null) return;
                    progressView.setText("دستیار\n" + partialAnswer);
                    messagesScroll.post(() -> messagesScroll.fullScroll(View.FOCUS_DOWN));
                });
            }

            @Override
            public void onError(String message) {
                if (fragmentView == null) return;
                messagesContainer.removeView(progressView);
                addMessage("خطا", message, false);
                sendButton.setEnabled(true);
                sendButton.setText("ارسال پیام");
            }
        });
    }

    private void addMessage(String title, String body, boolean user) {
        TextView item = new TextView(getContext());
        item.setText(title + "\n" + body);
        item.setTextSize(14);
        item.setTypeface(user ? Typeface.DEFAULT : Typeface.DEFAULT_BOLD);
        item.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourceProvider));
        item.setPadding(dp(12), dp(10), dp(12), dp(10));
        item.setBackground(Theme.createRoundRectDrawable(dp(12),
                Theme.getColor(user ? Theme.key_chat_inBubble : Theme.key_chat_outBubble, resourceProvider)));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(8);
        messagesContainer.addView(item, params);
        messagesScroll.post(() -> messagesScroll.fullScroll(View.FOCUS_DOWN));
    }

    @Override
    public void onFragmentDestroy() {
        super.onFragmentDestroy();
        client = null;
        signInClient = null;
        assistantPermissions = null;
        contextReader = null;
        planTaskClient = null;
        lastTelegramContext = "";
    }
}
