package com.phoneai.mailer;

import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * 系統在有新通知時叫它（要使用者在「通知存取」開啟）；開關關著就什麼都不記。
 * 寄信也在這裡自己計時：這個服務是系統綁住的，比 JobScheduler 的排程穩定（省電時排程常被延後好幾個小時），
 * 排程（MailerJob）只留作備用。
 */
public class MailerListener extends NotificationListenerService {
    private static final long DELAY_MS = 2 * 60_000L, RETRY_MS = 5 * 60_000L;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean waiting;

    private final Runnable sendTask = new Runnable() {
        @Override public void run() {
            waiting = false;
            if (!Mailer.on(MailerListener.this) || !Mailer.configured(MailerListener.this)) return;
            new Thread(() -> {
                try { Mailer.runIfDue(MailerListener.this); } catch (Exception ignored) { }
                // 還有剩（失敗、沒網路、一次寄不完）就過幾分鐘再試
                if (Mailer.on(MailerListener.this) && Mailer.pending(MailerListener.this) > 0) handler.post(() -> arm(RETRY_MS));
            }, "mailer-listener-send").start();
        }
    };

    private void arm(long ms) {
        if (waiting) return;
        waiting = true;
        handler.postDelayed(sendTask, ms);
    }

    @Override public void onListenerConnected() {
        // 服務（重新）連上：如果有卡住的待寄通知，馬上排一次
        if (Mailer.on(this) && Mailer.pending(this) > 0) arm(10_000L);
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        Mailer.capture(this, sbn);
        if (Mailer.on(this)) arm(DELAY_MS);
    }

    @Override public void onDestroy() {
        handler.removeCallbacks(sendTask);
        super.onDestroy();
    }
}
