package com.phoneai.overlay;

import android.content.Context;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 一鍵公網：App 自己帶起 cloudflared 的快速通道，把本機 127.0.0.1:47323 的連接器開成 https://xxx.trycloudflare.com，
 * 不用再開 Termux。cloudflared 第一次用時才下載（Cloudflare 在 GitHub 的官方發布檔，固定版本並核對 SHA-256），
 * 用 root 執行（targetSdk 29 以上的 App 不能直接執行自己下載的檔案）。快速通道每次開網址都會換。
 */
final class ConnectorTunnel {
    private ConnectorTunnel() { }

    static final String VERSION = "2026.12.0";
    static final String DOWNLOAD = "https://github.com/cloudflare/cloudflared/releases/download/" + VERSION + "/cloudflared-linux-arm64";
    static final String SHA256 = "113022beb797eb4bb1fa4a32f451aac7ea013dbfad1a55ee22b59c424bf2d373";   // Cloudflare 發布頁列的 cloudflared-linux-arm64 雜湊
    static final long SIZE = 37846263L;
    static final String CERT_DIRS = "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts";   // Android 14 起在 apex，舊的在 system
    static final String AUTO = "connector_tunnel_auto";   // 使用者按過「開公網」：之後開連接器就自動帶起通道

    private static final Pattern URL_RE = Pattern.compile("https://[a-z0-9-]+\\.trycloudflare\\.com");

    /** 通道狀態：給設定頁顯示。publicUrl 有值＝通道已開好。 */
    static volatile String publicUrl = "";
    static volatile String status = "";
    static volatile boolean running;
    static volatile Runnable listener;   // 設定頁註冊，狀態一變就叫（可能在背景執行緒）

    private static Process proc;

    static File bin(Context c) { return new File(c.getFilesDir(), "cloudflared-" + VERSION); }

    static boolean downloaded(Context c) {
        File f = bin(c);
        return f.isFile() && f.length() == SIZE;
    }

    static boolean auto(Context c) { return c.getSharedPreferences("cfg", Context.MODE_PRIVATE).getBoolean(AUTO, false); }

    static void setAuto(Context c, boolean on) { c.getSharedPreferences("cfg", Context.MODE_PRIVATE).edit().putBoolean(AUTO, on).apply(); }

    private static void set(String s) {
        status = s;
        Runnable l = listener;
        if (l != null) try { l.run(); } catch (Throwable ignored) { }
    }

    /** 下載 cloudflared 並核對 SHA-256。成功回 null，失敗回原因。在背景執行緒呼叫。 */
    static String download(Context c) {
        File dst = bin(c), part = new File(c.getFilesDir(), "cloudflared.part");
        set(L.t("正在下載 cloudflared…"));
        try {
            HttpURLConnection h = (HttpURLConnection) new URL(DOWNLOAD).openConnection();
            h.setInstanceFollowRedirects(true);   // GitHub 會轉到 release-assets 主機（都是 https）
            h.setConnectTimeout(20_000);
            h.setReadTimeout(60_000);
            if (h.getResponseCode() != 200) return L.t("下載失敗：HTTP ") + h.getResponseCode();
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            long got = 0;
            int lastPct = -1;
            try (InputStream in = h.getInputStream(); FileOutputStream out = new FileOutputStream(part)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    md.update(buf, 0, n);
                    got += n;
                    if (got > SIZE) return L.t("下載失敗：檔案大小不對");
                    int pct = (int) (got * 100 / SIZE);
                    if (pct / 10 != lastPct / 10) { lastPct = pct; set(String.format(L.t("正在下載 cloudflared… %d%%"), pct)); }
                }
            }
            if (got != SIZE || !SHA256.equals(hex(md.digest()))) {
                part.delete();
                return L.t("下載失敗：檔案核對不符（可能下載不完整），請再試一次");
            }
            if (!part.renameTo(dst)) return L.t("下載失敗：存檔失敗");
            dst.setExecutable(true, true);
            set(L.t("cloudflared 下載好了"));
            return null;
        } catch (Exception e) {
            part.delete();
            return L.t("下載失敗：") + e.getMessage();
        }
    }

    /** 再核對一次已下載的檔案（開通道前，避免檔案被換掉）。 */
    static boolean verify(Context c) {
        try (InputStream in = new FileInputStream(bin(c))) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            return SHA256.equals(hex(md.digest()));
        } catch (Exception e) {
            return false;
        }
    }

    /** 開通道（用 root 執行 cloudflared）。成功開始回 null，否則回原因；網址出來後 publicUrl 會有值。在背景執行緒呼叫。 */
    static synchronized String start(Context c) {
        if (running) return null;
        if (!Root.isRoot()) return L.t("一鍵公網要 root。沒有 root 請照說明在 Termux 開通道");
        if (!downloaded(c) || !verify(c)) return L.t("cloudflared 還沒下載，或檔案核對不符");
        killAll(c);   // App 被關掉時舊的 cloudflared 可能還留著（root 程序），先收掉
        String relayErr = DnsRelay.start();   // 這份 cloudflared 在 Android 上自己查不到 DNS，由 App 代查
        if (relayErr != null) CrashLog.w("ConnectorTunnel", relayErr);
        String path = bin(c).getAbsolutePath();
        // 這份是給一般 Linux 的版本，會去 /etc/ssl/certs 找根憑證；Android 放在別的資料夾，要告訴它，不然連 api.trycloudflare.com 會說憑證不認識
        String cmd = "SSL_CERT_DIR=" + CERT_DIRS + " exec '" + path + "' tunnel --no-autoupdate --url http://127.0.0.1:" + ClaudeConnector.PORT;
        try {
            final Process p = new ProcessBuilder(Root.su(), "-c", cmd).redirectErrorStream(true).start();
            proc = p;
            running = true;
            publicUrl = "";
            set(L.t("通道啟動中，等 Cloudflare 給網址…"));
            Thread t = new Thread(() -> {
                String lastLine = "";
                try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        if (!line.trim().isEmpty()) lastLine = line.trim();
                        if (publicUrl.isEmpty()) {
                            String u = findUrl(line);
                            if (u != null) {
                                publicUrl = u;
                                set(L.t("通道已開好"));
                                ConnectorService.refreshNotice(c);
                                TransferStore.log(c, L.t("Claude 連接器的公網通道已開好：") + publicUrl);
                            } else if (line.contains("429") || line.contains("Too Many Requests")) {
                                set(L.t("Cloudflare 暫時不給網址（429，請求太多），等幾分鐘再按一次，或換個網路"));
                            }
                        }
                    }
                } catch (Exception ignored) { }
                synchronized (ConnectorTunnel.class) {
                    if (proc == p) {
                        proc = null;
                        running = false;
                        boolean had = !publicUrl.isEmpty();
                        publicUrl = "";
                        DnsRelay.stop();
                        if (had) set(L.t("通道已關閉"));
                        else if (!status.contains("429")) set(L.t("通道沒開起來：") + why(lastLine));
                        ConnectorService.refreshNotice(c);
                    }
                }
            }, "connector-tunnel");
            t.setDaemon(true);
            t.start();
            return null;
        } catch (Exception e) {
            running = false;
            proc = null;
            return L.t("通道啟動失敗：") + e.getMessage();
        }
    }

    /** 關通道。 */
    static void stop(Context c) {
        Process p;
        synchronized (ConnectorTunnel.class) {
            p = proc;
            proc = null;
            running = false;
            publicUrl = "";
        }
        if (p != null) try { p.destroy(); } catch (Throwable ignored) { }
        killAll(c);
        DnsRelay.stop();
        set(L.t("通道已關閉"));
        ConnectorService.refreshNotice(c);
    }

    private static void killAll(Context c) {
        try { Maintenance.suRun("pkill -f '" + bin(c).getAbsolutePath() + "'"); } catch (Throwable ignored) { }
    }

    /** cloudflared 最後一行輸出：去掉時間和等級，太長就截短，給設定頁顯示。 */
    static String why(String line) {
        String s = line == null ? "" : line.replaceFirst("^\\S+Z\\s+(INF|WRN|ERR|DBG)\\s+", "").trim();
        if (s.isEmpty()) return L.t("沒有輸出");
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    /** 從一行 cloudflared 輸出找快速通道網址（給測試用）。 */
    static String findUrl(String line) {
        Matcher m = URL_RE.matcher(line == null ? "" : line);
        while (m.find()) if (!m.group().equals("https://api.trycloudflare.com")) return m.group();   // 日誌裡也會出現申請網址用的 api 主機
        return null;
    }
}
