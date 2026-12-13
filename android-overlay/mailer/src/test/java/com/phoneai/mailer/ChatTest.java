package com.phoneai.mailer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;
import org.junit.Test;

public class ChatTest {
    private static Chat.Msg img(String sender, long t) {
        Chat.Msg m = new Chat.Msg(sender, t, "");
        m.mime = "image/jpeg";
        m.uri = "content://jp.naver.line.android.fileprovider/x";
        return m;
    }

    @Test public void groupChatKeepsEveryMessageWithSender() throws Exception {
        List<Chat.Msg> msgs = Arrays.asList(new Chat.Msg("蔡信忠", 1000L, "明天早自習考英文"), new Chat.Msg("小美", 2000L, "收到"), new Chat.Msg(null, 3000L, "好"));
        List<JSONObject> it = Chat.items("LINE", "jp.naver.line.android", "205公告", true, msgs, null, 5000L, k -> false);
        assertEquals(3, it.size());
        assertEquals("205公告", it.get(0).getString("title"));
        assertEquals("蔡信忠：明天早自習考英文", it.get(0).getString("text"));
        assertEquals(1000L, it.get(0).getLong("t"));
        assertEquals("我：好", it.get(2).getString("text"));
        assertEquals("jp.naver.line.android", it.get(0).getString("pkg"));
    }

    @Test public void oneToOneOmitsRepeatedName() throws Exception {
        List<JSONObject> it = Chat.items("Instagram", "com.instagram.android", "謝小明", false,
                Arrays.asList(new Chat.Msg("謝小明", 1L, "市長回來能幹嘛嗎")), null, 2L, k -> false);
        assertEquals("市長回來能幹嘛嗎", it.get(0).getString("text"));
    }

    @Test public void updatesDoNotRepeatMessages() throws Exception {
        Set<String> seen = new HashSet<>();
        List<Chat.Msg> first = Arrays.asList(new Chat.Msg("A", 1L, "一"), new Chat.Msg("A", 2L, "二"));
        for (JSONObject o : Chat.items("LINE", "p", "A", false, first, null, 2L, seen::contains)) seen.add(o.getString("k"));
        List<Chat.Msg> second = Arrays.asList(new Chat.Msg("A", 1L, "一"), new Chat.Msg("A", 2L, "二"), new Chat.Msg("A", 3L, "三"));
        List<JSONObject> it = Chat.items("LINE", "p", "A", false, second, null, 3L, seen::contains);
        assertEquals(1, it.size());
        assertEquals("三", it.get(0).getString("text"));
    }

    @Test public void imageMessagesAreMarked() throws Exception {
        List<JSONObject> it = Chat.items("LINE", "p", "A", false, Arrays.asList(img("A", 9L), new Chat.Msg("A", 10L, "A傳送了照片")), null, 10L, k -> false);
        assertEquals("[圖片]", it.get(0).getString("text"));
        assertTrue(it.get(0).optBoolean("photo"));
        assertTrue(it.get(0).has("uri"));
        assertTrue(it.get(1).optBoolean("photo"));
    }

    @Test public void codesStayMaskedInChats() throws Exception {
        List<JSONObject> it = Chat.items("LINE", "p", "A", false, Arrays.asList(new Chat.Msg("A", 1L, "驗證碼 482913")), null, 1L, k -> false);
        assertEquals("驗證碼 [已遮蔽]", it.get(0).getString("text"));
    }

    @Test public void inboxLinesDedupe() throws Exception {
        Set<String> seen = new HashSet<>();
        for (JSONObject o : Chat.items("X", "p", "群", true, null, Arrays.asList("甲：嗨", "乙：安"), 1L, seen::contains)) seen.add(o.getString("k"));
        List<JSONObject> it = Chat.items("X", "p", "群", true, null, Arrays.asList("甲：嗨", "乙：安", "丙：在嗎"), 2L, seen::contains);
        assertEquals(1, it.size());
        assertEquals("丙：在嗎", it.get(0).getString("text"));
    }

    @Test public void detectsPhotoAndCountOnlyTexts() {
        assertTrue(Chat.isPhotoText("小明傳送了照片"));
        assertTrue(Chat.isPhotoText("小明傳送了2張照片"));
        assertTrue(Chat.isPhotoText("Ming sent a photo."));
        assertTrue(Chat.isPhotoText("[照片]"));
        assertFalse(Chat.isPhotoText("小明傳送了貼圖"));
        assertFalse(Chat.isPhotoText("照片我晚點傳"));
        assertTrue(Chat.isCountOnly("5 則訊息"));
        assertTrue(Chat.isCountOnly("還有 3 則訊息"));
        assertTrue(Chat.isCountOnly("謝小明傳送了一則訊息"));
        assertTrue(Chat.isCountOnly("4 new messages"));
        assertFalse(Chat.isCountOnly("我有 5 則訊息沒回"));
        assertTrue(Chat.isCountOnly("10+ 則新訊息"));
        assertTrue(Chat.isCountOnly("10+ new messages"));
        assertTrue(Chat.bodyCountOnly("Ethan Chen 和其他人：10+ 則新訊息"));
        assertFalse(Chat.bodyCountOnly("Ethan Chen：明天 10 點"));
    }

    @Test public void detectsVoiceAndFiles() throws Exception {
        assertTrue(Chat.isVoiceText("傳送了語音訊息"));
        assertTrue(Chat.isVoiceText("Sent a voice message"));
        assertTrue(Chat.isFileText("傳送了檔案"));
        assertTrue(Chat.isFileText("期末報告.pdf"));
        assertFalse(Chat.isFileText("傳送了語音訊息"));
        assertFalse(Chat.isFileText("明天要交報告"));
        org.json.JSONObject o = new org.json.JSONObject();
        Chat.markMedia(o, "傳送了檔案");
        assertTrue(o.optBoolean("file"));
        assertTrue(Chat.isVideoText("傳送了影片"));
        assertTrue(Chat.isVideoText("Sent a video"));
        assertFalse(Chat.isVideoText("今天看了一部影片很好笑"));
        org.json.JSONObject v = new org.json.JSONObject();
        Chat.markMedia(v, "傳送了影片");
        assertTrue(v.optBoolean("video") && !v.has("file"));
    }
}
