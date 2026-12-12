package com.phoneai.mailer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

public class NotifHistoryTest {
    // ---- 組一個跟系統通知紀錄同格式的 protobuf ----
    private static void varint(ByteArrayOutputStream o, long v) {
        while ((v & ~0x7fL) != 0) { o.write((int) ((v & 0x7f) | 0x80)); v >>>= 7; }
        o.write((int) v);
    }

    private static void str(ByteArrayOutputStream o, int field, String s) { bytes(o, field, s.getBytes(StandardCharsets.UTF_8)); }

    private static void bytes(ByteArrayOutputStream o, int field, byte[] b) {
        varint(o, ((long) field << 3) | 2);
        varint(o, b.length);
        o.write(b, 0, b.length);
    }

    private static void num(ByteArrayOutputStream o, int field, long v) { varint(o, (long) field << 3); varint(o, v); }

    private static byte[] note(String pkg, int pkgIndex, long time, String title, String text) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        if (pkg != null) str(o, 1, pkg); else num(o, 2, pkgIndex);
        num(o, 9, time);
        str(o, 10, title);
        str(o, 11, text);
        return o.toByteArray();
    }

    private static byte[] file() {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        str(pool, 2, "com.google.android.gm");   // 系統的字串表照字母排序
        str(pool, 2, "jp.naver.line.android");
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        bytes(o, 1, pool.toByteArray());
        bytes(o, 3, note(null, 2, 1765430000000L, "小明", "晚上吃飯？"));   // 系統存「位置＋1」
        bytes(o, 3, note("com.example.shop", 0, 1765430060000L, "訂單", "已出貨"));
        bytes(o, 3, note(null, 1, 1765430120000L, "我", "[Vertex] 通知摘要 2026-12-11"));
        bytes(o, 3, note(null, 0, 1765430180000L, "沒填", "位置 0 代表沒有 App"));
        return o.toByteArray();
    }

    @Test public void parsesHistoryFileWithStringPool() {
        List<NotifHistory.Entry> e = NotifHistory.parse(file());
        assertEquals(3, e.size());
        assertEquals("jp.naver.line.android", e.get(0).pkg);
        assertEquals(1765430000000L, e.get(0).time);
        assertEquals("小明", e.get(0).title);
        assertEquals("晚上吃飯？", e.get(0).text);
        assertEquals("com.example.shop", e.get(1).pkg);
        assertEquals("com.google.android.gm", e.get(2).pkg);
    }

    @Test public void readsChannelIdAndName() {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        str(pool, 2, "com.spotify.music");
        str(pool, 2, "playback_channel");
        ByteArrayOutputStream n = new ByteArrayOutputStream();
        num(n, 2, 1);
        num(n, 6, 2);                 // 管道 ID 用字串表位置＋1
        str(n, 3, "Spotify 播放");     // 管道名稱直接寫字串
        num(n, 9, 1765430000000L);
        str(n, 10, "魔術先生");
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        bytes(o, 1, pool.toByteArray());
        bytes(o, 3, n.toByteArray());
        List<NotifHistory.Entry> e = NotifHistory.parse(o.toByteArray());
        assertEquals(1, e.size());
        assertEquals("com.spotify.music", e.get(0).pkg);
        assertEquals("playback_channel", e.get(0).channelId);
        assertEquals("Spotify 播放", e.get(0).channelName);
    }

    @Test public void badBytesDoNotThrow() {
        assertEquals(0, NotifHistory.parse(new byte[]{(byte) 0xff, (byte) 0xff, 0x1a, 0x7f}).size());
        assertEquals(0, NotifHistory.parse(new byte[0]).size());
    }

    @Test public void readsSuDump() {
        String b64 = Base64.getEncoder().encodeToString(file());
        String out = "S:1\nD:1\nF:" + NotifHistory.DIR + "/1765411200000\n" + b64 + "\nF:" + NotifHistory.DIR + "/notes.txt\n" + b64 + "\n";
        NotifHistory.Result r = NotifHistory.parseDump(out);
        assertEquals(NotifHistory.OK, r.state);
        assertEquals(3, r.entries.size());   // 檔名不是數字的檔案不讀

        assertEquals(NotifHistory.OFF, NotifHistory.parseDump("S:0\nD:1\n").state);
        assertEquals(NotifHistory.OFF, NotifHistory.parseDump("S:null\n").state);
        assertEquals(NotifHistory.FAILED, NotifHistory.parseDump("S:1\n").state);   // 資料夾不在
        assertEquals(NotifHistory.FAILED, NotifHistory.parseDump("").state);        // 沒給 root
        assertEquals(NotifHistory.FAILED, NotifHistory.parseDump(null).state);
    }

    @Test public void itemSkipsOwnMailAndMasksCodes() throws Exception {
        assertNull(Mailer.item("Gmail", "com.google.android.gm", 1L, "我", "[Vertex] 通知摘要 2026-12-11"));
        assertNull(Mailer.item("X", "x", 1L, "", "  "));
        JSONObject o = Mailer.item("Google", "com.google.android.gms", 5L, "Google 驗證碼", "123456（10 分鐘內有效）");
        assertEquals("[已遮蔽]（10 分鐘內有效）", o.getString("text"));
        assertEquals(NotifHistory.key("com.google.android.gms", 5L, "Google 驗證碼"), o.getString("k"));
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 400; i++) longText.append('字');
        assertEquals(301, Mailer.item("LINE", "jp.naver.line.android", 1L, "小明", longText.toString()).getString("text").length());
    }

    @Test public void historyFillsGapsWithoutDuplicates() throws Exception {
        // 通知存取已經記到的一則
        JSONObject fromListener = Mailer.item("LINE", "jp.naver.line.android", 1000L, "小明", "晚上吃飯？");
        JSONArray buf = new JSONArray().put(fromListener);
        JSONObject seen = new JSONObject().put(fromListener.getString("k"), 1000L);
        // 已經寄出（不在待寄清單、但記在 seen）的一則
        JSONObject alreadySent = Mailer.item("Gmail", "com.google.android.gm", 500L, "老師", "作業");
        seen.put(alreadySent.getString("k"), 500L);

        List<JSONObject> hist = new ArrayList<>();
        hist.add(Mailer.item("LINE", "jp.naver.line.android", 1000L, "小明", "晚上吃飯？"));      // 同一則：跳過
        hist.add(Mailer.item("Gmail", "com.google.android.gm", 500L, "老師", "作業"));            // 寄過了：跳過
        hist.add(Mailer.item("蝦皮", "com.shopee.tw", 800L, "訂單", "已出貨"));                   // 漏掉的：補上
        hist.add(Mailer.item("下載", "com.android.providers.downloads", 2000L, "檔案", "50%"));  // 漏掉的：補上
        hist.add(Mailer.item("下載", "com.android.providers.downloads", 2500L, "檔案", "50%"));  // 同內容的更新：跳過

        JSONArray out = Mailer.addHistory(buf, seen, hist);
        assertEquals(3, out.length());
        assertEquals("蝦皮", out.getJSONObject(0).getString("app"));   // 依時間排
        assertEquals("LINE", out.getJSONObject(1).getString("app"));
        assertEquals("下載", out.getJSONObject(2).getString("app"));
        assertTrue(seen.has(NotifHistory.key("com.shopee.tw", 800L, "訂單")));

        // 再讀一次同樣的紀錄（下一輪寄信），不會再補
        JSONArray again = Mailer.addHistory(new JSONArray(), seen, hist);
        assertEquals(0, again.length());
    }

    @Test public void progressUpdatesCollapse() throws Exception {
        JSONObject seen = new JSONObject();
        List<JSONObject> hist = new ArrayList<>();
        long h = 3_600_000L;
        hist.add(Mailer.item("系統 UI", "com.android.systemui", 1000L, "正在充電", "47%，充飽還要 1 小時"));
        hist.add(Mailer.item("系統 UI", "com.android.systemui", 1000L + 60_000L, "正在充電", "52%，充飽還要 50 分鐘"));
        hist.add(Mailer.item("LINE", "jp.naver.line.android", 1000L + 90_000L, "小明", "好"));
        JSONArray out = Mailer.addHistory(new JSONArray(), seen, hist);
        assertEquals(2, out.length());   // 充電只記第一次
        assertEquals("47%，充飽還要 1 小時", out.getJSONObject(0).getString("text"));

        // 下一輪又讀到新的百分比：3 小時內不再記
        List<JSONObject> next = new ArrayList<>();
        next.add(Mailer.item("系統 UI", "com.android.systemui", 1000L + h, "正在充電", "90%，充飽還要 10 分鐘"));
        assertEquals(0, Mailer.addHistory(new JSONArray(), seen, next).length());
        // 隔很久再充電：記一次
        next.clear();
        next.add(Mailer.item("系統 UI", "com.android.systemui", 1000L + 5 * h, "正在充電", "20%，充飽還要 2 小時"));
        assertEquals(1, Mailer.addHistory(new JSONArray(), seen, next).length());
    }

    @Test public void pruneSeenDropsOldKeys() throws Exception {
        long now = 100L * 3_600_000L;
        JSONObject seen = new JSONObject().put("old", now - 49L * 3_600_000L).put("new", now - 3_600_000L);
        JSONObject p = Mailer.pruneSeen(seen, now);
        assertEquals(1, p.length());
        assertTrue(p.has("new"));
    }
}
