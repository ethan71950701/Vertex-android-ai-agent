package com.phoneai.overlay.wear;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

/** 手錶上的對話紀錄（最近 20 則）：kind = me（你說的）、ack（手機回報送出結果）、claude（Claude 的回覆）。 */
final class Store {
    static final String CHANGED = "com.phoneai.overlay.wear.CHANGED";
    private static final int MAX = 20;

    private Store() { }

    private static SharedPreferences p(Context c) { return c.getSharedPreferences("talk", Context.MODE_PRIVATE); }

    static synchronized void add(Context c, String kind, String text) {
        JSONArray a = all(c), out = new JSONArray();
        int start = Math.max(0, a.length() - (MAX - 1));
        for (int i = start; i < a.length(); i++) out.put(a.opt(i));
        try { out.put(new JSONObject().put("k", kind).put("t", text).put("at", System.currentTimeMillis())); } catch (Exception ignored) { }
        p(c).edit().putString("items", out.toString()).apply();
        c.sendBroadcast(new android.content.Intent(CHANGED).setPackage(c.getPackageName()));
    }

    static synchronized JSONArray all(Context c) {
        try { return new JSONArray(p(c).getString("items", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    static synchronized void clear(Context c) {
        p(c).edit().remove("items").apply();
        c.sendBroadcast(new android.content.Intent(CHANGED).setPackage(c.getPackageName()));
    }

    /**
     * 每次打開 App 只留這次的對話：清掉以前的紀錄。
     * 例外：上一句還在等 Claude 回（最後一則不是 Claude 的回覆，而且是 10 分鐘內講的），就先留著，回覆到了才看得到；
     * Claude 的回覆是 2 分鐘內才到的也留著（剛看完通知又打開 App 時不會一片空白）。
     */
    static synchronized void newSession(Context c) {
        JSONArray a = all(c);
        long lastMe = 0, lastClaude = 0;
        boolean answered = false;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            if ("me".equals(o.optString("k"))) { lastMe = o.optLong("at"); answered = false; }
            else if ("claude".equals(o.optString("k"))) { answered = true; lastClaude = o.optLong("at"); }
        }
        long now = System.currentTimeMillis();
        if (lastMe > 0 && !answered && now - lastMe < 10 * 60 * 1000L) return;
        if (lastClaude > 0 && now - lastClaude < 2 * 60 * 1000L) return;
        clear(c);
    }
}
