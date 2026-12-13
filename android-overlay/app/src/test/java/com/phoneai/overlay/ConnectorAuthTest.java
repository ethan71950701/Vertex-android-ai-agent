package com.phoneai.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.HashMap;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class ConnectorAuthTest {
    static final String CB = "https://claude.ai/api/mcp/auth_callback";
    static final String VERIFIER = "verifier-0123456789-abcdefghijklmnopqrstuvwxyz-ABCDEFG";

    private final Map<String, String> mem = new HashMap<>();
    private final long[] now = {1_000_000L};
    private final ConnectorAuth auth = new ConnectorAuth(new ConnectorAuth.Store() {
        @Override public String get(String k) { return mem.get(k); }
        @Override public void put(String k, String v) { mem.put(k, v); }
    }, () -> now[0]);

    private String register() throws Exception {
        return auth.register(new JSONObject().put("client_name", "Claude").put("redirect_uris", new JSONArray().put(CB))).getString("client_id");
    }

    private Map<String, String> authReq(String clientId) {
        Map<String, String> q = new HashMap<>();
        q.put("client_id", clientId);
        q.put("redirect_uri", CB);
        q.put("response_type", "code");
        q.put("code_challenge", ConnectorAuth.s256(VERIFIER));
        q.put("code_challenge_method", "S256");
        q.put("state", "st 1");
        return q;
    }

    private static String param(String url, String k) {
        for (String kv : url.substring(url.indexOf('?') + 1).split("&")) if (kv.startsWith(k + "=")) return java.net.URLDecoder.decode(kv.substring(k.length() + 1), java.nio.charset.StandardCharsets.UTF_8);
        return null;
    }

    /** 走完授權：回傳授權碼。 */
    private String authCode(String clientId) throws Exception {
        ConnectorAuth.Pending p = auth.startAuthorize(authReq(clientId));
        String to = auth.submitCode(p.id, p.code);
        assertNotNull(to);
        assertTrue(to.startsWith(CB + "?code="));
        assertEquals("st 1", param(to, "state"));
        return param(to, "code");
    }

    private Map<String, String> tokenReq(String clientId, String code, String verifier) {
        Map<String, String> f = new HashMap<>();
        f.put("grant_type", "authorization_code");
        f.put("client_id", clientId);
        f.put("code", code);
        f.put("redirect_uri", CB);
        f.put("code_verifier", verifier);
        return f;
    }

    @Test public void onlyClaudeCallbacksAreAllowed() {
        assertTrue(ConnectorAuth.allowedRedirect(CB));
        assertTrue(ConnectorAuth.allowedRedirect("https://claude.com/api/mcp/auth_callback"));
        assertTrue(ConnectorAuth.allowedRedirect("http://localhost:3118/callback"));
        assertTrue(ConnectorAuth.allowedRedirect("http://127.0.0.1:55555/callback"));
        assertFalse(ConnectorAuth.allowedRedirect("https://evil.example/api/mcp/auth_callback"));
        assertFalse(ConnectorAuth.allowedRedirect("https://claude.ai.evil.example/api/mcp/auth_callback"));
        assertFalse(ConnectorAuth.allowedRedirect("http://localhost.evil.example/callback"));
        assertFalse(ConnectorAuth.allowedRedirect("http://user@localhost:1/callback"));
        assertFalse(ConnectorAuth.allowedRedirect("http://localhost:1/other"));
        assertFalse(ConnectorAuth.allowedRedirect("http://localhost:1/callback?x=1"));
        assertFalse(ConnectorAuth.allowedRedirect(null));
    }

    @Test public void registerRejectsForeignRedirects() throws Exception {
        try {
            auth.register(new JSONObject().put("redirect_uris", new JSONArray().put(CB).put("https://evil.example/cb")));
            fail();
        } catch (ConnectorAuth.AuthError e) {
            assertEquals("invalid_redirect_uri", e.code);
        }
        try {
            auth.register(new JSONObject());
            fail();
        } catch (ConnectorAuth.AuthError e) {
            assertEquals("invalid_redirect_uri", e.code);
        }
        JSONObject c = auth.register(new JSONObject().put("redirect_uris", new JSONArray().put(CB)).put("token_endpoint_auth_method", "client_secret_basic"));
        assertEquals("none", c.getString("token_endpoint_auth_method"));
        assertFalse(c.has("client_secret"));
    }

    @Test public void fullFlowIssuesWorkingToken() throws Exception {
        String id = register();
        JSONObject t = auth.token(tokenReq(id, authCode(id), VERIFIER));
        assertEquals("Bearer", t.getString("token_type"));
        assertTrue(auth.checkBearer("Bearer " + t.getString("access_token")));
        assertTrue(auth.checkBearer("bearer " + t.getString("access_token")));
        assertFalse(auth.checkBearer("Bearer nope"));
        assertFalse(auth.checkBearer(null));
        assertFalse(mem.toString().contains(t.getString("access_token")));   // 只存雜湊
        assertEquals(1, auth.activeCount());
        now[0] += ConnectorAuth.ACCESS_TTL_MS + 1;
        assertFalse(auth.checkBearer("Bearer " + t.getString("access_token")));
    }

    @Test public void authorizeChecksClientRedirectAndPkce() throws Exception {
        String id = register();
        Map<String, String> q = authReq("unknown");
        try { auth.startAuthorize(q); fail(); } catch (ConnectorAuth.AuthError e) { assertEquals("invalid_client", e.code); }
        q = authReq(id);
        q.put("redirect_uri", "http://localhost:1/callback");   // 合規則但沒註冊
        try { auth.startAuthorize(q); fail(); } catch (ConnectorAuth.AuthError e) { assertEquals("invalid_request", e.code); }
        q = authReq(id);
        q.remove("code_challenge");
        try { auth.startAuthorize(q); fail(); } catch (ConnectorAuth.AuthError e) { assertEquals("invalid_request", e.code); }
        q = authReq(id);
        q.put("code_challenge_method", "plain");
        try { auth.startAuthorize(q); fail(); } catch (ConnectorAuth.AuthError e) { assertEquals("invalid_request", e.code); }
    }

    @Test public void wrongVerifierOrReusedCodeFails() throws Exception {
        String id = register();
        String code = authCode(id);
        try { auth.token(tokenReq(id, code, VERIFIER + "x")); fail(); } catch (ConnectorAuth.AuthError e) { assertEquals("invalid_grant", e.code); }
        try { auth.token(tokenReq(id, code, VERIFIER)); fail(); } catch (ConnectorAuth.AuthError e) { assertEquals("invalid_grant", e.code); }   // 用過就作廢
        String code2 = authCode(id);
        now[0] += ConnectorAuth.CODE_TTL_MS + 1;
        try { auth.token(tokenReq(id, code2, VERIFIER)); fail(); } catch (ConnectorAuth.AuthError e) { assertEquals("invalid_grant", e.code); }
    }

    @Test public void wrongCodesBurnTheRequestAndLockAfterTooMany() throws Exception {
        String id = register();
        ConnectorAuth.Pending p = auth.startAuthorize(authReq(id));
        String wrong = p.code.equals("000000") ? "111111" : "000000";
        for (int i = 0; i < ConnectorAuth.MAX_TRIES; i++) assertNull(auth.submitCode(p.id, wrong));
        assertNull(auth.submitCode(p.id, p.code));   // 錯 5 次：這筆作廢，對的也沒用
        assertEquals(0, auth.triesLeft(p.id));
        for (int r = 0; r < 3; r++) {
            ConnectorAuth.Pending q = auth.startAuthorize(authReq(id));
            String w = q.code.equals("000000") ? "111111" : "000000";
            for (int i = 0; i < ConnectorAuth.MAX_TRIES; i++) auth.submitCode(q.id, w);
        }
        assertTrue(auth.locked());   // 一小時錯 20 次
        try { auth.startAuthorize(authReq(id)); fail(); } catch (ConnectorAuth.AuthError e) { assertEquals("temporarily_unavailable", e.code); }
        auth.resetLock();
        assertFalse(auth.locked());
    }

    @Test public void tooManyConnectionRequestsAreRefused() throws Exception {
        String id = register();
        for (int i = 0; i < ConnectorAuth.MAX_STARTS_PER_10MIN; i++) auth.startAuthorize(authReq(id));
        try { auth.startAuthorize(authReq(id)); fail(); } catch (ConnectorAuth.AuthError e) { assertEquals("temporarily_unavailable", e.code); }
        now[0] += 10 * 60_000L + 1;
        assertNotNull(auth.startAuthorize(authReq(id)));
    }

    @Test public void pendingRequestExpires() throws Exception {
        String id = register();
        ConnectorAuth.Pending p = auth.startAuthorize(authReq(id));
        now[0] += ConnectorAuth.PENDING_TTL_MS + 1;
        assertNull(auth.submitCode(p.id, p.code));
    }

    @Test public void refreshRotatesAndExpires() throws Exception {
        String id = register();
        JSONObject t = auth.token(tokenReq(id, authCode(id), VERIFIER));
        Map<String, String> f = new HashMap<>();
        f.put("grant_type", "refresh_token");
        f.put("refresh_token", t.getString("refresh_token"));
        f.put("client_id", id);
        JSONObject t2 = auth.token(f);
        assertTrue(auth.checkBearer("Bearer " + t2.getString("access_token")));
        try { auth.token(f); fail(); } catch (ConnectorAuth.AuthError e) { assertEquals("invalid_grant", e.code); }   // 舊的已作廢
        f.put("refresh_token", t2.getString("refresh_token"));
        now[0] += ConnectorAuth.REFRESH_TTL_MS + 1;
        try { auth.token(f); fail(); } catch (ConnectorAuth.AuthError e) { assertEquals("invalid_grant", e.code); }
        Map<String, String> bad = new HashMap<>();
        bad.put("grant_type", "client_credentials");
        try { auth.token(bad); fail(); } catch (ConnectorAuth.AuthError e) { assertEquals("unsupported_grant_type", e.code); }
    }

    @Test public void revokeAllKillsTokensAndClients() throws Exception {
        String id = register();
        JSONObject t = auth.token(tokenReq(id, authCode(id), VERIFIER));
        auth.revokeAll();
        assertFalse(auth.checkBearer("Bearer " + t.getString("access_token")));
        assertEquals(0, auth.activeCount());
        try { auth.startAuthorize(authReq(id)); fail(); } catch (ConnectorAuth.AuthError e) { assertEquals("invalid_client", e.code); }
    }

    @Test public void clientListIsCapped() throws Exception {
        for (int i = 0; i < ConnectorAuth.MAX_CLIENTS + 5; i++) { now[0] += 1000; register(); }
        assertEquals(ConnectorAuth.MAX_CLIENTS, new JSONObject(mem.get("clients")).length());
    }

    @Test public void metadataPointsAtThisServer() throws Exception {
        JSONObject r = ConnectorAuth.resourceMetadata("https://x.trycloudflare.com");
        assertEquals("https://x.trycloudflare.com/mcp", r.getString("resource"));
        assertEquals("https://x.trycloudflare.com", r.getJSONArray("authorization_servers").getString(0));
        JSONObject s = ConnectorAuth.serverMetadata("https://x.trycloudflare.com");
        assertEquals("https://x.trycloudflare.com/token", s.getString("token_endpoint"));
        assertEquals("S256", s.getJSONArray("code_challenge_methods_supported").getString(0));
        assertEquals("none", s.getJSONArray("token_endpoint_auth_methods_supported").getString(0));
    }
}
