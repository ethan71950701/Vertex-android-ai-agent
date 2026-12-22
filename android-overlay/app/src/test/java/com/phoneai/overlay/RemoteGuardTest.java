package com.phoneai.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RemoteGuardTest {
    @Test public void actionsAreBlockedAfterBackgroundScreenCloses() {
        for (String t : new String[]{"tap", "long_press", "swipe", "type_text", "press_key"}) assertEquals(RemoteGuard.AfterLost.BLOCK, RemoteGuard.afterLost(t));
        assertEquals(RemoteGuard.AfterLost.NOTE, RemoteGuard.afterLost("screen_read"));
        assertEquals(RemoteGuard.AfterLost.CLEAR, RemoteGuard.afterLost("open_app"));
        assertEquals(RemoteGuard.AfterLost.IGNORE, RemoteGuard.afterLost("list_files"));
    }

    @Test public void asksWhenScreenCannotBeRead() {
        assertEquals("blind", RemoteGuard.blindKey("tap", "", null, true));               // 無障礙沒開
        assertEquals("blind", RemoteGuard.blindKey("screenshot", "", "", true));
        assertEquals("blind:com.bank", RemoteGuard.blindKey("tap", "", "com.bank", true)); // 知道是哪個 App，但讀不到元件
        assertEquals("blind", RemoteGuard.blindKey("press_key", "enter", null, true));
        assertNull(RemoteGuard.blindKey("press_key", "home", null, true));
        assertNull(RemoteGuard.blindKey("open_app", "", null, true));
        assertNull(RemoteGuard.blindKey("tap", "", "com.app", false));                     // 讀得到：照原本的規則
    }
}
