package com.phoneai.overlay;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 互傳「每次都詢問」：對方傳來的一批收好了（先放在收件匣），跳出資料夾選擇器問要存到哪；
 * 選了就搬過去（同名用「名稱 (1)」），取消就留在收件匣。透明的 Activity，跟 ConfirmActivity 一樣可以從背景叫出來。
 */
public class SaveAsActivity extends Activity {

    /** 從任何執行緒呼叫：問 who 傳來的 items 要存到哪。 */
    static void ask(Context c, String who, List<File> items) {
        if (items == null || items.isEmpty()) return;
        ArrayList<String> paths = new ArrayList<>();
        for (File f : items) paths.add(f.getAbsolutePath());
        final Context app = c.getApplicationContext();
        Intent it = new Intent(app, SaveAsActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                .putExtra("who", who).putStringArrayListExtra("paths", paths);
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            try {
                app.startActivity(it);
            } catch (Exception e) {
                TransferStore.log(app, L.t("沒辦法跳出「要存到哪」：檔案留在 ") + TransferStore.inboxLabel());
            }
        });
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        String who = getIntent().getStringExtra("who");
        ArrayList<String> raw = getIntent().getStringArrayListExtra("paths");
        final List<File> items = new ArrayList<>();
        if (raw != null) for (String p : raw) { File f = new File(p); if (f.exists()) items.add(f); }
        if (items.isEmpty()) { finish(); return; }
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < Math.min(3, items.size()); i++) names.append(i == 0 ? "" : "、").append(items.get(i).getName());
        if (items.size() > 3) names.append(L.t(" 等 ")).append(items.size()).append(L.t(" 項"));
        String title = (who == null ? "" : who) + L.t(" 傳來 ") + names + L.t("：要存到哪？");
        FolderPicker.show(this, title, TransferStore.inbox(), dest -> {
            final Context app = getApplicationContext();
            new Thread(() -> {
                String err = null;
                for (File f : items) {
                    try {
                        File to = SaveDest.moveInto(f, dest);
                        if (!to.equals(f)) TransferStore.log(app, L.t("已移到 ") + TransferStore.relOf(to));
                    } catch (Exception e) {
                        err = e.getMessage();
                    }
                }
                final String msg = err == null ? L.t("已存到 ") + TransferStore.relOf(dest)
                        : L.t("有些沒搬過去（留在 ") + TransferStore.inboxLabel() + L.t("）：") + err;
                runOnUiThread(() -> {
                    Toast.makeText(app, msg, Toast.LENGTH_LONG).show();
                    finish();
                });
            }, "save-as").start();
        }, this::finish);
    }
}
