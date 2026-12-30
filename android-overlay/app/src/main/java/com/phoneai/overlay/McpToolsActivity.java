package com.phoneai.overlay;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.LinearLayout;

/**
 * 遠端 AI 能用的功能：「不再詢問」總開關，加上每個工具一個開關（清單與預設值在 McpToolSet），改了馬上生效。
 * 只有使用者能改：這一頁開著的時候，遠端和手機自己的 AI 在這個螢幕上的點擊、滑動、打字都不執行（AgentLoop.execute）。
 */
public class McpToolsActivity extends Activity {
    private static final int REQ_TERMUX = 7312;
    private LinearLayout box;
    private boolean shownAccess;
    /** 現在看得到的這一頁（主螢幕、背景螢幕都可能有）。 */
    private static final java.util.Set<McpToolsActivity> OPEN = java.util.concurrent.ConcurrentHashMap.newKeySet();

    static boolean isOpenOn(int display) {
        for (McpToolsActivity a : OPEN) {
            android.view.Display d = a.getDisplay();
            if (d == null || d.getDisplayId() == display) return true;
        }
        return false;
    }

    @Override protected void onStart() { super.onStart(); OPEN.add(this); }

    @Override protected void onStop() { OPEN.remove(this); super.onStop(); }

    @Override protected void onDestroy() { OPEN.remove(this); super.onDestroy(); }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout[] c = new LinearLayout[1];
        setContentView(Ui.screen(this, L.t("遠端 AI 能用的功能"), true, c));
        Ui.enterSpring(this);
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        c[0].addView(box, new LinearLayout.LayoutParams(-1, -2));
        build();
    }

    private void rename() {
        final android.widget.EditText e = new android.widget.EditText(this);
        e.setText(TransferStore.myName(this));
        e.setSingleLine(true);
        android.widget.FrameLayout f = new android.widget.FrameLayout(this);
        int pad = Ui.dp(this, 20);
        f.setPadding(pad, pad / 2, pad, 0);
        f.addView(e);
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this).setTitle(L.t("這台裝置的名稱")).setView(f)
                .setPositiveButton(L.t("儲存"), (d, w) -> { TransferStore.setMyName(this, e.getText().toString()); build(); })
                .setNegativeButton(L.t("取消"), null).show();
    }

    /** Termux 的準備步驟：權限在這裡要，allow-external-apps 由使用者自己到 Termux 貼上。 */
    private void setupTermux() {
        com.google.android.material.dialog.MaterialAlertDialogBuilder b = new com.google.android.material.dialog.MaterialAlertDialogBuilder(this).setTitle(L.t("設定 Termux"));
        if (!TermuxRun.installed(this)) {
            b.setMessage(L.t("這支手機沒有安裝 Termux。請先從 F-Droid 或 GitHub 安裝（Google Play 版可能不支援），打開一次，再回來設定。")).setPositiveButton(L.t("知道了"), null).show();
            return;
        }
        b.setMessage((TermuxRun.permitted(this) ? L.t("1. 權限：已允許") : L.t("1. 權限：還沒允許，按「允許權限」")) + "\n\n"
                + L.t("2. 按「複製命令」，到 Termux 貼上執行一次，Termux 才會接受其他 App 的命令：") + "\n\n" + TermuxRun.SETUP + "\n\n"
                + L.t("這個設定對有 Termux 權限的 App 都有效。不想用了，把 ~/.termux/termux.properties 裡的那一行刪掉。"));
        b.setPositiveButton(L.t("複製命令"), (d, w) -> {
            ((android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(android.content.ClipData.newPlainText("termux", TermuxRun.SETUP));
            android.widget.Toast.makeText(this, L.t("已複製，到 Termux 貼上並按 Enter"), android.widget.Toast.LENGTH_LONG).show();
        });
        if (!TermuxRun.permitted(this)) b.setNeutralButton(L.t("允許權限"), (d, w) -> requestPermissions(new String[]{TermuxRun.PERMISSION}, REQ_TERMUX));
        b.setNegativeButton(L.t("取消"), null).show();
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code != REQ_TERMUX || res.length == 0) return;   // 長度 0＝對話框被中斷
        if (TermuxRun.permitted(this)) { setupTermux(); return; }
        android.widget.Toast.makeText(this, L.t("沒有允許。可以到「應用程式資訊 → 權限 → 其他權限」打開「在 Termux 執行命令」"), android.widget.Toast.LENGTH_LONG).show();
        try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); } catch (Exception ignored) { }
    }

    /** 從系統權限頁回來：提示卡要跟著變。 */
    @Override protected void onResume() { super.onResume(); if (shownAccess != TransferStore.hasAllFiles()) build(); }

    /** 打開前再講一次會少問什麼；沒按「打開」就撥回去。關掉不用問。 */
    private void neverAskChanged(android.widget.CompoundButton v, boolean on) {
        if (on == RemoteControl.neverAsk(this)) return;   // 自己撥回去的
        if (!on) { RemoteControl.setNeverAsk(this, false); return; }
        v.setChecked(false);
        if (AgentLoop.injectedRecently()) return;   // 剛剛的觸控可能是 AI 送的
        ConfirmActivity.guardButtons(new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(L.t("手機不再跳確認？"))
                .setMessage(L.t("之後 Claude 按付款、傳送、刪除、安裝，或打開登入頁和銀行 App，手機都會直接做，不會先問你。打開了終端命令的話，命令（包括 root）也會直接執行。隨時可以回來關掉。"))
                .setNegativeButton(L.t("取消"), null)
                .setPositiveButton(L.t("打開"), (d, w) -> { RemoteControl.setNeverAsk(this, true); v.setChecked(true); })
                .show());
    }

    private void build() {
        shownAccess = TransferStore.hasAllFiles();
        box.removeAllViews();
        LinearLayout info = Ui.card(this, box);
        info.addView(Ui.body(this, L.t("Claude 連接器和已配對的電腦共用這些開關。關掉的功能 AI 看不到也用不了，馬上生效；打開新功能後，Claude 可能要重新整理連接器或開新對話才看得到。")));
        if (!shownAccess) {
            LinearLayout w = Ui.card(this, box);
            w.addView(Ui.body(this, L.t("看檔案和改檔案需要「所有檔案存取」權限，現在還沒開。")));
            Ui.buttons(this, w, Ui.tonal(this, L.t("前往授權"), v -> {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
                } catch (Exception e) {
                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                }
            }));
        }
        Ui.section(this, box, L.t("這是哪一支手機"));
        Ui.row(this, box, 0, 1, "note", RemoteControl.phone(this), L.t("AI 會看到這個名稱，接了好幾支手機時才分得出來。點這裡改名，互傳檔案用的是同一個名稱"), Ui.chevron(this), v -> rename());
        Ui.section(this, box, L.t("手機上的確認"));
        Ui.switchRow(this, box, 0, 1, "shield", L.t("不再詢問"), L.t("預設關。打開後，Claude 和已配對的電腦操作這支手機時都不再跳確認，包括付款、傳送、刪除、安裝、登入頁、銀行 App，還有看檔案、改檔案和終端命令，要不要先問就看 Claude 那邊的設定。「做整個任務」還是會問；擋掉的資料夾、密碼檔和聊天資料庫一樣不給看"),
                RemoteControl.neverAsk(this), this::neverAskChanged);
        final android.content.SharedPreferences cfg = getSharedPreferences("cfg", MODE_PRIVATE);
        for (McpToolSet.Group g : McpToolSet.GROUPS) {
            Ui.section(this, box, L.t(g.title));
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            box.addView(col, new LinearLayout.LayoutParams(-1, -2));
            for (int i = 0; i < g.items.length; i++) {
                final McpToolSet.Item it = g.items[i];
                Ui.switchRow(this, col, i, g.items.length, it.icon, L.t(it.title), L.t(it.summary), cfg.getBoolean(it.pref(), it.def),
                        (v, on) -> {
                            cfg.edit().putBoolean(it.pref(), on).apply();
                            if (on && it.name.equals("run_termux")) setupTermux();
                        });
            }
            if (g.items[0].name.equals("run_termux"))
                Ui.row(this, box, 0, 1, "note", L.t("設定 Termux"), L.t("第一次用要做：允許權限，再到 Termux 貼一條設定命令"), Ui.chevron(this), v -> setupTermux());
        }
    }
}
