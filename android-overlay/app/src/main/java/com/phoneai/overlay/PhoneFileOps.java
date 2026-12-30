package com.phoneai.overlay;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 動手機檔案（MCP 的 move_file、copy_file、create_folder、write_file、append_file、overwrite_file、delete_file）。純 Java，可單元測試。
 * 先 plan（檢查路徑、算出目的地，還沒動檔案）→ RemoteControl 拿去問使用者 → 同意才 run。
 * 範圍跟讀檔一樣（PhoneFiles.resolve：只准共用儲存空間、敏感檔不碰），另外：
 * ① 整個 Android/ 不能動 ② DCIM、Download 這類系統資料夾本身不能搬走或刪掉（裡面的可以）
 * ③ 從不蓋掉已有的檔案；刪除和覆寫都是把舊的搬到 Vertex_Trash，救得回來，這裡沒有真正刪除使用者檔案的動作。
 */
final class PhoneFileOps {
    private PhoneFileOps() { }

    static final String TRASH = "Vertex_Trash";
    static final int MAX_WRITE = 60000;
    static final int MAX_COPY_FILES = 2000;
    static final long MAX_COPY_BYTES = 2L << 30;
    private static final long SPARE = 50L << 20;
    private static final Set<String> SYSTEM_DIRS = new HashSet<>(Arrays.asList("dcim", "download", "documents", "pictures", "movies", "music",
            "podcasts", "ringtones", "alarms", "notifications", "audiobooks", "recordings", "screenshots", TRASH.toLowerCase(Locale.ROOT)));

    static boolean handles(String name) {
        switch (name) {
            case "move_file": case "copy_file": case "create_folder": case "write_file": case "append_file": case "overwrite_file": case "delete_file": return true;
            default: return false;
        }
    }

    /** 三個寫檔工具各管一種權限，做法共用 write_file 的 plan。 */
    static String opOf(String tool) { return tool.equals("append_file") || tool.equals("overwrite_file") ? "write_file" : tool; }

    static String modeOf(String tool) { return tool.equals("append_file") ? "append" : tool.equals("overwrite_file") ? "overwrite" : "create"; }

    /** 準備好要做的事；error 有值就不能做。 */
    static final class Plan {
        final File root;
        final String op, error;
        File src, dst;          // delete 只有 src；create_folder／write_file 只有 dst
        String text;
        boolean append, replaces;   // replaces＝會換掉已有的檔案（舊的進垃圾桶）
        Plan(File root, String op, String error) { this.root = root; this.op = op; this.error = error; }

        /** 搬移的目的地在垃圾桶裡：等於刪除。 */
        boolean toTrash() {
            if (!"move_file".equals(op) || dst == null) return false;
            try { return inTrash(root, dst); } catch (IOException e) { return true; }
        }
    }

    static final class Done {
        final String text; final boolean error;
        final File[] touched;   // 要叫系統媒體庫重新掃描的檔案
        Done(String text, boolean error, File... touched) { this.text = text; this.error = error; this.touched = touched; }
    }

    private static Done fail(String why) { return new Done("Error: " + why, true); }

    private static final class Refused extends Exception { Refused(String m) { super(m); } }

    /** from／to 給搬移與複製；path 給其他。mode：create（預設）、append、overwrite。 */
    static Plan plan(File root, String op, String from, String to, String path, String text, String mode) {
        try {
            Plan p = new Plan(root, op, null);
            switch (op) {
                case "move_file": case "copy_file": {
                    boolean move = op.equals("move_file");
                    p.src = existing(root, from, move);
                    p.dst = target(root, p.src, to);
                    if (p.dst.getPath().equals(p.src.getPath())) throw new Refused("it is already there");
                    if (inside(p.src, p.dst)) throw new Refused("a folder can't be put inside itself");
                    if (p.dst.exists() && !(move && same(p.src, p.dst))) throw new Refused("something already exists at " + PhoneFiles.shown(root, p.dst) + ". Nothing is ever overwritten; choose another name");
                    return p;
                }
                case "create_folder":
                    p.dst = place(root, path);
                    if (p.dst.exists()) throw new Refused("already exists: " + PhoneFiles.shown(root, p.dst));
                    return p;
                case "write_file": {
                    p.dst = place(root, path);
                    p.text = text;
                    p.append = "append".equals(mode);
                    if (path.trim().endsWith("/") || p.dst.isDirectory()) throw new Refused("path must be a file, not a folder");
                    if (!p.dst.exists()) {
                        if (!"create".equals(mode)) throw new Refused("not found: " + PhoneFiles.shown(root, p.dst) + ". Use write_file to create a new file");
                        return p;
                    }
                    if (p.append) { checkAppend(root, p.dst); return p; }
                    if (!"overwrite".equals(mode)) throw new Refused("the file already exists: " + PhoneFiles.shown(root, p.dst) + ". Use append_file or overwrite_file, or another name");
                    checkText(root, p.dst);
                    p.replaces = true;
                    return p;
                }
                case "delete_file":
                    p.src = existing(root, path, true);
                    if (inTrash(root, p.src)) throw new Refused("it is already in " + TRASH + ". Only the user can empty that folder");
                    return p;
                default:
                    throw new Refused("unknown operation");
            }
        } catch (Refused e) {
            return new Plan(root, op, e.getMessage());
        } catch (IOException e) {
            return new Plan(root, op, "can't check this path (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** 使用者同意之後才呼叫。等同意的時候檔案可能變了，所以會再檢查一次。 */
    static synchronized Done run(Plan p) {
        if (p.error != null) return fail(p.error);
        try {
            if (p.src != null && !p.src.exists()) return fail("not found any more: " + PhoneFiles.shown(p.root, p.src));
            switch (p.op) {
                case "move_file":
                    if (p.dst.exists() && !same(p.src, p.dst)) return fail("something already exists at " + PhoneFiles.shown(p.root, p.dst));
                    parent(p.dst);
                    Files.move(p.src.toPath(), p.dst.toPath());
                    return new Done("Moved " + PhoneFiles.shown(p.root, p.src) + " to " + PhoneFiles.shown(p.root, p.dst), false, p.src, p.dst);
                case "copy_file":
                    return copy(p);
                case "create_folder":
                    if (!p.dst.mkdirs() && !p.dst.isDirectory()) return fail("the folder could not be created");
                    return new Done("Created folder " + PhoneFiles.shown(p.root, p.dst), false);
                case "write_file":
                    return write(p);
                case "delete_file": {
                    File t = trash(p.root, p.src);
                    return new Done("Moved " + PhoneFiles.shown(p.root, p.src) + " to the recycle folder: " + PhoneFiles.shown(p.root, t)
                            + ". To restore it, move it back with move_file. Space is freed only when the user empties " + TRASH + ".", false, p.src, t);
                }
                default:
                    return fail("unknown operation");
            }
        } catch (IOException | SecurityException e) {
            return fail("the phone could not do this (" + e.getClass().getSimpleName() + ")");
        }
    }

    // ---------- 檢查 ----------

    private static String rel(File root, File f) throws IOException {
        String rp = root.getCanonicalPath(), fp = f.getPath();
        return fp.equals(rp) ? "" : fp.substring(rp.length() + 1);
    }

    private static File resolve(File root, String path) throws Refused, IOException {
        PhoneFiles.Resolved r = PhoneFiles.resolve(root, path);
        if (r.error != null) throw new Refused(r.error);
        String low = rel(root, r.file).toLowerCase(Locale.ROOT);
        if (low.equals("android") || low.startsWith("android/")) throw new Refused("the Android folder belongs to other apps and can't be changed");
        return r.file;
    }

    /** 已經存在的檔案或資料夾。takeAway＝會從原位拿走：系統資料夾本身不行。 */
    private static File existing(File root, String path, boolean takeAway) throws Refused, IOException {
        File f = resolve(root, path);
        String rel = rel(root, f);
        if (rel.isEmpty()) throw new Refused("the whole storage can't be used here; name a file or folder");
        if (!f.exists()) throw new Refused("not found: " + PhoneFiles.shown(root, f) + ". Use list_files or find_files to find it");
        if (takeAway && SYSTEM_DIRS.contains(rel.toLowerCase(Locale.ROOT))) throw new Refused(rel + " is a system folder. Work on the items inside it instead");
        return f;
    }

    /** 要新建的位置：每一層名字都要是手機存得下的檔名。 */
    private static File place(File root, String path) throws Refused, IOException {
        File f = resolve(root, path);
        String rel = rel(root, f);
        if (rel.isEmpty()) throw new Refused("path is empty");
        for (String s : rel.split("/")) {
            if (s.getBytes(StandardCharsets.UTF_8).length > 240) throw new Refused("a name is too long");
            if (!s.equals(s.trim()) || s.endsWith(".")) throw new Refused("names can't start or end with a space, or end with a dot");
            for (int i = 0; i < s.length(); i++)
                if (s.charAt(i) < 32 || "\"*:<>?|".indexOf(s.charAt(i)) >= 0) throw new Refused("names can't contain \" * : < > ? |");
        }
        for (File d = f.getParentFile(); d != null && !d.equals(root.getCanonicalFile()); d = d.getParentFile())
            if (d.exists() && !d.isDirectory()) throw new Refused(PhoneFiles.shown(root, d) + " is a file, not a folder");
        return f;
    }

    /** 目的地是已有的資料夾（或以 / 結尾）＝放進去、名字不變；不然就是新的完整路徑（可以順便改名）。 */
    private static File target(File root, File src, String to) throws Refused, IOException {
        File d = resolve(root, to);
        boolean into = to.trim().replace('\\', '/').endsWith("/") || (d.isDirectory() && !same(src, d));
        String rel = rel(root, d);
        return place(root, into ? (rel.isEmpty() ? "" : rel + "/") + src.getName() : rel);
    }

    /** 同一個檔案（手機儲存空間不分大小寫：a.txt 改成 A.txt 時兩個路徑指到同一個）。 */
    private static boolean same(File a, File b) throws IOException { return a.exists() && b.exists() && Files.isSameFile(a.toPath(), b.toPath()); }

    private static boolean inside(File dir, File f) throws IOException {
        if (!dir.isDirectory()) return false;
        for (File p = f.getParentFile(); p != null; p = p.getParentFile()) if (same(dir, p)) return true;
        return false;
    }

    private static boolean inTrash(File root, File f) throws IOException {
        return (rel(root, f) + "/").toLowerCase(Locale.ROOT).startsWith(TRASH.toLowerCase(Locale.ROOT) + "/");
    }

    private static byte[] checkText(File root, File f) throws Refused, IOException {
        byte[] d = PhoneFiles.readHead(f, (int) Math.min(f.length(), PhoneFiles.MAX_TEXT_BYTES));
        if (PhoneFiles.isImage(f.getName()) || PhoneFiles.looksBinary(d, PhoneFiles.ext(f.getName()))) throw new Refused(PhoneFiles.shown(root, f) + " is not a text file");
        return d;
    }

    /** 接在後面只收 UTF-8：Big5、UTF-16 的舊檔接上 UTF-8 會變亂碼。 */
    private static void checkAppend(File root, File f) throws Refused, IOException {
        if (f.length() > PhoneFiles.MAX_TEXT_BYTES) throw new Refused("the file is too large to append to");
        byte[] d = checkText(root, f);
        try {
            StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(d));
        } catch (CharacterCodingException e) {
            throw new Refused("this file isn't UTF-8, so appending would garble it. Read it and write the whole text to a new file instead");
        }
    }

    // ---------- 動手 ----------

    private static void parent(File f) throws IOException { Files.createDirectories(f.getParentFile().toPath()); }

    /** 搬到 Vertex_Trash/時間/原本的路徑。 */
    private static File trash(File root, File f) throws IOException {
        File base = new File(root.getCanonicalFile(), TRASH);
        Files.createDirectories(base.toPath());
        new File(base, ".nomedia").createNewFile();   // 相簿不要顯示垃圾桶裡的照片
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        File slot = new File(base, stamp);
        for (int i = 2; !slot.mkdir(); i++) {
            if (i > 1000) throw new IOException("no slot");
            slot = new File(base, stamp + "-" + i);
        }
        File t = new File(slot, rel(root, f));
        parent(t);
        Files.move(f.toPath(), t.toPath());
        return t;
    }

    private static Done write(Plan p) throws IOException {
        byte[] data = p.text.getBytes(StandardCharsets.UTF_8);
        String shown = PhoneFiles.shown(p.root, p.dst);
        if (p.append && !p.dst.exists()) return fail("not found any more: " + shown);
        parent(p.dst);
        if (p.append) {
            try (FileOutputStream o = new FileOutputStream(p.dst, true)) { o.write(data); }
            return new Done("Appended " + p.text.length() + " characters to " + shown, false, p.dst);
        }
        if (p.dst.exists() && !p.replaces) return fail("something already exists at " + shown);
        File tmp = new File(p.dst.getParentFile(), ".vertex_" + System.nanoTime() + ".tmp");   // 先寫好再換上去，寫到一半失敗不會弄壞原檔
        File old = null;
        try {
            try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(data); }
            if (p.dst.exists()) old = trash(p.root, p.dst);
            try {
                Files.move(tmp.toPath(), p.dst.toPath());
            } catch (IOException e) {
                if (old != null) Files.move(old.toPath(), p.dst.toPath());
                throw e;
            }
        } finally {
            tmp.delete();
        }
        return old == null ? new Done("Wrote " + p.text.length() + " characters to " + shown, false, p.dst)
                : new Done("Replaced " + shown + ". The old version is in " + PhoneFiles.shown(p.root, old), false, p.dst, old);
    }

    private static Done copy(Plan p) throws IOException {
        final Path from = p.src.toPath(), to = p.dst.toPath();
        final long[] sum = {0, 0};   // 檔案數、位元組
        Files.walkFileTree(from, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) {
                if (a.isRegularFile()) { sum[0]++; sum[1] += a.size(); }
                return sum[0] > MAX_COPY_FILES || sum[1] > MAX_COPY_BYTES ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
            }
        });
        if (sum[0] > MAX_COPY_FILES || sum[1] > MAX_COPY_BYTES) return fail("too much to copy at once (limit " + MAX_COPY_FILES + " files, " + PhoneFiles.size(MAX_COPY_BYTES) + ")");
        if (p.root.getUsableSpace() < sum[1] + SPARE) return fail("not enough free space");
        if (p.dst.exists()) return fail("something already exists at " + PhoneFiles.shown(p.root, p.dst));
        parent(p.dst);
        try {
            Files.walkFileTree(from, new SimpleFileVisitor<Path>() {   // 不跟符號連結，也不複製它
                @Override public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) throws IOException {
                    Files.createDirectory(to.resolve(from.relativize(d).toString()));
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                    if (a.isRegularFile()) Files.copy(f, f.equals(from) ? to : to.resolve(from.relativize(f).toString()), StandardCopyOption.COPY_ATTRIBUTES);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            wipe(p.dst);   // 只有這次剛複製出來、還沒完成的那一份
            throw e;
        }
        return new Done("Copied " + PhoneFiles.shown(p.root, p.src) + " to " + PhoneFiles.shown(p.root, p.dst) + " (" + sum[0] + " files, " + PhoneFiles.size(sum[1]) + ")", false, p.dst);
    }

    private static void wipe(File f) {
        File[] kids = Files.isSymbolicLink(f.toPath()) ? null : f.listFiles();
        if (kids != null) for (File k : kids) wipe(k);
        f.delete();
    }
}
