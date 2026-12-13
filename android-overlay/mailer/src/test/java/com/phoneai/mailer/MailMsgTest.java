package com.phoneai.mailer;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MailMsgTest {
    @Test public void validatesAddresses() {
        assertTrue(MailMsg.valid("a.b@gmail.com"));
        assertFalse(MailMsg.valid("a b@gmail.com"));
        assertFalse(MailMsg.valid("nope"));
        assertFalse(MailMsg.valid(null));
    }

    @Test public void encodesUtf8SubjectAndBody() {
        String m = MailMsg.build("x@gmail.com", "y@gmail.com", "[Vertex] 通知摘要", "你好\n.點");
        assertTrue(m.contains("Subject: =?UTF-8?B?"));
        assertTrue(m.contains("Content-Transfer-Encoding: base64"));
        assertTrue(m.startsWith("From: <x@gmail.com>"));
        assertFalse(m.contains("你好"));
    }

    @Test public void omitsFromWhenUnknown() {
        assertTrue(MailMsg.build("", "y@gmail.com", "s", "b").startsWith("To: <y@gmail.com>"));
    }

    @Test public void buildsMultipartWithAttachments() {
        byte[] jpg = {(byte) 0xff, (byte) 0xd8, (byte) 0xff, 1, 2, 3};
        String m = MailMsg.build("x@gmail.com", "y@gmail.com", "s", "本文", java.util.Arrays.asList(new MailMsg.Att("img01.jpg", "image/jpeg", jpg)));
        assertTrue(m.contains("Content-Type: multipart/mixed; boundary=\"vertex_"));
        assertTrue(m.contains("Content-Disposition: attachment; filename=\"img01.jpg\""));
        assertTrue(m.contains(java.util.Base64.getEncoder().encodeToString(jpg)));
        assertTrue(m.trim().endsWith("--"));
        assertFalse(MailMsg.build("", "y@gmail.com", "s", "b", null).contains("multipart"));
    }
}
