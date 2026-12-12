package com.phoneai.mailer;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;

/**
 * Google OAuth（桌面應用程式型的 OAuth 用戶端 + PKCE + 本機回呼 http://127.0.0.1:埠）與 Gmail API 寄信。
 * 權限只要「寄信」（gmail.send）加上 openid email（只為了顯示登入的是哪個帳號）：讀不了信箱。純 Java，沒有第三方函式庫。
 */
final class GmailOAuth {
    private GmailOAuth() { }

    static final String AUTH = "https://accounts.google.com/o/oauth2/v2/auth";
    static final String TOKEN = "https://oauth2.googleapis.com/token";
    static final String SEND = "https://gmail.googleapis.com/gmail/v1/users/me/messages/send";
    /** 有附件時改用上傳網址：直接送整封信（message/rfc822），不用再包一層 base64，上限 35 MB（一般網址的 JSON 小很多）。 */
    static final String SEND_UPLOAD = "https://gmail.googleapis.com/upload/gmail/v1/users/me/messages/send?uploadType=media";
    static final String SCOPE = "https://www.googleapis.com/auth/gmail.send openid email";

    /** 授權或寄信失敗：message 是給使用者看的原因；reauth 為 true 代表授權已失效，要重新登入。 */
    static final class AuthException extends Exception {
        final boolean reauth;
        AuthException(String msg, boolean reauth) { super(msg); this.reauth = reauth; }
    }

    // ---- PKCE 與網址 ----

    private static String b64url(byte[] b) { return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(b); }

    static String newVerifier() {
        byte[] b = new byte[48];
        new SecureRandom().nextBytes(b);
        return b64url(b);
    }

    static String challenge(String verifier) throws Exception {
        return b64url(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
    }

    private static String enc(String s) throws Exception { return URLEncoder.encode(s, "UTF-8"); }

    static String authUrl(String clientId, String redirect, String challenge, String state, String loginHint) throws Exception {
        return AUTH + "?client_id=" + enc(clientId) + "&redirect_uri=" + enc(redirect) + "&response_type=code&scope=" + enc(SCOPE)
                + "&code_challenge=" + enc(challenge) + "&code_challenge_method=S256&state=" + enc(state)
                + "&access_type=offline&prompt=consent" + (loginHint == null || loginHint.isEmpty() ? "" : "&login_hint=" + enc(loginHint));
    }

    /** 從 HTTP 請求第一行（GET /?code=…&state=… HTTP/1.1）取出參數。 */
    static Map<String, String> parseRequestLine(String line) throws Exception {
        Map<String, String> out = new HashMap<>();
        if (line == null) return out;
        String[] parts = line.split(" ");
        if (parts.length < 2) return out;
        int q = parts[1].indexOf('?');
        if (q < 0) return out;
        for (String kv : parts[1].substring(q + 1).split("&")) {
            int e = kv.indexOf('=');
            if (e > 0) out.put(URLDecoder.decode(kv.substring(0, e), "UTF-8"), URLDecoder.decode(kv.substring(e + 1), "UTF-8"));
        }
        return out;
    }

    /** id_token 是 JWT：中間那段是 base64url 的 JSON，裡面有 email。只拿來顯示，不拿來當授權依據。 */
    static String emailFromIdToken(String idToken) {
        try {
            String[] p = idToken.split("\\.");
            return new JSONObject(new String(java.util.Base64.getUrlDecoder().decode(p[1]), StandardCharsets.UTF_8)).optString("email", "");
        } catch (Exception e) { return ""; }
    }

    static String rawFor(String mime) { return b64url(mime.getBytes(StandardCharsets.UTF_8)); }

    // ---- 本機回呼伺服器 ----

    /** 只聽 127.0.0.1 的一次性伺服器：收到 Google 導回來的那一個請求就回一頁「完成」然後關掉。 */
    static final class Loopback implements AutoCloseable {
        private final ServerSocket ss;

        Loopback() throws Exception { ss = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")); }

        String redirectUri() { return "http://127.0.0.1:" + ss.getLocalPort(); }

        Map<String, String> await(int seconds) throws Exception {
            long end = System.currentTimeMillis() + seconds * 1000L;
            while (System.currentTimeMillis() < end) {
                Socket s;
                try {
                    ss.setSoTimeout((int) Math.max(1000, end - System.currentTimeMillis()));
                    s = ss.accept();
                } catch (java.net.SocketTimeoutException e) {
                    break;
                }
                // 瀏覽器常會先開一條什麼都不送的預連線、或在收完回應前就斷線：這些單一連線的錯誤都略過，繼續等真正的回呼
                try (Socket c = s) {
                    c.setSoTimeout(5000);
                    java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
                    Map<String, String> p = parseRequestLine(in.readLine());
                    boolean ok = p.containsKey("code") || p.containsKey("error");
                    String html = ok ? "<html><head><meta charset=utf-8></head><body style='font-family:sans-serif;padding:2em'><h2>授權完成</h2><p>可以回到 Vertex 通知信了。Authorization finished; you can go back to the app.</p></body></html>"
                            : "<html><body></body></html>";   // 瀏覽器順手要的 /favicon.ico 之類，忽略
                    byte[] b = html.getBytes(StandardCharsets.UTF_8);
                    try {
                        OutputStream o = c.getOutputStream();
                        o.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + b.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                        o.write(b);
                        o.flush();
                    } catch (java.io.IOException ignored) { }   // 回應沒送完也沒關係，參數已經拿到了
                    if (ok) return p;
                } catch (java.io.IOException ignored) { }
            }
            throw new AuthException("等太久沒有完成 Google 登入，請再按一次", false);
        }

        @Override public void close() { try { ss.close(); } catch (Exception ignored) { } }
    }

    // ---- HTTP ----

    private static String post(String url, String contentType, String body, String bearer) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(15_000);
            c.setReadTimeout(60_000);   // 有附件的信可能好幾 MB
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", contentType);
            if (bearer != null) c.setRequestProperty("Authorization", "Bearer " + bearer);
            try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
            int code = c.getResponseCode();
            InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            if (is != null) { byte[] buf = new byte[4096]; int n; while ((n = is.read(buf)) > 0) bo.write(buf, 0, n); }
            String resp = bo.toString("UTF-8");
            if (code >= 400) throw new AuthException(explain(code, resp), code == 400 && resp.contains("invalid_grant") || code == 401);
            return resp;
        } finally {
            c.disconnect();
        }
    }

    /** 把 Google 回的錯誤轉成看得懂的話（不包含任何密鑰）。 */
    static String explain(int code, String resp) {
        String err = "", desc = "";
        try { JSONObject o = new JSONObject(resp); Object e = o.opt("error"); err = e instanceof JSONObject ? ((JSONObject) e).optString("message") : String.valueOf(o.optString("error")); desc = o.optString("error_description"); } catch (Exception ignored) { }
        if (err.equals("invalid_grant")) return "Google 授權已失效（可能超過 7 天或你撤銷了），請重新按「用 Google 登入」";
        if (err.equals("invalid_client") || err.equals("unauthorized_client")) return "Client ID 或 Client Secret 不對，請回 Google Cloud 檢查（要選「桌面應用程式」類型）";
        if (code == 403 && resp.contains("accessNotConfigured")) return "這個 Google Cloud 專案還沒啟用 Gmail API，請到「API 和服務 → 程式庫」啟用";
        if (code == 403 && resp.contains("insufficientPermissions")) return "授權的權限不夠，請重新按「用 Google 登入」，並勾選寄信權限";
        return "Google 回應錯誤（" + code + "）：" + (desc.isEmpty() ? err : desc);
    }

    static JSONObject exchange(String clientId, String secret, String code, String verifier, String redirect) throws Exception {
        String body = "client_id=" + enc(clientId) + "&client_secret=" + enc(secret) + "&code=" + enc(code)
                + "&code_verifier=" + enc(verifier) + "&redirect_uri=" + enc(redirect) + "&grant_type=authorization_code";
        return new JSONObject(post(TOKEN, "application/x-www-form-urlencoded", body, null));
    }

    static String accessToken(String clientId, String secret, String refreshToken) throws Exception {
        String body = "client_id=" + enc(clientId) + "&client_secret=" + enc(secret) + "&refresh_token=" + enc(refreshToken) + "&grant_type=refresh_token";
        return new JSONObject(post(TOKEN, "application/x-www-form-urlencoded", body, null)).getString("access_token");
    }

    static void send(String accessToken, String mime) throws Exception {
        if (mime.contains("Content-Type: multipart/")) post(SEND_UPLOAD, "message/rfc822", mime, accessToken);
        else post(SEND, "application/json", new JSONObject().put("raw", rawFor(mime)).toString(), accessToken);
    }
}
