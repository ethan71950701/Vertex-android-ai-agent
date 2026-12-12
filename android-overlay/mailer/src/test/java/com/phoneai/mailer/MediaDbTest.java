package com.phoneai.mailer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import org.junit.Test;

public class MediaDbTest {
    @Test public void picksClosestFileInWindow() {
        long t = 1_000_000_000L;
        List<Media.Hit> hits = Arrays.asList(
                new Media.Hit(t - 120_000L, 50_000, "/a/too_early"),
                new Media.Hit(t + 30_000L, 50_000, "/a/near"),
                new Media.Hit(t + 5_000L, 50_000, "/a/nearest"),
                new Media.Hit(t + 11 * 60_000L, 50_000, "/a/too_late"));
        List<Media.Hit> c = Media.candidates(hits, t, new HashSet<>());
        assertEquals(2, c.size());
        assertEquals("/a/nearest", c.get(0).path);
        assertEquals(1, Media.candidates(hits, t, new HashSet<>(Arrays.asList("/a/nearest"))).size());
    }

    @Test public void parsesOnlyImageHits() {
        String out = "1765450000 81234 ffd8ffe000104a4649460001 /data/media/0/Android/data/jp.naver.line.android/storage/mo/123 abc\n"
                + "1765450001 9000 00112233445566778899aabb /data/data/jp.naver.line.android/cache/enc\n"
                + "1765450002 9100 89504e470d0a1a0a00000000 /x/y.png\n"
                + "garbage\n";
        List<Media.Hit> h = Media.parseImageHits(out);
        assertEquals(2, h.size());
        assertEquals("/data/media/0/Android/data/jp.naver.line.android/storage/mo/123 abc", h.get(0).path);
        assertEquals(1765450000000L, h.get(0).mtime);
        assertEquals("WebP", Media.kindOfHex("524946460000000057454250"));
        assertEquals("HEIC", Media.kindOfHex("000000186674797068656963"));
        assertEquals("", Media.kindOfHex("00112233"));
    }

    @Test public void rejectsUnsafeShellArgs() {
        assertTrue(Media.safeArg("/data/data/jp.naver.line.android/cache/a b"));
        assertFalse(Media.safeArg("/x'; rm -rf /; '"));
        assertFalse(Media.safeArg("a\nb"));
        assertFalse(Media.safeArg(null));
    }

    @Test public void recognisesImageHeaders() {
        assertTrue(Media.looksLikeImage(new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0, 0, 0, 0, 0, 0, 0, 0, 0}));
        assertFalse(Media.looksLikeImage(new byte[12]));
        assertFalse(Media.looksLikeImage(null));
    }

    @Test public void guessesMessageTablesFromColumns() {
        List<AppDb.Table> ts = Arrays.asList(
                new AppDb.Table("messages_fts", Arrays.asList("text", "timestamp_ms")),
                new AppDb.Table("messages", Arrays.asList("message_id", "thread_key", "sender_id", "text", "timestamp_ms")),
                new AppDb.Table("contacts", Arrays.asList("id", "name", "profile_picture_url")),
                new AppDb.Table("threads", Arrays.asList("thread_key", "thread_name", "last_activity_timestamp_ms")),
                new AppDb.Table("attachments", Arrays.asList("message_id", "playable_url")));
        AppDb.Pick p = AppDb.pick(ts);
        assertEquals("messages", p.msg.name);
        assertEquals("text", p.text);
        assertEquals("timestamp_ms", p.time);
        assertEquals("thread_key", p.thread);
        assertEquals("sender_id", p.sender);
        assertEquals("contacts", p.contacts.name);
        assertEquals("name", p.cName);
        assertEquals("threads", p.threads.name);
        assertEquals("thread_name", p.tName);
        assertNull(AppDb.pick(Arrays.asList(new AppDb.Table("users", Arrays.asList("id", "name")))).msg);
    }

    @Test public void normalisesTimeUnits() {
        long ms = 1765450000123L;
        assertEquals(ms, AppDb.toMs(ms));
        assertEquals(1765450000000L, AppDb.toMs(1765450000L));
        assertEquals(ms, AppDb.toMs(ms * 1000L));
        assertEquals(ms, AppDb.toMs(ms * 1_000_000L));
        assertEquals(1765450000L, AppDb.fromMs(1765450000999L, 1765000000L));
        assertEquals(ms * 1000L, AppDb.fromMs(ms, 1765000000000000L));
    }

    @Test public void summarisesFolderProbe() {
        String out = "D:/data/data/jp.naver.line.android/cache:1\n"
                + "1765450000 81234 ffd8ffe000104a4649460001 /data/data/jp.naver.line.android/cache/img/a\n"
                + "1765450000 9000 0011223344556677 /data/data/jp.naver.line.android/cache/enc/b\n"
                + "D:/data/media/0/Android/data/jp.naver.line.android:0\n";
        String s = Diag.summarizeDirs(out);
        assertTrue(s, s.contains("JPEG 1"));
        assertTrue(s, s.contains("看不出是圖片 1"));
        assertTrue(s, s.contains("不存在或讀不到"));
        assertTrue(s, s.contains("img"));
    }

    @Test public void globalNamespaceWrapperKeepsQuotes() throws Exception {
        String cmd = "[ -d '/data/data/x' ] && echo \"a b\"";
        String w = Media.globalNs(cmd);
        assertTrue(w, w.contains("nsenter -t 1 -m -- /system/bin/sh -c '[ -d '\\''/data/data/x'\\'' ] && echo \"a b\"'"));
        Process p = new ProcessBuilder("sh", "-c", Media.globalNs("echo 'ok it'")
                .replace("/system/bin/sh", "sh")).start();   // 測試機沒有 /system/bin/sh；nsenter 失敗會走 else
        String out = new String(p.getInputStream().readAllBytes()).trim();
        p.waitFor();
        assertEquals("ok it", out);
        assertEquals("1234567890.jpg", Diag.fileName("files/chats/abc/messages/1234567890.jpg"));
    }
}
