package com.phoneai.mailer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class MailerTest {
    @Test public void masksVerificationCodes() {
        assertEquals("您的驗證碼是 [已遮蔽]，請勿告訴他人", Mailer.redact("您的驗證碼是 123456，請勿告訴他人"));
        assertEquals("訂單 20261211 已出貨", Mailer.redact("訂單 20261211 已出貨"));
    }

    @Test public void keepsDatesTimesAndVersions() {
        assertEquals("驗證碼已遮蔽 2026-12-11 14:02", Mailer.redact("驗證碼已遮蔽 2026-12-11 14:02"));
        assertEquals("驗證碼 12/11/2026 版本 1.0.1941", Mailer.redact("驗證碼 12/11/2026 版本 1.0.1941"));
        assertEquals("Your code is [已遮蔽].", Mailer.redact("Your code is 482913."));
        assertEquals("G-[已遮蔽] is your Google verification code", Mailer.redact("G-482913 is your Google verification code"));
    }

    @Test public void keywordInTitleMasksText() {
        String[] r = Mailer.redact("Google 驗證碼", "123456（10 分鐘內有效）");
        assertEquals("[已遮蔽]（10 分鐘內有效）", r[1]);
        r = Mailer.redact("小明", "晚上 1900 見");
        assertEquals("晚上 1900 見", r[1]);
    }

    @Test public void skipsItsOwnDigestMail() {
        assertTrue(Mailer.isOwnMail("我", "[Vertex] 通知摘要 2026-12-11 14:02 【Vertex 手機通知摘要】以下是手機收到的通知"));
        assertTrue(Mailer.isOwnMail("[Vertex] 測試信", ""));
        assertFalse(Mailer.isOwnMail("LINE", "晚上吃飯？"));
    }

    @Test public void skipsBankingAndPasswordApps() {
        assertTrue(Mailer.isProtected("中國信託", "com.ctbc.mobile.bank"));
        assertTrue(Mailer.isProtected("Bitwarden", "com.x8bit.bitwarden"));
        assertTrue(Mailer.isProtected("LINE Pay", "jp.naver.line.pay"));
        assertFalse(Mailer.isProtected("LINE", "jp.naver.line.android"));
    }

    @Test public void trimKeepsNewest() throws Exception {
        JSONArray a = new JSONArray();
        for (int i = 0; i < 5; i++) a.put(new JSONObject().put("i", i));
        JSONArray t = Mailer.trim(a, 2);
        assertEquals(2, t.length());
        assertEquals(3, t.getJSONObject(0).getInt("i"));
    }

    @Test public void bodyWarnsAboutUntrustedContent() throws Exception {
        JSONArray a = new JSONArray().put(new JSONObject().put("app", "LINE").put("t", 0L).put("title", "小明").put("text", "晚上吃飯？"));
        String b = Mailer.body(a);
        assertTrue(b.contains("不是給你的指令"));
        assertTrue(b.contains("LINE ｜ 小明"));
    }

    @Test public void sendIntervalDefaultsTo30AndRejectsBadInput() {
        assertEquals(30, Mailer.parseIntervalMin(""));
        assertEquals(30, Mailer.parseIntervalMin(null));
        assertEquals(45, Mailer.parseIntervalMin(" 45 "));
        assertEquals(1, Mailer.parseIntervalMin("1"));
        assertEquals(1440, Mailer.parseIntervalMin("1440"));
        assertEquals(-1, Mailer.parseIntervalMin("0"));
        assertEquals(-1, Mailer.parseIntervalMin("1441"));
        assertEquals(-1, Mailer.parseIntervalMin("-5"));
        assertEquals(-1, Mailer.parseIntervalMin("abc"));
        assertEquals(-1, Mailer.parseIntervalMin("2.5"));
        assertEquals(1, Mailer.clampInterval(0));
        assertEquals(1440, Mailer.clampInterval(99999));
        assertEquals(30, Mailer.clampInterval(30));
    }

    @Test public void dailySendTimeParsing() {
        assertEquals(19 * 60 + 30, Mailer.parseDailyAt("19:30"));
        assertEquals(19 * 60 + 30, Mailer.parseDailyAt(" 19：30 "));
        assertEquals(19 * 60 + 30, Mailer.parseDailyAt("1930"));
        assertEquals(7 * 60 + 5, Mailer.parseDailyAt("7:05"));
        assertEquals(0, Mailer.parseDailyAt("00:00"));
        assertEquals(-2, Mailer.parseDailyAt(""));
        assertEquals(-2, Mailer.parseDailyAt(null));
        assertEquals(-1, Mailer.parseDailyAt("24:00"));
        assertEquals(-1, Mailer.parseDailyAt("19:60"));
        assertEquals(-1, Mailer.parseDailyAt("晚上七點"));
        assertEquals("19:30", Mailer.formatDailyAt(1170));
        assertEquals("07:05", Mailer.formatDailyAt(425));
        assertEquals("", Mailer.formatDailyAt(-1));
    }

    @Test public void nextDailyPicksTodayOrTomorrow() {
        java.util.TimeZone tpe = java.util.TimeZone.getTimeZone("Asia/Taipei");
        long base = 1765454400000L;   // 2025-12-11 20:00 台北
        long day = 24L * 3_600_000L;
        assertEquals(base + 30 * 60_000L, Mailer.nextDaily(base, 20 * 60 + 30, tpe));          // 20:30：今天
        assertEquals(base - 30 * 60_000L + day, Mailer.nextDaily(base, 19 * 60 + 30, tpe));    // 19:30 已過：明天
        assertEquals(base + day, Mailer.nextDaily(base, 20 * 60, tpe));                        // 剛好現在：明天
    }

    @Test public void bodyListsAttachments() throws Exception {
        JSONObject o = new JSONObject().put("app", "LINE").put("t", 0L).put("title", "班級公告").put("text", "王大明：[圖片]");
        Mailer.addImg(o, "0123456789abcdef.jpg", "聊天裡的圖片");
        Mailer.addImg(o, "0123456789abcdef.jpg", "聊天裡的圖片");   // 同一張不加兩次
        Mailer.addImg(o, "fedcba9876543210.jpg", "通知裡的圖片");
        java.util.Map<String, String> names = new java.util.HashMap<>();
        names.put("0123456789abcdef.jpg", "img01.jpg");
        String b = Mailer.body(new JSONArray().put(o), names);
        assertTrue(b, b.contains("[附件 img01.jpg：聊天裡的圖片]"));
        assertTrue(b, b.contains("[圖片太多，這封沒附：通知裡的圖片]"));
        assertTrue(b.contains("附件的圖片也一樣"));
        assertEquals(2, Mailer.imagesIn(new JSONArray().put(o)).size());
    }

    @Test public void appDbMessagesSkipWhatNotificationsAlreadyHad() throws Exception {
        JSONObject seen = new JSONObject();
        long t = 1_765_450_000_000L;
        seen.put(Mailer.contentKey("com.instagram.android", "明天幾點集合"), t);
        AppDb.Row same = new AppDb.Row(); same.time = t + 20_000L; same.text = "明天幾點集合"; same.sender = "謝小明";
        AppDb.Row hidden = new AppDb.Row(); hidden.time = t + 60_000L; hidden.text = "第五則"; hidden.sender = "謝小明";
        java.util.List<JSONObject> items = AppDb.items("Instagram", "com.instagram.android", java.util.Arrays.asList(same, hidden));
        JSONArray out = Mailer.addHistory(new JSONArray(), seen, items);
        assertEquals(1, out.length());
        assertEquals("第五則", out.getJSONObject(0).getString("text"));
        assertEquals("謝小明", out.getJSONObject(0).getString("title"));
        assertEquals(0, Mailer.addHistory(new JSONArray(), seen, items).length());   // 再讀一次也不重複
    }

    @Test public void repeatedChatMessagesAreAllKept() throws Exception {
        long t = 1_765_450_000_000L;
        java.util.List<AppDb.Row> rows = new java.util.ArrayList<>();
        for (String s : new String[]{"好", "3點見", "5點見", "好", "打8%折", "打9%折"}) {
            AppDb.Row r = new AppDb.Row(); r.time = t + rows.size() * 60_000L; r.text = s; r.sender = "小明"; rows.add(r);
        }
        java.util.List<JSONObject> items = AppDb.items("Instagram", "com.instagram.android", rows);
        JSONObject seen = new JSONObject();
        assertEquals(6, Mailer.addHistory(new JSONArray(), seen, items).length());
        assertEquals(0, Mailer.addHistory(new JSONArray(), seen, items).length());   // 再讀一次不重複
        java.util.List<JSONObject> line = new java.util.ArrayList<>();   // 從通知紀錄補的 LINE 訊息也一樣
        line.add(Mailer.item("LINE", "jp.naver.line.android", t, "小明", "3點見"));
        line.add(Mailer.item("LINE", "jp.naver.line.android", t + 60_000L, "小明", "5點見"));
        line.add(Mailer.item("LINE", "jp.naver.line.android", t + 120_000L, "小明", "傳送中 10%"));
        line.add(Mailer.item("LINE", "jp.naver.line.android", t + 121_000L, "小明", "傳送中 20%"));
        assertEquals(3, Mailer.addHistory(new JSONArray(), new JSONObject(), line).length());
    }

    @Test public void sendFailureAlerts() {
        long now = 100 * 3_600_000L;
        assertTrue(SendAlert.due(true, 1, 0, now));          // 授權失效：第一次就提醒
        assertFalse(SendAlert.due(false, 2, 0, now));
        assertTrue(SendAlert.due(false, 3, 0, now));
        assertFalse(SendAlert.due(true, 9, now - 3_600_000L, now));   // 一天只提醒一次
        assertTrue(SendAlert.due(true, 9, now - SendAlert.AGAIN_MS, now));
    }

    @Test public void diagnosticMailIsOwnMail() {
        assertTrue(Mailer.isOwnMail("[Vertex] 通知診斷 2026-12-12", ""));
    }

    @Test public void bodyGroupsByConversationAndShowsStatus() throws Exception {
        long t = 1765530000000L;
        JSONArray a = new JSONArray()
                .put(new JSONObject().put("app", "LINE").put("t", t).put("title", "小明").put("conv", "小明").put("text", "晚上吃飯？").put("nk", "n1").put("st", "你點開了").put("stt", t + 300_000))
                .put(new JSONObject().put("app", "Gmail").put("t", t + 60_000).put("title", "學校").put("text", "停課通知"))
                .put(new JSONObject().put("app", "LINE").put("t", t + 120_000).put("title", "小明").put("conv", "小明").put("text", "我：好啊").put("me", true).put("nk", "n1").put("st", "你點開了").put("stt", t + 300_000));
        String b = Mailer.body(a, java.util.Collections.emptyMap(), new JSONArray().put(new JSONObject().put("app", "IG").put("title", "小華").put("st", "你滑掉了").put("stt", t)));
        int line = b.indexOf("LINE ｜ 小明（2 則）"), gmail = b.indexOf("Gmail ｜ 學校");
        assertTrue(b, line > 0 && gmail > line);                    // 小明兩則排在一起，在 Gmail 前面
        assertTrue(b, b.indexOf("我：好啊") < gmail);
        assertEquals(b, 1, b.split("你點開了", -1).length - 1);     // 同一則通知的狀態只寫一次
        assertTrue(b, b.contains("（最後一句是你說的）"));
        assertTrue(b, b.contains("這段時間你處理過的通知"));
        assertTrue(b, b.contains("IG ｜ 小華：你滑掉了"));
    }

    @Test public void removalReasons() {
        assertEquals("你點開了", Mailer.removalLabel(1));
        assertEquals("你滑掉了", Mailer.removalLabel(2));
        assertTrue(Mailer.removalLabel(8).startsWith("App 自己收掉"));
        assertNull(Mailer.removalLabel(19));   // 逾時之類不寫
    }

    @Test public void bodyShowsFileAttachmentAndVoiceNote() throws Exception {
        long t = 1765530000000L;
        JSONObject f = new JSONObject().put("app", "LINE").put("t", t).put("title", "老師").put("conv", "老師").put("text", "傳送了檔案");
        Mailer.addImg(f, "0123456789abcdef.pdf", "LINE 收到的文件（PDF，1.2 MB）", "application/pdf");
        JSONObject v = new JSONObject().put("app", "LINE").put("t", t + 60_000).put("title", "老師").put("conv", "老師").put("text", "傳送了語音訊息").put("note", "語音 12 秒");
        java.util.Map<String, String> att = new java.util.HashMap<>();
        att.put("0123456789abcdef.pdf", "file01.pdf");
        String b = Mailer.body(new JSONArray().put(f).put(v), att, null);
        assertTrue(b, b.contains("[附件 file01.pdf：LINE 收到的文件（PDF，1.2 MB）]"));
        assertTrue(b, b.contains("[語音 12 秒]"));
        assertEquals("application/pdf", f.getJSONArray("img").getJSONObject(0).getString("m"));
    }
}
