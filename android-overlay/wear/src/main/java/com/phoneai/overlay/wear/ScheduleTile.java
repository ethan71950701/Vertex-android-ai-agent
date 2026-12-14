package com.phoneai.overlay.wear;

import static androidx.wear.protolayout.ColorBuilders.argb;
import static androidx.wear.protolayout.DimensionBuilders.dp;
import static androidx.wear.protolayout.DimensionBuilders.expand;
import static androidx.wear.protolayout.DimensionBuilders.sp;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.wear.protolayout.ActionBuilders;
import androidx.wear.protolayout.LayoutElementBuilders;
import androidx.wear.protolayout.ModifiersBuilders;
import androidx.wear.protolayout.ResourceBuilders;
import androidx.wear.protolayout.TimelineBuilders;
import androidx.wear.tiles.RequestBuilders;
import androidx.wear.tiles.TileBuilders;
import androidx.wear.tiles.TileService;

import com.google.android.gms.wearable.Node;
import com.google.android.gms.wearable.Wearable;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * 課表磚塊：上面是下一堂（或正在上的）課，下面是明天要交的。課表和「明天要交」由手機的 Vertex 用 /vertex/tile 傳來；
 * 資料超過 30 分鐘或日期不對時，請手機重送（/vertex/tile-refresh），收到後重畫。
 */
public class ScheduleTile extends TileService {
    static final String PATH = "/vertex/tile", REFRESH = "/vertex/tile-refresh";
    private static final String DAY_NAMES = "一二三四五六日";
    private static final long STALE_MS = 30 * 60 * 1000L;

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("tile", Context.MODE_PRIVATE); }

    static void save(Context c, String json) {
        prefs(c).edit().putString("data", json).apply();
        try { TileService.getUpdater(c).requestUpdate(ScheduleTile.class); } catch (Exception ignored) { }
    }

    /** 要顯示的字：[標籤, 科目, 明天要交的標題, 明天要交的每一行…]。 */
    static List<String> lines(JSONObject data, Calendar now) {
        List<String> out = new ArrayList<>();
        JSONObject table = data == null ? null : data.optJSONObject("table");
        if (table == null) {
            out.add("課表");
            out.add("等手機傳課表…");
            out.add("");
            out.add("手機的 Vertex 設定 → 手錶課表磚塊");
            return out;
        }
        JSONArray periods = table.optJSONArray("periods");
        JSONObject days = table.optJSONObject("days");
        int minute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        int today = dow(now);
        String label = null, subject = null;
        // 今天：正在上的或下一堂
        JSONArray t = days == null ? null : days.optJSONArray(String.valueOf(today));
        if (t != null && periods != null) {
            for (int p = 0; p < periods.length() && p < t.length(); p++) {
                String s = t.optString(p).trim();
                if (s.isEmpty()) continue;
                int st = mins(periods.optJSONArray(p).optString(0)), en = mins(periods.optJSONArray(p).optString(1));
                if (minute >= en) continue;
                if (minute >= st) { label = "現在 · 到 " + periods.optJSONArray(p).optString(1); }
                else { label = "下一堂 · " + periods.optJSONArray(p).optString(0); }
                subject = s;
                break;
            }
        }
        // 今天上完了：找下一個有課的日子的第一堂
        if (subject == null && days != null && periods != null) {
            for (int add = 1; add <= 7 && subject == null; add++) {
                int d = (today - 1 + add) % 7 + 1;
                JSONArray a = days.optJSONArray(String.valueOf(d));
                if (a == null) continue;
                for (int p = 0; p < a.length() && p < periods.length(); p++) {
                    String s = a.optString(p).trim();
                    if (s.isEmpty()) continue;
                    String when = add == 1 ? "明天" : "週" + DAY_NAMES.charAt(d - 1);
                    label = when + " · " + periods.optJSONArray(p).optString(0);
                    subject = s;
                    break;
                }
            }
        }
        out.add(label == null ? "課表" : label);
        out.add(subject == null ? "沒有課" : subject);

        Calendar tm = (Calendar) now.clone();
        tm.add(Calendar.DAY_OF_YEAR, 1);
        String tomorrow = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(tm.getTime());
        if (data.optBoolean("noCalendar")) {
            out.add("明天要交");
            out.add("手機的 Vertex 還沒有行事曆權限");
        } else if (!tomorrow.equals(data.optString("dueDay"))) {
            out.add("明天要交");
            out.add("更新中…");
        } else {
            JSONArray due = data.optJSONArray("due");
            if (due == null || due.length() == 0) {
                out.add("明天沒有要交的");
            } else {
                out.add("明天要交");
                for (int i = 0; i < due.length() && i < 3; i++) out.add(due.optString(i));
                if (due.length() > 3) out.add("還有 " + (due.length() - 3) + " 項");
            }
        }
        return out;
    }

    /** 星期一＝1 … 星期日＝7。 */
    static int dow(Calendar c) {
        int d = c.get(Calendar.DAY_OF_WEEK);   // 週日＝1
        return d == Calendar.SUNDAY ? 7 : d - 1;
    }

    private static int mins(String hhmm) {
        try {
            String[] p = hhmm.split(":");
            return Integer.parseInt(p[0]) * 60 + Integer.parseInt(p[1]);
        } catch (Exception e) { return 0; }
    }

    private static JSONObject data(Context c) {
        try { return new JSONObject(prefs(c).getString("data", "")); } catch (Exception e) { return null; }
    }

    /** 資料舊了或日期不對：請手機重送（不等結果，收到後會自己重畫）。 */
    private void maybeRefresh(JSONObject d, Calendar now) {
        Calendar tm = (Calendar) now.clone();
        tm.add(Calendar.DAY_OF_YEAR, 1);
        String tomorrow = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(tm.getTime());
        boolean stale = d == null || System.currentTimeMillis() - d.optLong("at") > STALE_MS || !tomorrow.equals(d.optString("dueDay"));
        long last = prefs(this).getLong("asked", 0);
        if (!stale || System.currentTimeMillis() - last < 5 * 60 * 1000L) return;
        prefs(this).edit().putLong("asked", System.currentTimeMillis()).apply();
        final Context app = getApplicationContext();
        Wearable.getNodeClient(app).getConnectedNodes().addOnSuccessListener(nodes -> {
            for (Node n : nodes) Wearable.getMessageClient(app).sendMessage(n.getId(), REFRESH, new byte[0]);
        });
    }

    @Override
    protected ListenableFuture<TileBuilders.Tile> onTileRequest(RequestBuilders.TileRequest req) {
        Calendar now = Calendar.getInstance();
        JSONObject d = data(this);
        maybeRefresh(d, now);
        List<String> l = lines(d, now);

        LayoutElementBuilders.Column.Builder col = new LayoutElementBuilders.Column.Builder()
                .setWidth(expand())
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .addContent(text(l.get(0), 12, 0xFFB7B5AE, 1))
                .addContent(text(l.get(1), 20, 0xFFFFFFFF, 1))
                .addContent(new LayoutElementBuilders.Spacer.Builder().setHeight(dp(10)).build())
                .addContent(text(l.get(2), 12, 0xFFD97757, 1));
        for (int i = 3; i < l.size(); i++) col.addContent(text(l.get(i), 13, 0xFFFFFFFF, 1));

        ModifiersBuilders.Clickable open = new ModifiersBuilders.Clickable.Builder()
                .setId("open")
                .setOnClick(new ActionBuilders.LaunchAction.Builder()
                        .setAndroidActivity(new ActionBuilders.AndroidActivity.Builder()
                                .setPackageName(getPackageName())
                                .setClassName(AskActivity.class.getName())
                                .build())
                        .build())
                .build();

        LayoutElementBuilders.Box root = new LayoutElementBuilders.Box.Builder()
                .setWidth(expand())
                .setHeight(expand())
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                        .setClickable(open)
                        .setPadding(new ModifiersBuilders.Padding.Builder().setStart(dp(28)).setEnd(dp(28)).build())
                        .build())
                .addContent(col.build())
                .build();

        return Futures.immediateFuture(new TileBuilders.Tile.Builder()
                .setResourcesVersion("1")
                .setFreshnessIntervalMillis(5 * 60 * 1000L)   // 每 5 分鐘重算一次「下一堂」
                .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root))
                .build());
    }

    private static LayoutElementBuilders.Text text(String s, int size, int color, int maxLines) {
        return new LayoutElementBuilders.Text.Builder()
                .setText(s)
                .setMaxLines(maxLines)
                .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                        .setColor(argb(color))
                        .setSize(sp(size))
                        .build())
                .build();
    }

    @Override
    protected ListenableFuture<ResourceBuilders.Resources> onTileResourcesRequest(RequestBuilders.ResourcesRequest req) {
        return Futures.immediateFuture(new ResourceBuilders.Resources.Builder().setVersion("1").build());
    }
}
