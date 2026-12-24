package com.phoneai.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

public class WatchExtTest {
    private static final String A = "a".repeat(64), B = "b".repeat(64);

    @After public void off() { McpServerCore.watch = false; }

    @Test public void picksTheShaOfTheNamedFile() {
        String sums = A + "  PhoneAI.apk\n" + B + " *VertexWatch.apk\n";
        assertEquals(A, Updater.shaIn(sums, "PhoneAI.apk"));
        assertEquals(B, Updater.shaIn(sums, "VertexWatch.apk"));
        assertNull(Updater.shaIn(A + "  PhoneAI.apk\n", "VertexWatch.apk"));   // 舊的 Release 沒有手錶 App
        assertNull(Updater.shaIn("xyz  VertexWatch.apk", "VertexWatch.apk"));
    }

    @Test public void sendToWatchIsListedOnlyWhenExtensionIsOn() {
        assertFalse(McpServerCore.tools().toString().contains("send_to_watch"));
        McpServerCore.watch = true;
        assertTrue(McpServerCore.tools().toString().contains("send_to_watch"));
    }
}
