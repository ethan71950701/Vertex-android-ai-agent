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
 * Claude 連接器的常駐服務：在 127.0.0.1 開 ConnectorServer（外面連不進來，靠 Termux 的通道轉出去）。
 * 開關在「設定 → 執行任務時」；常駐通知上有「關閉連接器」。
 */
public class ConnectorService extends Service {
    static final String ACTION_OFF = "com.phoneai.overlay.CONNECTOR_OFF";
    private static final String CHANNEL = "connector";
    private static final int NOTIF_ID = 7304;

    static volatile boolean running;
    static volatile String lastError = "";
    private ConnectorServer server;

    static void start(Context c) {
        try {
            c.startForegroundService(new Intent(c, ConnectorService.class));
        } catch (Throwable t) {
            lastError = t.toString();
        }
    }

    private Notification buildNotice() {
        return new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_menu_share)
                .setContentTitle(L.t("Claude 連接器已開啟"))
                .setContentText(String.format(L.t("本機 127.0.0.1:%d，要用通道（cloudflared）開成 HTTPS 網址；到「設定 → 執行任務時」可以關閉"), ClaudeConnector.PORT))
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, L.t("關閉連接器"), ClaudeConnector.offIntent(this)).build())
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
            startServer();
            return START_STICKY;
        } catch (Throwable t) {
            lastError = t.toString();
            TransferStore.log(this, L.t("Claude 連接器啟動失敗：") + t);
            stopSelf();
            return START_NOT_STICKY;
        }
    }

    private void startServer() throws Exception {
        if (server != null) return;
        final Context c = getApplicationContext();
        server = new ConnectorServer(new ConnectorServer.Host() {
            @Override public boolean enabled() { return ClaudeConnector.enabled(c); }
            @Override public String mcp(String body) { return RemoteControl.handleConnector(c, body); }
            @Override public void showCode(String code, String clientName, String redirectHost) { ClaudeConnector.showCode(c, code, clientName, redirectHost); }
            @Override public void event(String what) {
                if (what.startsWith("authorized")) ClaudeConnector.cancelCode(c);
            }
        }, ClaudeConnector.auth(c));
        try {
            server.start(ClaudeConnector.PORT);
        } catch (Exception e) {
            server = null;
            throw e;
        }
        running = true;
        lastError = "";
    }

    @Override
    public void onDestroy() {
        running = false;
        if (server != null) server.stop();
        server = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
