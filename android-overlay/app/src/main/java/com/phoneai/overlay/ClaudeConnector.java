package com.phoneai.overlay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/**
 * 讓 Claude（claude.ai 網頁、手機 App、Claude Code）透過「自訂連接器」操作這支手機。
 * App 在 127.0.0.1:47323 開 MCP 伺服器（ConnectorServer），使用者在 Termux 用 cloudflared 等通道把它轉成公開 HTTPS 網址，
 * 再把「網址/mcp」加成 Claude 的自訂連接器。驗證用 OAuth（ConnectorAuth）：連線時手機會跳通知顯示 6 位數驗證碼，要在授權頁輸入。
 * 工具與確認規則跟「讓已配對的電腦遠端操作」相同（RemoteControl）；開關分開、預設關。設計見 docs/CLAUDE_CONNECTOR.md。
 */
final class ClaudeConnector {
    private ClaudeConnector() { }

    static final String PREF = "claude_connector_on";
    static final int PORT = ConnectorServer.DEFAULT_PORT;
    private static final String CODE_CHANNEL = "connector_code";
    private static final int CODE_NOTIF_ID = 7305;
    private static volatile ConnectorAuth auth;

    private static SharedPreferences cfg(Context c) { return c.getSharedPreferences("cfg", Context.MODE_PRIVATE); }

    static boolean enabled(Context c) { return cfg(c).getBoolean(PREF, false); }

    static void setEnabled(Context c, boolean on) {
        cfg(c).edit().putBoolean(PREF, on).apply();
        RemoteControl.forget(RemoteControl.CONNECTOR);
        if (on) {
            auth(c).resetLock();
            bringUp(c);
            TransferStore.log(c, L.t("已開啟：Claude 連接器"));
        } else {
            RemoteControl.stopTaskOf(RemoteControl.CONNECTOR);
            RemoteControl.cancelNotice(c);
            cancelCode(c);
            c.stopService(new Intent(c, ConnectorService.class));
            ConnectorCore.stop(c);
            TransferStore.log(c, L.t("已關閉：Claude 連接器"));
        }
    }

    /** OAuth 狀態（註冊、權杖雜湊）存在自己的 SharedPreferences。 */
    static ConnectorAuth auth(Context c) {
        ConnectorAuth a = auth;
        if (a != null) return a;
        synchronized (ClaudeConnector.class) {
            if (auth == null) {
                final SharedPreferences sp = c.getApplicationContext().getSharedPreferences("connector_auth", Context.MODE_PRIVATE);
                auth = new ConnectorAuth(new ConnectorAuth.Store() {
                    @Override public String get(String key) { return sp.getString(key, null); }
                    @Override public void put(String key, String value) { sp.edit().putString(key, value).commit(); }
                }, System::currentTimeMillis);
            }
            return auth;
        }
    }

    /** 撤銷所有連線：Claude 那邊之後要重新連線（重新輸入驗證碼）。 */
    static void revokeAll(Context c) {
        auth(c).revokeAll();
        RemoteControl.stopTaskOf(RemoteControl.CONNECTOR);
        RemoteControl.forget(RemoteControl.CONNECTOR);
        TransferStore.log(c, L.t("已撤銷 Claude 連接器的所有連線"));
    }

    /** 通知上的「關閉連接器」。 */
    static PendingIntent offIntent(Context c) {
        return PendingIntent.getService(c, 35, new Intent(c, ConnectorService.class).setAction(ConnectorService.ACTION_OFF),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** App 啟動時：開關開著就把伺服器帶起來（重開機後打開 App 一次即可）。 */
    static void resume(Context c) {
        if (enabled(c)) bringUp(c);
    }

    /** 依模式帶起連接器：安靜模式直接在程序裡開伺服器、收掉常駐通知；否則用常駐通知服務。 */
    static void bringUp(Context c) {
        if (ConnectorCore.quiet(c)) {
            String err = ConnectorCore.start(c);
            if (err != null) TransferStore.log(c, L.t("Claude 連接器啟動失敗：") + err);
            c.stopService(new Intent(c, ConnectorService.class));
        } else {
            ConnectorService.start(c);
        }
    }

    /** 有人要連線：跳通知顯示驗證碼（10 分鐘後自己消失）。 */
    static void showCode(Context c, String code, String clientName, String redirectHost) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(CODE_CHANNEL, L.t("Claude 連接器驗證碼"), NotificationManager.IMPORTANCE_HIGH));
            Notification n = new Notification.Builder(c, CODE_CHANNEL).setSmallIcon(android.R.drawable.ic_lock_lock)
                    .setContentTitle(String.format(L.t("驗證碼 %s：「%s」要連線操作這支手機"), code, clientName))
                    .setContentText(String.format(L.t("在 %s 的授權頁輸入這組數字。不是你發起的就不要輸入"), redirectHost))
                    .setStyle(new Notification.BigTextStyle().bigText(String.format(L.t("在 %s 的授權頁輸入這組數字。不是你發起的就不要輸入"), redirectHost)))
                    .setTimeoutAfter(10 * 60_000L)
                    .setAutoCancel(true)
                    .addAction(new Notification.Action.Builder(null, L.t("關閉連接器"), offIntent(c)).build())
                    .build();
            nm.notify(CODE_NOTIF_ID, n);
        } catch (Throwable ignored) { }
        TransferStore.log(c, String.format(L.t("「%s」要求連線 Claude 連接器（已在通知顯示驗證碼）"), clientName));
    }

    static void cancelCode(Context c) {
        try {
            ((NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(CODE_NOTIF_ID);
        } catch (Throwable ignored) { }
    }
}
