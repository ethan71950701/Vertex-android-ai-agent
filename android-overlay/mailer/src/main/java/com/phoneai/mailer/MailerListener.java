package com.phoneai.mailer;

import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/** 系統在有新通知時叫它（要使用者在「通知存取」開啟）；開關關著就什麼都不記。寄信由定時鬧鐘負責（間隔可在畫面上設定，預設 30 分鐘）（Mailer.tick）。 */
public class MailerListener extends NotificationListenerService {
    @Override public void onListenerConnected() { Mailer.ensureTick(this); }   // 服務（重新）連上：順便確認鬧鐘還在

    /** 記通知改在背景的單一執行緒做：讀聊天圖片可能要用 root（最多等 20 秒），不能卡住系統叫我們的主執行緒；單一執行緒保持先後順序。 */
    private static final java.util.concurrent.ExecutorService WORK = java.util.concurrent.Executors.newSingleThreadExecutor(r -> new Thread(r, "mailer-capture"));

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        final android.content.Context app = getApplicationContext();
        WORK.execute(() -> Mailer.capture(app, sbn));
    }
}
