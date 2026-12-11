package com.phoneai.overlay;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 等待核對中的配對請求不能被後來的請求取代（防止同網段的人在使用者按「相符」前換掉金鑰）。 */
public class PairingGuardTest {
    @Test public void waitingRequestIsNotReplaced() {
        TransferService.Pending p = new TransferService.Pending();
        assertFalse(TransferService.mayReplace(p, p.at + 1000));
    }

    @Test public void emptyAnsweredOrExpiredCanBeReplaced() {
        assertTrue(TransferService.mayReplace(null, System.currentTimeMillis()));
        TransferService.Pending answered = new TransferService.Pending();
        answered.state = "rejected";
        assertTrue(TransferService.mayReplace(answered, answered.at + 1000));
        TransferService.Pending old = new TransferService.Pending();
        assertTrue(TransferService.mayReplace(old, old.at + TransferService.PENDING_TTL_MS + 1));
    }
}
