package com.phoneai.overlay;

import java.io.File;
import java.io.OutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

/**
 * 傳整個資料夾（純 Java，不依賴 Android，可單元測試）。做法是「逐檔傳」：沿用原本單檔的傳送／取回（加密、校驗碼、斷線續傳都一樣），
 * 只是先把資料夾展開成清單，再一個一個傳，並在對方那邊照原本的目錄結構放好。
 * 不打包成 zip：zip 要先在手機上多寫一份（空間加倍）、傳到一半斷掉要整包重來、對方還要能解壓並擋掉壓縮檔裡的 ../ 路徑。
 *
 * 送出（我 → 對方的收件匣）：先 /v1/mkdir?fresh=1 在對方收件匣開一個不重名的頂層資料夾（同名已存在就變「名稱 (1)」），
 * 再為每個子資料夾（含空資料夾）呼叫 /v1/mkdir，每個檔案用 /v1/put 帶 dir＝它所在的子資料夾。舊版對方沒有 /v1/mkdir（回 404），直接說要先更新，不會把檔案全攤平在收件匣。
 * 取回（對方 → 我的 下載/PhoneAI）：用 /v1/list 分頁一層一層列出來，再逐檔 /v1/file；只用到舊端點，所以舊版手機與電腦版也能取。
 * 速度：小檔案（&lt; RESUMABLE_MIN）每個各連一次線會很慢，所以串成一條連線一批一批送／收（/v1/packput、/v1/pack：同樣加密，邊讀邊寫，不產生暫存的 zip 檔、不多佔空間、不用壓縮——
 * 照片影片本來就壓過）；大檔案仍單獨傳（可續傳、有整檔校驗）。對方是舊版（沒有打包端點）就自動改回逐檔。
 * 路徑安全：對方給的名稱一律只取最後一段，去掉 .、..、斜線、控制字元，再確認真實路徑沒有跑出目的資料夾；伺服器那邊（inboxSubdir）也一樣檢查。
 */
final class FolderTransfer {
    private FolderTransfer() { }

    static final int MAX_DEPTH = 32;          // 子資料夾最多幾層（也擋住 Windows 的目錄連結繞圈）
    static final int MAX_ITEMS = 20000;       // 一次最多幾個項目（檔案＋資料夾）
    static final int MAX_LISTED = 5000;       // 對方列一個資料夾最多回這麼多項（TransferServer.LIST_CAP、電腦版 LIST_CAP）
    static final long RESUMABLE_MIN = 4L * 1024 * 1024;   // 這麼大以上的檔案才用可續傳的方式（小檔案多問一次斷點反而慢）
    static final String OLD_PEER = "對方的 App 版本太舊，不支援收整個資料夾，請先更新對方的 App（或電腦版）";

    /** 一個項目。rel＝相對頂層資料夾的路徑（用 / 分隔，已清理過），dir＝是不是資料夾，src＝本機的絕對路徑或對方的路徑。 */
    static final class Item {
        final String rel, src;
        final boolean dir;
        final long size;
        Item(String rel, boolean dir, long size, String src) { this.rel = rel; this.dir = dir; this.size = size; this.src = src; }
    }

    static final class Plan {
        String name = "";                          // 頂層資料夾的名稱
        String src = "";                           // 對方那邊的資料夾路徑（取回用）
        final List<Item> items = new ArrayList<>(); // 父資料夾一定排在它裡面的東西前面
        long bytes;
        int files, dirs;

        void add(Item it) throws IOException {
            if (items.size() >= MAX_ITEMS) throw new IOException("資料夾裡的東西太多（超過 " + MAX_ITEMS + " 個），請分批傳");
            items.add(it);
            if (it.dir) dirs++;
            else { files++; bytes += it.size; }
        }
    }

    /** 進度：name＝現在這個檔案，index／count＝第幾個／共幾個檔案，done／total＝整個資料夾的位元組。 */
    interface Tick { void on(String name, int index, int count, long done, long total); }

    // ---------- 名稱與路徑 ----------

    /** 一段名稱可以用嗎：不能是空的、.、..，不能有斜線、反斜線、控制字元，長度合理。 */
    static boolean safeName(String s) {
        if (s == null || s.isEmpty() || s.equals(".") || s.equals("..") || s.length() > 255) return false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '/' || ch == '\\' || ch < 0x20 || ch == 0x7f) return false;
        }
        return true;
    }

    /** 對方列出來的路徑只取最後一段當名稱；Windows 不能用的字元換成 _。不能用（.、..、空的）回 null。 */
    static String cleanName(String remotePath) {
        if (remotePath == null) return null;
        String p = remotePath.replace('\\', '/');
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        String s = p.substring(p.lastIndexOf('/') + 1);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            b.append(ch < 0x20 || ch == 0x7f || "<>:\"|?*".indexOf(ch) >= 0 ? '_' : ch);
        }
        String r = b.toString().trim();
        if (r.length() > 255) r = r.substring(0, 255);
        return safeName(r) ? r : null;
    }

    /** 收件匣底下的子資料夾 dir（「A/B」這種相對路徑）。空的回收件匣本身；有不合法的段、太深，或真實路徑跑出收件匣就回 null。 */
    static File inboxSubdir(File inbox, String dir) {
        if (dir == null || dir.isEmpty()) return inbox;
        if (dir.length() > 4096) return null;
        String[] segs = dir.split("/", -1);
        if (segs.length > MAX_DEPTH + 1) return null;
        File f = inbox;
        for (String s : segs) {
            if (!safeName(s)) return null;
            f = new File(f, s);
        }
        return inside(inbox, f) ? f : null;
    }

    /** f 的真實路徑在 top 之內（不含 top 本身）。 */
    static boolean inside(File top, File f) {
        try {
            String t = top.getCanonicalPath(), p = f.getCanonicalPath();
            return p.startsWith(t + File.separator);
        } catch (IOException e) {
            return false;
        }
    }

    /** parent 底下不重名的資料夾名稱：「名稱」已經有了就用「名稱 (1)」。 */
    static File uniqueDir(File parent, String name) {
        File f = new File(parent, name);
        if (!f.exists()) return f;
        for (int i = 1; i < 1000; i++) {
            f = new File(parent, name + " (" + i + ")");
            if (!f.exists()) return f;
        }
        return new File(parent, name + "-" + System.currentTimeMillis());
    }

    /** 檔案的不重名版本（給取回時名稱清理後撞名用）。 */
    static File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name, ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            f = new File(dir, stem + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
        return new File(dir, stem + "-" + System.currentTimeMillis() + ext);
    }

    // ---------- 展開成清單 ----------

    /** 本機資料夾：遞迴列出（不跟符號連結，讀不到的項目略過）。 */
    static Plan scanLocal(File top) throws IOException {
        if (!top.isDirectory()) throw new IOException("不是資料夾：" + top.getName());
        Plan p = new Plan();
        p.name = top.getName();
        walkLocal(p, top, "", 0);
        return p;
    }

    private static void walkLocal(Plan p, File dir, String prefix, int depth) throws IOException {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        java.util.Arrays.sort(kids, (x, y) -> x.getName().compareToIgnoreCase(y.getName()));
        List<File> subdirs = new ArrayList<>();
        for (File k : kids) {
            BasicFileAttributes a;
            try {
                a = Files.readAttributes(k.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (IOException | RuntimeException e) {
                continue;
            }
            if (a.isSymbolicLink() || !safeName(k.getName())) continue;
            String rel = prefix + k.getName();
            if (a.isDirectory()) {
                if (depth + 1 > MAX_DEPTH) throw new IOException("資料夾太深（超過 " + MAX_DEPTH + " 層）：" + rel);
                p.add(new Item(rel, true, 0, k.getAbsolutePath()));
                subdirs.add(k);
            } else if (a.isRegularFile()) {
                p.add(new Item(rel, false, a.size(), k.getAbsolutePath()));
            }
        }
        for (File d : subdirs) walkLocal(p, d, prefix + d.getName() + "/", depth + 1);
    }

    /** 對方的資料夾：用 /v1/list 分頁一層一層列（舊版對方一次回完整份也可以）。 */
    static Plan scanRemote(BrowseLoader.Source src, String remoteDir) throws IOException {
        String name = cleanName(remoteDir);
        if (name == null) throw new IOException("這個資料夾不能整個取回：" + remoteDir);
        Plan p = new Plan();
        p.name = name;
        p.src = remoteDir;
        walkRemote(p, src, remoteDir, "", 0);
        return p;
    }

    private static void walkRemote(Plan p, BrowseLoader.Source src, String remoteDir, String prefix, int depth) throws IOException {
        List<String[]> rows = BrowseLoader.loadAll(src, remoteDir, (r, loaded, total) -> true);
        if (rows == null) return;
        if (rows.size() >= MAX_LISTED) throw new IOException("「" + (prefix.isEmpty() ? p.name : prefix) + "」裡的項目太多（" + MAX_LISTED + " 個以上），對方一次列不完，請分批傳");
        java.util.Set<String> used = new java.util.HashSet<>();
        List<String[]> subdirs = new ArrayList<>();
        for (String[] r : rows) {   // {類型, 大小, 路徑, 時間}
            String n = cleanName(r[2]);
            if (n == null) continue;
            String key = n.toLowerCase(java.util.Locale.ROOT);
            if (!used.add(key)) continue;   // 清理後撞名（或對方回了重複的）：只取第一個
            boolean d = "D".equals(r[0]);
            long size = 0;
            try { size = Long.parseLong(r[1]); } catch (NumberFormatException ignored) { }
            String rel = prefix + n;
            if (d) {
                if (depth + 1 > MAX_DEPTH) throw new IOException("資料夾太深（超過 " + MAX_DEPTH + " 層）：" + rel);
                p.add(new Item(rel, true, 0, r[2]));
                subdirs.add(new String[]{r[2], rel});
            } else {
                p.add(new Item(rel, false, size, r[2]));
            }
        }
        for (String[] d : subdirs) walkRemote(p, src, d[0], d[1] + "/", depth + 1);
    }

    // ---------- 送出與取回 ----------

    /** 結果：to＝存成的頂層資料夾名稱（對方收件匣裡的、或本機的完整路徑），files／bytes＝傳了多少。 */
    static final class Result {
        String to;
        int files, dirs;
        long bytes;
    }

    static final int PACK_MAX_FILES = 2000;                 // 一批最多幾個小檔案
    static final long PACK_MAX_BYTES = 64L * 1024 * 1024;   // 一批最多多少位元組（斷線最多重來這麼多）

    private static String dirOf(String rel) {
        int s = rel.lastIndexOf('/');
        return s < 0 ? "" : rel.substring(0, s);
    }

    private static String baseOf(String rel) { return rel.substring(rel.lastIndexOf('/') + 1); }

    /**
     * 把本機資料夾整個送到對方的收件匣。小檔案（&lt; RESUMABLE_MIN）串成一條連線一批一批送（每個檔案各連一次線會很慢），
     * 大檔案照舊單獨送（可續傳）。對方是舊版（沒有打包端點）就全部改回逐檔送。
     */
    static Result send(TransferClient cl, Plan plan, Tick tick) throws IOException {
        long[] v = cl.space();
        if (v != null) {   // 先一次看完：最大的那個檔案對方收不收、全部加起來放不放得下（不要傳到一半才發現）
            long biggest = 0;
            for (Item it : plan.items) if (!it.dir) biggest = Math.max(biggest, it.size);
            String why = SpaceCheck.problem(biggest, Long.MAX_VALUE / 2, 0, v[2]);
            if (why == null) why = SpaceCheck.problem(plan.bytes, v[0], v[1], Long.MAX_VALUE);
            if (why != null) throw new IOException(why);
        }
        Result res = new Result();
        String want = plan.name.replaceFirst("^\\.+", "");   // 對方收件匣的頂層不收「.」開頭的名稱（那是半成品用的）
        final String top = cl.mkdir(want.isEmpty() ? "folder" : want, true);
        res.to = top;
        for (Item it : plan.items) if (it.dir) { cl.mkdir(top + "/" + it.rel, false); res.dirs++; }   // 空資料夾也要建；先全部建好，檔案才有地方放
        final long[] before = {0};
        final int[] index = {0};
        List<Item> small = new ArrayList<>(), big = new ArrayList<>();
        for (Item it : plan.items) if (!it.dir) (it.size < RESUMABLE_MIN ? small : big).add(it);
        boolean packOk = true;
        for (int i = 0; i < small.size() && packOk; ) {   // 一批一批打包送
            List<TransferClient.PackItem> batch = new ArrayList<>();
            long bytes = 0;
            int from = i;
            while (i < small.size() && batch.size() < PACK_MAX_FILES && (batch.isEmpty() || bytes + small.get(i).size <= PACK_MAX_BYTES)) {
                final File f = new File(small.get(i).src);
                batch.add(new TransferClient.PackItem(small.get(i).rel, small.get(i).size, () -> new FileInputStream(f)));
                bytes += small.get(i).size;
                i++;
            }
            final int base = index[0], first = from;
            final long b0 = before[0];
            final int[] cursor = {first};
            try {
                cl.putPack(top, batch, bytes, (rel, d) -> {
                    while (cursor[0] < small.size() - 1 && !small.get(cursor[0]).rel.equals(rel)) cursor[0]++;   // 檔案是依序送的，游標只往前
                    if (tick != null) tick.on(rel, base + (cursor[0] - first) + 1, plan.files, b0 + d, plan.bytes);
                });
            } catch (IOException e) {
                if (!FolderTransfer.OLD_PEER.equals(e.getMessage()) || res.files > 0) throw e;
                packOk = false;
                i = 0;   // 對方是舊版：全部逐檔送（第一批就被拒絕，什麼都還沒送出）
                break;
            }
            index[0] += batch.size();
            before[0] += bytes;
            res.files += batch.size();
            res.bytes += bytes;
        }
        List<Item> single = new ArrayList<>(big);
        if (!packOk) single.addAll(0, small);
        for (Item it : single) {
            index[0]++;
            final int idx = index[0];
            final String name = baseOf(it.rel), dir = top + (dirOf(it.rel).isEmpty() ? "" : "/" + dirOf(it.rel));
            final File f = new File(it.src);
            if (tick != null) tick.on(it.rel, idx, plan.files, before[0], plan.bytes);
            final long b0 = before[0];
            TransferClient.Progress cb = (d, t) -> { if (tick != null) tick.on(it.rel, idx, plan.files, b0 + d, plan.bytes); };
            if (it.size >= RESUMABLE_MIN) cl.putResumable(() -> new FileInputStream(f), f.length(), name, dir, cb);
            else cl.putTo(new FileInputStream(f), f.length(), name, dir, false, cb);
            before[0] += it.size;
            res.files++;
            res.bytes += it.size;
        }
        return res;
    }

    /** 從對方取回整個資料夾，放在 destParent 底下（頂層名稱不重複）。小檔案一條連線收完，大檔案（或打包漏掉的）再逐檔取。 */
    static Result fetch(TransferClient cl, Plan plan, File destParent, Tick tick) throws IOException {
        if (!destParent.isDirectory() && !destParent.mkdirs()) throw new IOException("無法建立 " + destParent.getName());
        final File top = uniqueDir(destParent, plan.name);
        if (!top.mkdirs()) throw new IOException("無法建立資料夾 " + top.getName());
        if (!inside(destParent, top)) throw new IOException("資料夾位置不對：" + top.getName());
        final Result res = new Result();
        res.to = top.getAbsolutePath();
        for (Item it : plan.items) {
            if (!it.dir) continue;
            File d = new File(top, it.rel);
            if (!inside(top, d)) throw new IOException("路徑不安全，已略過整個資料夾：" + it.rel);
            if (!d.isDirectory() && !d.mkdirs()) throw new IOException("無法建立資料夾 " + it.rel);
            res.dirs++;
        }
        final java.util.Map<String, Item> want = new java.util.HashMap<>();   // 打包只收清單裡的小檔案（對方亂塞別的東西一律丟掉）
        for (Item it : plan.items) if (!it.dir && it.size < RESUMABLE_MIN) want.put(it.rel, it);
        final java.util.Set<String> got = new java.util.HashSet<>();
        final long[] before = {0};
        final int[] index = {0};
        if (!want.isEmpty()) {
            try {
                cl.getPack(plan.src, RESUMABLE_MIN, new TransferClient.PackSink() {
                    File tmp, target;
                    String cur;
                    public OutputStream open(String rel, long size) throws IOException {
                        Item it = want.get(rel);
                        cur = rel;
                        if (it == null || got.contains(rel) || it.size != size) { tmp = null; return null; }
                        target = new File(top, rel);
                        if (!inside(top, target)) { tmp = null; return null; }
                        tmp = new File(target.getParentFile(), "." + target.getName() + ".part");
                        if (tick != null) tick.on(rel, index[0] + 1, plan.files, before[0], plan.bytes);
                        return new java.io.FileOutputStream(tmp);
                    }
                    public void progress(String rel, long bytes) { if (tick != null && tmp != null) tick.on(rel, index[0] + 1, plan.files, before[0] + bytes, plan.bytes); }
                    public void done(String rel, long size) {
                        if (tmp == null) return;
                        File dest = target.exists() ? uniqueFile(target.getParentFile(), target.getName()) : target;
                        if (tmp.renameTo(dest)) { got.add(rel); index[0]++; before[0] += size; res.files++; res.bytes += size; }
                        else tmp.delete();
                        tmp = null;
                    }
                });
            } catch (IOException e) {
                // 打包失敗（舊版對方沒有這個端點、或中途斷線）：已收完的留著，其餘改成逐檔取（逐檔取連不上會丟真正的原因）
            }
        }
        for (Item it : plan.items) {
            if (it.dir || got.contains(it.rel)) continue;
            File target = new File(top, it.rel);
            if (!inside(top, target)) throw new IOException("路徑不安全，已略過整個資料夾：" + it.rel);
            index[0]++;
            final int idx = index[0];
            File parent = target.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            if (target.exists()) target = uniqueFile(parent, target.getName());
            final long b0 = before[0];
            if (tick != null) tick.on(it.rel, idx, plan.files, b0, plan.bytes);
            long n = cl.download(it.src, target, (d, t) -> { if (tick != null) tick.on(it.rel, idx, plan.files, b0 + d, plan.bytes); });
            before[0] += n;
            res.files++;
            res.bytes += n;
        }
        return res;
    }
}
