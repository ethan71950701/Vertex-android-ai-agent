package com.phoneai.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class ConnectorServerTest {
    private String host = "abc-def.ngrok-free.app";   // 有些測試換成 Cloudflare 快速通道
    static final String CB = "https://claude.ai/api/mcp/auth_callback";
    static final String VERIFIER = "verifier-0123456789-abcdefghijklmnopqrstuvwxyz-ABCDEFG";

    private final Map<String, String> mem = new HashMap<>();
    private volatile boolean on = true;
    private volatile String shownCode;
    private volatile long toolDelayMs;
    private ConnectorServer server;
    private int port;

    private final McpServerCore.Tools fake = (peer, name, args) -> {
        if (toolDelayMs > 0) Thread.sleep(toolDelayMs);
        return McpServerCore.Result.ok(peer + " did " + name);
    };

    @Before public void up() throws Exception {
        ConnectorServer.keepAliveMs = 100;
        ConnectorAuth auth = new ConnectorAuth(new ConnectorAuth.Store() {
            @Override public synchronized String get(String k) { return mem.get(k); }
            @Override public synchronized void put(String k, String v) { mem.put(k, v); }
        }, System::currentTimeMillis);
        server = new ConnectorServer(new ConnectorServer.Host() {
            @Override public boolean enabled() { return on; }
            @Override public String mcp(String body) { return McpServerCore.handle(body, "conn", fake); }
            @Override public void showCode(String code, String clientName, String redirectHost) { shownCode = code; }
        }, auth);
        server.start(0);
        port = server.port();
    }

    @After public void down() {
        server.stop();
        ConnectorServer.keepAliveMs = 15_000;
    }

    static final class Resp {
        int status;
        final Map<String, String> headers = new HashMap<>();
        String body;
    }

    private Resp http(String method, String path, String contentType, String body, String... extra) throws Exception {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(10_000);
            byte[] b = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            StringBuilder h = new StringBuilder(method + " " + path + " HTTP/1.1\r\nHost: " + host + "\r\n");
            if (contentType != null) h.append("Content-Type: ").append(contentType).append("\r\n");
            if (body != null) h.append("Content-Length: ").append(b.length).append("\r\n");
            for (String e : extra) h.append(e).append("\r\n");
            h.append("\r\n");
            OutputStream out = s.getOutputStream();
            out.write(h.toString().getBytes(StandardCharsets.UTF_8));
            out.write(b);
            out.flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) all.write(buf, 0, n);
            String raw = all.toString("UTF-8");
            int sep = raw.indexOf("\r\n\r\n");
            Resp r = new Resp();
            String[] lines = raw.substring(0, sep).split("\r\n");
            r.status = Integer.parseInt(lines[0].split(" ")[1]);
            for (int i = 1; i < lines.length; i++) {
                int c = lines[i].indexOf(':');
                r.headers.put(lines[i].substring(0, c).toLowerCase(), lines[i].substring(c + 1).trim());
            }
            r.body = raw.substring(sep + 4);
            return r;
        }
    }

    private static String enc(String s) throws Exception { return URLEncoder.encode(s, "UTF-8"); }

    private static String param(String url, String k) throws Exception {
        for (String kv : url.substring(url.indexOf('?') + 1).split("&")) if (kv.startsWith(k + "=")) return java.net.URLDecoder.decode(kv.substring(k.length() + 1), "UTF-8");
        return null;
    }

    private static String hidden(String html) {
        int i = html.indexOf("name=req value=\"") + 16;
        return html.substring(i, html.indexOf('"', i));
    }

    /** 整個 OAuth 流程，回傳存取權杖 JSON。 */
    private JSONObject connect() throws Exception {
        Resp reg = http("POST", "/register", "application/json",
                new JSONObject().put("client_name", "Claude").put("redirect_uris", new JSONArray().put(CB)).toString());
        assertEquals(201, reg.status);
        String clientId = new JSONObject(reg.body).getString("client_id");
        String q = "client_id=" + enc(clientId) + "&redirect_uri=" + enc(CB) + "&response_type=code&state=xyz"
                + "&code_challenge=" + ConnectorAuth.s256(VERIFIER) + "&code_challenge_method=S256&scope=phone";
        Resp page = http("GET", "/authorize?" + q, null, null);
        assertEquals(200, page.status);
        assertEquals("DENY", page.headers.get("x-frame-options"));
        assertNotNull(shownCode);
        assertFalse(page.body.contains(shownCode));   // 驗證碼只在手機上，不在網頁上
        String req = hidden(page.body);
        String wrong = shownCode.equals("000000") ? "111111" : "000000";
        Resp bad = http("POST", "/authorize", "application/x-www-form-urlencoded", "req=" + enc(req) + "&code=" + wrong);
        assertEquals(200, bad.status);
        assertTrue(bad.body.contains("4"));
        Resp ok = http("POST", "/authorize", "application/x-www-form-urlencoded", "req=" + enc(req) + "&code=" + shownCode);
        assertEquals(302, ok.status);
        String loc = ok.headers.get("location");
        assertTrue(loc.startsWith(CB + "?code="));
        assertEquals("xyz", param(loc, "state"));
        Resp tok = http("POST", "/token", "application/x-www-form-urlencoded",
                "grant_type=authorization_code&client_id=" + enc(clientId) + "&code=" + enc(param(loc, "code"))
                        + "&redirect_uri=" + enc(CB) + "&code_verifier=" + VERIFIER);
        assertEquals(200, tok.status);
        assertEquals("no-store", tok.headers.get("cache-control"));
        return new JSONObject(tok.body);
    }

    @Test public void discoveryWorksWithoutToken() throws Exception {
        Resp r = http("POST", "/mcp", "application/json", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}");
        assertEquals(401, r.status);
        assertTrue(r.headers.get("www-authenticate").contains("resource_metadata=\"" + "https://" + host + "/.well-known/oauth-protected-resource/mcp\""));
        JSONObject prm = new JSONObject(http("GET", "/.well-known/oauth-protected-resource/mcp", null, null).body);
        assertEquals("https://" + host + "/mcp", prm.getString("resource"));
        JSONObject as = new JSONObject(http("GET", "/.well-known/oauth-authorization-server", null, null).body);
        assertEquals("https://" + host + "/register", as.getString("registration_endpoint"));
        Resp bogus = http("POST", "/mcp", "application/json", "{}", "Authorization: Bearer nope");
        assertEquals(401, bogus.status);
        assertTrue(bogus.headers.get("www-authenticate").contains("invalid_token"));
    }

    @Test public void fullFlowThenToolsWork() throws Exception {
        String at = connect().getString("access_token");
        String bearer = "Authorization: Bearer " + at;
        Resp init = http("POST", "/mcp", "application/json",
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\"}}",
                bearer, "Accept: application/json, text/event-stream");
        assertEquals(200, init.status);
        assertEquals("vertex-phone", new JSONObject(init.body).getJSONObject("result").getJSONObject("serverInfo").getString("name"));
        Resp note = http("POST", "/mcp", "application/json", "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", bearer);
        assertEquals(202, note.status);
        Resp list = http("POST", "/mcp", "application/json", "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}", bearer, "Accept: application/json, text/event-stream");
        assertTrue(new JSONObject(list.body).getJSONObject("result").getJSONArray("tools").length() >= 10);
        toolDelayMs = 350;   // 比保持連線的間隔久：要先收到幾行 keepalive，最後才是結果
        Resp call = http("POST", "/mcp", "application/json",
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"screen_read\",\"arguments\":{}}}",
                bearer, "Accept: application/json, text/event-stream");
        assertEquals(200, call.status);
        assertTrue(call.headers.get("content-type").startsWith("text/event-stream"));
        assertTrue(call.body.contains(": keepalive"));
        String data = call.body.substring(call.body.indexOf("data: ") + 6).trim();
        JSONObject res = new JSONObject(data).getJSONObject("result");
        assertEquals("conn did screen_read", res.getJSONArray("content").getJSONObject(0).getString("text"));
        toolDelayMs = 0;
        Resp plain = http("POST", "/mcp", "application/json",
                "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"tap\",\"arguments\":{\"x\":5000,\"y\":1}}}",
                bearer, "Accept: application/json");
        JSONObject r4 = new JSONObject(plain.body).getJSONObject("result");
        assertTrue(r4.getBoolean("isError"));   // 參數檢查照舊
        assertEquals(405, http("GET", "/mcp", null, null, bearer).status);
        assertEquals(403, http("POST", "/mcp", "application/json", "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"ping\"}", bearer, "Origin: https://evil.example").status);
        assertEquals(400, http("POST", "/mcp", "application/json", "[{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"ping\"}]", bearer).status);
    }

    @Test public void quickTunnelGetsPlainJson() throws Exception {
        host = "abc-def.trycloudflare.com";   // 快速通道不支援 SSE：工具呼叫也要回普通 JSON
        String at = connect().getString("access_token");
        toolDelayMs = 350;
        Resp call = http("POST", "/mcp", "application/json",
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"screen_read\",\"arguments\":{}}}",
                "Authorization: Bearer " + at, "Accept: application/json, text/event-stream");
        assertEquals(200, call.status);
        assertTrue(call.headers.get("content-type").startsWith("application/json"));
        JSONObject res = new JSONObject(call.body).getJSONObject("result");
        assertEquals("conn did screen_read", res.getJSONArray("content").getJSONObject(0).getString("text"));
    }

    @Test public void sseOnlyOffQuickTunnels() {
        assertFalse(ConnectorServer.sseOk("https://abc-def.trycloudflare.com"));
        assertFalse(ConnectorServer.sseOk("https://ABC.trycloudflare.com:443"));
        assertTrue(ConnectorServer.sseOk("https://phone.example.com"));
        assertTrue(ConnectorServer.sseOk("https://x.ngrok-free.app"));
        assertTrue(ConnectorServer.sseOk("https://nottrycloudflare.com"));
    }

    @Test public void refreshThroughHttp() throws Exception {
        JSONObject t = connect();
        Resp r = http("POST", "/token", "application/x-www-form-urlencoded", "grant_type=refresh_token&refresh_token=" + enc(t.getString("refresh_token")));
        assertEquals(200, r.status);
        Resp again = http("POST", "/token", "application/x-www-form-urlencoded", "grant_type=refresh_token&refresh_token=" + enc(t.getString("refresh_token")));
        assertEquals(400, again.status);
        assertEquals("invalid_grant", new JSONObject(again.body).getString("error"));
    }

    @Test public void foreignRedirectCannotRegister() throws Exception {
        Resp reg = http("POST", "/register", "application/json",
                new JSONObject().put("redirect_uris", new JSONArray().put("https://evil.example/cb")).toString());
        assertEquals(400, reg.status);
        assertEquals("invalid_redirect_uri", new JSONObject(reg.body).getString("error"));
    }

    @Test public void turnedOffMeansUnavailable() throws Exception {
        String at = connect().getString("access_token");
        on = false;
        assertEquals(503, http("POST", "/mcp", "application/json", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}", "Authorization: Bearer " + at).status);
        assertEquals(503, http("GET", "/authorize?client_id=x", null, null).status);
        assertEquals(200, http("GET", "/.well-known/oauth-authorization-server", null, null).status);
    }

    @Test public void baseUrlFromHost() {
        assertEquals("https://a.trycloudflare.com", ConnectorServer.baseUrl("a.trycloudflare.com"));
        assertEquals("https://x.ngrok-free.app", ConnectorServer.baseUrl("X.ngrok-free.app"));
        assertEquals("http://127.0.0.1:47323", ConnectorServer.baseUrl("127.0.0.1:47323"));
        assertEquals(null, ConnectorServer.baseUrl("evil.com/\"><script>"));
        assertEquals(null, ConnectorServer.baseUrl(null));
    }

    @Test public void escapesHtml() {
        assertEquals("&lt;b&gt;&amp;&quot;&#39;", ConnectorServer.esc("<b>&\"'"));
    }
}
