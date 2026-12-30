package com.phoneai.overlay;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.LinearLayout;

/** 遠端 AI 能用的功能：每個工具一個開關（清單與預設值在 McpToolSet），改了馬上生效。 */
public class McpToolsActivity extends Activity {
    private static final int REQ_TERMUX = 7312;
    private LinearLayout box;
    private boolean shownAccess;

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
