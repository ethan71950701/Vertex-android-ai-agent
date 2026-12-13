package com.phoneai.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Test;

public class PhoneFilesTest {
    private static File tmpRoot() throws Exception { return Files.createTempDirectory("sdcard").toFile(); }

    private static File write(File root, String rel, byte[] data) throws Exception {
        File f = new File(root, rel);
        f.getParentFile().mkdirs();
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(data); }
        return f;
    }

    @Test public void acceptsSdcardStyleAndRelativePaths() throws Exception {
        File root = tmpRoot();
        write(root, "Download/a.txt", "hi".getBytes(StandardCharsets.UTF_8));
        for (String p : new String[]{"/sdcard/Download/a.txt", "/storage/emulated/0/Download/a.txt", "Download/a.txt", "/Download/a.txt"}) {
            PhoneFiles.Resolved r = PhoneFiles.resolve(root, p);
            assertNull(p, r.error);
            assertEquals(p, new File(root, "Download/a.txt").getCanonicalPath(), r.file.getPath());
        }
        assertNull(PhoneFiles.resolve(root, "").error);
        assertEquals("/sdcard", PhoneFiles.shown(root, PhoneFiles.resolve(root, "/sdcard").file));
    }

    @Test public void refusesEscapesAndSensitivePlaces() throws Exception {
        File root = tmpRoot();
        for (String p : new String[]{"../etc/passwd", "/sdcard/../../data", "Download/../../x",
                "Android/data/com.x/files/a.txt", "/sdcard/android/OBB/x", "WhatsApp/Databases/msgstore.db.crypt14",
                "Android/media/com.whatsapp/WhatsApp/Backups/x.txt", "Documents/vault.kdbx", "Download/my_passwords.txt",
                "keys/server.pem", "app.sqlite", ".ssh/id_rsa"}) {
            assertNotNull(p, PhoneFiles.resolve(root, p).error);
        }
        assertNotNull(PhoneFiles.denied("Download/私鑰.txt"));   // 中文檔名直接測規則（不經過檔案系統，避免電腦的語系影響）
        assertNull(PhoneFiles.resolve(root, "Android/media/com.whatsapp/WhatsApp/Media/a.jpg").error);
        assertNull(PhoneFiles.resolve(root, "Android").error);
    }

    @Test public void symlinkOutOfStorageIsRefused() throws Exception {
        File root = tmpRoot();
        File outside = Files.createTempDirectory("outside").toFile();
        write(outside, "secret.txt", "x".getBytes(StandardCharsets.UTF_8));
        try {
            Files.createSymbolicLink(new File(root, "link").toPath(), outside.toPath());
        } catch (Exception e) {
            return;   // 有些系統不能建符號連結
        }
        assertNotNull(PhoneFiles.resolve(root, "link/secret.txt").error);
    }

    @Test public void readsUtf8Big5AndUtf16() throws Exception {
        File root = tmpRoot();
        String zh = "第一行\n英文雜誌 Unit 7";
        File u8 = write(root, "a.txt", zh.getBytes(StandardCharsets.UTF_8));
        File b5 = write(root, "b.txt", zh.getBytes(Charset.forName("Big5")));
        byte[] le = zh.getBytes(StandardCharsets.UTF_16LE);
        byte[] bom = new byte[le.length + 2]; bom[0] = (byte) 0xFF; bom[1] = (byte) 0xFE; System.arraycopy(le, 0, bom, 2, le.length);
        File u16 = write(root, "c.txt", bom);
        for (File f : new File[]{u8, b5, u16}) {
            String out = PhoneFiles.readText(root, f, 0);
            assertTrue(f.getName() + ": " + out, out.contains(zh));
            assertFalse(out.contains("More remains"));
        }
    }

    @Test public void longTextIsPagedByOffset() throws Exception {
        File root = tmpRoot();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < PhoneFiles.MAX_CHARS + 500; i++) sb.append((char) ('a' + i % 26));
        File f = write(root, "long.txt", sb.toString().getBytes(StandardCharsets.UTF_8));
        String first = PhoneFiles.readText(root, f, 0);
        assertTrue(first.contains("offset=" + PhoneFiles.MAX_CHARS));
        String rest = PhoneFiles.readText(root, f, PhoneFiles.MAX_CHARS);
        assertTrue(rest.contains("Characters " + PhoneFiles.MAX_CHARS + "-" + (PhoneFiles.MAX_CHARS + 500)));
        assertFalse(rest.contains("More remains"));
    }

    @Test public void binaryIsRefused() throws Exception {
        File root = tmpRoot();
        File f = write(root, "x.bin", new byte[]{0x25, 0x50, 0x44, 0x46, 0, 1, 2, 3});
        assertTrue(PhoneFiles.readText(root, f, 0).startsWith("Error:"));
    }

    @Test public void listShowsFoldersFirst() throws Exception {
        File root = tmpRoot();
        write(root, "Download/a.txt", "1".getBytes(StandardCharsets.UTF_8));
        new File(root, "Download/sub").mkdirs();
        String out = PhoneFiles.list(root, "/sdcard/Download");
        assertTrue(out, out.indexOf("[dir]  sub/") < out.indexOf("[file] a.txt"));
        assertTrue(PhoneFiles.list(root, "Download/a.txt").startsWith("Error:"));
        assertTrue(PhoneFiles.list(root, "Android/data").startsWith("Error:"));
    }
}
