package com.phoneai.overlay.wear;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

import com.google.android.gms.wearable.MessageEvent;
import com.google.android.gms.wearable.WearableListenerService;

import java.nio.charset.StandardCharsets;

/** 收手機傳回來的訊息：/vertex/ack（送出結果）、/vertex/reply（Claude 的回覆）。畫面沒開著就發一則手錶通知。 */
public class WatchListener extends WearableListenerService {
    static final String ACK = "/vertex/ack", REPLY = "/vertex/reply";
    static final String CH = "claude_reply";
    static volatile boolean visible;   // AskActivity 正在前景

    @Override
    public void onMessageReceived(MessageEvent e) {
        String text = new String(e.getData(), StandardCharsets.UTF_8).trim();
        if (text.isEmpty()) return;
        if (ACK.equals(e.getPath())) {
            Store.add(this, "ack", text);
        } else if (REPLY.equals(e.getPath())) {
            Store.add(this, "claude", text);
            if (!visible) notifyReply(this, text);
            else buzz(this);
        }
    }

    static void notifyReply(Context c, String text) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.createNotificationChannel(new NotificationChannel(CH, "Claude 的回覆", NotificationManager.IMPORTANCE_HIGH));
        PendingIntent open = PendingIntent.getActivity(c, 0, new Intent(c, AskActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(c, CH)
                .setSmallIcon(R.drawable.ic_vertex)
                .setContentTitle("Claude")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build();
        try { nm.notify(1, n); } catch (SecurityException ignored) { }   // 還沒允許通知
    }

    static void buzz(Context c) {
        try {
            android.os.Vibrator v = c.getSystemService(android.os.Vibrator.class);
            if (v != null) v.vibrate(android.os.VibrationEffect.createOneShot(120, android.os.VibrationEffect.DEFAULT_AMPLITUDE));
        } catch (Exception ignored) { }
    }
}
