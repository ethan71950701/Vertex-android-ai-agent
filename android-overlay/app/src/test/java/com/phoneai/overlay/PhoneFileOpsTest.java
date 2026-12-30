package com.phoneai.overlay;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Before;
import org.junit.Test;

public class PhoneFileOpsTest {
    private File root;

    @Before public void setUp() throws Exception { root = Files.createTempDirectory("sdcard").toFile().getCanonicalFile(); }

    private File put(String rel, String text) throws Exception {
        File f = new File(root, rel);
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    private String read(String rel) throws Exception { return new String(Files.readAllBytes(new File(root, rel).toPath()), StandardCharsets.UTF_8); }
    private boolean has(String rel) { return new File(root, rel).exists(); }

    private PhoneFileOps.Plan two(String op, String from, String to) { return PhoneFileOps.plan(root, op, from, to, "", "", "create"); }
    private PhoneFileOps.Plan one(String op, String path) { return PhoneFileOps.plan(root, op, "", "", path, "", "create"); }
    private PhoneFileOps.Plan write(String path, String text, String mode) { return PhoneFileOps.plan(root, "write_file", "", "", path, text, mode); }

    private static PhoneFileOps.Done ok(PhoneFileOps.Plan p) {
        assertNull(p.error);
        PhoneFileOps.Done d = PhoneFileOps.run(p);
        assertFalse(d.text, d.error);
        return d;
    }

    private File onlyTrashed(String rel) {
        File[] slots = new File(root, PhoneFileOps.TRASH).listFiles(File::isDirectory);
        assertEquals(1, slots.length);
        return new File(slots[0], rel);
    }

    @Test public void movesIntoFolderAndRenames() throws Exception {
        put("Download/a.txt", "hi");
        new File(root, "Documents").mkdirs();
        ok(two("move_file", "/sdcard/Download/a.txt", "/sdcard/Documents"));
        assertFalse(has("Download/a.txt"));
        assertEquals("hi", read("Documents/a.txt"));
        ok(two("move_file", "Documents/a.txt", "School/new/"));          // 結尾有 /：沒有的資料夾會建好
        ok(two("move_file", "School/new/a.txt", "School/b.txt"));        // 完整新路徑：順便改名
        assertEquals("hi", read("School/b.txt"));
        ok(two("move_file", "School", "Documents/"));                    // 整個資料夾
        assertEquals("hi", read("Documents/School/b.txt"));
    }

    @Test public void planAloneChangesNothing() throws Exception {
        put("Download/a.txt", "hi");
        assertNull(two("move_file", "Download/a.txt", "New/").error);
        assertNull(one("delete_file", "Download/a.txt").error);
        assertNull(write("Download/c.txt", "x", "create").error);
        assertArrayEquals(new String[]{"Download"}, root.list());
        assertArrayEquals(new String[]{"a.txt"}, new File(root, "Download").list());
    }

    @Test public void neverOverwrites() throws Exception {
        put("a.txt", "A");
        put("d/a.txt", "B");
        assertNotNull(two("move_file", "a.txt", "d").error);
        assertNotNull(two("copy_file", "a.txt", "d/a.txt").error);
        assertNotNull(write("a.txt", "x", "create").error);
        PhoneFileOps.Plan late = two("move_file", "a.txt", "e.txt");     // 等使用者按同意的時候才冒出同名檔
        PhoneFileOps.Plan lateNew = write("n.txt", "x", "create");
        put("e.txt", "E");
        put("n.txt", "N");
        assertTrue(PhoneFileOps.run(late).error);
        assertTrue(PhoneFileOps.run(lateNew).error);
        assertEquals("A", read("a.txt"));
        assertEquals("E", read("e.txt"));
        assertEquals("N", read("n.txt"));
    }

    @Test public void refusesProtectedPlaces() throws Exception {
        put("Android/media/x/a.txt", "x");
        put("DCIM/Camera/1.jpg", "x");
        put("ok.txt", "x");
        put("vault.kdbx", "x");
        for (String p : new String[]{"", "/sdcard", "DCIM", "Download/../DCIM", "Android", "android/media/x/a.txt", "vault.kdbx", "../x", "nope.txt"}) {
            assertNotNull(p, one("delete_file", p).error);
            assertNotNull(p, two("move_file", p, "z").error);
        }
        for (String p : new String[]{"Android/media/x/", "Android/data/x/b.txt", "../b.txt", "b.key", "a:b.txt", "x /b.txt", "ok.txt/b.txt"}) {
            assertNotNull(p, two("move_file", "ok.txt", p).error);
            assertNotNull(p, two("copy_file", "ok.txt", p).error);
            assertNotNull(p, write(p, "x", "create").error);
        }
        assertNull(one("delete_file", "DCIM/Camera/1.jpg").error);       // 系統資料夾裡面的可以
        assertNotNull(two("move_file", "DCIM/Camera", "DCIM/Camera/sub/").error);
        assertNotNull(two("copy_file", "DCIM", "DCIM/copy").error);
        assertNotNull(two("move_file", "ok.txt", "/sdcard/").error);     // 本來就在那裡
    }

    @Test public void deleteGoesToTrashAndCanBeRestored() throws Exception {
        put("Documents/s/a.txt", "hi");
        PhoneFileOps.Done d = ok(one("delete_file", "Documents/s"));
        assertFalse(has("Documents/s"));
        File t = onlyTrashed("Documents/s");
        assertTrue(new File(t, "a.txt").isFile());
        assertTrue(d.text.contains(PhoneFiles.shown(root, t)));
        assertTrue(has("Vertex_Trash/.nomedia"));
        assertNotNull(one("delete_file", PhoneFiles.shown(root, t)).error);   // 垃圾桶裡的只有使用者能清
        assertNotNull(one("delete_file", "Vertex_Trash").error);
        ok(two("move_file", PhoneFiles.shown(root, t), "Documents/"));
        assertEquals("hi", read("Documents/s/a.txt"));
    }

    /** 搬移不問使用者，但搬進垃圾桶等於刪除，要問。 */
    @Test public void movingIntoTheTrashCountsAsDeleting() throws Exception {
        put("Download/a.txt", "x");
        assertFalse(two("move_file", "Download/a.txt", "Documents/").toTrash());
        assertTrue(two("move_file", "Download/a.txt", "Vertex_Trash/").toTrash());
        assertTrue(two("move_file", "Download/a.txt", "vertex_trash/x/a.txt").toTrash());
        put("Vertex_Trash/1/b.txt", "y");
        assertFalse(two("move_file", "Vertex_Trash/1/b.txt", "Download/").toTrash());   // 救回來
    }

    @Test public void sameSecondDeletesDoNotCollide() throws Exception {
        for (int i = 0; i < 3; i++) { put("a.txt", "v" + i); ok(one("delete_file", "a.txt")); }
        assertEquals(3, new File(root, PhoneFileOps.TRASH).listFiles(File::isDirectory).length);
    }

    @Test public void writesAppendsAndReplaces() throws Exception {
        ok(write("Notes/n.txt", "一", "create"));
        PhoneFileOps.Plan ap = write("Notes/n.txt", "二", "append");
        assertFalse(ap.replaces);
        ok(ap);
        assertEquals("一二", read("Notes/n.txt"));
        PhoneFileOps.Plan ow = write("Notes/n.txt", "三", "overwrite");
        assertTrue(ow.replaces);
        ok(ow);
        assertEquals("三", read("Notes/n.txt"));
        assertEquals("一二", new String(Files.readAllBytes(onlyTrashed("Notes/n.txt").toPath()), StandardCharsets.UTF_8));
        assertArrayEquals(new String[]{"n.txt"}, new File(root, "Notes").list());   // 沒留下暫存檔
    }

    @Test public void eachWriteToolDoesOnlyItsOwnJob() throws Exception {
        assertEquals("write_file/create", PhoneFileOps.opOf("write_file") + "/" + PhoneFileOps.modeOf("write_file"));
        assertEquals("write_file/append", PhoneFileOps.opOf("append_file") + "/" + PhoneFileOps.modeOf("append_file"));
        assertEquals("write_file/overwrite", PhoneFileOps.opOf("overwrite_file") + "/" + PhoneFileOps.modeOf("overwrite_file"));
        assertNotNull(write("new.txt", "x", "append").error);      // 接寫和覆寫不能拿來建新檔
        assertNotNull(write("new.txt", "x", "overwrite").error);
        File f = put("gone.txt", "x");
        PhoneFileOps.Plan p = write("gone.txt", "y", "append");
        assertTrue(f.delete());                                     // 等同意的時候檔案不見了
        assertTrue(PhoneFileOps.run(p).error);
        assertFalse(has("gone.txt"));
    }

    @Test public void writeRefusesNonTextAndOtherEncodings() throws Exception {
        put("p.jpg", "notreally");
        Files.write(new File(root, "b.bin").toPath(), new byte[]{0, 1, 2, 3});
        Files.write(new File(root, "big5.txt").toPath(), "中文".getBytes("Big5"));
        assertNotNull(write("p.jpg", "x", "overwrite").error);
        assertNotNull(write("b.bin", "x", "append").error);
        assertNotNull(write("big5.txt", "x", "append").error);
        assertNull(write("big5.txt", "x", "overwrite").error);
        new File(root, "dir").mkdirs();
        assertNotNull(write("dir", "x", "overwrite").error);
    }

    @Test public void copiesFoldersAndLeavesTheOriginal() throws Exception {
        put("src/a.txt", "1");
        put("src/in/b.txt", "2");
        ok(two("copy_file", "src", "Backup2/"));
        assertEquals("2", read("Backup2/src/in/b.txt"));
        assertEquals("1", read("src/a.txt"));
        ok(two("copy_file", "src/a.txt", "src/c.txt"));
        assertEquals("1", read("src/c.txt"));
        assertNotNull(one("create_folder", "src/in").error);
        ok(one("create_folder", "x/y/z"));
        assertTrue(has("x/y/z"));
    }

    @Test public void findsByNameAndSkipsHiddenPlaces() throws Exception {
        put("Download/Report1.PDF", "x");
        put("Documents/report2.txt", "x");
        put("Android/media/report3.pdf", "x");
        put("Vertex_Trash/1/report4.pdf", "x");
        put("Documents/report.kdbx", "x");
        String all = PhoneFiles.find(root, "", "report");
        assertTrue(all, all.contains("/sdcard/Download/Report1.PDF") && all.contains("report2.txt"));
        assertFalse(all, all.contains("report3") || all.contains("report4") || all.contains("kdbx"));
        String pdf = PhoneFiles.find(root, "", "*.pdf");
        assertTrue(pdf, pdf.contains("Report1.PDF") && !pdf.contains("report2"));
        assertTrue(PhoneFiles.find(root, "Documents", "*.pdf").startsWith("No file"));
        assertTrue(PhoneFiles.find(root, "Android/data", "x").startsWith("Error:"));
    }
}
