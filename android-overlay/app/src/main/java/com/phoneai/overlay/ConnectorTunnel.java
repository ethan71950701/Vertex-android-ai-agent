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
 * 也可以改用 ngrok（使用者自己註冊、在設定頁貼金鑰）：免費版給一個固定網址，重開不會換。
 * ngrok 沒有固定版本的下載檔，所以第一次下載時記下 SHA-256，之後每次開通道前核對（檔案被換掉就不跑）。
 */
final class ConnectorTunnel {
    private ConnectorTunnel() { }

    static final String VERSION = "2026.12.0";
    static final String DOWNLOAD = "https://github.com/cloudflare/cloudflared/releases/download/" + VERSION + "/cloudflared-linux-arm64";
    static final String SHA256 = "113022beb797eb4bb1fa4a32f451aac7ea013dbfad1a55ee22b59c424bf2d373";   // Cloudflare 發布頁列的 cloudflared-linux-arm64 雜湊
    static final long SIZE = 37846263L;
    static final String CERT_DIRS = "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts";   // Android 14 起在 apex，舊的在 system
    static final String AUTO = "connector_tunnel_auto";   // 使用者按過「開公網」：之後開連接器就自動帶起通道
    static final String PROVIDER = "connector_tunnel_provider";   // "cloudflare"（預設，臨時網址）或 "ngrok"（固定網址）
    static final String NGROK_DOWNLOAD = "https://bin.ngrok.com/c/bNyj1mQVY4c/ngrok-v3-stable-linux-arm64.tgz";   // ngrok 官方下載頁的 linux arm64 版
    static final long NGROK_MAX = 80L * 1024 * 1024;
    private static final Pattern NGROK_URL_RE = Pattern.compile("url=(https://[a-z0-9.-]+)");

    private static final Pattern URL_RE = Pattern.compile("https://[a-z0-9-]+\\.trycloudflare\\.com");

    /** 通道狀態：給設定頁顯示。publicUrl 有值＝通道已開好。 */
    static volatile String publicUrl = "";
    static volatile String status = "";
    static volatile boolean running;
    static volatile Runnable listener;   // 設定頁註冊，狀態一變就叫（可能在背景執行緒）

    private static Process proc;

    static File bin(Context c) { return new File(c.getFilesDir(), "cloudflared-" + VERSION); }

    static boolean downloaded(Context c) {
        if (ngrok(c)) return ngrokBin(c).isFile() && ngrokSha(c) != null;
        File f = bin(c);
        return f.isFile() && f.length() == SIZE;
    }

    private static android.content.SharedPreferences cfg(Context c) { return c.getSharedPreferences("cfg", Context.MODE_PRIVATE); }
    private static android.content.SharedPreferences secret(Context c) { return c.getSharedPreferences("ngrok", Context.MODE_PRIVATE); }

    /** 目前用 ngrok（固定網址）還是 Cloudflare 快速通道（臨時網址）。 */
    static boolean ngrok(Context c) { return "ngrok".equals(cfg(c).getString(PROVIDER, "cloudflare")); }

    static void setNgrok(Context c, boolean on) { cfg(c).edit().putString(PROVIDER, on ? "ngrok" : "cloudflare").apply(); }

    static File ngrokBin(Context c) { return new File(c.getFilesDir(), "ngrok-bin"); }

    private static String ngrokSha(Context c) { return secret(c).getString("sha256", null); }

    /** 使用者貼的 ngrok 金鑰（只存在 App 私有設定裡，不顯示、不記到紀錄）。 */
    static boolean hasNgrokToken(Context c) { String t = secret(c).getString("authtoken", ""); return t != null && !t.isEmpty(); }

    static void setNgrokToken(Context c, String token) {
        String t = token == null ? "" : token.trim();
        secret(c).edit().putString("authtoken", t).apply();
    }

    /** 下載 ngrok（官方 tgz），用 root 的 tar 解開，記下執行檔的 SHA-256。成功回 null。在背景執行緒呼叫。 */
    static String downloadNgrok(Context c) {
        File tgz = new File(c.getFilesDir(), "ngrok.tgz"), dir = new File(c.getFilesDir(), "ngrok-x");
        set(L.t("正在下載 ngrok…"));
        try {
            HttpURLConnection h = (HttpURLConnection) new URL(NGROK_DOWNLOAD).openConnection();
            h.setInstanceFollowRedirects(true);
            h.setConnectTimeout(20_000);
            h.setReadTimeout(60_000);
            if (h.getResponseCode() != 200) return L.t("下載失敗：HTTP ") + h.getResponseCode();
            if (!"https".equals(h.getURL().getProtocol())) return L.t("下載失敗：") + h.getURL().getHost();
            long total = h.getContentLengthLong(), got = 0;
            int lastPct = -1;
            try (InputStream in = h.getInputStream(); FileOutputStream out = new FileOutputStream(tgz)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    got += n;
                    if (got > NGROK_MAX) { tgz.delete(); return L.t("下載失敗：檔案大小不對"); }
                    if (total > 0) {
                        int pct = (int) (got * 100 / total);
                        if (pct / 10 != lastPct / 10) { lastPct = pct; set(String.format(L.t("正在下載 ngrok… %d%%"), pct)); }
                    }
                }
            }
            String d = dir.getAbsolutePath(), b = ngrokBin(c).getAbsolutePath();
            Maintenance.suRun("rm -rf '" + d + "'; mkdir -p '" + d + "' && tar -xzf '" + tgz.getAbsolutePath() + "' -C '" + d + "' && mv -f '" + d + "/ngrok' '" + b + "' && chmod 700 '" + b + "' && chown $(stat -c %u:%g '" + c.getFilesDir().getAbsolutePath() + "') '" + b + "'; restorecon '" + b + "' 2>/dev/null; rm -rf '" + d + "'");
            tgz.delete();
            File f = ngrokBin(c);
            if (!f.isFile() || f.length() < 1_000_000) return L.t("下載失敗：解壓縮後找不到 ngrok");
            String sha = sha256(f);
            if (sha == null) return L.t("下載失敗：存檔失敗");
            secret(c).edit().putString("sha256", sha).apply();
            set(L.t("ngrok 下載好了"));
            return null;
        } catch (Exception e) {
            tgz.delete();
            return L.t("下載失敗：") + e.getMessage();
        }
    }

    private static String sha256(File f) {
        try (InputStream in = new FileInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            return hex(md.digest());
        } catch (Exception e) {
            return null;
        }
    }

    /** 給 ngrok 的設定檔（App 私有目錄、只有自己讀得到）：金鑰放這裡，不放在指令列。 */
    private static File writeNgrokConfig(Context c) throws java.io.IOException {
        File f = new File(c.getFilesDir(), "ngrok.yml");
        String tok = secret(c).getString("authtoken", "");
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(("version: \"3\"\nagent:\n  authtoken: " + tok.replaceAll("[^A-Za-z0-9_\\-]", "") + "\n").getBytes("UTF-8"));
        }
        f.setReadable(false, false);
        f.setReadable(true, true);
        return f;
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
        if (ngrok(c)) { String want = ngrokSha(c); return want != null && want.equals(sha256(ngrokBin(c))); }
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
        final boolean ng = ngrok(c);
        if (ng && !hasNgrokToken(c)) return L.t("還沒貼 ngrok 金鑰：按「設定 ngrok」貼上");
        if (!downloaded(c) || !verify(c)) return ng ? L.t("ngrok 還沒下載，或檔案核對不符") : L.t("cloudflared 還沒下載，或檔案核對不符");
        killAll(c);   // App 被關掉時舊的 cloudflared／ngrok 可能還留著（root 程序），先收掉
        String relayErr = DnsRelay.start();   // 這兩個都是一般 Linux 版的 Go 程式，在 Android 上自己查不到 DNS，由 App 代查
        if (relayErr != null) CrashLog.w("ConnectorTunnel", relayErr);
        String cmd;
        // 一般 Linux 版會去 /etc/ssl/certs 找根憑證；Android 放在別的資料夾，要告訴它，不然會說憑證不認識
        if (ng) {
            String conf;
            try { conf = writeNgrokConfig(c).getAbsolutePath(); } catch (Exception e) { return L.t("通道啟動失敗：") + e.getMessage(); }
            cmd = "SSL_CERT_DIR=" + CERT_DIRS + " HOME='" + c.getFilesDir().getAbsolutePath() + "' exec '" + ngrokBin(c).getAbsolutePath()
                    + "' http http://127.0.0.1:" + ClaudeConnector.PORT + " --config '" + conf + "' --log stdout --log-format logfmt";
        } else {
            cmd = "SSL_CERT_DIR=" + CERT_DIRS + " exec '" + bin(c).getAbsolutePath() + "' tunnel --no-autoupdate --url http://127.0.0.1:" + ClaudeConnector.PORT;
        }
        try {
            final Process p = new ProcessBuilder(Root.su(), "-c", cmd).redirectErrorStream(true).start();
            proc = p;
            running = true;
            publicUrl = "";
            set(ng ? L.t("通道啟動中，等 ngrok 給網址…") : L.t("通道啟動中，等 Cloudflare 給網址…"));
            Thread t = new Thread(() -> {
                final java.util.ArrayDeque<String> tail = new java.util.ArrayDeque<>();
                try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        if (!line.trim().isEmpty()) { tail.addLast(line.trim()); if (tail.size() > 12) tail.removeFirst(); }
                        if (publicUrl.isEmpty()) {
                            String u = ng ? findNgrokUrl(line) : findUrl(line);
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
                        else if (!status.contains("429")) {
                            set(L.t("通道沒開起來：") + whyOf(new java.util.ArrayList<>(tail)));
                            CrashLog.w("ConnectorTunnel", String.join(" | ", tail));
                        }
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
        try { Maintenance.suRun("pkill -f '" + bin(c).getAbsolutePath() + "'; pkill -f '" + ngrokBin(c).getAbsolutePath() + "'"); } catch (Throwable ignored) { }
    }

    /** cloudflared 最後一行輸出：去掉時間和等級，太長就截短，給設定頁顯示。 */
    static String why(String line) {
        String s = line == null ? "" : line.replaceFirst("^\\S+Z\\s+(INF|WRN|ERR|DBG)\\s+", "").trim();
        Matcher em = Pattern.compile("err=\"([^\"]+)\"").matcher(s);   // ngrok 的 logfmt：只留錯誤說明
        if (em.find()) s = em.group(1);
        if (s.isEmpty()) return L.t("沒有輸出");
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }

    /** 從最後幾行輸出挑出真正的錯誤：ngrok 出錯時印好幾行「ERROR:  …」，最後一行常常只剩「ERROR:」。 */
    static String whyOf(java.util.List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (String l : lines) {
            String t = l.replaceFirst("^ERROR:\\s*", "").trim();
            if (l.startsWith("ERROR:") && !t.isEmpty()) {
                if (sb.length() > 0) sb.append(" ");
                sb.append(t);
            }
        }
        if (sb.length() > 0) {
            String s = sb.toString();
            return s.length() > 300 ? s.substring(0, 300) + "…" : s;
        }
        for (int i = lines.size() - 1; i >= 0; i--) {
            String w = why(lines.get(i));
            if (!w.equals("ERROR") && !w.equals("ERROR:") && !w.equals(L.t("沒有輸出"))) return w;
        }
        return lines.isEmpty() ? L.t("沒有輸出") : why(lines.get(lines.size() - 1));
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

    /** 從一行 ngrok 日誌（logfmt）找通道網址（給測試用）。 */
    static String findNgrokUrl(String line) {
        if (line == null || !line.contains("started tunnel")) return null;
        Matcher m = NGROK_URL_RE.matcher(line);
        return m.find() ? m.group(1) : null;
    }
}
