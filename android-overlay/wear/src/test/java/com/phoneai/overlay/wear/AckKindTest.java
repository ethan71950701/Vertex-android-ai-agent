package com.phoneai.overlay.wear;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class AckKindTest {
    @Test public void explicitKindWinsOverText() {
        String ok = AckKind.encode(AckKind.OK, "背景送出沒成功（逾時），改用其他方式：已用 Claude Duet 的通知回覆送出。");
        assertEquals(AckKind.OK, AckKind.of(ok));
        assertEquals("背景送出沒成功（逾時），改用其他方式：已用 Claude Duet 的通知回覆送出。", AckKind.text(ok));
        assertEquals(AckKind.FAIL, AckKind.of(AckKind.encode(AckKind.FAIL, "Not sent: Claude Duet has no notification to reply to.")));
        assertEquals(AckKind.PROGRESS, AckKind.of(AckKind.encode(AckKind.PROGRESS, "x")));
    }

    @Test public void oldPhoneStillGuessed() {
        assertEquals(AckKind.FAIL, AckKind.of("沒送出：Claude Duet 現在沒有可以回覆的通知。"));
        assertEquals(AckKind.OK, AckKind.of("已在背景送進 Claude Duet。"));
    }
}
