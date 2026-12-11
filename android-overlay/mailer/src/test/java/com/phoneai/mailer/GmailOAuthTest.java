package com.phoneai.mailer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.junit.Test;

public class GmailOAuthTest {
    @Test public void pkceChallengeMatchesRfcExample() throws Exception {
        // RFC 7636 附錄 B 的範例
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", GmailOAuth.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"));
    }

    @Test public void authUrlRequestsOfflineSendOnlyScope() throws Exception {
        String u = GmailOAuth.authUrl("cid.apps.googleusercontent.com", "http://127.0.0.1:5555", "CH", "ST", "");
        assertTrue(u.startsWith(GmailOAuth.AUTH + "?client_id=cid.apps.googleusercontent.com"));
        assertTrue(u.contains("redirect_uri=http%3A%2F%2F127.0.0.1%3A5555"));
        assertTrue(u.contains("gmail.send"));
        assertFalse(u.contains("gmail.readonly") || u.contains("mail.google.com"));
        assertTrue(u.contains("access_type=offline"));
        assertTrue(u.contains("code_challenge_method=S256"));
    }

    @Test public void parsesCallbackRequestLine() throws Exception {
        Map<String, String> p = GmailOAuth.parseRequestLine("GET /?state=ab%2Bc&code=4%2F0AX HTTP/1.1");
        assertEquals("4/0AX", p.get("code"));
        assertEquals("ab+c", p.get("state"));
        assertTrue(GmailOAuth.parseRequestLine("GET /favicon.ico HTTP/1.1").isEmpty());
    }

    @Test public void readsEmailFromIdToken() {
        String payload = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("{\"email\":\"me@gmail.com\"}".getBytes(StandardCharsets.UTF_8));
        assertEquals("me@gmail.com", GmailOAuth.emailFromIdToken("h." + payload + ".s"));
        assertEquals("", GmailOAuth.emailFromIdToken("garbage"));
    }

    @Test public void rawIsBase64UrlWithoutPadding() {
        String r = GmailOAuth.rawFor("To: <a@b.com>\r\n\r\nhi???");
        assertFalse(r.contains("=") || r.contains("+") || r.contains("/"));
    }

    @Test public void explainsCommonGoogleErrors() {
        assertTrue(GmailOAuth.explain(400, "{\"error\":\"invalid_grant\"}").contains("重新"));
        assertTrue(GmailOAuth.explain(401, "{\"error\":\"invalid_client\"}").contains("桌面應用程式"));
        assertTrue(GmailOAuth.explain(403, "{\"error\":{\"message\":\"x\",\"errors\":[{\"reason\":\"accessNotConfigured\"}]}}").contains("Gmail API"));
    }

    @Test public void loopbackReturnsCodeAndIgnoresFavicon() throws Exception {
        try (GmailOAuth.Loopback lb = new GmailOAuth.Loopback()) {
            int port = Integer.parseInt(lb.redirectUri().substring(lb.redirectUri().lastIndexOf(':') + 1));
            Thread t = new Thread(() -> {
                try { new Socket("127.0.0.1", port).close(); hit(port, "GET /favicon.ico HTTP/1.1"); hit(port, "GET /?code=abc&state=xyz HTTP/1.1"); } catch (Exception ignored) { }
            });
            t.start();
            Map<String, String> p = lb.await(10);
            assertEquals("abc", p.get("code"));
            assertEquals("xyz", p.get("state"));
            t.join();
        }
    }

    private static void hit(int port, String line) throws Exception {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.getOutputStream().write((line + "\r\nHost: x\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            s.getOutputStream().flush();
            s.getInputStream().read(new byte[64]);
        }
    }
}
