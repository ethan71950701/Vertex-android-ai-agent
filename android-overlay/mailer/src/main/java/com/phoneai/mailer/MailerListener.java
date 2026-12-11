package com.phoneai.mailer;

import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/** 系統在有新通知時叫它（要使用者在「通知存取」開啟）；開關關著就什麼都不記。 */
public class MailerListener extends NotificationListenerService {
    @Override public void onNotificationPosted(StatusBarNotification sbn) { Mailer.capture(this, sbn); }
}
