package com.phoneai.mailer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/** 寄信一直失敗時跳通知：以前只寫在 App 畫面上，Google 授權過期（測試中的專案 7 天就過期）後信停了也不會發現。 */
final class SendAlert {
    private SendAlert() { }

    private static final String P_FAILS = "alert_fails", P_AT = "alert_at", CH = "send_failed";
    private static final int ID = 7401;
    static final int FAILS = 3;                       // 網路這類會自己好的問題：連續失敗這麼多次才提醒
    static final long AGAIN_MS = 24 * 3_600_000L;     // 還沒好的話，隔一天再提醒一次

    /** 這次失敗要不要提醒。授權失效不會自己好，第一次就提醒。 */
    static boolean due(boolean reauth, int fails, long lastAlert, long now) {
        return (reauth || fails >= FAILS) && (lastAlert <= 0 || now - lastAlert >= AGAIN_MS || now < lastAlert);
    }

    static void failed(Context c, String err, boolean reauth) {
        SharedPreferences p = Mailer.prefs(c);
        int fails = p.getInt(P_FAILS, 0) + 1;
        long now = System.currentTimeMillis();
        boolean show = due(reauth, fails, p.getLong(P_AT, 0), now) && post(c, err, reauth);
        SharedPreferences.Editor e = p.edit().putInt(P_FAILS, fails);
        if (show) e.putLong(P_AT, now);
        e.apply();
    }

    /** 寄成功、重新登入或關掉：從頭算，通知也收掉。 */
    static void clear(Context c) {
        SharedPreferences p = Mailer.prefs(c);
        if (p.contains(P_FAILS) || p.contains(P_AT)) p.edit().remove(P_FAILS).remove(P_AT).apply();
        try { c.getSystemService(NotificationManager.class).cancel(ID); } catch (Exception ignored) { }
    }

    /** 沒有通知權限回 false（之後開了權限還會再提醒）。 */
    private static boolean post(Context c, String err, boolean reauth) {
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (!nm.areNotificationsEnabled()) return false;
            nm.createNotificationChannel(new NotificationChannel(CH, MainActivity.t("寄信失敗", "Sending failed"), NotificationManager.IMPORTANCE_DEFAULT));
            PendingIntent open = PendingIntent.getActivity(c, ID, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            String title = reauth ? MainActivity.t("通知信停了：要重新用 Google 登入", "Notification mail stopped: sign in with Google again")
                    : MainActivity.t("通知信一直寄不出去", "Notification mail keeps failing");
            nm.notify(ID, new Notification.Builder(c, CH).setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle(title).setContentText(err)
                    .setStyle(new Notification.BigTextStyle().bigText(err + "\n" + MainActivity.t("還沒寄的通知都留著，修好後會一起寄。", "Unsent notifications are kept and will be sent once this is fixed.")))
                    .setContentIntent(open).setAutoCancel(true).build());
            return true;
        } catch (Exception e) { return false; }
    }
}
