package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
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
import org.telegram.messenger.ai.ChatGPTApiClient;\nimport org.telegram.messenger.ai.ChatGPTSignInWithChatGPT;
import org.telegram.messenger.ai.ChatGPTConversationStore;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;

import java.util.List;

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
    private EditText apiKeyInput;\n    private ChatGPTSignInWithChatGPT signInClient;\n    private TextView chatGptAccountStatus;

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
        conversationId = client.createConversation();

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(10), dp(14), dp(12));
        root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite, resourceProvider));

        TextView billingNote = new TextView(context);
        billingNote.setText("حالت گفتگوی عمومی با کلید API شخصی کار می‌کند؛ هزینه API جدا از اشتراک ChatGPT محاسبه می‌شود.");
        billingNote.setTextSize(12);
        billingNote.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText, resourceProvider));
        root.addView(billingNote, new LinearLayout.LayoutParams(-1, -2));

        chatGptAccountStatus = new TextView(context);
        chatGptAccountStatus.setTextSize(13);
        chatGptAccountStatus.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourceProvider));
        root.addView(chatGptAccountStatus, new LinearLayout.LayoutParams(-1, -2));

        Button signInButton = new Button(context);
        signInButton.setText("ورود رسمی با حساب ChatGPT");
        root.addView(signInButton, new LinearLayout.LayoutParams(-1, dp(44)));
        signInButton.setOnClickListener(v -> {
            signInButton.setEnabled(false);
            signInClient.signIn(getParentActivity(), new ChatGPTSignInWithChatGPT.Callback() {
                @Override
                public void onSuccess(ChatGPTSignInWithChatGPT.Profile profile) {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (fragmentView == null) return;
                        signInButton.setEnabled(true);
                        updateChatGptAccountStatus();
                        String message = profile.planUsageGranted
                                ? "حساب شناسایی شد و مجوز استفاده از پلن در توکن وجود دارد؛ اتصال درخواست‌های مخصوص تلگرام هنوز در حال تکمیل است."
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
        root.addView(disconnectButton, new LinearLayout.LayoutParams(-1, dp(40)));
        disconnectButton.setOnClickListener(v -> {
            signInClient.disconnectActive();
            updateChatGptAccountStatus();
            Toast.makeText(getParentActivity(), "اطلاعات اتصال محلی پاک شد", Toast.LENGTH_SHORT).show();
        });
        updateChatGptAccountStatus();

        apiKeyInput = new EditText(context);
        apiKeyInput.setSingleLine(true);
        apiKeyInput.setTextSize(14);
        apiKeyInput.setHint("کلید API شخصی OpenAI (با sk-)");
        apiKeyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout.LayoutParams keyParams = new LinearLayout.LayoutParams(-1, dp(48));
        keyParams.topMargin = dp(8);
        root.addView(apiKeyInput, keyParams);

        saveKeyButton = new Button(context);
        saveKeyButton.setText("ذخیره امن کلید API");
        root.addView(saveKeyButton, new LinearLayout.LayoutParams(-1, dp(44)));
        saveKeyButton.setOnClickListener(v -> {
            try {
                client.saveApiKey(apiKeyInput.getText().toString());
                apiKeyInput.setText("");
                Toast.makeText(getParentActivity(), "کلید به‌صورت رمزگذاری‌شده ذخیره شد", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(getParentActivity(), e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });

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

        fragmentView = root;
        return fragmentView;
    }

    private void updateChatGptAccountStatus() {
        if (chatGptAccountStatus == null || signInClient == null) return;
        ChatGPTSignInWithChatGPT.Profile profile = signInClient.getActiveProfile();
        if (profile == null) {
            chatGptAccountStatus.setText("حساب ChatGPT: متصل نیست");
        } else {
            chatGptAccountStatus.setText("حساب ChatGPT: " + (profile.email.isEmpty() ? "متصل" : profile.email)
                    + "\\nمجوز استفاده از پلن: " + (profile.planUsageGranted ? "در توکن موجود است" : "اعطا نشده"));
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
        client.send(conversationId, prompt, new ChatGPTApiClient.Callback() {
            @Override
            public void onSuccess(String answer) {
                if (fragmentView == null) return;
                addMessage("دستیار", answer, false);
                sendButton.setEnabled(true);
                sendButton.setText("ارسال پیام");
            }

            @Override
            public void onError(String message) {
                if (fragmentView == null) return;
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
        client = null;\n        signInClient = null;
    }
}
