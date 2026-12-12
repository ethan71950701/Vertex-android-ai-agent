package com.phoneai.mailer;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * 用 root 讀系統的「通知紀錄」（設定 → 通知 → 進階設定 → 通知紀錄要開著），跟主 App 的 NotifHistory 同一種讀法：
 * 檔案在 /data/system_ce/0/notification_history/history/，格式是 protobuf：最外層欄位 3 是一則通知，裡面 1＝App 套件、
 * 9＝發出時間（毫秒）、10＝標題、11＝內容；有字串表時（最外層欄位 1，裡面欄位 2 是字串），通知的欄位 2 是套件在字串表裡的編號。
 * 用途：通知信被系統關掉、還沒開、或通知被滑掉時漏記的通知，寄信前從這裡補回來。只讀，不改任何系統檔案或設定。
 */
final class NotifHistory {
    private NotifHistory() { }

    static final String DIR = "/data/system_ce/0/notification_history/history";

    /** 讀取結果的狀態：讀到了／系統的通知紀錄沒開／讀不到（沒給 root、資料夾不在）。 */
    static final int OK = 0, OFF = 1, FAILED = 2;

    static final class Entry {
        String pkg = "", title = "", text = "", channelId = "", channelName = "";
        long time;
    }

    static final class Result {
        int state = FAILED;
        final List<Entry> entries = new ArrayList<>();
    }

    private static long[] varint(byte[] b, int i) {
        long r = 0;
        int s = 0;
        while (true) {
            int x = b[i++] & 0xff;
            r |= (long) (x & 0x7f) << s;
            s += 7;
            if (x < 0x80) return new long[]{r, i};
            if (s > 63) throw new IllegalStateException("bad varint");
        }
    }

    /** 解析一個紀錄檔；格式不對的部分略過，不會丟例外。 */
    static List<Entry> parse(byte[] b) {
        List<Entry> out = new ArrayList<>();
        List<String> pool = new ArrayList<>();
        List<byte[]> raw = new ArrayList<>();
        try {
            int i = 0;
            while (i < b.length) {
                long[] k = varint(b, i);
                i = (int) k[1];
                int f = (int) (k[0] >>> 3), w = (int) (k[0] & 7);
                if (w == 0) { i = (int) varint(b, i)[1]; continue; }
                if (w == 1) { i += 8; continue; }
                if (w == 5) { i += 4; continue; }
                if (w != 2) break;
                long[] n = varint(b, i);
                i = (int) n[1];
                int len = (int) n[0];
                if (len < 0 || i + len > b.length) break;
                byte[] sub = java.util.Arrays.copyOfRange(b, i, i + len);
                i += len;
                if (f == 1) pool.addAll(strings(sub, 2));
                else if (f == 3) raw.add(sub);
            }
        } catch (Exception ignored) { }
        for (byte[] r : raw) {
            Entry e = entry(r, pool);
            if (e != null) out.add(e);
        }
        return out;
    }

    private static List<String> strings(byte[] b, int field) {
        List<String> out = new ArrayList<>();
        try {
            int i = 0;
            while (i < b.length) {
                long[] k = varint(b, i);
                i = (int) k[1];
                int f = (int) (k[0] >>> 3), w = (int) (k[0] & 7);
                if (w == 0) { i = (int) varint(b, i)[1]; continue; }
                if (w == 1) { i += 8; continue; }
                if (w == 5) { i += 4; continue; }
                if (w != 2) break;
                long[] n = varint(b, i);
                i = (int) n[1];
                int len = (int) n[0];
                if (len < 0 || i + len > b.length) break;
                if (f == field) out.add(new String(b, i, len, StandardCharsets.UTF_8));
                i += len;
            }
        } catch (Exception ignored) { }
        return out;
    }

    private static Entry entry(byte[] b, List<String> pool) {
        Entry e = new Entry();
        try {
            int i = 0;
            while (i < b.length) {
                long[] k = varint(b, i);
                i = (int) k[1];
                int f = (int) (k[0] >>> 3), w = (int) (k[0] & 7);
                if (w == 0) {
                    long[] v = varint(b, i);
                    i = (int) v[1];
                    if (f == 9) e.time = v[0];
                    else if (f == 2 && e.pkg.isEmpty() && v[0] >= 1 && v[0] <= pool.size()) e.pkg = pool.get((int) v[0] - 1);   // 系統存的是「位置＋1」（0 代表沒填），直接拿會對到字母順序的下一個 App
                    else if (f == 4 && e.channelName.isEmpty() && v[0] >= 1 && v[0] <= pool.size()) e.channelName = pool.get((int) v[0] - 1);   // 通知管道名稱、ID 也一樣存位置＋1
                    else if (f == 6 && e.channelId.isEmpty() && v[0] >= 1 && v[0] <= pool.size()) e.channelId = pool.get((int) v[0] - 1);
                    continue;
                }
                if (w == 1) { i += 8; continue; }
                if (w == 5) { i += 4; continue; }
                if (w != 2) break;
                long[] n = varint(b, i);
                i = (int) n[1];
                int len = (int) n[0];
                if (len < 0 || i + len > b.length) break;
                if (f == 1 || f == 3 || f == 5 || f == 10 || f == 11) {
                    String s = new String(b, i, len, StandardCharsets.UTF_8);
                    if (f == 1) e.pkg = s; else if (f == 3) e.channelName = s; else if (f == 5) e.channelId = s; else if (f == 10) e.title = s; else e.text = s;
                }
                i += len;
            }
        } catch (Exception ignored) { }
        return e.pkg.isEmpty() || e.time <= 0 ? null : e;
    }

    /**
     * su 指令的輸出：第一行「S:」後面是系統設定 notification_history_enabled 的值（1＝開著），
     * 之後每個紀錄檔兩行：「F:檔名」與檔案內容的 base64（一次 su 讀完全部，不用每個檔案各叫一次）。
     */
    static Result parseDump(String out) {
        Result r = new Result();
        if (out == null) return r;
        boolean on = false, sawSetting = false, sawDir = false;
        String name = null;
        for (String line : out.split("\n")) {
            line = line.trim();
            if (line.startsWith("S:")) { sawSetting = true; on = line.substring(2).trim().equals("1"); continue; }
            if (line.equals("D:1")) { sawDir = true; continue; }
            if (line.startsWith("F:")) { name = line.substring(2).trim(); continue; }
            if (name == null || line.isEmpty()) continue;
            String base = name.substring(name.lastIndexOf('/') + 1);
            name = null;
            if (!base.matches("\\d{10,16}")) continue;   // 紀錄檔的檔名是日期的毫秒數；其他檔案不讀
            try { r.entries.addAll(parse(Base64.getDecoder().decode(line))); } catch (Exception ignored) { }
        }
        if (!sawSetting) return r;   // su 沒成功（沒給 root）
        if (!on) { r.state = OFF; return r; }
        r.state = sawDir ? OK : FAILED;
        return r;
    }

    private static final String CMD =
            "echo S:$(settings get secure notification_history_enabled 2>/dev/null); "
            + "if [ -d " + DIR + " ]; then echo D:1; for f in " + DIR + "/*; do [ -f \"$f\" ] || continue; echo \"F:$f\"; base64 -w 0 \"$f\"; echo; done; fi; true";

    /** 用 root 讀全部紀錄檔。要在背景執行緒呼叫；最多等 20 秒（例如 root 管理程式在等你按允許）。 */
    static Result read() {
        Process p = null;
        try {
            p = new ProcessBuilder("su", "-c", CMD).redirectErrorStream(false).start();
            try { p.getOutputStream().close(); } catch (Exception ignored) { }
            final Process proc = p;
            Thread dog = new Thread(() -> {
                try { if (!proc.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)) proc.destroy(); } catch (Exception ignored) { }
            }, "mailer-hist-timeout");
            dog.setDaemon(true);
            dog.start();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            try (InputStream in = p.getInputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            }
            return parseDump(new String(bo.toByteArray(), StandardCharsets.UTF_8));
        } catch (Exception e) {
            if (p != null) p.destroy();
            return new Result();
        }
    }

    /** 判斷「同一則通知」用的鍵：套件＋發出時間＋原始標題。通知存取與通知紀錄記的發出時間是同一個，兩邊來的同一則會對上。 */
    static String key(String pkg, long time, String rawTitle) {
        return (pkg == null ? "" : pkg) + "|" + time + "|" + Integer.toHexString((rawTitle == null ? "" : rawTitle).hashCode());
    }
}
