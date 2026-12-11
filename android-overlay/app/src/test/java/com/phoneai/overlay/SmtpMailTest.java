package com.phoneai.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;

import org.junit.Test;

public class SmtpMailTest {
    @Test public void validatesAddresses() {
        assertTrue(SmtpMail.valid("a.b@gmail.com"));
        assertFalse(SmtpMail.valid("a b@gmail.com"));
        assertFalse(SmtpMail.valid("nope"));
        assertFalse(SmtpMail.valid(null));
    }

    @Test public void dotStuffsLinesStartingWithDot() {
        assertEquals("a\r\n..b\r\nc", SmtpMail.dotStuff("a\r\n.b\r\nc"));
    }

    @Test public void messageEncodesUtf8SubjectAndBody() {
        String m = SmtpMail.message("x@gmail.com", "y@gmail.com", "[Vertex] 通知摘要", "你好\n.點");
        assertTrue(m.contains("Subject: =?UTF-8?B?"));
        assertTrue(m.contains("Content-Transfer-Encoding: base64"));
        assertFalse(m.contains("你好"));   // 本文是 base64，不會有裸的中文或以「.」開頭的行
    }

    @Test public void conversePlaysSmtpAndSendsCredentials() throws Exception {
        String server = "220 hi\r\n250-x\r\n250 ok\r\n235 ok\r\n250 ok\r\n250 ok\r\n354 go\r\n250 queued\r\n";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        SmtpMail.converse(new BufferedReader(new StringReader(server)), out, "a@gmail.com", "pw", "b@gmail.com", SmtpMail.message("a@gmail.com", "b@gmail.com", "s", "body"));
        String sent = out.toString(StandardCharsets.UTF_8.name());
        assertTrue(sent.contains("EHLO "));
        assertTrue(sent.contains("RCPT TO:<b@gmail.com>"));
        assertTrue(sent.contains("\r\n.\r\n"));
        assertTrue(sent.contains("QUIT"));
    }

    @Test public void badLoginGivesReadableError() throws Exception {
        String server = "220 hi\r\n250 ok\r\n535 5.7.8 bad credentials\r\n";
        try {
            SmtpMail.converse(new BufferedReader(new StringReader(server)), new ByteArrayOutputStream(), "a@gmail.com", "pw", "b@gmail.com", "m");
            fail();
        } catch (java.io.IOException e) {
            assertTrue(e.getMessage().contains("應用程式密碼"));
        }
    }
}
