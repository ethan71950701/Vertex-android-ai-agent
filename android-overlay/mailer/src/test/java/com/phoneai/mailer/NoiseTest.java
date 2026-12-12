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
}
