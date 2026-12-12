package com.phoneai.mailer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

public class NoiseTest {
    private final List<Noise.Rule> def = Noise.parse(Noise.DEFAULT);

    @Test public void defaultListDropsSeenNoise() {
        assertTrue(Noise.blocked(def, "哔哩哔哩", "tv.danmaku.bili", "龍珠", "子源动漫·背景播放省流量"));
        assertTrue(Noise.blocked(def, "哔哩哔哩", "com.bilibili.app.in", "x", "y"));
        assertTrue(Noise.blocked(def, "系統 UI", "com.android.systemui", "正在充電", "69% (還有 37 分鐘即充飽)"));
        assertTrue(Noise.blocked(def, "系統 UI", "com.android.systemui", "MediaOngoingActivity", ""));
        assertTrue(Noise.blocked(def, "Gmail", "com.google.android.gm", "正在同步處理新郵件", ""));
        assertTrue(Noise.blocked(def, "三星雲端", "com.samsung.android.scloud", "自動備份", "正在自動備份資料…"));
    }

    @Test public void defaultListKeepsRealMessages() {
        assertFalse(Noise.blocked(def, "Instagram", "com.instagram.android", "謝小明", "市長回來能幹嘛嗎"));
        assertFalse(Noise.blocked(def, "Gmail", "com.google.android.gm", "Google", "安全性快訊"));
        assertFalse(Noise.blocked(def, "系統 UI", "com.android.systemui", "螢幕截圖已儲存", ""));
        assertFalse(Noise.blocked(def, "LINE", "jp.naver.line.android", "205公告", "明天充電站集合"));   // 「充電」只擋系統 UI 的
    }

    @Test public void parsesRuleKinds() {
        List<Noise.Rule> r = Noise.parse("# 註解\n\ncom.foo.app\ncom.bar.\nLINE：廣告\nhttps://x.y\n抽獎");
        assertEquals(5, r.size());
        assertEquals(Noise.PKG, r.get(0).kind);
        assertEquals(Noise.PKG, r.get(1).kind);
        assertEquals(Noise.APP_WORD, r.get(2).kind);
        assertEquals(Noise.WORD, r.get(3).kind);   // 網址的冒號不算「App: 關鍵字」
        assertTrue(Noise.blocked(r, "Foo", "com.foo.app", "", ""));
        assertFalse(Noise.blocked(r, "Foo", "com.foo.application", "", ""));
        assertTrue(Noise.blocked(r, "Bar", "com.bar.anything", "", ""));
        assertTrue(Noise.blocked(r, "LINE", "jp.naver.line.android", "官方帳號", "限時廣告"));
        assertFalse(Noise.blocked(r, "IG", "com.instagram.android", "官方帳號", "限時廣告"));
        assertTrue(Noise.blocked(r, "IG", "com.instagram.android", "", "抽獎活動"));
    }

    @Test public void emptyListBlocksNothing() {
        assertFalse(Noise.blocked(Noise.parse(""), "哔哩哔哩", "tv.danmaku.bili", "a", "b"));
        assertFalse(Noise.blocked(Noise.parse(null), "x", "y", "z", "w"));
    }

    @Test public void chargingProgressFromAnyApp() {
        assertTrue(Noise.chargingText("正在充電 69%", ""));
        assertTrue(Noise.chargingText("Charging", "Battery 80 %"));
        assertTrue(Noise.chargingText("超級快充", "已充電 45％"));
        assertFalse(Noise.chargingText("正在充電", "記得帶充電線"));   // 沒有百分比
        assertFalse(Noise.chargingText("折扣", "全館 20% off"));          // 沒有充電字眼
        assertTrue(Noise.byType(false, null, null, "系統 UI", "正在充電 70%"));
        assertFalse(Noise.byType(true, null, null, "小明", "手機充電到 80% 了"));   // 聊天訊息不看文字
    }

    @Test public void mediaAndBatteryChannels() {
        assertTrue(Noise.noiseChannel("playback_channel", null));
        assertTrue(Noise.noiseChannel("", "背景播放"));
        assertTrue(Noise.noiseChannel("media", ""));
        assertTrue(Noise.noiseChannel("battery_status", null));
        assertFalse(Noise.noiseChannel("messages", "訊息"));
        assertFalse(Noise.noiseChannel("social_media_mentions", null));
        assertTrue(Noise.byType(true, "music_player", null, "IG", "正在播放"));
        assertFalse(Noise.byType(true, "battery_saver_tips", null, "小明", "嗨"));
    }

    @Test public void mediaStyleNotification() {
        assertTrue(Noise.mediaNotification(true, null, null));
        assertTrue(Noise.mediaNotification(false, "android.app.Notification$MediaStyle", null));
        assertTrue(Noise.mediaNotification(false, "android.app.Notification$DecoratedMediaCustomViewStyle", null));
        assertTrue(Noise.mediaNotification(false, null, "transport"));
        assertFalse(Noise.mediaNotification(false, "android.app.Notification$MessagingStyle", "msg"));
    }
}
