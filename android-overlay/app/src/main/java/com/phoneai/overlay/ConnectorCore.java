package com.phoneai.overlay;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Claude 連接器的本機伺服器＋公網通道，跟「誰讓程序活著」分開。
 * 安靜模式（預設）：不開常駐通知，靠系統一直綁著的「通知存取」服務（NotifListener）讓程序活著；
 * 系統開機後綁定這個服務時會建立程序（App.onCreate → ClaudeConnector.resume），所以重開機也會自己帶起來，
 * 也不會列在「運作中的應用程式」。沒開通知存取時退回常駐通知（ConnectorService）。
 */
final class ConnectorCore {
    private ConnectorCore() { }

    static final String PREF_QUIET = "connector_quiet";
    static volatile boolean running;
    static volatile String lastError = "";
    private static ConnectorServer server;

    private static SharedPreferences cfg(Context c) { return c.getSharedPreferences("cfg", Context.MODE_PRIVATE); }

    static boolean quietPref(Context c) { return cfg(c).getBoolean(PREF_QUIET, true); }

    static void setQuietPref(Context c, boolean on) { cfg(c).edit().putBoolean(PREF_QUIET, on).apply(); }

    /** 這次要不要用安靜模式：使用者開著，而且通知存取有開（系統會一直綁著它，程序才活得下去）。 */
    static boolean quiet(Context c) { return quietPref(c) && NotifListener.enabled(c); }

    /** 帶起伺服器；已經在跑就不動。回傳 null 表示成功。 */
    static synchronized String start(Context ctx) {
        if (server != null) return null;
        final Context c = ctx.getApplicationContext();
        ConnectorServer s = new ConnectorServer(new ConnectorServer.Host() {
            @Override public boolean enabled() { return ClaudeConnector.enabled(c); }
            @Override public String mcp(String body) { return RemoteControl.handleConnector(c, body); }
            @Override public void showCode(String code, String clientName, String redirectHost) { ClaudeConnector.showCode(c, code, clientName, redirectHost); }
            @Override public void event(String what) {
                if (what.startsWith("authorized")) ClaudeConnector.cancelCode(c);
            }
        }, ClaudeConnector.auth(c));
        try {
            s.start(ClaudeConnector.PORT);
        } catch (Throwable e) {
            lastError = e.toString();
            return lastError;
        }
        server = s;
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
        return null;
    }

    /** 收掉伺服器和通道。 */
    static synchronized void stop(Context ctx) {
        final Context app = ctx.getApplicationContext();
        running = false;
        new Thread(() -> ConnectorTunnel.stop(app), "connector-tunnel-stop").start();   // 要用 root 收掉 cloudflared，不要卡主執行緒
        if (server != null) server.stop();
        server = null;
    }
}
