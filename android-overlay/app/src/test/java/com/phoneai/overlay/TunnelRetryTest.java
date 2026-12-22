package com.phoneai.overlay;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class TunnelRetryTest {
    @Test public void backsOffAndGivesUpWhenNeverUp() {
        assertEquals(5_000L, TunnelRetry.delayMs(1, true, false));
        assertEquals(600_000L, TunnelRetry.delayMs(50, true, false));
        assertEquals(300_000L, TunnelRetry.delayMs(1, false, true));
        assertEquals(-1L, TunnelRetry.delayMs(11, false, false));
    }
}
