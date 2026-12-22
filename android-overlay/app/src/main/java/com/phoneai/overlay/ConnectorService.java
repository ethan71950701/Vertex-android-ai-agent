package com.phoneai.overlay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;

/**
 * Claude 連接器的常駐通知版：安靜模式關掉、或沒開通知存取時才用（見 ConnectorCore）。
 * 伺服器本身在 ConnectorCore；開關在「設定 → 執行任務時」；常駐通知上有「關閉連接器」。
 */
public class ConnectorService extends Service {
    static final String ACTION_OFF = "com.phoneai.overlay.CONNECTOR_OFF";
    private static final String CHANNEL = "connector";
    private static final int NOTIF_ID = 7304;
    private static volatile boolean shown;

    static void start(Context c) {
        try {
            c.startForegroundService(new Intent(c, ConnectorService.class));
        } catch (Throwable t) {
            ConnectorCore.lastError = t.toString();
        }
    }

    /** 通道網址出來或關掉時更新常駐通知。 */
    static void refreshNotice(Context c) {
        if (!ConnectorCore.running || !shown) return;
        try {
            ((NotificationManager) c.getSystemService(NOTIFICATION_SERVICE)).notify(NOTIF_ID, buildNotice(c));
        } catch (Throwable ignored) { }
    }

    private Notification buildNotice() { return buildNotice(this); }

    private static Notification buildNotice(Context c) {
        String url = ConnectorTunnel.publicUrl;
        String text = url.isEmpty()
                ? String.format(L.t("本機 127.0.0.1:%d，要用通道（cloudflared）開成 HTTPS 網址；到「設定 → 執行任務時」可以關閉"), ClaudeConnector.PORT)
                : String.format(L.t("公網網址：%s/mcp（加到 Claude 的自訂連接器）"), url);
        return new Notification.Builder(c, CHANNEL).setSmallIcon(android.R.drawable.ic_menu_share)
                .setContentTitle(L.t("Claude 連接器已開啟"))
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, L.t("關閉連接器"), ClaudeConnector.offIntent(c)).build())
                .build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_OFF.equals(intent.getAction())) {
            ClaudeConnector.setEnabled(this, false);
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, L.t("Claude 連接器"), NotificationManager.IMPORTANCE_LOW));
            startForeground(NOTIF_ID, buildNotice(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            if (!ClaudeConnector.enabled(this)) {
                stopSelf();
                return START_NOT_STICKY;
            }
            if (ConnectorCore.quiet(this)) {   // 安靜模式（例如舊版留下、被系統重開的常駐服務）：伺服器改在程序裡跑，常駐通知收掉
                String err = ConnectorCore.start(this);
                if (err != null) TransferStore.log(this, L.t("Claude 連接器啟動失敗：") + err);
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
                return START_NOT_STICKY;
            }
            shown = true;
            String err = ConnectorCore.start(this);
            if (err != null) throw new RuntimeException(err);
            return START_STICKY;
        } catch (Throwable t) {
            ConnectorCore.lastError = t.toString();
            TransferStore.log(this, L.t("Claude 連接器啟動失敗：") + t);
            stopSelf();
            return START_NOT_STICKY;
        }
    }

    @Override
    public void onDestroy() {
        shown = false;
        if (!(ClaudeConnector.enabled(this) && ConnectorCore.quiet(this))) ConnectorCore.stop(this);   // 換成安靜模式時伺服器留著
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
