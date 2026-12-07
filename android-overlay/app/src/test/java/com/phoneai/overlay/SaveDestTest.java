package com.phoneai.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** 互傳收檔位置：自訂收件匣路徑、「每次都詢問」的分批、搬到選的資料夾（同名「名稱 (1)」），以及伺服器真的收檔時回報的位置。 */
public class SaveDestTest {
    private File tmp;

    @Before
    public void setUp() throws IOException { tmp = Files.createTempDirectory("savedest").toFile(); }

    @After
    public void tearDown() { deleteTree(tmp); }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    private static void write(File f, String s) throws IOException {
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), s.getBytes("UTF-8"));
    }

    private static String read(File f) throws IOException { return new String(Files.readAllBytes(f.toPath()), "UTF-8"); }

    @Test
    public void cleanRelNormalizes() {
        assertEquals("Download/PhoneAI", SaveDest.cleanRel("Download/PhoneAI"));
        assertEquals("Download/收件", SaveDest.cleanRel("/sdcard/Download/收件/"));
        assertEquals("DCIM/x", SaveDest.cleanRel("/storage/emulated/0/DCIM//x"));
        assertEquals("Documents/a b", SaveDest.cleanRel("Documents\\a b"));
    }

    @Test
    public void cleanRelRejectsBadPaths() {
        assertNull(SaveDest.cleanRel(null));
        assertNull(SaveDest.cleanRel(""));
        assertNull("根目錄本身不行", SaveDest.cleanRel("/sdcard"));
        assertNull(SaveDest.cleanRel("Download/../.."));
        assertNull(SaveDest.cleanRel("./Download"));
        assertNull("別的 App 的私有資料", SaveDest.cleanRel("Android/data/x"));
        assertNull(SaveDest.cleanRel("android/obb"));
    }

    @Test
    public void topItemFindsFileOrTopFolder() {
        File inbox = new File(tmp, "inbox");
        assertEquals(new File(inbox, "a.jpg"), SaveDest.topItem(inbox, new File(inbox, "a.jpg")));
        assertEquals(new File(inbox, "相簿"), SaveDest.topItem(inbox, new File(inbox, "相簿/子/b.jpg")));
        assertEquals(new File(inbox, "相簿"), SaveDest.topItem(inbox, new File(inbox, "相簿")));
        assertNull(SaveDest.topItem(inbox, inbox));
        assertNull(SaveDest.topItem(inbox, new File(tmp, "inbox2/a.jpg")));
        assertNull(SaveDest.topItem(inbox, new File(tmp, "other/a.jpg")));
        assertNull(SaveDest.topItem(inbox, null));
    }

    @Test
    public void batcherWaitsForQuietAndGroupsByPeer() {
        SaveDest.AskBatcher b = new SaveDest.AskBatcher(3000);
        File a = new File("/i/A"), x = new File("/i/x.jpg");
        b.add("p1", a, 0);
        b.add("p1", a, 1000);   // 同一個資料夾的下一個檔案：不重複
        b.add("p2", x, 1000);
        b.touch("p1", 2000);    // p1 還在收
        assertTrue(b.due(3500).isEmpty());
        Map<String, List<File>> d = b.due(4000);
        assertEquals(Collections.singletonList(x), d.get("p2"));
        assertFalse(d.containsKey("p1"));
        assertEquals(Collections.singletonList(a), b.due(5000).get("p1"));
        assertFalse(b.pending());
        assertTrue("交出去就不再問", b.due(100000).isEmpty());
    }

    @Test
    public void batcherIgnoresTouchWithoutItemsAndNull() {
        SaveDest.AskBatcher b = new SaveDest.AskBatcher(1000);
        b.touch("p1", 0);
        b.add("p1", null, 0);
        assertFalse(b.pending());
        assertTrue(b.due(10000).isEmpty());
    }

    @Test
    public void moveFileNumbersWhenNameTaken() throws IOException {
        File src = new File(tmp, "inbox/a.txt");
        write(src, "new");
        File dest = new File(tmp, "dest");
        write(new File(dest, "a.txt"), "old");
        File out = SaveDest.moveInto(src, dest);
        assertEquals(new File(dest, "a (1).txt"), out);
        assertFalse(src.exists());
        assertEquals("new", read(out));
        assertEquals("舊檔不會被蓋掉", "old", read(new File(dest, "a.txt")));
    }

    @Test
    public void moveFolderWholeTree() throws IOException {
        File src = new File(tmp, "inbox/相簿");
        write(new File(src, "子/b.jpg"), "b");
        File dest = new File(tmp, "dest");
        new File(dest, "相簿").mkdirs();
        File out = SaveDest.moveInto(src, dest);
        assertEquals(new File(dest, "相簿 (1)"), out);
        assertEquals("b", read(new File(out, "子/b.jpg")));
        assertFalse(src.exists());
    }

    @Test
    public void moveIntoSameFolderIsNoop() throws IOException {
        File src = new File(tmp, "inbox/a.txt");
        write(src, "x");
        assertEquals(src, SaveDest.moveInto(src, new File(tmp, "inbox")));
        assertTrue(src.exists());
    }

    @Test
    public void moveIntoItselfRefused() throws IOException {
        File src = new File(tmp, "inbox/A");
        src.mkdirs();
        try {
            SaveDest.moveInto(src, new File(src, "inner"));
            fail("不能把資料夾搬進它自己裡面");
        } catch (IOException expected) { }
        assertTrue(src.isDirectory());
    }

    @Test
    public void subfoldersHideDotAndAndroidAtRoot() throws IOException {
        for (String n : new String[]{"b", "A", ".hidden", "Android", "c"}) new File(tmp, n).mkdirs();
        write(new File(tmp, "file.txt"), "x");
        assertEquals(Arrays.asList("A", "b", "c"), SaveDest.subfolders(tmp, true));
        assertEquals(Arrays.asList("A", "Android", "b", "c"), SaveDest.subfolders(tmp, false));
        assertTrue(SaveDest.subfolders(new File(tmp, "nope"), false).isEmpty());
    }

    /** 真的透過伺服器收檔：單一檔案回報檔案本身；傳整個資料夾，所有回報都歸到同一個頂層資料夾（一批只問一次）。 */
    @Test
    public void serverReportsReceivedItems() throws Exception {
        final File root = new File(tmp, "root"), inbox = new File(root, "Custom/收件");
        inbox.mkdirs();
        final byte[] k = TransferCrypto.random(32);
        final List<File> got = Collections.synchronizedList(new ArrayList<>());
        TransferServer server = new TransferServer(new TransferServer.Host() {
            @Override public String myId() { return "srv"; }
            @Override public String myName() { return "server"; }
            @Override public byte[] keyOf(String peerId) { return peerId.equals("cli") ? k : null; }
            @Override public File root() { return root; }
            @Override public File inbox() { return inbox; }
            @Override public boolean pairingOpen() { return false; }
            @Override public void pairRequest(String peerId, String peerName, byte[] key, String sas) { }
            @Override public String pairState(String peerId) { return "none"; }
            @Override public void event(String peerId, String kind, String what, long size) { }
            @Override public void peerName(String peerId, String name) { }
            @Override public void progress(String peerId, boolean toPeer, String name, long done, long total) { }
            @Override public void transferEnded() { }
            @Override public void peerSeen(String peerId, String ip) { }
            @Override public void received(String peerId, File f) { assertEquals("cli", peerId); got.add(f); }
        });
        server.start(0);
        try {
            TransferClient client = new TransferClient("127.0.0.1", server.port(), "cli", "client", k);
            File one = new File(tmp, "local/one.txt");
            write(one, "hello");
            client.put(one, null);
            assertEquals("檔案收在自訂的收件匣", "hello", read(new File(inbox, "one.txt")));
            assertEquals(new File(inbox, "one.txt"), SaveDest.topItem(inbox, got.get(0)));

            got.clear();
            File dir = new File(tmp, "local/Trip");
            write(new File(dir, "a.txt"), "a");
            write(new File(dir, "sub/b.txt"), "b");
            new File(dir, "empty").mkdirs();
            FolderTransfer.Result r = FolderTransfer.send(client, FolderTransfer.scanLocal(dir), null);
            assertFalse(got.isEmpty());
            for (File f : new ArrayList<>(got)) assertEquals(new File(inbox, r.to), SaveDest.topItem(inbox, f));
        } finally {
            server.stop();
        }
    }
}
