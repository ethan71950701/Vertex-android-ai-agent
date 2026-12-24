package com.phoneai.overlay;

import android.app.Activity;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 擴展：預設沒有、要用才下載的功能。現在只有「手錶傳話」（狀態與下載在 WatchExt）。 */
public class ExtensionsActivity extends Activity {
    private LinearLayout box;
    private TextView status;
    private boolean shownOn, shownBusy;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout[] c = new LinearLayout[1];
        setContentView(Ui.screen(this, L.t("擴展"), true, c));
        Ui.enterSpring(this);
        LinearLayout holder = c[0];
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        holder.addView(box, new LinearLayout.LayoutParams(-1, -2));
        build();
    }

    @Override protected void onResume() { super.onResume(); WatchExt.listener = () -> runOnUiThread(this::changed); changed(); }
    @Override protected void onPause() { WatchExt.listener = null; super.onPause(); }

    /** 進度文字變了只改字；開關狀態變了才重建整頁。 */
    private void changed() {
        if (isDestroyed()) return;
        if (shownOn != WatchExt.on || shownBusy != WatchExt.busy) build();
        else status.setText(WatchExt.status);
    }

    private void build() {
        shownOn = WatchExt.on;
        shownBusy = WatchExt.busy;
        box.removeAllViews();
        Ui.section(this, box, L.t("手錶傳話"));
        LinearLayout info = Ui.card(this, box);
        info.addView(Ui.body(this, L.t("在 Galaxy Watch 上講一句話，Vertex 幫你送進 Claude Duet，Claude 的回覆會顯示在手錶上；手錶磚塊還能看課表。")));
        info.addView(Ui.body(this, shownOn ? L.t("狀態：已開啟") : L.t("狀態：沒有下載。會下載手錶 App（約 12 MB）和文字辨識模型。")));
        status = Ui.infoCard(this, box, 14, false, true);
        status.setText(WatchExt.status);
        if (shownBusy) return;   // 下載中：等它做完，不給按別的
        if (!shownOn) {
            Ui.buttons(this, box, Ui.pill(this, L.t("下載並開啟"), true, v -> WatchExt.installAsync(this)));
            return;
        }
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        box.addView(g, new LinearLayout.LayoutParams(-1, -2));
        final boolean hasRoot = Root.knownRoot();
        final int n = hasRoot ? 5 : 4;
        int k = 0;
        Ui.row(this, g, k++, n, "clock", L.t("手錶課表磚塊"), L.t("手錶磚塊顯示下一堂課和明天要交的作業；在這裡改課表"), Ui.chevron(this), v -> chooseWatchSchedule());
        if (hasRoot) Ui.row(this, g, k++, n, "monitor", L.t("手錶傳話：Claude Duet 送出鍵位置"), L.t("背景螢幕上按這個位置送出（像素 x,y）。留空＝自動找右下角的送出鍵"), Ui.chevron(this), v -> chooseDuetSend());
        Ui.row(this, g, k++, n, "note", L.t("怎麼裝到手錶"), L.t("用無線偵錯裝一次，之後更新也是同樣步驟"), Ui.chevron(this), v -> showInstallHelp());
        Ui.row(this, g, k++, n, "transfer", L.t("重新下載手錶 App"), L.t("Vertex 更新後，手錶 App 不會自動更新；要更新就在這裡重新下載再裝"), Ui.chevron(this), v -> WatchExt.downloadApkAsync(this));
        Ui.row(this, g, k, n, "list", L.t("移除手錶傳話"), L.t("關掉功能並刪除下載的檔案；課表會留著"), Ui.chevron(this), v -> confirmRemove());
    }

    private void showInstallHelp() {
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(L.t("怎麼裝到手錶"))
                .setMessage(L.t("1. 手錶「設定 → 關於手錶 → 軟體資訊」連點「軟體版本」，打開開發人員選項。\n2. 手錶「開發人員選項」打開「ADB 偵錯」和「無線偵錯」，手機和手錶連同一個 Wi‑Fi。\n3. 手機打開 Termux，執行 pkg install android-tools。\n4. 手錶「無線偵錯 → 配對新裝置」會顯示位址和配對碼，在 Termux 執行：adb pair 位址:埠 配對碼\n5. 再用無線偵錯畫面上的位址連線：adb connect 位址:埠\n6. 安裝：adb install -r /sdcard/Download/PhoneAI/VertexWatch.apk\n（Termux 讀不到檔案時，先執行 termux-setup-storage）"))
                .setPositiveButton(L.t("知道了"), null)
                .show();
    }

    private void confirmRemove() {
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(L.t("移除手錶傳話"))
                .setMessage(L.t("手機不再接收手錶的話。手錶上的 App 要自己在手錶上移除。"))
                .setPositiveButton(L.t("移除"), (d, w) -> WatchExt.removeAsync(this))
                .setNegativeButton(L.t("取消"), null)
                .show();
    }

    /** 手錶課表磚塊：改課表和「明天要交」的關鍵字，儲存後馬上傳到手錶。 */
    private void chooseWatchSchedule() {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setText(WatchSchedule.table(this));
        et.setTextSize(13);
        et.setMinLines(6);
        et.setHorizontallyScrolling(false);
        final android.widget.EditText kw = new android.widget.EditText(this);
        kw.setSingleLine(true);
        kw.setHint(L.t("關鍵字（空白＝明天全部的活動）"));
        kw.setText(WatchSchedule.keyword(this));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 20);
        col.setPadding(pad, pad / 2, pad, 0);
        col.addView(Ui.body(this, L.t("第一行是每節的時間，接著每天一行，科目用逗號隔開，空堂就留空。")));
        col.addView(et);
        col.addView(Ui.body(this, L.t("「明天要交」：行事曆明天的活動，標題有這個字的才顯示")));
        col.addView(kw);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(col);
        final androidx.appcompat.app.AlertDialog dlg = new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(L.t("手錶課表磚塊"))
                .setView(sv)
                .setPositiveButton(L.t("儲存"), null)
                .setNeutralButton(L.t("填入範例"), null)
                .setNegativeButton(L.t("取消"), null)
                .create();
        dlg.setOnShowListener(d -> {
            dlg.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener(v -> et.setText(WatchSchedule.SAMPLE_TABLE));
            dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
                String text = et.getText().toString();
                try { WatchSchedule.parse(text); }
                catch (Exception e) { android.widget.Toast.makeText(this, L.t("課表格式不對：") + e.getMessage(), android.widget.Toast.LENGTH_LONG).show(); return; }
                WatchSchedule.prefs(this).edit().putString("table", text).putString("keyword", kw.getText().toString().trim()).apply();
                if (checkSelfPermission(android.Manifest.permission.READ_CALENDAR) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    requestPermissions(new String[]{android.Manifest.permission.READ_CALENDAR}, 7311);
                dlg.dismiss();
                final android.content.Context app = getApplicationContext();
                new Thread(() -> {
                    String r = WatchSchedule.push(app);
                    runOnUiThread(() -> android.widget.Toast.makeText(app, r, android.widget.Toast.LENGTH_SHORT).show());
                }).start();
            });
        });
        dlg.show();
    }

    /** 手錶傳話：填 Claude Duet 送出鍵在背景螢幕上的位置；「看位置」會在背景螢幕開 Claude Duet 截圖並標出會按的地方。 */
    private void chooseDuetSend() {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setHint(L.t("例如 650,1125（留空＝自動找）"));
        et.setText(getSharedPreferences("cfg", MODE_PRIVATE).getString("duet_send_xy", ""));
        et.setSingleLine(true);
        android.widget.FrameLayout box = new android.widget.FrameLayout(this);
        int pad = Ui.dp(this, 20);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(et);
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(L.t("Claude Duet 送出鍵位置"))
                .setMessage(L.t("背景螢幕大小是 720x1200。按「看位置」會在背景螢幕打開 Claude Duet、放一段測試文字（不會送出），截圖標出會按的位置。"))
                .setView(box)
                .setPositiveButton(L.t("儲存"), (d, w) -> {
                    String v = et.getText().toString().trim();
                    if (!v.isEmpty() && DuetOcr.parseXy(v) == null) { android.widget.Toast.makeText(this, L.t("格式要像 650,1125"), android.widget.Toast.LENGTH_SHORT).show(); return; }
                    getSharedPreferences("cfg", MODE_PRIVATE).edit().putString("duet_send_xy", v).apply();
                })
                .setNeutralButton(L.t("看位置"), (d, w) -> {
                    String v = et.getText().toString().trim();
                    if (v.isEmpty() || DuetOcr.parseXy(v) != null) getSharedPreferences("cfg", MODE_PRIVATE).edit().putString("duet_send_xy", v).apply();
                    android.widget.Toast.makeText(this, L.t("檢查中…（約 10 秒）"), android.widget.Toast.LENGTH_SHORT).show();
                    new Thread(() -> {
                        String r = DuetOcr.preview(this);
                        final android.graphics.Bitmap shot = DuetOcr.lastPreview;
                        runOnUiThread(() -> {
                            com.google.android.material.dialog.MaterialAlertDialogBuilder b = new com.google.android.material.dialog.MaterialAlertDialogBuilder(this).setTitle(L.t("Claude Duet 送出鍵位置")).setPositiveButton(L.t("知道了"), null);
                            if (shot == null) b.setMessage(r);
                            else {
                                android.widget.LinearLayout col = new android.widget.LinearLayout(this);
                                col.setOrientation(android.widget.LinearLayout.VERTICAL);
                                col.setPadding(pad, pad / 2, pad, 0);
                                col.addView(Ui.body(this, r));
                                android.widget.ImageView iv = new android.widget.ImageView(this);
                                iv.setImageBitmap(shot);
                                iv.setAdjustViewBounds(true);
                                col.addView(iv, new android.widget.LinearLayout.LayoutParams(Ui.dp(this, 220), -2));
                                android.widget.ScrollView sv = new android.widget.ScrollView(this);
                                sv.addView(col);
                                b.setView(sv);
                            }
                            b.show();
                        });
                    }).start();
                })
                .setNegativeButton(L.t("取消"), null)
                .show();
    }
}
