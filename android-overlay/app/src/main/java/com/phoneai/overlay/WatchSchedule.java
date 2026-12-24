package com.phoneai.overlay;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CalendarContract;

import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.PutDataRequest;
import com.google.android.gms.wearable.Wearable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;

/**
 * 手錶的課表磚塊：課表在手機上改（功能 → 擴展「手錶課表磚塊」），連同「明天要交的」（行事曆明天、標題含關鍵字的活動）
 * 用 Data Layer 的 /vertex/tile 傳給手錶。手錶看磚塊時資料舊了會用 /vertex/tile-refresh 請手機重送。
 */
final class WatchSchedule {
    static final String PATH = "/vertex/tile", REFRESH = "/vertex/tile-refresh";
    /** 範例課表：只給編輯視窗當格式參考，使用者存過自己的課表之後才會傳到手錶。 */
    static final String SAMPLE_TABLE =
            "時間: 08:00-08:50, 09:00-09:50, 10:00-10:50\n"
            + "一: 國文, 英文, 數學\n"
            + "二: 數學, , 體育\n"
            + "三: 英文, 國文, 自然\n"
            + "四: 社會, 數學, 英文\n"
            + "五: 國文, 音樂, 美術";
    static final String DEFAULT_KEYWORD = "交";
    private static final String DAYS = "一二三四五六日";

    private WatchSchedule() { }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("watch_schedule", Context.MODE_PRIVATE); }
    static String table(Context c) { return prefs(c).getString("table", SAMPLE_TABLE); }
    /** 使用者存過自己的課表了沒。 */
    static boolean hasTable(Context c) { return prefs(c).contains("table"); }
    static String keyword(Context c) { return prefs(c).getString("keyword", DEFAULT_KEYWORD); }

    /** 把課表文字轉成 JSON；格式不對就丟出錯誤，訊息給人看。 */
    static JSONObject parse(String text) throws Exception {
        JSONArray periods = new JSONArray();
        JSONObject days = new JSONObject();
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            int a = line.indexOf(':'), b = line.indexOf('：');
            int colon = a < 0 ? b : (b < 0 ? a : Math.min(a, b));   // 第一個冒號（半形或全形），時間裡的冒號不算
            if (colon < 0) throw new Exception(L.t("這行少了冒號：") + line);
            String head = line.substring(0, colon).trim();
            String[] parts = line.substring(colon + 1).split("[,，、]", -1);
            if (head.equals("時間") || head.equalsIgnoreCase("time")) {
                for (String p : parts) {
                    String s = p.trim();
                    if (s.isEmpty()) continue;
                    String[] se = s.split("[-~～－]");
                    if (se.length != 2 || !hhmm(se[0].trim()) || !hhmm(se[1].trim())) throw new Exception(L.t("時間要寫成 08:00-08:50：") + s);
                    periods.put(new JSONArray().put(norm(se[0].trim())).put(norm(se[1].trim())));
                }
            } else {
                int d = DAYS.indexOf(head.replace("週", "").replace("星期", ""));
                if (head.length() == 0 || d < 0) throw new Exception(L.t("開頭要是 時間 或 一～日：") + head);
                JSONArray subj = new JSONArray();
                for (String p : parts) subj.put(p.trim());
                days.put(String.valueOf(d + 1), subj);
            }
        }
        if (periods.length() == 0) throw new Exception(L.t("少了「時間:」那一行"));
        return new JSONObject().put("periods", periods).put("days", days);
    }

    private static boolean hhmm(String s) { return s.matches("\\d{1,2}:\\d{2}"); }
    private static String norm(String s) { return s.length() == 4 ? "0" + s : s; }

    /** 行事曆裡明天、標題含關鍵字的活動（關鍵字空白＝明天全部）；沒有行事曆權限回傳 null。 */
    static JSONArray tomorrowDue(Context c, String keyword) {
        if (c.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return null;
        JSONArray out = new JSONArray();
        Calendar start = Calendar.getInstance();
        start.add(Calendar.DAY_OF_YEAR, 1);
        start.set(Calendar.HOUR_OF_DAY, 0);
        start.set(Calendar.MINUTE, 0);
        start.set(Calendar.SECOND, 0);
        start.set(Calendar.MILLISECOND, 0);
        long from = start.getTimeInMillis(), to = from + 24 * 3600 * 1000L;
        SimpleDateFormat utcDay = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        utcDay.setTimeZone(TimeZone.getTimeZone("UTC"));
        SimpleDateFormat localDay = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        String want = localDay.format(start.getTime());
        Uri.Builder b = CalendarContract.Instances.CONTENT_URI.buildUpon();
        android.content.ContentUris.appendId(b, from - 24 * 3600 * 1000L);   // 全天活動是 UTC 午夜，前後放寬再自己挑
        android.content.ContentUris.appendId(b, to + 24 * 3600 * 1000L);
        String[] cols = {CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.ALL_DAY};
        try (Cursor cur = c.getContentResolver().query(b.build(), cols, null, null, CalendarContract.Instances.BEGIN + " ASC")) {
            if (cur == null) return out;
            java.util.HashSet<String> seen = new java.util.HashSet<>();
            while (cur.moveToNext()) {
                String title = cur.getString(0);
                long begin = cur.getLong(1);
                boolean allDay = cur.getInt(2) != 0;
                if (title == null) continue;
                boolean tomorrow = allDay ? want.equals(utcDay.format(begin)) : (begin >= from && begin < to);
                if (!tomorrow) continue;
                if (keyword != null && !keyword.isEmpty() && !title.contains(keyword)) continue;
                if (seen.add(title)) out.put(title);
            }
        } catch (Exception e) { CrashLog.w("WatchSchedule", e); }
        return out;
    }

    /** 把課表和明天要交的送到手錶（背景執行緒呼叫）。回傳給人看的結果。 */
    static String push(Context c) {
        if (!hasTable(c)) return L.t("還沒填課表：到「功能 → 擴展」的「手錶課表磚塊」填好再存");   // 不把範例當成真的課表傳過去；手錶上原本的資料留著
        try {
            JSONObject data = new JSONObject();
            data.put("table", parse(table(c)));
            JSONArray due = tomorrowDue(c, keyword(c));
            Calendar t = Calendar.getInstance();
            t.add(Calendar.DAY_OF_YEAR, 1);
            data.put("dueDay", new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(t.getTime()));
            if (due == null) data.put("noCalendar", true); else data.put("due", due);
            data.put("at", System.currentTimeMillis());
            PutDataRequest req = PutDataRequest.create(PATH).setData(data.toString().getBytes(StandardCharsets.UTF_8)).setUrgent();
            Tasks.await(Wearable.getDataClient(c).putDataItem(req), 15, TimeUnit.SECONDS);
            return L.t("已傳到手錶");
        } catch (Exception e) {
            CrashLog.w("WatchSchedule", e);
            return L.t("傳到手錶失敗：") + e.getMessage();
        }
    }
}
