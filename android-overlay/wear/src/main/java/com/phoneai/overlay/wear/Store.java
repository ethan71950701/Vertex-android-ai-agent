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
}
