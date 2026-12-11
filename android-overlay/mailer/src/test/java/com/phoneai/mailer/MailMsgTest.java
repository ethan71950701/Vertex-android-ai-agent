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
}
