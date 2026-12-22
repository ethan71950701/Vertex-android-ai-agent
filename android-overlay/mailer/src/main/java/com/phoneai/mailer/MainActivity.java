package com.phoneai.mailer;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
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

/** 唯一的畫面：Google OAuth 的 Client ID／Secret、收件信箱、用 Google 登入、開關、測試信。 */
public class MainActivity extends Activity {
    private TextView status, countdown;
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable clock = new Runnable() {
        @Override public void run() { updateCountdown(); ui.postDelayed(this, 1000); }
    };
    private EditText eCid, eSecret, eTo, eInterval, eDaily, eBlock;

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
        info.setText(t("通知出現時先記下來，每隔一段時間（預設 30 分鐘），或每天固定時間（可在下面設），整理成信寄出，方便用 Claude Duet 等工具的 Gmail 連接器讀取。有 root 時，寄信前還會讀系統的「通知紀錄」，補上這個 App 沒在跑、或已經被滑掉而漏記的通知（系統的通知紀錄要開著）。不經過 AI；銀行、支付、密碼管理類的 App 不記，驗證碼會遮掉。用 Google 登入只授權「寄信」，這個 App 讀不了你的信箱。Client ID 與 Secret 要先到 Google Cloud 建立（步驟見專案說明 docs/MAILER_OAUTH.md）。",
                "Notifications are recorded as they arrive and emailed as a digest at a set interval (30 minutes by default) or once a day at a set time (set below), so tools like Claude Duet can read them through a Gmail connector. With root, it also reads the system's notification history before each send, to add notifications it missed while it wasn't running or that were already swiped away (the system's notification history must be on). No AI involved; banking, payment and password apps are skipped and verification codes are masked. Google sign-in only grants permission to send mail; this app cannot read your mailbox. Create the Client ID and Secret in Google Cloud first (steps in docs/MAILER_OAUTH.md)."));
        info.setPadding(0, p / 2, 0, p / 2);
        box.addView(info);
        countdown = new TextView(this);
        countdown.setTextSize(18);
        countdown.setPadding(0, p / 2, 0, 0);
        box.addView(countdown);
        status = new TextView(this);
        status.setPadding(0, p / 2, 0, p / 2);
        box.addView(status);
        eCid = field(box, t("Google OAuth Client ID", "Google OAuth Client ID"), InputType.TYPE_TEXT_VARIATION_URI);
        eSecret = field(box, Mailer.hasSecret(this) ? t("Client Secret（已儲存，不改就留空）", "Client Secret (saved; leave empty to keep)") : t("Client Secret", "Client Secret"), InputType.TYPE_TEXT_VARIATION_PASSWORD);
        eTo = field(box, t("收件的信箱（只會寄到這個地址）", "Recipient mailbox (mail goes only here)"), InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        eCid.setText(Mailer.clientId(this));
        eTo.setText(Mailer.to(this));
        TextView lInt = new TextView(this);
        lInt.setText(t("每幾分鐘寄一次（1～1440，預設 30）", "Send every how many minutes (1-1440, default 30)"));
        lInt.setPadding(0, p / 2, 0, 0);
        box.addView(lInt);
        eInterval = new EditText(this);
        eInterval.setHint(t("30", "30"));
        eInterval.setSingleLine(true);
        eInterval.setInputType(InputType.TYPE_CLASS_NUMBER);
        eInterval.setText(String.valueOf(Mailer.intervalMin(this)));
        box.addView(eInterval);
        TextView lDaily = new TextView(this);
        lDaily.setText(t("或每天固定時間寄一次，一封寄整天的（例如 19:30；留空就照上面的間隔）", "Or send once a day at a set time, one mail for the whole day (e.g. 19:30; leave empty to use the interval above)"));
        lDaily.setPadding(0, p / 2, 0, 0);
        box.addView(lDaily);
        eDaily = new EditText(this);
        eDaily.setHint(t("例如 19:30", "e.g. 19:30"));
        eDaily.setSingleLine(true);
        eDaily.setInputType(InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_TIME);
        eDaily.setText(Mailer.formatDailyAt(Mailer.dailyAt(this)));
        box.addView(eDaily);
        button(box, t("儲存寄信時間", "Save send schedule"), v -> saveInterval());
        button(box, t("1. 開啟通知存取", "1. Grant notification access"), v -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        button(box, t("2. 用 Google 登入（授權寄信）", "2. Sign in with Google (allow sending)"), v -> signIn());
        button(box, t("3. 寄一封測試信", "3. Send a test email"), v -> test());
        button(box, t("4. 開啟並儲存", "4. Turn on and save"), v -> save(true));
        button(box, t("立即寄出待寄通知", "Send pending notifications now"), v -> sendNow());
        button(box, t("關閉", "Turn off"), v -> save(false));

        TextView hMore = new TextView(this);
        hMore.setText(t("內容更完整", "Richer content"));
        hMore.setTextSize(18);
        hMore.setPadding(0, p, 0, 0);
        box.addView(hMore);
        TextView iMore = new TextView(this);
        iMore.setText(t("聊天通知（LINE、IG、Messenger…）會寄出整串對話和發話人。通知裡的圖片會縮小後附在信裡；銀行、支付、密碼類 App，以及提到驗證碼、密碼的通知，圖片一律不附。有 root 時，「傳了照片」的 LINE／IG 訊息會到它們自己的資料夾找時間對得上的原圖（推測，信裡會註明），IG 訊息一多只顯示「N 則訊息」時會讀 IG 的本機私訊資料補上文字；都只讀，不改它們的任何檔案。",
                "Chat notifications (LINE, Instagram, Messenger…) are sent as the whole conversation with sender names. Pictures in notifications are shrunk and attached; pictures are never attached from banking, payment or password apps, or from notifications that mention codes or passwords. With root, LINE/Instagram \"sent a photo\" messages are matched by time to images in those apps' own folders (a best guess, marked in the mail), and when Instagram only shows \"N messages\" the text is read from Instagram's local message data. Read-only: nothing in those apps is changed."));
        iMore.setPadding(0, p / 2, 0, p / 2);
        box.addView(iMore);
        android.widget.CheckBox cImg = new android.widget.CheckBox(this);
        cImg.setText(t("附上通知裡的圖片", "Attach pictures from notifications"));
        cImg.setChecked(Mailer.imagesOn(this));
        cImg.setOnCheckedChangeListener((b2, v) -> Mailer.setImagesOn(this, v));
        box.addView(cImg);
        android.widget.CheckBox cRoot = new android.widget.CheckBox(this);
        cRoot.setText(t("有 root 時讀 LINE／IG 的原圖與 IG 私訊文字", "With root, read LINE/Instagram original images and Instagram message text"));
        cRoot.setChecked(Mailer.rootMediaOn(this));
        cRoot.setOnCheckedChangeListener((b2, v) -> Mailer.setRootMediaOn(this, v));
        box.addView(cRoot);
        TextView lBlock = new TextView(this);
        lBlock.setText(t("不要記的通知（一行一條）：套件名稱＝整個 App 不記；「App 名稱或套件: 關鍵字」＝那個 App 有這段字才不記；其他文字＝任何通知有這段字就不記。播放控制和充電進度不管在不在清單都不記", "Notifications to skip (one per line): a package name skips the whole app; \"app name or package: word\" skips that app's notifications containing the word; any other text skips every notification containing it. Playback controls and charging progress are always skipped"));
        lBlock.setPadding(0, p / 2, 0, 0);
        box.addView(lBlock);
        eBlock = new EditText(this);
        eBlock.setSingleLine(false);
        eBlock.setMinLines(4);
        eBlock.setMaxLines(12);
        eBlock.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        eBlock.setText(Mailer.blockText(this));
        box.addView(eBlock);
        button(box, t("儲存不要記的清單", "Save skip list"), v -> { Mailer.setBlockText(this, eBlock.getText().toString()); toast(t("已儲存，之後的通知照新清單過濾", "Saved; later notifications use the new list")); });
        button(box, t("清單恢復預設", "Reset list to default"), v -> { Mailer.setBlockText(this, Noise.DEFAULT); eBlock.setText(Noise.DEFAULT); toast(t("已恢復預設清單", "Default list restored")); });
        button(box, t("寄一封診斷信（LINE／IG 通知欄位、資料夾與資料庫結構）", "Send a diagnostic email (LINE/Instagram notification fields, folder and database structure)"), v -> diag());
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        setContentView(sv);
        if (b == null && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1);   // 寄信失敗時才會用到
    }

    @Override protected void onResume() {
        super.onResume();
        final android.content.Context app = getApplicationContext();
        if (Mailer.on(this)) {
            Mailer.ensureTick(app);   // 鬧鐘被清掉或逾時就補上，順便把卡住的待寄通知寄掉
            new Thread(() -> { Mailer.applyRoot(app); runOnUiThread(this::refresh); }, "mailer-root").start();   // 有 root 就套用保活設定（沒有 root 會很快結束）
        }
        refresh();
        ui.post(clock);
    }

    @Override protected void onPause() { super.onPause(); ui.removeCallbacks(clock); }

    private void updateCountdown() {
        if (!Mailer.on(this)) { countdown.setText(""); return; }
        long left = Mailer.nextAt(this) - System.currentTimeMillis();
        int pending = Mailer.pending(this);
        String line;
        if (left >= 3_600_000L) line = String.format(Locale.US, t("下次寄信倒數 %d:%02d:%02d", "Next send in %d:%02d:%02d"), left / 3_600_000L, (left / 60000) % 60, (left / 1000) % 60);
        else if (left > 0) line = String.format(Locale.US, t("下次寄信倒數 %d:%02d", "Next send in %d:%02d"), left / 60000, (left / 1000) % 60);
        else line = t("正在寄信／等系統叫醒…", "Sending / waiting for the alarm…");
        countdown.setText(line + "\n" + (pending > 0 ? String.format(Locale.US, t("待寄 %d 則", "%d pending"), pending) : t("目前沒有待寄通知（沒有通知就不會寄信）", "Nothing pending (no email is sent without notifications)")));
        if (left < -35_000L) Mailer.ensureTick(getApplicationContext());
    }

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
        if (Mailer.daily(this)) sb.append('\n').append(t("寄信時間：每天 ", "Send time: daily at ")).append(Mailer.formatDailyAt(Mailer.dailyAt(this))).append(t("，一封寄整天的", ", one mail for the whole day"));
        else sb.append('\n').append(String.format(Locale.US, t("寄信間隔：每 %d 分鐘", "Send interval: every %d minutes"), Mailer.intervalMin(this)));
        sb.append('\n').append(Mailer.signedIn(this) ? t("Google 登入：已授權 ", "Google sign-in: authorized ") + Mailer.email(this) : t("Google 登入：還沒授權（按第 2 步）", "Google sign-in: not authorized (step 2)"));
        sb.append('\n').append(listenerEnabled() ? t("通知存取：已開啟", "Notification access: granted") : t("通知存取：還沒開啟（按第 1 步）", "Notification access: not granted (step 1)"));
        sb.append('\n').append(t("待寄通知：", "Pending notifications: ")).append(Mailer.pending(this));
        sb.append('\n').append("ok".equals(Mailer.rootState(this)) ? t("Root：已套用保活設定", "Root: keep-alive settings applied") : "no".equals(Mailer.rootState(this)) ? t("Root：沒有 root（建議到設定把電池改成「不受限制」）", "Root: not available (set battery to Unrestricted in system settings)") : t("Root：尚未檢查", "Root: not checked yet"));
        String h = Mailer.historyState(this);
        sb.append('\n').append("ok".equals(h) ? t("通知紀錄（root）：讀得到，寄信前會補上漏掉或已滑掉的通知", "Notification history (root): readable; missed or swiped-away notifications are added before each send")
                : "off".equals(h) ? t("通知紀錄（root）：系統的「通知紀錄」沒開，請到 設定 → 通知 → 進階設定 打開", "Notification history (root): the system's notification history is off; turn it on in Settings → Notifications → Advanced settings")
                : "fail".equals(h) ? t("通知紀錄（root）：讀不到，先只用通知存取記通知", "Notification history (root): can't be read; only notification access is used")
                : "noroot".equals(h) ? t("通知紀錄：沒有 root，只用通知存取記通知", "Notification history: no root; only notification access is used")
                : t("通知紀錄：尚未讀取（下次寄信時會試）", "Notification history: not read yet (tried at the next send)"));
        if (!Mailer.canExact(this)) sb.append('\n').append(t("精準鬧鐘未允許：寄信時間可能被系統延後", "Exact alarms not allowed: sending may be delayed by the system"));
        int dbRows = Mailer.prefs(this).getInt("db_rows_" + Media.IG, -1);
        if (dbRows >= 0 && Mailer.rootMediaOn(this)) sb.append('\n').append(String.format(Locale.US, t("IG 本機私訊（root）：上次讀到 %d 則", "Instagram local messages (root): %d read last time"), dbRows));
        if (!Mailer.lastError(this).isEmpty()) sb.append('\n').append(t("上次寄信失敗：", "Last send failed: ")).append(Mailer.lastError(this));
        status.setText(sb);
    }

    private void saveFields() {
        Mailer.saveSettings(this, eCid.getText().toString(), eSecret.getText().toString(), eTo.getText().toString());
        eSecret.setText("");
        int m = Mailer.parseIntervalMin(eInterval.getText().toString());
        if (m > 0) { Mailer.setIntervalMin(this, m); eInterval.setText(String.valueOf(m)); }
        int d = Mailer.parseDailyAt(eDaily.getText().toString());
        if (d != -1) { Mailer.setDailyAt(this, d); eDaily.setText(Mailer.formatDailyAt(Mailer.dailyAt(this))); }
    }

    private boolean intervalOk() {
        if (Mailer.parseIntervalMin(eInterval.getText().toString()) > 0) return true;
        toast(t("寄信間隔請填 1 到 1440 之間的整數（分鐘）", "Send interval must be a whole number from 1 to 1440 (minutes)"));
        return false;
    }

    private boolean dailyOk() {
        if (Mailer.parseDailyAt(eDaily.getText().toString()) != -1) return true;
        toast(t("每天寄信的時間請填像 19:30 這樣（24 小時制），不用就留空", "Daily send time must look like 19:30 (24-hour), or leave it empty"));
        return false;
    }

    /** 只改寄信間隔與每天寄信時間：開著的話下一次馬上照新的設定。 */
    private void saveInterval() {
        if (!intervalOk() || !dailyOk()) return;
        int m = Mailer.parseIntervalMin(eInterval.getText().toString());
        Mailer.setIntervalMin(this, m);
        eInterval.setText(String.valueOf(m));
        int d = Mailer.parseDailyAt(eDaily.getText().toString());
        Mailer.setDailyAt(this, d);
        eDaily.setText(Mailer.formatDailyAt(Mailer.dailyAt(this)));
        toast(Mailer.daily(this) ? t("已改成每天 ", "Now sending daily at ") + Mailer.formatDailyAt(Mailer.dailyAt(this)) + t(" 寄一次", "")
                : String.format(Locale.US, t("已改成每 %d 分鐘寄一次", "Now sending every %d minutes"), m));
        updateCountdown();
        refresh();
    }

    private boolean fieldsOk(boolean needSignIn) {
        if (!intervalOk() || !dailyOk()) return false;
        boolean ok = !eCid.getText().toString().trim().isEmpty() && (Mailer.hasSecret(this) || !eSecret.getText().toString().trim().isEmpty()) && MailMsg.valid(eTo.getText().toString().trim());
        if (!ok) { toast(t("Client ID、Client Secret 或收件地址不完整", "Client ID, Client Secret or recipient is incomplete")); return false; }
        if (needSignIn && !Mailer.signedIn(this)) { toast(t("還沒用 Google 登入授權（按第 2 步）", "Not signed in with Google yet (step 2)")); return false; }
        return true;
    }

    private void toast(String s) { Toast.makeText(getApplicationContext(), s, Toast.LENGTH_LONG).show(); }

    private void signIn() {
        if (!fieldsOk(false)) return;
        saveFields();
        final android.content.Context app = getApplicationContext();
        toast(t("即將打開瀏覽器，請用要寄信的帳號登入並按「允許」", "Opening the browser; sign in with the sender account and tap Allow"));
        new Thread(() -> {
            String err = Mailer.signIn(app, url -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
            runOnUiThread(() -> { toast(err == null ? t("授權完成", "Authorized") : err); refresh(); });
        }, "mailer-signin").start();
    }

    private void test() {
        if (!fieldsOk(true)) return;
        saveFields();
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            String err = Mailer.sendMail(app, "[Vertex] 測試信", "這是 Vertex 通知信的測試信，收到代表寄信設定正確。");
            runOnUiThread(() -> toast(err == null ? t("測試信已寄出，請到收件信箱確認", "Test email sent; check the recipient mailbox") : err));
        }, "mailer-test").start();
    }

    private void sendNow() {
        if (!fieldsOk(true)) return;
        saveFields();
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            Mailer.mergeHistory(app);   // 有 root：先從系統的通知紀錄補回漏掉的，再算有沒有待寄
            int n = Mailer.pending(app);
            String err = n == 0 ? null : Mailer.sendNow(app);
            runOnUiThread(() -> { toast(n == 0 ? t("沒有待寄的通知", "Nothing pending") : err == null ? t("已寄出", "Sent") : err); refresh(); });
        }, "mailer-now").start();
    }

    /** 診斷信：寄到同一個收件信箱，給 Claude 看 IG 收起來的通知到底帶了什麼、LINE／IG 的資料夾與資料庫長怎樣。 */
    private void diag() {
        if (!fieldsOk(true)) return;
        saveFields();
        final android.content.Context app = getApplicationContext();
        toast(t("正在收集（有 root 時會跳幾次 root 授權提示），大約半分鐘", "Collecting (root prompts may appear), about half a minute"));
        new Thread(() -> {
            Mailer.applyRoot(app);
            String err = Mailer.sendMail(app, Diag.SUBJECT + " " + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.TAIWAN).format(new java.util.Date()), Diag.report(app));
            runOnUiThread(() -> toast(err == null ? t("診斷信已寄出", "Diagnostic email sent") : err));
        }, "mailer-diag").start();
    }

    private void save(boolean enable) {
        if (enable && !fieldsOk(true)) return;
        saveFields();
        Mailer.setEnabled(this, enable);
        if (enable) { final android.content.Context app = getApplicationContext(); new Thread(() -> { Mailer.applyRoot(app); runOnUiThread(this::refresh); }, "mailer-root").start(); }
        toast(enable ? t("已開啟：之後的通知會整理寄出", "Turned on: later notifications will be emailed") : t("已關閉，並清掉待寄的通知", "Turned off; pending notifications cleared"));
        refresh();
    }
}
