package com.phoneai.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class WatchFixesTest {
    @Test public void onlySameContentCountsAsAlreadySent() {
        WatchDedup d = new WatchDedup();
        d.add("我查一下", 1000);
        assertFalse(d.seen("明天第一節是數學", 500));       // 先回一句，後面的正式答案要送得出去
        d.add("明天 **第一節** 是數學，記得帶課本。", 2000);
        assertTrue(d.seen("⌚ 明天第一節是數學，記得帶課本", 500));
        assertTrue(d.seen("明天第一節是數學", 500));         // 是已送內容的一部分
        assertFalse(d.seen("明天第一節是數學，記得帶課本。第二節是英文", 500));   // 比較長：送完整的
        assertFalse(d.seen("明天第一節是數學，記得帶課本", 3000));   // 上一個問題的回覆不算
    }

    @Test public void shortTextNeedsExactMatchAndFailureIsForgotten() {
        WatchDedup d = new WatchDedup();
        d.add("好的沒問題", 10);
        assertFalse(d.seen("好", 0));
        assertTrue(d.seen("好的，沒問題！", 0));
        d.remove("好的沒問題");
        assertFalse(d.seen("好的沒問題", 0));
        assertTrue(WatchDedup.covers("👍", "👍"));
    }

    @Test public void emptyOcrIsNotProofOfSending() {
        SendCheck c = new SendCheck(true, 900);
        for (int i = 0; i < 8; i++) assertFalse(c.feed(0, false, -1));
        assertEquals(SendCheck.Result.UNKNOWN, c.result());
    }

    @Test public void cardStillThereMeansNotSent() {
        SendCheck c = new SendCheck(true, 900);
        assertFalse(c.feed(12, true, 900));
        assertFalse(c.feed(0, false, -1));
        assertEquals(SendCheck.Result.NOT_SENT, c.result());
    }

    @Test public void cardGoneTwiceOrMessageVisibleMeansSent() {
        SendCheck a = new SendCheck(true, 900);
        assertFalse(a.feed(10, false, -1));   // 一次可能只是認錯
        assertTrue(a.feed(10, false, -1));
        assertTrue(new SendCheck(true, 900).feed(10, false, 500));
        SendCheck b = new SendCheck(false, 900);
        assertFalse(b.feed(10, false, 900));  // 沒認出過卡片：我們那句話要換了位置才算
        assertTrue(b.feed(10, false, 500));
    }

    @Test public void phoneOnlySleepsWhenUserIsNotUsingIt() {
        assertTrue(DuetBg.shouldSleep(true, true, true, "a", "a"));
        assertFalse(DuetBg.shouldSleep(true, true, false, "a", "a"));   // 使用者解鎖了
        assertFalse(DuetBg.shouldSleep(false, true, true, "a", "a"));   // 已經睡了
        assertFalse(DuetBg.shouldSleep(true, false, false, "a", "b"));  // 沒設鎖：換了 App
        assertTrue(DuetBg.shouldSleep(true, false, false, "a", "a"));
    }

    @Test public void ackKindIsAppendedInvisibly() {
        assertEquals("已送出\u2063\u2063", AckKind.encode(AckKind.OK, "已送出"));
    }

    @Test public void tunnelRetryBacksOff() {
        assertEquals(5_000L, TunnelRetry.delayMs(1, true, false));
        assertEquals(600_000L, TunnelRetry.delayMs(50, true, false));
        assertEquals(300_000L, TunnelRetry.delayMs(1, false, true));
        assertEquals(-1L, TunnelRetry.delayMs(11, false, false));
    }
}
