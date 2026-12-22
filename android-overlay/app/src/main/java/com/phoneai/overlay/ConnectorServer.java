package com.phoneai.overlay;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Claude 連接器用的 MCP 伺服器（純 Java，可單元測試）：Streamable HTTP（POST /mcp）＋OAuth（ConnectorAuth）。
 * 只聽 127.0.0.1：外面連不進來，要靠同一支手機上的通道程式（Termux 的 cloudflared 等）轉成公開的 HTTPS 網址。
 * 公開網址由通道送來的 Host 標頭決定（https://那個主機名稱），中介資料與授權頁都用它。
 * 工具執行可能很久（確認框最多等 2 分鐘、run_task 幾分鐘）：呼叫端接受 SSE 時，tools/call 先回標頭、每 15 秒送一行保持連線，
 * 做完再送結果，不然通道（Cloudflare 100 秒）會先斷線。
 */
final class ConnectorServer {
    static final int DEFAULT_PORT = 47323;
    static final int MAX_BODY = McpServerCore.MAX_BODY, MAX_FORM = 16 * 1024, MAX_HEADER_BYTES = 16 * 1024, MAX_CONN = 16;
    static volatile long keepAliveMs = 15_000;   // 測試會調短

    interface Host {
        /** 開關開著嗎（關著一律 503）。 */
        boolean enabled();
        /** 處理一則 JSON-RPC 請求，回傳回應（RemoteControl → McpServerCore）。可能等確認框或整個任務（很久）。 */
        String mcp(String body);
        /** 有人要連線：在手機上顯示驗證碼（通知）。 */
        void showCode(String code, String clientName, String redirectHost);
        /** 記錄（給使用者看的紀錄頁）。 */
        default void event(String what) { }
    }

    private final Host host;
    private final ConnectorAuth auth;
    private final Semaphore slots = new Semaphore(MAX_CONN);
    private final ExecutorService workers = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "connector-conn");
        t.setDaemon(true);
        return t;
    });
    private ServerSocket server;
    private volatile boolean running;

    ConnectorServer(Host host, ConnectorAuth auth) {
        this.host = host;
        this.auth = auth;
    }

    synchronized void start(int port) throws IOException {
        if (running) return;
        server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port));   // 只聽本機（IPv4；通道指令要寫 127.0.0.1）
        running = true;
        Thread t = new Thread(this::loop, "connector-server");
        t.setDaemon(true);
        t.start();
    }

    synchronized int port() { return server == null ? -1 : server.getLocalPort(); }

    boolean running() { return running; }

    synchronized void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (IOException ignored) { }
        server = null;
    }

    private void loop() {
        while (running) {
            Socket s;
            try {
                ServerSocket ss;
                synchronized (this) { ss = server; }
                if (ss == null) return;
                s = ss.accept();
            } catch (IOException e) {
                if (!running) return;
                continue;
            }
            if (!slots.tryAcquire()) { closeQuietly(s); continue; }
            final Socket sock = s;
            try {
                workers.execute(() -> {
                    try { serve(sock); } catch (Throwable ignored) { } finally { closeQuietly(sock); slots.release(); }
                });
            } catch (Throwable t) {
                closeQuietly(s);
                slots.release();
            }
        }
    }

    // ---------- 請求 ----------

    static final class Req {
        String method, path, query = "";
        final Map<String, String> headers = new HashMap<>();
        byte[] body = new byte[0];
        String header(String k) { return headers.get(k.toLowerCase(Locale.ROOT)); }
    }

    private void serve(Socket s) throws IOException {
        s.setSoTimeout(20_000);
        InputStream in = new BufferedInputStream(s.getInputStream());
        OutputStream out = s.getOutputStream();
        Req r = readRequest(in);
        if (r == null) { send(out, 400, "text/plain", "bad request", null); return; }
        int limit = "/mcp".equals(r.path) ? MAX_BODY : MAX_FORM;
        if (!readBody(in, r, limit)) { send(out, 413, "text/plain", "body too large or malformed", null); return; }
        route(r, out);
    }

    static Req readRequest(InputStream in) throws IOException {
        String line = readLine(in, 4096);
        if (line == null) return null;
        String[] p = line.split(" ");
        if (p.length != 3 || !p[2].startsWith("HTTP/1.")) return null;
        Req r = new Req();
        r.method = p[0];
        String target = p[1];
        int q = target.indexOf('?');
        r.path = q < 0 ? target : target.substring(0, q);
        if (q >= 0) r.query = target.substring(q + 1);
        int total = 0;
        for (int i = 0; i < 100; i++) {
            String h = readLine(in, 8192);
            if (h == null) return null;
            if (h.isEmpty()) return r;
            total += h.length();
            if (total > MAX_HEADER_BYTES) return null;
            int c = h.indexOf(':');
            if (c <= 0) continue;
            r.headers.put(h.substring(0, c).trim().toLowerCase(Locale.ROOT), h.substring(c + 1).trim());
        }
        return null;
    }

    private static String readLine(InputStream in, int max) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > max) return null;
        }
        if (c == -1 && b.size() == 0) return null;
        return b.toString("UTF-8");
    }

    static boolean readBody(InputStream in, Req r, int limit) throws IOException {
        String te = r.header("transfer-encoding");
        if (te != null && te.toLowerCase(Locale.ROOT).contains("chunked")) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            while (true) {
                String sz = readLine(in, 64);
                if (sz == null) return false;
                int semi = sz.indexOf(';');
                int n;
                try { n = Integer.parseInt((semi < 0 ? sz : sz.substring(0, semi)).trim(), 16); } catch (NumberFormatException e) { return false; }
                if (n < 0 || b.size() + n > limit) return false;
                if (n == 0) { readLine(in, 64); break; }
                byte[] chunk = readN(in, n);
                if (chunk == null) return false;
                b.write(chunk);
                readLine(in, 8);
            }
            r.body = b.toByteArray();
            return true;
        }
        String cl = r.header("content-length");
        if (cl == null) return true;
        int n;
        try { n = Integer.parseInt(cl.trim()); } catch (NumberFormatException e) { return false; }
        if (n < 0 || n > limit) return false;
        byte[] b = readN(in, n);
        if (b == null) return false;
        r.body = b;
        return true;
    }

    private static byte[] readN(InputStream in, int n) throws IOException {
        byte[] b = new byte[n];
        int got = 0;
        while (got < n) {
            int k = in.read(b, got, n - got);
            if (k < 0) return null;
            got += k;
        }
        return b;
    }

    // ---------- 路由 ----------

    private void route(Req r, OutputStream out) throws IOException {
        String base = baseUrl(r.header("host"));
        if (base == null) { send(out, 400, "text/plain", "bad Host header", null); return; }
        String path = r.path;
        try {
            if (path.equals("/.well-known/oauth-protected-resource") || path.equals("/.well-known/oauth-protected-resource/mcp")) {
                json(out, 200, ConnectorAuth.resourceMetadata(base));
                return;
            }
            if (path.startsWith("/.well-known/oauth-authorization-server")) {
                json(out, 200, ConnectorAuth.serverMetadata(base));
                return;
            }
            if (path.equals("/")) {
                send(out, 200, "text/plain; charset=utf-8", "Vertex MCP connector. Add " + base + "/mcp as a custom connector in Claude.", null);
                return;
            }
            if (!host.enabled()) {
                if (path.equals("/authorize")) page(out, 503, errorPage("連接器在手機上是關著的。到 Vertex「設定 → 執行任務時」打開後，回 Claude 重新連線。",
                        "The connector is turned off on the phone. Turn it on in Vertex (Settings → While a task runs), then reconnect in Claude."));
                else send(out, 503, "text/plain", "connector is turned off on the phone", null);
                return;
            }
            switch (path) {
                case "/register":
                    if (!"POST".equals(r.method)) { send(out, 405, "text/plain", "use POST", "Allow: POST"); return; }
                    register(r, out);
                    return;
                case "/authorize":
                    if ("GET".equals(r.method)) authorizeGet(r, out);
                    else if ("POST".equals(r.method)) authorizePost(r, out);
                    else send(out, 405, "text/plain", "use GET or POST", "Allow: GET, POST");
                    return;
                case "/token":
                    if (!"POST".equals(r.method)) { send(out, 405, "text/plain", "use POST", "Allow: POST"); return; }
                    token(r, out);
                    return;
                case "/mcp":
                    mcp(r, out, base);
                    return;
                default:
                    send(out, 404, "text/plain", "not found", null);
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            send(out, 500, "text/plain", "internal error", null);
        }
    }

    /** 公開網址：通道送來的 Host（只收主機名稱與埠）；本機測試用 http，其他一律 https。 */
    /** Cloudflare 快速通道（trycloudflare.com）不支援 SSE：那裡一律回普通 JSON（超過 100 秒的工具呼叫會被斷線，但一般操作都很快）。 */
    static boolean sseOk(String base) {
        if (base == null) return true;
        String h = base.toLowerCase(Locale.ROOT);
        int s = h.indexOf("://");
        if (s >= 0) h = h.substring(s + 3);
        int c = h.indexOf(':');
        if (c >= 0) h = h.substring(0, c);
        return !(h.equals("trycloudflare.com") || h.endsWith(".trycloudflare.com"));
    }

    static String baseUrl(String hostHeader) {
        if (hostHeader == null) return null;
        String h = hostHeader.trim().toLowerCase(Locale.ROOT);
        if (!h.matches("[a-z0-9.-]{1,253}(:[0-9]{1,5})?")) return null;
        String name = h.contains(":") ? h.substring(0, h.indexOf(':')) : h;
        boolean local = name.equals("localhost") || name.equals("127.0.0.1");
        return (local ? "http://" : "https://") + h;
    }

    private void register(Req r, OutputStream out) throws IOException {
        try {
            JSONObject c = auth.register(new JSONObject(new String(r.body, StandardCharsets.UTF_8)));
            host.event("register " + c.optString("client_name"));
            json(out, 201, c);
        } catch (ConnectorAuth.AuthError e) {
            oauthError(out, e);
        } catch (Exception e) {
            oauthError(out, new ConnectorAuth.AuthError("invalid_client_metadata", "body must be a JSON object"));
        }
    }

    private void authorizeGet(Req r, OutputStream out) throws IOException {
        ConnectorAuth.Pending p;
        try {
            p = auth.startAuthorize(parseForm(r.query));
        } catch (ConnectorAuth.AuthError e) {
            page(out, 400, errorPage("連線請求有問題：" + e.getMessage(), "This connection request is not valid: " + e.getMessage()));
            return;
        }
        host.showCode(p.code, p.clientName, hostOf(p.redirect));
        host.event("authorize " + p.clientName);
        page(out, 200, codePage(p, null));
    }

    private void authorizePost(Req r, OutputStream out) throws IOException {
        Map<String, String> f = parseForm(new String(r.body, StandardCharsets.UTF_8));
        String id = f.get("req");
        ConnectorAuth.Pending p = auth.pending(id);
        String to = auth.submitCode(id, f.get("code"));
        if (to != null) {
            host.event("authorized " + (p == null ? "" : p.clientName));
            send(out, 302, "text/plain", "redirecting", "Location: " + to);
            return;
        }
        int left = auth.triesLeft(id);
        if (p == null || left <= 0 || auth.locked()) {
            page(out, 400, errorPage("驗證碼錯太多次或已過期。回到 Claude 重新連線，會收到新的驗證碼。",
                    "Too many wrong codes, or the request expired. Go back to Claude and connect again to get a new code."));
            return;
        }
        page(out, 200, codePage(p, "驗證碼不對，還可以再試 " + left + " 次。｜Wrong code. " + left + " tries left."));
    }

    private void token(Req r, OutputStream out) throws IOException {
        try {
            JSONObject t = auth.token(parseForm(new String(r.body, StandardCharsets.UTF_8)));
            json(out, 200, t);
        } catch (ConnectorAuth.AuthError e) {
            oauthError(out, e);
        } catch (Exception e) {
            oauthError(out, new ConnectorAuth.AuthError("invalid_request", "bad token request"));
        }
    }

    // ---------- MCP ----------

    private void mcp(Req r, OutputStream out, String base) throws IOException {
        String meta = "resource_metadata=\"" + base + "/.well-known/oauth-protected-resource/mcp\"";
        String authz = r.header("authorization");
        if (!auth.checkBearer(authz)) {
            String www = authz == null ? "Bearer " + meta + ", scope=\"" + ConnectorAuth.SCOPE + "\""
                    : "Bearer error=\"invalid_token\", " + meta;
            send(out, 401, "application/json", "{\"error\":\"invalid_token\"}", "WWW-Authenticate: " + www);
            return;
        }
        String origin = r.header("origin");   // 瀏覽器來的請求（DNS rebinding 之類）：只收 Claude 自己或這個網址
        if (origin != null && !origin.equals(base) && !origin.equals("https://claude.ai") && !origin.equals("https://claude.com")) {
            send(out, 403, "text/plain", "origin not allowed", null);
            return;
        }
        if ("GET".equals(r.method) || "DELETE".equals(r.method)) {   // 不開伺服器主動推送的串流、也沒有工作階段可刪
            send(out, 405, "text/plain", "method not allowed", "Allow: POST");
            return;
        }
        if (!"POST".equals(r.method)) { send(out, 405, "text/plain", "method not allowed", "Allow: POST"); return; }
        String body = new String(r.body, StandardCharsets.UTF_8);
        JSONObject msg;
        try {
            msg = new JSONObject(body);
        } catch (Exception e) {
            send(out, 400, "application/json", McpServerCore.error(null, -32700, "parse error (batches are not supported)"), null);
            return;
        }
        if (!msg.has("method") || !msg.has("id") || msg.opt("id") == JSONObject.NULL) {   // 通知或回應：收下就好
            host.mcp(body);
            send(out, 202, "text/plain", "", null);
            return;
        }
        String accept = r.header("accept");
        boolean sse = accept != null && accept.contains("text/event-stream") && "tools/call".equals(msg.optString("method"))
                && sseOk(base);
        if (!sse) {
            String resp = host.mcp(body);
            send(out, 200, "application/json", resp == null || resp.isEmpty() ? McpServerCore.error(msg.opt("id"), -32603, "no response") : resp, null);
            return;
        }
        Future<String> f = workers.submit(() -> host.mcp(body));
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache, no-store\r\n"
                + "X-Accel-Buffering: no\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
        String resp;
        while (true) {
            try {
                resp = f.get(keepAliveMs, TimeUnit.MILLISECONDS);
                break;
            } catch (TimeoutException e) {
                out.write(": keepalive\n\n".getBytes(StandardCharsets.UTF_8));   // 連線斷了會在這裡丟 IOException
                out.flush();
            } catch (Exception e) {
                resp = McpServerCore.error(msg.opt("id"), -32603, "internal error");
                break;
            }
        }
        if (resp == null || resp.isEmpty()) resp = McpServerCore.error(msg.opt("id"), -32603, "no response");
        out.write(("event: message\ndata: " + resp.replace("\n", "\\n") + "\n\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    // ---------- 頁面 ----------

    private static String codePage(ConnectorAuth.Pending p, String err) {
        return html("連線到 Vertex",
                "<h1>讓「" + esc(p.clientName) + "」操作這支手機？</h1>"
                        + "<p>手機上剛跳出一則通知，裡面有 <b>6 位數驗證碼</b>。輸入後，" + esc(hostOf(p.redirect)) + " 就能讀畫面、截圖、點擊、輸入和開 App（付款、傳送、刪除等敏感操作仍會先在手機上問你）。</p>"
                        + "<p class=en>A notification with a <b>6-digit code</b> just appeared on the phone. Enter it to let " + esc(hostOf(p.redirect))
                        + " read the screen, take screenshots, tap, type and open apps. Sensitive actions still ask you on the phone first.</p>"
                        + (err == null ? "" : "<p class=err>" + esc(err) + "</p>")
                        + "<form method=post action=/authorize><input type=hidden name=req value=\"" + esc(p.id) + "\">"
                        + "<input name=code inputmode=numeric autocomplete=one-time-code maxlength=6 placeholder=000000 autofocus required>"
                        + "<button type=submit>允許｜Allow</button></form>"
                        + "<p class=small>不是你自己發起的連線？關掉這個頁面就好，沒輸入驗證碼就不會連上。｜Didn't start this? Just close the page.</p>");
    }

    private static String errorPage(String zh, String en) {
        return html("Vertex", "<h1>無法連線</h1><p>" + esc(zh) + "</p><p class=en>" + esc(en) + "</p>");
    }

    private static String html(String title, String body) {
        return "<!doctype html><html><head><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\">"
                + "<title>" + esc(title) + "</title><style>"
                + "body{font-family:system-ui,sans-serif;max-width:30rem;margin:2rem auto;padding:0 1rem;line-height:1.5;color:#1b1b1f;background:#fbf8ff}"
                + "h1{font-size:1.3rem}.en{color:#555;font-size:.9rem}.small{color:#666;font-size:.85rem}.err{color:#b3261e;font-weight:600}"
                + "input{font-size:2rem;letter-spacing:.4rem;width:100%;box-sizing:border-box;padding:.5rem;text-align:center;border:2px solid #6750a4;border-radius:12px}"
                + "button{margin-top:1rem;width:100%;padding:.8rem;font-size:1.1rem;border:0;border-radius:24px;background:#6750a4;color:#fff}"
                + "@media(prefers-color-scheme:dark){body{background:#141218;color:#e6e0e9}.en,.small{color:#aaa}}"
                + "</style></head><body>" + body + "</body></html>";
    }

    static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '&': b.append("&amp;"); break;
                case '"': b.append("&quot;"); break;
                case '\'': b.append("&#39;"); break;
                default: b.append(c);
            }
        }
        return b.toString();
    }

    static String hostOf(String url) {
        try {
            String h = new java.net.URI(url).getHost();
            return h == null ? url : h;
        } catch (Exception e) {
            return url;
        }
    }

    // ---------- 回應 ----------

    private static void page(OutputStream out, int code, String html) throws IOException {
        send(out, code, "text/html; charset=utf-8", html,
                "X-Frame-Options: DENY\r\nContent-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; form-action 'self' https://claude.ai https://claude.com http://localhost:* http://127.0.0.1:*; frame-ancestors 'none'\r\nReferrer-Policy: no-referrer");
    }

    private static void json(OutputStream out, int code, JSONObject o) throws IOException {
        send(out, code, "application/json", o.toString(), null);
    }

    private static void oauthError(OutputStream out, ConnectorAuth.AuthError e) throws IOException {
        try {
            json(out, 400, new JSONObject().put("error", e.code).put("error_description", e.getMessage()));
        } catch (org.json.JSONException x) {
            send(out, 400, "application/json", "{\"error\":\"invalid_request\"}", null);
        }
    }

    static void send(OutputStream out, int code, String type, String body, String extra) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        StringBuilder h = new StringBuilder("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n");
        h.append("Content-Type: ").append(type).append("\r\n");
        h.append("Content-Length: ").append(b.length).append("\r\n");
        h.append("Cache-Control: no-store\r\nConnection: close\r\n");
        if (extra != null) h.append(extra).append("\r\n");
        h.append("\r\n");
        out.write(h.toString().getBytes(StandardCharsets.UTF_8));
        out.write(b);
        out.flush();
    }

    private static String reason(int c) {
        switch (c) {
            case 200: return "OK";
            case 201: return "Created";
            case 202: return "Accepted";
            case 302: return "Found";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 413: return "Payload Too Large";
            case 503: return "Service Unavailable";
            default: return "Error";
        }
    }

    static Map<String, String> parseForm(String s) {
        Map<String, String> m = new HashMap<>();
        if (s == null || s.isEmpty()) return m;
        for (String kv : s.split("&")) {
            int e = kv.indexOf('=');
            try {
                String k = URLDecoder.decode(e < 0 ? kv : kv.substring(0, e), "UTF-8");
                String v = e < 0 ? "" : URLDecoder.decode(kv.substring(e + 1), "UTF-8");
                if (!m.containsKey(k)) m.put(k, v);
            } catch (Exception ignored) { }
        }
        return m;
    }

    private static void closeQuietly(Socket s) {
        try { s.close(); } catch (IOException ignored) { }
    }
}
