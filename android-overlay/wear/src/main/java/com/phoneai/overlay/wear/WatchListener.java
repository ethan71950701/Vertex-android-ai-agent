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

    /** 手機傳來的課表磚塊資料（/vertex/tile）：存起來，請系統重畫課表磚塊。 */
    @Override
    public void onDataChanged(com.google.android.gms.wearable.DataEventBuffer events) {
        for (com.google.android.gms.wearable.DataEvent ev : events) {
            if (ev.getType() != com.google.android.gms.wearable.DataEvent.TYPE_CHANGED) continue;
            com.google.android.gms.wearable.DataItem item = ev.getDataItem();
            if (!ScheduleTile.PATH.equals(item.getUri().getPath()) || item.getData() == null) continue;
            ScheduleTile.save(this, new String(item.getData(), StandardCharsets.UTF_8));
        }
    }

    @Override
    public void onMessageReceived(MessageEvent e) {
        String text = new String(e.getData(), StandardCharsets.UTF_8).trim();
        if (text.isEmpty()) return;
        if (ACK.equals(e.getPath())) {
            Store.add(this, "ack", text);
        } else if (REPLY.equals(e.getPath())) {
            Store.add(this, "claude", text);
            if (visible) { buzz(this); return; }
            // 畫面沒開著：直接把 App 叫到前面顯示回覆（系統允許的話），同時發一則通知當備援，點了也是回到同一段對話
            notifyReply(this, text);
            try { startActivity(showIntent(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) { }
        }
    }

    static void notifyReply(Context c, String text) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.createNotificationChannel(new NotificationChannel(CH, "Claude 的回覆", NotificationManager.IMPORTANCE_HIGH));
        PendingIntent open = PendingIntent.getActivity(c, 0, showIntent(c), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(c, CH)
                .setSmallIcon(R.drawable.ic_vertex)
                .setContentTitle("Claude")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setCategory(Notification.CATEGORY_MESSAGE)
                // 全螢幕意圖：手錶允許時，回覆一到就直接打開 App（螢幕暗著也會亮起來）
                .setFullScreenIntent(open, true)
                .setAutoCancel(true)
                .build();
        try { nm.notify(1, n); } catch (SecurityException ignored) { }   // 還沒允許通知
    }

    /** 打開 App 只看對話（不開始聽、不清掉紀錄）。 */
    static Intent showIntent(Context c) {
        return new Intent(c, AskActivity.class).setAction(AskActivity.ACTION_SHOW);
    }

    static void buzz(Context c) {
        try {
            android.os.Vibrator v = c.getSystemService(android.os.Vibrator.class);
            if (v != null) v.vibrate(android.os.VibrationEffect.createOneShot(120, android.os.VibrationEffect.DEFAULT_AMPLITUDE));
        } catch (Exception ignored) { }
    }
}
