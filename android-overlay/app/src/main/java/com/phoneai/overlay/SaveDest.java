package com.phoneai.overlay;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 互傳收檔位置：自訂收件匣的路徑整理、「每次都詢問」要問的項目怎麼分批、把收到的東西搬到使用者選的資料夾。
 * 純邏輯（只用 java.io），可單元測試；電腦版 windows-transfer/phoneai_transfer/savedest.py 規則相同。
 */
final class SaveDest {
    private SaveDest() { }

    /** 同一台裝置這麼久沒有新的收檔動靜，才當作「這一批收完了」再問（傳整個資料夾是很多個請求組成的）。 */
    static final long QUIET_MS = 3000;

    /**
     * 使用者選的收件匣（相對於儲存空間根目錄，用 / 分隔）整理成固定格式；不能用回 null。
     * 接受「/sdcard/…」「/storage/emulated/0/…」開頭；不能是根目錄本身、不能有「.」「..」、不能在 Android/ 底下（別的 App 的私有資料）。
     */
    static String cleanRel(String rel) {
        if (rel == null) return null;
        String r = rel.trim().replace('\\', '/');
        for (String pre : new String[]{"/storage/emulated/0", "/sdcard"}) {
            if (r.equals(pre) || r.startsWith(pre + "/")) { r = r.substring(pre.length()); break; }
        }
        List<String> segs = new ArrayList<>();
        for (String s : r.split("/")) {
            if (s.isEmpty()) continue;
            if (!FolderTransfer.safeName(s)) return null;
            segs.add(s);
        }
        if (segs.isEmpty() || segs.size() > 32) return null;
        if (segs.get(0).equalsIgnoreCase("Android")) return null;
        return String.join("/", segs);
    }

    /** 收到的 f 在收件匣裡屬於哪個頂層項目（檔案本身，或傳整個資料夾時的頂層資料夾）；不在收件匣裡回 null。只看路徑，不碰檔案系統。 */
    static File topItem(File inbox, File f) {
        if (inbox == null || f == null) return null;
        String root = inbox.getAbsolutePath(), p = f.getAbsolutePath();
        while (root.endsWith(File.separator) && root.length() > 1) root = root.substring(0, root.length() - 1);
        if (!p.startsWith(root + File.separator)) return null;
        String rest = p.substring(root.length() + 1);
        int slash = rest.indexOf(File.separatorChar);
        String first = slash < 0 ? rest : rest.substring(0, slash);
        if (first.isEmpty() || first.equals(".") || first.equals("..")) return null;
        return new File(root, first);
    }

    /** 資料夾選擇器要列出的子資料夾：不含隱藏的（「.」開頭）；在儲存空間根目錄時也不列 Android。依名稱排序（不分大小寫）。 */
    static List<String> subfolders(File dir, boolean atRoot) {
        List<String> out = new ArrayList<>();
        File[] kids = dir == null ? null : dir.listFiles();
        if (kids == null) return out;
        for (File k : kids) {
            String n = k.getName();
            if (!k.isDirectory() || n.startsWith(".")) continue;
            if (atRoot && n.equalsIgnoreCase("Android")) continue;
            out.add(n);
        }
        out.sort((a, b) -> {
            int c = a.toLowerCase(Locale.ROOT).compareTo(b.toLowerCase(Locale.ROOT));
            return c != 0 ? c : a.compareTo(b);
        });
        return out;
    }

    /** 把同一台裝置連續收到的項目收成一批：有收檔進度就延後，安靜 quietMs 之後 due() 才交出來（一批只問一次）。執行緒安全。 */
    static final class AskBatcher {
        final long quietMs;
        private final Map<String, List<File>> items = new LinkedHashMap<>();
        private final Map<String, Long> last = new LinkedHashMap<>();

        AskBatcher(long quietMs) { this.quietMs = quietMs; }

        synchronized void add(String peerId, File item, long now) {
            if (item == null) return;
            List<File> l = items.get(peerId);
            if (l == null) { l = new ArrayList<>(); items.put(peerId, l); }
            if (!l.contains(item)) l.add(item);
            last.put(peerId, now);
        }

        /** 還在收（進度更新）：這台的一批先不要問。 */
        synchronized void touch(String peerId, long now) {
            if (items.containsKey(peerId)) last.put(peerId, now);
        }

        synchronized boolean pending() { return !items.isEmpty(); }

        /** 已經安靜夠久的批次（裝置 id → 項目），並從等待清單拿掉。 */
        synchronized Map<String, List<File>> due(long now) {
            Map<String, List<File>> out = new LinkedHashMap<>();
            for (String id : new ArrayList<>(items.keySet())) {
                Long t = last.get(id);
                if (t == null || now - t >= quietMs) {
                    out.put(id, items.remove(id));
                    last.remove(id);
                }
            }
            return out;
        }
    }

    /** 把檔案或資料夾 src 搬進 destDir；同名已存在就用「名稱 (1)」。回傳搬過去後的位置（本來就在那裡就原樣回傳）。 */
    static File moveInto(File src, File destDir) throws IOException {
        if (src == null || !src.exists()) throw new IOException("找不到：" + (src == null ? "" : src.getName()));
        if (!destDir.isDirectory() && !destDir.mkdirs()) throw new IOException("無法建立資料夾：" + destDir.getName());
        File parent = src.getAbsoluteFile().getParentFile();
        if (parent != null && parent.getCanonicalFile().equals(destDir.getCanonicalFile())) return src;
        if (src.isDirectory()) {
            String s = src.getCanonicalPath(), d = destDir.getCanonicalPath();
            if (d.equals(s) || d.startsWith(s + File.separator)) throw new IOException("不能把資料夾搬進它自己裡面");
        }
        File dest = src.isDirectory() ? FolderTransfer.uniqueDir(destDir, src.getName()) : FolderTransfer.uniqueFile(destDir, src.getName());
        if (src.renameTo(dest)) return dest;
        copyTree(src, dest);   // 不同的儲存空間（例如記憶卡）不能直接改名：複製完再刪掉原本的
        deleteTree(src);
        return dest;
    }

    private static void copyTree(File src, File dest) throws IOException {
        if (src.isDirectory()) {
            if (!dest.mkdirs() && !dest.isDirectory()) throw new IOException("無法建立資料夾：" + dest.getName());
            File[] kids = src.listFiles();
            if (kids != null) for (File k : kids) copyTree(k, new File(dest, k.getName()));
            return;
        }
        try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        if (dest.length() != src.length()) throw new IOException("複製不完整：" + src.getName());
    }

    private static void deleteTree(File f) {
        File[] kids = f.isDirectory() ? f.listFiles() : null;
        if (kids != null) for (File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
