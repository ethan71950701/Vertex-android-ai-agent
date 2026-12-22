package com.phoneai.mailer;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class DiagIgTest {
    private static final String GROUP_DIGEST =
            "12/12 20:41:56 com.instagram.android id=64278 channel=ig_direct\n"
            + "    android.conversationTitle = \"205群組\"\n"
            + "    android.subText = \"205群組\"\n"
            + "    android.text = \"10+ 則新訊息\"\n"
            + "    android.title = \"205群組：薩買迪和其他人\"\n";
    private static final String SINGLE =
            "12/15 08:46:00 com.instagram.android id=1 channel=ig_direct\n"
            + "    android.text = \"實驗的物理老師說要帶明天要做實驗的器具\"\n"
            + "    android.title = \"黑大壯\"\n";
    private static final String NO_TEXT =
            "12/20 15:57:00 com.instagram.android id=2\n"
            + "    android.text = \"謝小明傳送了一則訊息\"\n"
            + "    android.title = \"Instagram\"\n";

    @Test public void markersFromGroupDigest() {
        List<String[]> m = Diag.igMarkers(Arrays.asList(GROUP_DIGEST));
        assertEquals(2, m.size());
        assertArrayEquals(new String[]{"群組名稱", "205群組"}, m.get(0));
        assertArrayEquals(new String[]{"發話人", "薩買迪"}, m.get(1));
    }

    @Test public void markersTakeMessageTextPrefixAndSkipCountsAndGeneric() {
        List<String[]> m = Diag.igMarkers(Arrays.asList(SINGLE, NO_TEXT));
        assertEquals(2, m.size());
        assertArrayEquals(new String[]{"訊息文字", "實驗的物理老師說要帶明天"}, m.get(0));
        assertArrayEquals(new String[]{"發話人", "黑大壯"}, m.get(1));
    }

    @Test public void markersDedupAndCap() {
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 20; i++) many.append("    android.title = \"人").append(i).append("號\"\n");
        List<String[]> m = Diag.igMarkers(Arrays.asList(many.toString(), many.toString()));
        assertEquals(10, m.size());
    }

    @Test public void maskShowsOnlyFirstChar() {
        assertEquals("謝…（3 字）", Diag.maskMarker("謝小明"));
        assertEquals("薩買迪", Diag.stripOthers("薩買迪和其他人"));
    }

    @Test public void plausibleTimeUnits() {
        long now = 1797758790000L;
        assertTrue(Diag.plausibleTime(1797758000L, now));          // 秒
        assertTrue(Diag.plausibleTime(1797758000000L, now));       // 毫秒
        assertTrue(Diag.plausibleTime(1797758000000000L, now));    // 微秒
        assertFalse(Diag.plausibleTime(42L, now));
        assertFalse(Diag.plausibleTime(1897758000000L, now));      // 太遠的未來
    }
}
