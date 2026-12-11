package com.phoneai.mailer;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 每 5 分鐘的鬧鐘響了：排好下一次，再把待寄的通知寄出。 */
public class TickReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        final PendingResult pr = goAsync();
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            try { Mailer.tick(app); } catch (Exception ignored) { } finally { pr.finish(); }
        }, "mailer-tick").start();
    }
}
