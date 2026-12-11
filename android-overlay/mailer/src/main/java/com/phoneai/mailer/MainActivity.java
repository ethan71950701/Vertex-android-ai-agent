package com.phoneai.mailer;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/** 唯一的畫面：寄信帳號、應用程式密碼、收件信箱、開關、測試信。 */
public class MainActivity extends Activity {
    private TextView status;
    private EditText eUser, ePw, eTo;

    static String t(String zh, String en) { return Locale.getDefault().getLanguage().startsWith("zh") ? zh : en; }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        int p = (int) (20 * getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(p, p * 2, p, p);
        TextView title = new TextView(this);
        title.setText(t("Vertex 通知信", "Vertex Notification Mailer"));
        title.setTextSize(22);
        box.addView(title);
        TextView info = new TextView(this);
        info.setText(t("通知出現時先記下來，大約每 15 分鐘整理成一封信寄出，方便用 Claude Duet 等工具的 Gmail 連接器讀取。不經過 AI；銀行、支付、密碼管理類的 App 不記，驗證碼會遮掉。通知內容會經過 Gmail，請只用專用的新帳號寄信。",
                "Notifications are recorded as they arrive and emailed as one digest about every 15 minutes, so tools like Claude Duet can read them through a Gmail connector. No AI involved; banking, payment and password apps are skipped and verification codes are masked. Notification text passes through Gmail, so use a dedicated new account to send."));
        info.setPadding(0, p / 2, 0, p / 2);
        box.addView(info);
        status = new TextView(this);
        status.setPadding(0, p / 2, 0, p / 2);
        box.addView(status);
        eUser = field(box, t("寄信的 Gmail（專用新帳號）", "Sender Gmail (dedicated new account)"), InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        ePw = field(box, Mailer.hasPassword(this) ? t("應用程式密碼（已儲存，不改就留空）", "App password (saved; leave empty to keep)") : t("Google 應用程式密碼（16 碼）", "Google app password (16 characters)"), InputType.TYPE_TEXT_VARIATION_PASSWORD);
        eTo = field(box, t("收件的信箱（只會寄到這個地址）", "Recipient mailbox (mail goes only here)"), InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        eUser.setText(Mailer.user(this));
        eTo.setText(Mailer.to(this));
        button(box, t("1. 開啟通知存取", "1. Grant notification access"), v -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        button(box, t("2. 寄一封測試信", "2. Send a test email"), v -> test());
        button(box, t("3. 開啟並儲存", "3. Turn on and save"), v -> save(true));
        button(box, t("關閉", "Turn off"), v -> save(false));
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        setContentView(sv);
    }

    @Override protected void onResume() { super.onResume(); refresh(); }

    private EditText field(LinearLayout box, String hint, int variation) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | variation);
        box.addView(e);
        return e;
    }

    private void button(LinearLayout box, String text, android.view.View.OnClickListener l) {
        Button bt = new Button(this);
        bt.setText(text);
        bt.setOnClickListener(l);
        box.addView(bt);
    }

    private boolean listenerEnabled() {
        String s = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        return s != null && s.contains(new ComponentName(this, MailerListener.class).flattenToString());
    }

    private void refresh() {
        StringBuilder sb = new StringBuilder();
        sb.append(Mailer.on(this) ? (Mailer.configured(this) ? t("狀態：開啟，寄到 ", "Status: on, sending to ") + Mailer.to(this) : t("狀態：開啟但還沒設好", "Status: on, but not fully set up")) : t("狀態：關閉", "Status: off"));
        sb.append('\n').append(listenerEnabled() ? t("通知存取：已開啟", "Notification access: granted") : t("通知存取：還沒開啟（按下面第 1 步）", "Notification access: not granted (step 1 below)"));
        sb.append('\n').append(t("待寄通知：", "Pending notifications: ")).append(Mailer.pending(this));
        if (!Mailer.lastError(this).isEmpty()) sb.append('\n').append(t("上次寄信失敗：", "Last send failed: ")).append(Mailer.lastError(this));
        status.setText(sb);
    }

    private boolean inputOk() {
        String u = eUser.getText().toString().trim(), to = eTo.getText().toString().trim();
        if (SmtpMail.valid(u) && SmtpMail.valid(to) && (!ePw.getText().toString().trim().isEmpty() || Mailer.hasPassword(this))) return true;
        Toast.makeText(this, t("帳號、密碼或收件地址不完整", "Account, password or recipient is incomplete"), Toast.LENGTH_LONG).show();
        return false;
    }

    private void test() {
        if (!inputOk()) return;
        final String u = eUser.getText().toString().trim(), to = eTo.getText().toString().trim();
        if (!ePw.getText().toString().trim().isEmpty()) Mailer.savePassword(this, ePw.getText().toString());
        final String pw = Mailer.password(this);
        new Thread(() -> {
            String err = null;
            try { SmtpMail.send(u, pw, to, "[Vertex] 測試信", "這是 Vertex 通知信的測試信，收到代表寄信設定正確。"); }
            catch (Exception e) { err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(); }
            final String msg = err == null ? t("測試信已寄出，請到收件信箱確認", "Test email sent; check the recipient mailbox") : err;
            runOnUiThread(() -> Toast.makeText(this, msg, Toast.LENGTH_LONG).show());
        }).start();
    }

    private void save(boolean enable) {
        if (enable && !inputOk()) return;
        Mailer.apply(this, enable, eUser.getText().toString(), ePw.getText().toString(), eTo.getText().toString());
        ePw.setText("");
        Toast.makeText(this, enable ? t("已開啟：之後的通知會整理寄出", "Turned on: later notifications will be emailed") : t("已關閉，並清掉待寄的通知", "Turned off; pending notifications cleared"), Toast.LENGTH_LONG).show();
        refresh();
    }
}
