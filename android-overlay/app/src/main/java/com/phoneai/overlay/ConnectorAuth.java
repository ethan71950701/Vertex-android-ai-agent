package com.phoneai.overlay;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Claude 連接器（claude.ai 網頁、手機 App、Claude Code 的「新增自訂連接器」）的 OAuth 2.1（純 Java，可單元測試）。
 * 網址會經通道（cloudflared 等）公開到網路上，所以不能沒有驗證：
 * ①動態註冊（RFC 7591）只收 Claude 的回呼網址（claude.ai／claude.com 的 auth_callback，或 Claude Code 的 localhost 回呼），別人拿不到授權碼。
 * ②授權頁要輸入「手機通知上顯示的 6 位數驗證碼」：只有拿著這支手機的人看得到；每次請求最多錯 5 次，一小時內總共錯 20 次就鎖起來。
 * ③一定要 PKCE S256。授權碼 5 分鐘、只能用一次。存取權杖 1 小時、更新權杖 30 天且每次換新；只存雜湊（SHA-256），不存原文。
 * 狀態存在 Store（手機上是 SharedPreferences，測試用 HashMap）；等待輸入驗證碼的請求與授權碼只放記憶體。
 */
final class ConnectorAuth {
    interface Store {
        String get(String key);
        void put(String key, String value);
    }

    static final long ACCESS_TTL_MS = 60 * 60_000L;
    static final long REFRESH_TTL_MS = 30L * 24 * 60 * 60_000L;
    static final long PENDING_TTL_MS = 10 * 60_000L;
    static final long CODE_TTL_MS = 5 * 60_000L;
    static final int MAX_TRIES = 5, MAX_PENDING = 5, MAX_FAILS_PER_HOUR = 20, MAX_CLIENTS = 20, MAX_TOKENS = 20;
    static final String SCOPE = "phone";

    /** 等使用者輸入驗證碼的一筆授權請求。 */
    static final class Pending {
        final String id, clientId, clientName, redirect, challenge, state, code;
        final long expires;
        int tries;
        Pending(String id, String clientId, String clientName, String redirect, String challenge, String state, String code, long expires) {
            this.id = id; this.clientId = clientId; this.clientName = clientName; this.redirect = redirect;
            this.challenge = challenge; this.state = state; this.code = code; this.expires = expires;
        }
    }

    private static final class Grant {
        final String clientId, redirect, challenge;
        final long expires;
        Grant(String clientId, String redirect, String challenge, long expires) {
            this.clientId = clientId; this.redirect = redirect; this.challenge = challenge; this.expires = expires;
        }
    }

    /** OAuth 錯誤：code 是標準的 error 代碼（invalid_grant…），訊息給人看。 */
    static final class AuthError extends Exception {
        final String code;
        AuthError(String code, String msg) { super(msg); this.code = code; }
    }

    private final Store store;
    private final LongSupplier clock;
    private final SecureRandom rnd = new SecureRandom();
    private final LinkedHashMap<String, Pending> pending = new LinkedHashMap<>();
    private final LinkedHashMap<String, Grant> grants = new LinkedHashMap<>();
    private final java.util.ArrayDeque<Long> fails = new java.util.ArrayDeque<>();
    private final java.util.ArrayDeque<Long> starts = new java.util.ArrayDeque<>();   // 最近的授權請求（每筆都會在手機跳通知：限量，免得被洗版）
    static final int MAX_STARTS_PER_10MIN = 10;

    ConnectorAuth(Store store, LongSupplier clock) {
        this.store = store;
        this.clock = clock;
    }

    // ---------- 回呼網址 ----------

    /** 只收 Claude 的回呼：claude.ai／claude.com 的 auth_callback（網頁、手機、桌面版），或 Claude Code 的 localhost／127.0.0.1 任意埠 /callback。 */
    static boolean allowedRedirect(String uri) {
        if (uri == null || uri.length() > 300) return false;
        if (uri.equals("https://claude.ai/api/mcp/auth_callback") || uri.equals("https://claude.com/api/mcp/auth_callback")) return true;
        try {
            URI u = new URI(uri);
            if (!"http".equals(u.getScheme()) || u.getRawUserInfo() != null || u.getRawQuery() != null || u.getRawFragment() != null) return false;
            String h = u.getHost();
            return ("localhost".equals(h) || "127.0.0.1".equals(h)) && "/callback".equals(u.getRawPath());
        } catch (Exception e) {
            return false;
        }
    }

    // ---------- 動態註冊 ----------

    /** RFC 7591：回傳註冊結果（201 的本文）；網址不合規則丟 AuthError（400）。 */
    synchronized JSONObject register(JSONObject req) throws Exception {
        JSONArray uris = req.optJSONArray("redirect_uris");
        if (uris == null || uris.length() == 0 || uris.length() > 5) throw new AuthError("invalid_redirect_uri", "redirect_uris is required (1-5 entries)");
        JSONArray keep = new JSONArray();
        for (int i = 0; i < uris.length(); i++) {
            String u = uris.optString(i, null);
            if (!allowedRedirect(u)) throw new AuthError("invalid_redirect_uri", "Only Claude's callback URLs are accepted by this server");
            keep.put(u);
        }
        String auth = req.optString("token_endpoint_auth_method", "none");
        if (!"none".equals(auth)) auth = "none";   // 公開用戶端：不發 client_secret，靠 PKCE
        String name = req.optString("client_name", "Claude");
        if (name.length() > 60) name = name.substring(0, 60);
        String id = "vx_" + token(16);
        long now = clock.getAsLong();
        JSONObject c = new JSONObject().put("client_id", id).put("client_name", name).put("redirect_uris", keep)
                .put("token_endpoint_auth_method", auth)
                .put("grant_types", new JSONArray().put("authorization_code").put("refresh_token"))
                .put("response_types", new JSONArray().put("code"))
                .put("client_id_issued_at", now / 1000);
        JSONObject all = load("clients");
        all.put(id, c);
        trim(all, MAX_CLIENTS);
        save("clients", all);
        return c;
    }

    synchronized JSONObject client(String id) {
        return id == null ? null : load("clients").optJSONObject(id);
    }

    // ---------- 授權（要輸入手機上的驗證碼） ----------

    /** 鎖住了嗎（一小時內錯太多次）。 */
    synchronized boolean locked() {
        long now = clock.getAsLong();
        while (!fails.isEmpty() && now - fails.peekFirst() > 60 * 60_000L) fails.pollFirst();
        return fails.size() >= MAX_FAILS_PER_HOUR;
    }

    /**
     * 檢查 /authorize 的參數，建立一筆等待輸入驗證碼的請求（呼叫端要把 code 顯示在手機上）。
     * client_id 或回呼網址不對丟 AuthError（不能帶回回呼網址，直接顯示錯誤）。
     */
    synchronized Pending startAuthorize(Map<String, String> q) throws AuthError {
        if (locked()) throw new AuthError("temporarily_unavailable", "Too many wrong codes. Wait an hour, or turn the connector off and on again on the phone.");
        JSONObject c = client(q.get("client_id"));
        if (c == null) throw new AuthError("invalid_client", "Unknown client_id. Remove the connector in Claude and add it again.");
        String redirect = q.get("redirect_uri");
        if (redirect == null || !contains(c.optJSONArray("redirect_uris"), redirect) || !allowedRedirect(redirect))
            throw new AuthError("invalid_request", "redirect_uri is not registered for this client");
        if (!"code".equals(q.get("response_type"))) throw new AuthError("unsupported_response_type", "response_type must be code");
        String ch = q.get("code_challenge");
        if (ch == null || !ch.matches("[A-Za-z0-9_-]{43,128}") || !"S256".equals(q.get("code_challenge_method")))
            throw new AuthError("invalid_request", "PKCE with code_challenge_method=S256 is required");
        String state = q.get("state");
        if (state != null && state.length() > 500) throw new AuthError("invalid_request", "state too long");
        long now = clock.getAsLong();
        while (!starts.isEmpty() && now - starts.peekFirst() > 10 * 60_000L) starts.pollFirst();
        if (starts.size() >= MAX_STARTS_PER_10MIN) throw new AuthError("temporarily_unavailable", "Too many connection requests. Wait 10 minutes and try again.");
        starts.addLast(now);
        prune(now);
        while (pending.size() >= MAX_PENDING) pending.remove(pending.keySet().iterator().next());
        String code = String.format(java.util.Locale.US, "%06d", rnd.nextInt(1_000_000));
        Pending p = new Pending(token(16), c.optString("client_id"), c.optString("client_name", "Claude"), redirect, ch, state, code, now + PENDING_TTL_MS);
        pending.put(p.id, p);
        return p;
    }

    synchronized Pending pending(String id) {
        prune(clock.getAsLong());
        return id == null ? null : pending.get(id);
    }

    /**
     * 使用者在授權頁輸入驗證碼。對了回傳要轉址過去的網址（帶授權碼與 state）；錯了回 null（錯太多次這筆請求就作廢）。
     * 請求不存在或過期也回 null。
     */
    synchronized String submitCode(String pendingId, String entered) {
        long now = clock.getAsLong();
        prune(now);
        Pending p = pendingId == null ? null : pending.get(pendingId);
        if (p == null || locked()) return null;
        String e = entered == null ? "" : entered.replaceAll("[^0-9]", "");
        if (!MessageDigest.isEqual(e.getBytes(StandardCharsets.UTF_8), p.code.getBytes(StandardCharsets.UTF_8))) {
            p.tries++;
            fails.addLast(now);
            if (p.tries >= MAX_TRIES) pending.remove(p.id);
            return null;
        }
        pending.remove(p.id);
        String code = token(32);
        grants.put(sha(code), new Grant(p.clientId, p.redirect, p.challenge, now + CODE_TTL_MS));
        return p.redirect + (p.redirect.contains("?") ? "&" : "?") + "code=" + enc(code) + (p.state == null ? "" : "&state=" + enc(p.state));
    }

    /** 這筆請求還能再試幾次（不存在回 0）。 */
    synchronized int triesLeft(String pendingId) {
        Pending p = pendingId == null ? null : pending.get(pendingId);
        return p == null ? 0 : MAX_TRIES - p.tries;
    }

    // ---------- 權杖 ----------

    /** /token：回傳成功的 JSON；失敗丟 AuthError（400，error 欄位用 code）。 */
    synchronized JSONObject token(Map<String, String> f) throws Exception {
        long now = clock.getAsLong();
        String type = f.get("grant_type");
        String clientId = f.get("client_id");
        if ("authorization_code".equals(type)) {
            String code = f.get("code");
            Grant g = code == null ? null : grants.remove(sha(code));
            if (g == null || g.expires < now) throw new AuthError("invalid_grant", "authorization code is invalid or expired");
            if (clientId != null && !clientId.equals(g.clientId)) throw new AuthError("invalid_grant", "client_id mismatch");
            if (!g.redirect.equals(f.get("redirect_uri"))) throw new AuthError("invalid_grant", "redirect_uri mismatch");
            String v = f.get("code_verifier");
            if (v == null || !v.matches("[A-Za-z0-9._~-]{43,128}") || !s256(v).equals(g.challenge)) throw new AuthError("invalid_grant", "PKCE verification failed");
            return issue(g.clientId, now);
        }
        if ("refresh_token".equals(type)) {
            String rt = f.get("refresh_token");
            JSONObject all = load("refresh");
            JSONObject r = rt == null ? null : all.optJSONObject(sha(rt));
            if (r == null || r.optLong("exp") < now) {
                if (r != null) { all.remove(sha(rt)); save("refresh", all); }
                throw new AuthError("invalid_grant", "refresh token is invalid or expired");
            }
            if (clientId != null && !clientId.equals(r.optString("client"))) throw new AuthError("invalid_grant", "client_id mismatch");
            all.remove(sha(rt));   // 換新：舊的立刻作廢
            save("refresh", all);
            return issue(r.optString("client"), now);
        }
        throw new AuthError("unsupported_grant_type", "grant_type must be authorization_code or refresh_token");
    }

    private JSONObject issue(String clientId, long now) throws Exception {
        String at = token(32), rt = token(32);
        JSONObject acc = load("access");
        dropExpired(acc, now);
        acc.put(sha(at), new JSONObject().put("client", clientId).put("exp", now + ACCESS_TTL_MS));
        trim(acc, MAX_TOKENS);
        save("access", acc);
        JSONObject ref = load("refresh");
        dropExpired(ref, now);
        ref.put(sha(rt), new JSONObject().put("client", clientId).put("exp", now + REFRESH_TTL_MS));
        trim(ref, MAX_TOKENS);
        save("refresh", ref);
        return new JSONObject().put("access_token", at).put("token_type", "Bearer").put("expires_in", ACCESS_TTL_MS / 1000)
                .put("refresh_token", rt).put("scope", SCOPE);
    }

    /** Authorization 標頭（Bearer xxx）裡的權杖有效嗎。 */
    synchronized boolean checkBearer(String header) {
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) return false;
        String t = header.substring(7).trim();
        if (t.isEmpty() || t.length() > 200) return false;
        JSONObject r = load("access").optJSONObject(sha(t));
        return r != null && r.optLong("exp") >= clock.getAsLong();
    }

    /** 撤銷所有連線：權杖、註冊、等待中的請求、授權碼、錯誤計數全部清掉（Claude 那邊要重新連線）。 */
    synchronized void revokeAll() {
        save("access", new JSONObject());
        save("refresh", new JSONObject());
        save("clients", new JSONObject());
        pending.clear();
        grants.clear();
        fails.clear();
        starts.clear();
    }

    /** 有幾個還有效的連線（更新權杖）。 */
    synchronized int activeCount() {
        JSONObject r = load("refresh");
        dropExpired(r, clock.getAsLong());
        return r.length();
    }

    /** 錯誤計數歸零（重新打開開關時）。 */
    synchronized void resetLock() { fails.clear(); starts.clear(); }

    // ---------- 中介資料 ----------

    static JSONObject resourceMetadata(String base) throws Exception {
        return new JSONObject().put("resource", base + "/mcp")
                .put("authorization_servers", new JSONArray().put(base))
                .put("scopes_supported", new JSONArray().put(SCOPE))
                .put("bearer_methods_supported", new JSONArray().put("header"))
                .put("resource_name", "Vertex phone");
    }

    static JSONObject serverMetadata(String base) throws Exception {
        return new JSONObject().put("issuer", base)
                .put("authorization_endpoint", base + "/authorize")
                .put("token_endpoint", base + "/token")
                .put("registration_endpoint", base + "/register")
                .put("response_types_supported", new JSONArray().put("code"))
                .put("grant_types_supported", new JSONArray().put("authorization_code").put("refresh_token"))
                .put("code_challenge_methods_supported", new JSONArray().put("S256"))
                .put("token_endpoint_auth_methods_supported", new JSONArray().put("none"))
                .put("scopes_supported", new JSONArray().put(SCOPE));
    }

    // ---------- 工具 ----------

    static String s256(String verifier) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(d);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String sha(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String token(int bytes) {
        byte[] b = new byte[bytes];
        rnd.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private static boolean contains(JSONArray a, String v) {
        if (a == null) return false;
        for (int i = 0; i < a.length(); i++) if (v.equals(a.optString(i))) return true;
        return false;
    }

    private void prune(long now) {
        for (Iterator<Pending> it = pending.values().iterator(); it.hasNext();) if (it.next().expires < now) it.remove();
        for (Iterator<Grant> it = grants.values().iterator(); it.hasNext();) if (it.next().expires < now) it.remove();
    }

    private static void dropExpired(JSONObject o, long now) {
        for (Iterator<String> it = o.keys(); it.hasNext();) {
            JSONObject v = o.optJSONObject(it.next());
            if (v == null || v.optLong("exp") < now) it.remove();
        }
    }

    /** 超過上限：丟掉最早放進去的（org.json 的 keys 不保證順序，所以照 exp／client_id_issued_at 找最舊的）。 */
    private static void trim(JSONObject o, int max) {
        while (o.length() > max) {
            String oldest = null;
            long best = Long.MAX_VALUE;
            for (Iterator<String> it = o.keys(); it.hasNext();) {
                String k = it.next();
                JSONObject v = o.optJSONObject(k);
                long t = v == null ? Long.MIN_VALUE : v.has("exp") ? v.optLong("exp") : v.optLong("client_id_issued_at");
                if (t < best) { best = t; oldest = k; }
            }
            if (oldest == null) break;
            o.remove(oldest);
        }
    }

    private JSONObject load(String k) {
        try {
            String s = store.get(k);
            return s == null || s.isEmpty() ? new JSONObject() : new JSONObject(s);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private void save(String k, JSONObject o) { store.put(k, o.toString()); }
}
