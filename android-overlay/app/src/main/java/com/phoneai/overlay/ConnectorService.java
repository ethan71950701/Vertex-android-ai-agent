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

    /** 通道網址出來或關掉時更新常駐通知。 */
    static void refreshNotice(Context c) {
        if (!running) return;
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
        if (ConnectorTunnel.auto(c) && ConnectorTunnel.downloaded(c)) {   // 按過「開公網」：連接器一開就自動帶起通道
            Thread t = new Thread(() -> {
                String err = ConnectorTunnel.start(c);
                if (err != null) ConnectorTunnel.status = err;
            }, "connector-tunnel-start");
            t.setDaemon(true);
            t.start();
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        final Context app = getApplicationContext();
        new Thread(() -> ConnectorTunnel.stop(app), "connector-tunnel-stop").start();   // 要用 root 收掉 cloudflared，不要卡主執行緒
        if (server != null) server.stop();
        server = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
