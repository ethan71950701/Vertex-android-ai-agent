package com.phoneai.overlay;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.LinearLayout;

/** 遠端 AI 能用的功能：每個工具一個開關（清單與預設值在 McpToolSet），改了馬上生效。 */
public class McpToolsActivity extends Activity {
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
                        (v, on) -> cfg.edit().putBoolean(it.pref(), on).apply());
            }
        }
    }
}
