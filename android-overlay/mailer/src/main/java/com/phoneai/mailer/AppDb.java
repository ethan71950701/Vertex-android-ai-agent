package com.phoneai.mailer;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 有 root 時讀聊天 App 自己的本機資料庫補訊息文字（目前只用在 IG：訊息一多，IG 的通知只寫「N 則訊息」、沒有內容）。
 * 做法：用 root 把 /data/data/套件/databases/ 裡的資料庫（連同 -wal、-shm）複製到本 App 的快取資料夾，只開這份複本；
 * 不碰 App 原本的檔案。資料表的名字各版本不同，所以用欄位名稱猜哪張是訊息表（有內容欄＋時間欄）、哪張是聯絡人表、哪張是對話表。
 * App 改版或資料庫加密就會讀不到，診斷信會寫出看到的結構。
 */
final class AppDb {
    private AppDb() { }

    static final String[] TEXT_COLS = {"text", "message_text", "content", "body"};
    static final String[] TIME_COLS = {"timestamp_ms", "timestamp", "created_time", "created_at", "sent_at", "time", "timestamp_precise"};
    static final String[] THREAD_COLS = {"thread_key", "thread_id", "chat_id", "conversation_id"};
    static final String[] SENDER_COLS = {"sender_id", "user_id", "from_mid", "sender", "author_id"};
    static final String[] ID_COLS = {"id", "user_id", "contact_id", "pk", "mid", "fbid"};
    static final String[] NAME_COLS = {"name", "full_name", "display_name", "username", "thread_name", "thread_title", "title"};

    /** 一張資料表的欄位（小寫）。 */
    static final class Table {
        final String name;
        final List<String> cols;
        Table(String name, List<String> cols) {
            this.name = name;
            List<String> l = new ArrayList<>();
            for (String c : cols) l.add(c.toLowerCase(Locale.ROOT));
            this.cols = l;
        }
        String first(String[] want) {
            for (String w : want) if (cols.contains(w)) return w;
            return null;
        }
    }

    /** 猜出來的訊息表與欄位。 */
    static final class Pick {
        Table msg, contacts, threads;
        String text, time, thread, sender, cId, cName, tId, tName;
        /** IG 的 direct.db：訊息表有整則訊息的 JSON（message 欄），對話表有 thread_info JSON（群組名稱、成員名字）；user_id 欄是帳號本人，不是發話人。 */
        String msgJson, tInfo;
    }

    /** 從所有資料表猜：訊息表要有內容欄和時間欄，名字有 message 的優先；聯絡人表要有 id 欄和名字欄；對話表要有對話欄和名字欄。 */
    static Pick pick(List<Table> tables) {
        Pick p = new Pick();
        int best = -1;
        for (Table t : tables) {
            String tx = t.first(TEXT_COLS), tm = t.first(TIME_COLS);
            if (tx == null || tm == null) continue;
            String n = t.name.toLowerCase(Locale.ROOT);
            if (n.startsWith("sqlite_") || n.contains("fts") || n.contains("search") || n.contains("draft")) continue;
            int score = (n.equals("messages") ? 10 : n.contains("message") ? 6 : 0) + (t.first(THREAD_COLS) != null ? 3 : 0) + (t.first(SENDER_COLS) != null ? 2 : 0);
            if (score > best) { best = score; p.msg = t; p.text = tx; p.time = tm; p.thread = t.first(THREAD_COLS); p.sender = t.first(SENDER_COLS); }
        }
        if (p.msg == null) return p;
        if (p.msg.cols.contains("message")) p.msgJson = "message";
        for (Table t : tables) {
            if (t != p.msg && p.thread != null && t.cols.contains(p.thread) && t.cols.contains("thread_info")) { p.threads = t; p.tId = p.thread; p.tInfo = "thread_info"; }
        }
        for (Table t : tables) {
            if (t == p.msg) continue;
            String n = t.name.toLowerCase(Locale.ROOT);
            String name = t.first(NAME_COLS);
            if (name == null) continue;
            if (p.contacts == null && (n.contains("contact") || n.contains("user")) && t.first(ID_COLS) != null) {
                p.contacts = t; p.cId = t.first(ID_COLS); p.cName = name;
            } else if (p.threads == null && n.contains("thread") && p.thread != null && t.cols.contains(p.thread)) {
                p.threads = t; p.tId = p.thread; p.tName = t.first(new String[]{"thread_name", "thread_title", "name", "title"});
                if (p.tName == null) p.tName = name;
            }
        }
        return p;
    }

    /** IG thread_info 裡的對話名稱和成員名字。 */
    static final class ThreadInfo {
        String title = "", viewer = "";
        final Map<String, String> names = new HashMap<>();
    }

    private static String firstStr(JSONObject o, String... keys) {
        if (o == null) return "";
        for (String k : keys) {
            Object v = o.opt(k);
            if (v != null && v != JSONObject.NULL && !String.valueOf(v).isEmpty()) return String.valueOf(v);
        }
        return "";
    }

    /** 解析 thread_info（照 IG 的欄位名：thread_title、users[pk／full_name／username]、viewer_id；名稱不同時試幾個常見的）。 */
    static ThreadInfo threadInfo(String json) {
        ThreadInfo t = new ThreadInfo();
        try {
            JSONObject o = new JSONObject(json);
            t.title = firstStr(o, "thread_title", "title", "thread_name", "name");
            t.viewer = firstStr(o, "viewer_id", "viewerId");
            for (String key : new String[]{"users", "participants", "left_users"}) {
                org.json.JSONArray a = o.optJSONArray(key);
                if (a == null) continue;
                for (int i = 0; i < a.length(); i++) {
                    JSONObject u = a.optJSONObject(i);
                    if (u == null) continue;
                    if (u.optJSONObject("user") != null) u = u.optJSONObject("user");
                    String id = firstStr(u, "pk", "pk_id", "id", "user_id", "strong_id__");
                    String nm = firstStr(u, "full_name", "username", "name");
                    if (!id.isEmpty() && !nm.isEmpty()) t.names.put(id, nm);
                }
            }
            JSONObject inviter = o.optJSONObject("inviter");
            if (inviter != null) {
                String id = firstStr(inviter, "pk", "id"), nm = firstStr(inviter, "full_name", "username");
                if (!id.isEmpty() && !nm.isEmpty()) t.names.putIfAbsent(id, nm);
            }
        } catch (Exception ignored) { }
        return t;
    }

    /** 從整則訊息的 JSON 找發話人 ID。 */
    static String jsonSender(String json) {
        try {
            JSONObject o = new JSONObject(json);
            String id = firstStr(o, "user_id", "sender_id", "senderId", "userId", "author_id");
            if (id.isEmpty()) id = firstStr(o.optJSONObject("user"), "pk", "id");
            if (id.isEmpty()) id = firstStr(o.optJSONObject("sender"), "pk", "id");
            return id;
        } catch (Exception e) { return ""; }
    }

    /** 只列 JSON 的欄位名（不含值），診斷信用來確認結構。 */
    static String jsonShape(String json) {
        try {
            JSONObject o = new JSONObject(json);
            StringBuilder sb = new StringBuilder();
            java.util.Iterator<String> it = o.keys();
            List<String> keys = new ArrayList<>();
            while (it.hasNext()) keys.add(it.next());
            java.util.Collections.sort(keys);
            for (String k : keys) {
                if (sb.length() > 0) sb.append(',');
                sb.append(k);
                Object v = o.opt(k);
                JSONObject inner = v instanceof JSONObject ? (JSONObject) v : v instanceof org.json.JSONArray && ((org.json.JSONArray) v).optJSONObject(0) != null ? ((org.json.JSONArray) v).optJSONObject(0) : null;
                if (inner != null) {
                    List<String> ik = new ArrayList<>();
                    java.util.Iterator<String> it2 = inner.keys();
                    while (it2.hasNext() && ik.size() < 25) ik.add(it2.next());
                    java.util.Collections.sort(ik);
                    sb.append(v instanceof org.json.JSONArray ? "[{" : "{").append(String.join(",", ik)).append(v instanceof org.json.JSONArray ? "}]" : "}");
                }
            }
            String r = sb.toString();
            return r.length() > 1500 ? r.substring(0, 1500) + "…" : r;
        } catch (Exception e) { return "（不是 JSON）"; }
    }

    /** 時間欄可能是秒、毫秒、微秒或奈秒：轉成毫秒。 */
    static long toMs(long v) {
        if (v > 100_000_000_000_000_000L) return v / 1_000_000L;
        if (v > 100_000_000_000_000L) return v / 1000L;
        if (v > 100_000_000_000L) return v;
        return v * 1000L;
    }

    /** 把毫秒門檻換回資料表用的單位（看最大值是哪一種）。 */
    static long fromMs(long ms, long sample) {
        if (sample > 100_000_000_000_000_000L) return ms * 1_000_000L;
        if (sample > 100_000_000_000_000L) return ms * 1000L;
        if (sample > 100_000_000_000L) return ms;
        return ms / 1000L;
    }

    // ---- Android：複製與讀取 ----

    static File copyDir(Context c, String pkg) { return new File(c.getCacheDir(), "appdb/" + pkg); }

    /** 用 root 列出 App 的資料庫檔（大小 修改時間 路徑）。 */
    static List<Media.Hit> listDbs(String pkg) {
        String d = "/data/data/" + pkg + "/databases";
        byte[] out = Media.su("[ -d '" + d + "' ] && for f in '" + d + "'/*; do [ -f \"$f\" ] && stat -c '%Y %s %n' \"$f\"; done; true", 15, 1 << 20);
        return Media.parseHits(out == null ? null : new String(out, java.nio.charset.StandardCharsets.UTF_8));
    }

    /**
     * 用 root 把指定的資料庫檔（含 -wal、-shm）複製到本 App 的快取資料夾，改成本 App 的擁有者。只讀來源、只寫本 App 自己的資料夾。
     * 回傳複本路徑（失敗 null）。
     */
    static File copy(Context c, String pkg, String srcPath) {
        if (!Media.safeArg(srcPath) || !srcPath.startsWith("/data/data/" + pkg + "/") || srcPath.contains("..")) return null;
        File dir = copyDir(c, pkg);
        dir.mkdirs();
        String base = srcPath.substring(srcPath.lastIndexOf('/') + 1);
        File dst = new File(dir, base);
        for (String suf : new String[]{"", "-wal", "-shm", "-journal"}) new File(dir, base + suf).delete();
        int uid = android.os.Process.myUid();
        String d = dir.getAbsolutePath();
        if (!Media.safeArg(d)) return null;
        String cmd = "for s in '' -wal -shm; do [ -f '" + srcPath + "'$s ] && cp '" + srcPath + "'$s '" + d + "/" + base + "'$s && chown " + uid + ":" + uid + " '" + d + "/" + base + "'$s && chmod 600 '" + d + "/" + base + "'$s; done; restorecon -R '" + d + "' 2>/dev/null; true";
        Media.su(cmd, 60, 1 << 16);
        return dst.length() > 0 ? dst : null;
    }

    /** 用 root 找 App 資料夾裡 databases 以外的 SQLite 檔（看檔頭），略過快取。 */
    static List<Media.Hit> otherDbs(String pkg) {
        String d = "/data/data/" + pkg;
        String cmd = "[ -d '" + d + "' ] && find '" + d + "' -type f -size +8k ! -path '*/databases/*' ! -path '*/cache/*' 2>/dev/null | head -n 4000 | while IFS= read -r f; do "
                + "[ \"$(head -c 15 \"$f\" 2>/dev/null)\" = 'SQLite format 3' ] && stat -c '%Y %s %n' \"$f\"; done; true";
        byte[] out = Media.su(cmd, 40, 1 << 20);
        return Media.parseHits(out == null ? null : new String(out, java.nio.charset.StandardCharsets.UTF_8));
    }

    /** 找一張表的時間欄：先用常見名字，再找名字裡有 time／ts 的整數欄。 */
    static String timeCol(Table t) {
        String[] pref = {"timestamp_ms", "timestamp", "server_timestamp_ms", "timestamp_precise", "sent_ts", "created_time", "created_at", "last_activity_time", "time", "ts"};
        for (String p : pref) for (String c : t.cols) if (c.equalsIgnoreCase(p)) return c;
        for (String c : t.cols) { String l = c.toLowerCase(java.util.Locale.ROOT); if (l.contains("time") || l.endsWith("_ts")) return c; }
        return null;
    }

    static List<Table> tables(SQLiteDatabase db) {
        List<Table> out = new ArrayList<>();
        try (Cursor t = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null)) {
            while (t.moveToNext()) {
                String name = t.getString(0);
                List<String> cols = new ArrayList<>();
                try (Cursor ci = db.rawQuery("PRAGMA table_info(\"" + name.replace("\"", "") + "\")", null)) {
                    while (ci.moveToNext()) cols.add(ci.getString(1));
                } catch (Exception ignored) { }
                out.add(new Table(name, cols));
            }
        }
        return out;
    }

    static String q(String id) { return "\"" + id.replace("\"", "") + "\""; }

    /** 一則從資料庫讀到的訊息。 */
    static final class Row {
        long time;
        String text = "", thread = "", sender = "";
        boolean me;
    }

    /** 讀 since（毫秒）之後的訊息，最多 limit 則，照時間排；發話人和對話換成名字（查得到的話）。 */
    static List<Row> read(SQLiteDatabase db, Pick p, long since, int limit) {
        List<Row> out = new ArrayList<>();
        if (p.msg == null) return out;
        long sample = 0;
        try (Cursor m = db.rawQuery("SELECT MAX(" + q(p.time) + ") FROM " + q(p.msg.name), null)) { if (m.moveToFirst()) sample = m.getLong(0); }
        if (sample <= 0) return out;
        Map<String, String> names = new HashMap<>(), threads = new HashMap<>();
        if (p.contacts != null) {
            try (Cursor cc = db.rawQuery("SELECT " + q(p.cId) + "," + q(p.cName) + " FROM " + q(p.contacts.name) + " LIMIT 20000", null)) {
                while (cc.moveToNext()) if (cc.getString(1) != null) names.put(cc.getString(0), cc.getString(1));
            } catch (Exception ignored) { }
        }
        Map<String, String> viewers = new HashMap<>();
        if (p.threads != null && p.tInfo != null) {
            try (Cursor tc = db.rawQuery("SELECT " + q(p.tId) + "," + q(p.tInfo) + " FROM " + q(p.threads.name) + " LIMIT 5000", null)) {
                while (tc.moveToNext()) {
                    if (tc.getString(1) == null) continue;
                    ThreadInfo ti = threadInfo(tc.getString(1));
                    if (!ti.title.isEmpty()) threads.put(tc.getString(0), ti.title);
                    if (!ti.viewer.isEmpty()) viewers.put(tc.getString(0), ti.viewer);
                    for (Map.Entry<String, String> e : ti.names.entrySet()) names.putIfAbsent(e.getKey(), e.getValue());
                }
            } catch (Exception ignored) { }
        } else if (p.threads != null && p.tName != null) {
            try (Cursor tc = db.rawQuery("SELECT " + q(p.tId) + "," + q(p.tName) + " FROM " + q(p.threads.name) + " LIMIT 20000", null)) {
                while (tc.moveToNext()) if (tc.getString(1) != null) threads.put(tc.getString(0), tc.getString(1));
            } catch (Exception ignored) { }
        }
        String sql = "SELECT " + q(p.text) + "," + q(p.time) + "," + (p.thread == null ? "''" : q(p.thread)) + "," + (p.sender == null ? "''" : q(p.sender))
                + "," + (p.msgJson == null ? "''" : q(p.msgJson))
                + " FROM " + q(p.msg.name) + " WHERE " + q(p.time) + " >= ? AND " + q(p.text) + " IS NOT NULL AND " + q(p.text) + " != '' ORDER BY " + q(p.time) + " LIMIT " + limit;
        try (Cursor r = db.rawQuery(sql, new String[]{String.valueOf(fromMs(since, sample))})) {
            while (r.moveToNext()) {
                Row row = new Row();
                row.text = r.getString(0);
                row.time = toMs(r.getLong(1));
                String th = r.getString(2), se = r.getString(3);
                row.thread = th == null ? "" : threads.getOrDefault(th, "");
                if (p.msgJson != null) {   // IG：user_id 欄是帳號本人；真正的發話人在訊息 JSON 裡
                    String owner = se, js = r.getString(4);
                    String from = js == null ? "" : jsonSender(js);
                    String viewer = th == null ? null : viewers.get(th);
                    if (!from.isEmpty()) {
                        if (from.equals(viewer) || (viewer == null && from.equals(owner))) { row.sender = "我"; row.me = true; out.add(row); continue; }
                        se = from;
                    } else se = null;
                }
                String nm = se == null ? null : names.get(se);
                row.sender = nm != null ? nm : (se == null || se.isEmpty() ? "" : "ID…" + se.substring(Math.max(0, se.length() - 4)));
                out.add(row);
            }
        } catch (Exception ignored) { }
        return out;
    }

    /** 從 rows 做成待寄的項目（鍵用「d|套件|時間|內容」；ct 用來跟通知那邊來的同一則對上）。 */
    static List<JSONObject> items(String app, String pkg, List<Row> rows) {
        List<JSONObject> out = new ArrayList<>();
        for (Row r : rows) {
            try {
                String title = !r.thread.isEmpty() ? r.thread : (r.sender.isEmpty() ? app : r.sender);
                String body = r.sender.isEmpty() || r.sender.equals(title) ? r.text : r.sender + "：" + r.text;
                JSONObject o = Mailer.item(app, pkg, r.time, title, body);
                if (o == null) continue;
                o.put("k", "d|" + pkg + "|" + r.time + "|" + Integer.toHexString(r.text.hashCode())).put("ct", Mailer.contentKey(pkg, r.text)).put("src", "db");
                if (!r.thread.isEmpty()) o.put("conv", r.thread);   // 跟通知那邊的同一個群組排在一起
                if (r.me) o.put("me", true);
                if (Chat.isPhotoText(r.text)) o.put("photo", true);
                out.add(o);
            } catch (Exception ignored) { }
        }
        return out;
    }

    /**
     * 讀某個 App 的訊息：列出資料庫、挑最可能有訊息的（每個都試，用第一個猜得到訊息表的），回傳 since 之後的。
     * 讀完刪掉複本。要在背景執行緒呼叫。
     */
    static List<Row> readApp(Context c, String pkg, long since) {
        List<Row> rows = new ArrayList<>();
        try {
            List<Media.Hit> dbs = listDbs(pkg);
            dbs.sort((a, b) -> Long.compare(b.mtime, a.mtime));   // 最近有寫入的先試
            for (Media.Hit h : dbs) {
                String n = h.path.substring(h.path.lastIndexOf('/') + 1);
                if (n.endsWith("-wal") || n.endsWith("-shm") || n.endsWith("-journal") || h.size > 300L * 1024 * 1024) continue;
                if (!(n.contains("direct") || n.contains("msys") || n.contains("message") || n.contains("thread"))) continue;
                File f = copy(c, pkg, h.path);
                if (f == null) continue;
                try (SQLiteDatabase db = SQLiteDatabase.openDatabase(f.getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE)) {   // 開複本；可寫是為了讓 -wal 裡最新的訊息併進來
                    Pick p = pick(tables(db));
                    if (p.msg != null) { rows = read(db, p, since, 2000); break; }
                } catch (Exception ignored) {
                } finally {
                    for (String suf : new String[]{"", "-wal", "-shm", "-journal"}) new File(f.getParentFile(), f.getName() + suf).delete();
                }
            }
        } catch (Exception ignored) { }
        return rows;
    }
}
