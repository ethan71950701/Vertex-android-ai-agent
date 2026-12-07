package com.phoneai.overlay;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** 傳整個資料夾：名稱清理、路徑安全，以及真的開本機伺服器（127.0.0.1）送出與取回一個有子資料夾、空資料夾、很多小檔案的資料夾。 */
public class FolderTransferTest {
    private File root, inbox, local;
    private TransferServer server;
    private TransferClient client;
    private final List<String> events = new ArrayList<>();

    @Before
    public void setUp() throws Exception {
        root = Files.createTempDirectory("ft-root").toFile();
        inbox = new File(root, "Download/PhoneAI");
        inbox.mkdirs();
        local = Files.createTempDirectory("ft-local").toFile();
        final byte[] k = TransferCrypto.random(32);
        server = new TransferServer(new TransferServer.Host() {
            @Override public String myId() { return "srv"; }
            @Override public String myName() { return "server"; }
            @Override public byte[] keyOf(String peerId) { return peerId.equals("cli") ? k : null; }
            @Override public File root() { return root; }
            @Override public File inbox() { return inbox; }
            @Override public boolean pairingOpen() { return false; }
            @Override public void pairRequest(String peerId, String peerName, byte[] key, String sas) { }
            @Override public String pairState(String peerId) { return "none"; }
            @Override public void event(String peerId, String kind, String what, long size) { synchronized (events) { events.add(kind + " " + what); } }
            @Override public void peerName(String peerId, String name) { }
            @Override public void progress(String peerId, boolean toPeer, String name, long done, long total) { }
            @Override public void transferEnded() { }
            @Override public void peerSeen(String peerId, String ip) { }
        });
        server.start(0);
        client = new TransferClient("127.0.0.1", server.port(), "cli", "client", k);
    }

    @After
    public void tearDown() {
        server.stop();
    }

    private static void write(File f, byte[] b) throws IOException {
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), b);
    }

    private static byte[] data(int n, long seed) {
        byte[] b = new byte[n];
        new java.util.Random(seed).nextBytes(b);
        return b;
    }

    /** 一個測試用資料夾：子資料夾、空資料夾、0 位元組檔案、很多小檔案、一個大到要走續傳的檔案。 */
    private File makeTree(File parent) throws IOException {
        File top = new File(parent, "Trip Photos");
        write(new File(top, "a.txt"), "hello".getBytes());
        write(new File(top, "empty.bin"), new byte[0]);
        write(new File(top, "sub/deeper/b.jpg"), data(70_000, 1));
        new File(top, "sub/empty").mkdirs();
        for (int i = 0; i < 40; i++) write(new File(top, "many/f" + i + ".txt"), ("n" + i).getBytes());
        write(new File(top, "big.bin"), data((int) FolderTransfer.RESUMABLE_MIN + 123, 2));
        return top;
    }

    private static void assertSameTree(File want, File got) throws IOException {
        assertTrue(got + " 應該是資料夾", got.isDirectory());
        String[] a = want.list(), b = got.list((d, n) -> !n.endsWith(".part"));
        java.util.Arrays.sort(a);
        java.util.Arrays.sort(b);
        assertArrayEquals(a, b);
        for (String n : a) {
            File x = new File(want, n), y = new File(got, n);
            if (x.isDirectory()) assertSameTree(x, y);
            else assertArrayEquals(n, Files.readAllBytes(x.toPath()), Files.readAllBytes(y.toPath()));
        }
    }

    // ---------- 名稱與路徑 ----------

    @Test
    public void safeNameRejectsTraversal() {
        assertTrue(FolderTransfer.safeName("photo.jpg"));
        assertTrue(FolderTransfer.safeName(".hidden"));
        assertFalse(FolderTransfer.safeName(""));
        assertFalse(FolderTransfer.safeName("."));
        assertFalse(FolderTransfer.safeName(".."));
        assertFalse(FolderTransfer.safeName("a/b"));
        assertFalse(FolderTransfer.safeName("a\\b"));
        assertFalse(FolderTransfer.safeName("a\u0000b"));
    }

    @Test
    public void cleanNameTakesLastSegment() {
        assertEquals("Camera", FolderTransfer.cleanName("DCIM/Camera"));
        assertEquals("Camera", FolderTransfer.cleanName("DCIM/Camera/"));
        assertEquals("Users", FolderTransfer.cleanName("C:/Users"));
        assertEquals("a_b", FolderTransfer.cleanName("x/a:b"));
        assertNull(FolderTransfer.cleanName("x/.."));
        assertNull(FolderTransfer.cleanName(".."));
        assertNull(FolderTransfer.cleanName(""));
    }

    @Test
    public void inboxSubdirStaysInside() throws Exception {
        assertEquals(inbox, FolderTransfer.inboxSubdir(inbox, ""));
        assertNotNull(FolderTransfer.inboxSubdir(inbox, "A/B"));
        assertNull(FolderTransfer.inboxSubdir(inbox, "../x"));
        assertNull(FolderTransfer.inboxSubdir(inbox, "A/../../x"));
        assertNull(FolderTransfer.inboxSubdir(inbox, "/etc"));
        assertNull(FolderTransfer.inboxSubdir(inbox, "A//B"));
        assertNull(FolderTransfer.inboxSubdir(inbox, "A\\..\\..\\x"));
        File outside = Files.createTempDirectory("ft-out").toFile();
        Files.createSymbolicLink(new File(inbox, "link").toPath(), outside.toPath());
        assertNull("符號連結指到收件匣外面", FolderTransfer.inboxSubdir(inbox, "link/x"));
    }

    // ---------- 真的傳 ----------

    @Test
    public void sendFolderKeepsStructure() throws Exception {
        File top = makeTree(local);
        FolderTransfer.Plan plan = FolderTransfer.scanLocal(top);
        assertEquals(44, plan.files);
        final long[] last = {0};
        FolderTransfer.Result r = FolderTransfer.send(client, plan, (name, i, n, d, t) -> {
            assertTrue("進度不能倒退", d >= last[0]);
            last[0] = d;
        });
        assertEquals("Trip Photos", r.to);
        assertEquals(44, r.files);
        assertSameTree(top, new File(inbox, "Trip Photos"));
        assertTrue("空資料夾也要建", new File(inbox, "Trip Photos/sub/empty").isDirectory());

        FolderTransfer.Result again = FolderTransfer.send(client, FolderTransfer.scanLocal(top), null);
        assertEquals("同名資料夾已存在：另開一個，不混在一起", "Trip Photos (1)", again.to);
        assertSameTree(top, new File(inbox, "Trip Photos (1)"));
    }

    @Test
    public void fetchFolderKeepsStructure() throws Exception {
        File top = makeTree(new File(root, "DCIM"));
        File dest = new File(local, "Download");
        FolderTransfer.Plan plan = FolderTransfer.scanRemote(client::listPage, "DCIM/Trip Photos");
        assertEquals(44, plan.files);
        FolderTransfer.Result r = FolderTransfer.fetch(client, plan, dest, null);
        assertEquals(new File(dest, "Trip Photos").getAbsolutePath(), r.to);
        assertSameTree(top, new File(dest, "Trip Photos"));
        FolderTransfer.Result again = FolderTransfer.fetch(client, FolderTransfer.scanRemote(client::listPage, "DCIM/Trip Photos"), dest, null);
        assertEquals(new File(dest, "Trip Photos (1)").getAbsolutePath(), again.to);
    }

    @Test
    public void serverRejectsBadDirs() throws Exception {
        try {
            client.mkdir("../evil", true);
            fail("頂層名稱不能有 ..");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().startsWith("400"));
        }
        try {
            client.mkdir("nope/inner", false);
            fail("要先建頂層才能建子資料夾");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().startsWith("400"));
        }
        String top = client.mkdir("ok", true);
        try {
            client.putTo(new java.io.ByteArrayInputStream("x".getBytes()), 1, "x.txt", top + "/../../..", false, null);
            fail("dir 不能跳出收件匣");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().startsWith("400"));
        }
        assertFalse(new File(root, "x.txt").exists());
        assertEquals("ok/x.txt", client.putTo(new java.io.ByteArrayInputStream("x".getBytes()), 1, "../x.txt", top, false, null));
        assertTrue("檔名只取最後一段", new File(inbox, "ok/x.txt").isFile());
    }

    @Test
    public void packRejectsTraversalAndPutsSmallFilesInPlace() throws Exception {
        String top = client.mkdir("pk", true);
        client.mkdir(top + "/d", false);
        java.util.List<TransferClient.PackItem> ok = new ArrayList<>();
        ok.add(new TransferClient.PackItem("a.txt", 3, () -> new java.io.ByteArrayInputStream("abc".getBytes())));
        ok.add(new TransferClient.PackItem("d/b.txt", 2, () -> new java.io.ByteArrayInputStream("hi".getBytes())));
        assertEquals(2, client.putPack(top, ok, 5, null));
        assertEquals("abc", new String(Files.readAllBytes(new File(inbox, "pk/a.txt").toPath())));
        assertEquals("hi", new String(Files.readAllBytes(new File(inbox, "pk/d/b.txt").toPath())));
        for (String bad : new String[]{"../evil.txt", "d/../../evil.txt", "nodir/x.txt"}) {
            java.util.List<TransferClient.PackItem> b = new ArrayList<>();
            b.add(new TransferClient.PackItem(bad, 1, () -> new java.io.ByteArrayInputStream("x".getBytes())));
            try {
                client.putPack(top, b, 1, null);
                fail("應該拒絕：" + bad);
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().startsWith("500"));
            }
        }
        assertFalse(new File(inbox, "evil.txt").exists());
        assertFalse(new File(inbox, "pk/evil.txt").exists());
        try {
            client.putPack("../x", new ArrayList<>(), 0, null);
            fail("dir 不能跳出收件匣");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().startsWith("400"));
        }
    }
}
