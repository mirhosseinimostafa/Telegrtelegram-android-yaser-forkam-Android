package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.R;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.proxy.ProxyPoolController;
import org.telegram.messenger.proxy.ProxyPoolRepository;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import java.util.ArrayList;
import java.util.HashSet;

/** Foreground-only controls for the separate automatic proxy candidate pool. */
public class ProxyPoolActivity extends BaseFragment {
    private TextView status;
    private ProxyPoolController controller;

    @Override
    protected boolean useSimpleActionBar() {
        return true;
    }

    @Override
    public View createView(Context context) {
        simpleActionBar.setBackButtonImage(R.drawable.ic_ab_back);
        simpleActionBar.setTitle("مدیر هوشمند پروکسی");
        simpleActionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) finishFragment();
            }
        });

        controller = ProxyPoolController.getInstance(context);
        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(18), dp(18), dp(18));
        root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite, resourceProvider));

        TextView info = new TextView(context);
        info.setText("این مخزن از پروکسی‌های دستی تلگرام جداست. موارد جدید ابتدا فقط نامزد هستند و تا تأیید تست بومی تلگرام فعال نمی‌شوند. منابع عمومی هر ۱۵ دقیقه فقط هنگام بازبودن برنامه به‌روزرسانی می‌شوند. پروکسی عمومی ناشناس است؛ تست اتصال تضمین امنیت یا محرمانگی آن نیست.");
        info.setTextSize(14);
        info.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourceProvider));
        root.addView(info, new LinearLayout.LayoutParams(-1, -2));

        status = new TextView(context);
        status.setTextSize(14);
        status.setPadding(0, dp(18), 0, dp(18));
        status.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourceProvider));
        root.addView(status, new LinearLayout.LayoutParams(-1, -2));

        EditText proxyInput = new EditText(context);
        proxyInput.setSingleLine(false);
        proxyInput.setMinLines(2);
        proxyInput.setMaxLines(4);
        proxyInput.setHint("لینک t.me/proxy یا t.me/socks یا host:port را وارد کن");
        root.addView(proxyInput, new LinearLayout.LayoutParams(-1, dp(76)));

        Button addProxy = new Button(context);
        addProxy.setText("افزودن پروکسی به مخزن خودکار");
        root.addView(addProxy, new LinearLayout.LayoutParams(-1, dp(46)));
        addProxy.setOnClickListener(v -> {
            int added = controller.addCandidatesFromUserInput(proxyInput.getText().toString());
            updateStatus();
            Toast.makeText(getParentActivity(), added > 0 ? added + " پروکسی به مخزن اضافه شد" : "پروکسی معتبر جدیدی پیدا نشد", Toast.LENGTH_LONG).show();
            if (added > 0) proxyInput.setText("");
        });

        Button chooseChats = new Button(context);
        chooseChats.setText("انتخاب کانال‌ها و گروه‌های مجاز برای شکار پروکسی");
        root.addView(chooseChats, new LinearLayout.LayoutParams(-1, dp(48)));
        chooseChats.setOnClickListener(v -> openChatPicker());

        Button scanChats = new Button(context);
        scanChats.setText("جست‌وجوی لینک پروکسی در پیام‌های جدید");
        root.addView(scanChats, new LinearLayout.LayoutParams(-1, dp(48)));
        scanChats.setOnClickListener(v -> {
            scanChats.setEnabled(false);
            status.setText("در حال بررسی پیام‌های جدید چت‌های انتخاب‌شده...");
            controller.scanSelectedChats((chats, messages, added) -> {
                scanChats.setEnabled(true);
                updateStatus();
                Toast.makeText(getParentActivity(), "چت بررسی‌شده: " + chats
                        + " | پیام بررسی‌شده: " + messages
                        + " | پروکسی جدید: " + added, Toast.LENGTH_LONG).show();
            });
        });

        Button revokeHunter = new Button(context);
        revokeHunter.setText("لغو دسترسی شکارچی به چت‌ها");
        root.addView(revokeHunter, new LinearLayout.LayoutParams(-1, dp(44)));
        revokeHunter.setOnClickListener(v -> {
            controller.setSelectedChats(new HashSet<>(), false);
            updateStatus();
            Toast.makeText(getParentActivity(), "دسترسی شکارچی لغو شد", Toast.LENGTH_SHORT).show();
        });

        EditText sourceUrlInput = new EditText(context);
        sourceUrlInput.setSingleLine(true);
        sourceUrlInput.setTextSize(14);
        sourceUrlInput.setHint("نشانی منبع عمومی HTTPS (فقط متن)");
        root.addView(sourceUrlInput, new LinearLayout.LayoutParams(-1, dp(48)));

        Button addSource = new Button(context);
        addSource.setText("افزودن منبع عمومی HTTPS");
        root.addView(addSource, new LinearLayout.LayoutParams(-1, dp(44)));
        addSource.setOnClickListener(v -> {
            boolean added = controller.addPublicSource(sourceUrlInput.getText().toString());
            updateStatus();
            Toast.makeText(getParentActivity(), added ? "منبع اضافه شد" : "نشانی نامعتبر، تکراری یا سقف ۲۰ منبع پر است",
                    Toast.LENGTH_LONG).show();
            if (added) sourceUrlInput.setText("");
        });

        Button refreshSources = new Button(context);
        refreshSources.setText("دریافت پروکسی از منابع عمومی");
        root.addView(refreshSources, new LinearLayout.LayoutParams(-1, dp(44)));
        refreshSources.setOnClickListener(v -> {
            refreshSources.setEnabled(false);
            status.setText("در حال دریافت متن منابع HTTPS...");
            controller.refreshPublicSources((checked, added, failed) -> {
                refreshSources.setEnabled(true);
                updateStatus();
                Toast.makeText(getParentActivity(), "منبع موفق: " + checked
                        + " | پروکسی جدید: " + added + " | منبع ناموفق: " + failed,
                        Toast.LENGTH_LONG).show();
            });
        });

        Button clearSources = new Button(context);
        clearSources.setText("پاک‌کردن فهرست منابع عمومی");
        root.addView(clearSources, new LinearLayout.LayoutParams(-1, dp(40)));
        clearSources.setOnClickListener(v -> {
            controller.clearPublicSources();
            updateStatus();
        });

        Button check = new Button(context);
        check.setText("آزمایش دسته بعدی پروکسی‌های نیازمند بررسی");
        root.addView(check, new LinearLayout.LayoutParams(-1, dp(48)));
        check.setOnClickListener(v -> {
            check.setEnabled(false);
            status.setText("در حال آزمایش با موتور بومی تلگرام...");
            controller.checkPendingCandidates((checked, healthy, removed) -> {
                check.setEnabled(true);
                updateStatus();
                Toast.makeText(getParentActivity(),
                        "بررسی: " + checked + " | سالم: " + healthy + " | حذف پس از دو شکست: " + removed,
                        Toast.LENGTH_LONG).show();
            });
        });

        Button activate = new Button(context);
        activate.setText("اتصال به بهترین پروکسی سالم");
        root.addView(activate, new LinearLayout.LayoutParams(-1, dp(48)));
        activate.setOnClickListener(v -> {
            if (controller.activateBestHealthyCandidate()) {
                Toast.makeText(getParentActivity(), "پروکسی سالم انتخاب‌شده فعال شد", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(getParentActivity(), "هنوز پروکسی سالمی در مخزن نیست", Toast.LENGTH_SHORT).show();
            }
        });

        Button stopAuto = new Button(context);
        stopAuto.setText("توقف مدیریت و چرخش خودکار پروکسی");
        root.addView(stopAuto, new LinearLayout.LayoutParams(-1, dp(46)));
        stopAuto.setOnClickListener(v -> {
            controller.setAutoEnabled(false);
            // Keep the foreground runtime alive when the separately authorized
            // proxy hunter is enabled; only automatic rotation is disabled.
            updateStatus();
            Toast.makeText(getParentActivity(), "مدیریت خودکار متوقف شد؛ فهرست پروکسی‌های دستی تغییری نکرد", Toast.LENGTH_LONG).show();
        });

        Button manual = new Button(context);
        manual.setText("تنظیمات پروکسی دستی تلگرام");
        root.addView(manual, new LinearLayout.LayoutParams(-1, dp(48)));
        manual.setOnClickListener(v -> presentFragment(new ProxyListActivity()));

        Button clear = new Button(context);
        clear.setText("پاک‌کردن مخزن خودکار");
        root.addView(clear, new LinearLayout.LayoutParams(-1, dp(48)));
        clear.setOnClickListener(v -> {
            new org.telegram.ui.ActionBar.AlertDialog.Builder(getParentActivity())
                    .setTitle("پاک‌کردن مخزن")
                    .setMessage("فقط پروکسی‌های خودکار حذف می‌شوند؛ فهرست دستی تلگرام دست‌نخورده می‌ماند.")
                    .setNegativeButton("انصراف", null)
                    .setPositiveButton("پاک کن", (dialog, which) -> {
                        controller.clearAutomaticPool();
                        updateStatus();
                    }).show();
        });

        TextView note = new TextView(context);
        note.setText("شکارچی پیام‌های جدید چت‌های انتخابی را افزایشی بررسی می‌کند؛ حداکثر ۲۰۰ پیام از هر چت در هر نوبت. منابع عمومی HTTPS هم قابل افزودن‌اند؛ فایل‌های پیوست هنوز پشتیبانی نمی‌شوند.");
        note.setTextSize(12);
        note.setPadding(0, dp(16), 0, 0);
        note.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText, resourceProvider));
        root.addView(note, new LinearLayout.LayoutParams(-1, -2));

        fragmentView = root;
        updateStatus();
        return fragmentView;
    }

    private void openChatPicker() {
        Bundle args = new Bundle();
        args.putBoolean("onlySelect", true);
        args.putInt("dialogsType", DialogsActivity.DIALOGS_TYPE_FORWARD);
        args.putInt("messagesCount", 1);
        args.putBoolean("canSelectTopics", false);
        DialogsActivity picker = new DialogsActivity(args);
        picker.allowChannels = true;
        picker.allowGroups = true;
        picker.allowMegagroups = true;
        picker.allowUsers = false;
        picker.setDelegate((fragment, dids, message, param, notify, scheduleDate, scheduleRepeatPeriod, topicsFragment) -> {
            HashSet<Long> selected = new HashSet<>();
            for (MessagesStorage.TopicKey key : dids) {
                if (key != null && key.dialogId != 0) selected.add(key.dialogId);
            }
            controller.setSelectedChats(selected, true);
            updateStatus();
            Toast.makeText(getParentActivity(), "دسترسی شکار پروکسی برای " + selected.size()
                    + " گفت‌وگو فعال شد", Toast.LENGTH_LONG).show();
            return true;
        });
        presentFragment(picker);
    }

    private void updateStatus() {
        if (status == null || controller == null) return;
        int total = controller.getRepository().getEntries().size();
        int healthy = controller.getRepository().getAvailableEntries().size();
        status.setText("مخزن خودکار: " + total + " از ظرفیت ۵۰\nپروکسی‌های سالم و تأییدشده: " + healthy
                + " (هدف: ۱۵؛ یک مورد فعال و بقیه ذخیره آماده)");
    }
}
