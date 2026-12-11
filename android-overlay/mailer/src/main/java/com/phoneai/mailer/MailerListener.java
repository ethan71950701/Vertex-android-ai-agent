package com.phoneai.mailer;

import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/** 系統在有新通知時叫它（要使用者在「通知存取」開啟）；開關關著就什麼都不記。寄信由 5 分鐘的鬧鐘負責（Mailer.tick）。 */
public class MailerListener extends NotificationListenerService {
    @Override public void onListenerConnected() { Mailer.ensureTick(this); }   // 服務（重新）連上：順便確認鬧鐘還在

    @Override public void onNotificationPosted(StatusBarNotification sbn) { Mailer.capture(this, sbn); }
}
