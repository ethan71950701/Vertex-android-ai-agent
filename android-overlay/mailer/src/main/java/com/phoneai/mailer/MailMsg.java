package com.phoneai.mailer;

import java.nio.charset.StandardCharsets;

/** 組出一封純文字信（RFC 2822）：主旨與本文都用 UTF-8，本文用 base64，中文不會亂碼。 */
final class MailMsg {
    private MailMsg() { }

    static boolean valid(String addr) { return addr != null && addr.matches("[^\\s@<>\"',;:]+@[^\\s@<>\"',;:]+\\.[^\\s@<>\"',;:]+"); }

    /** from 可以是空的（Gmail API 會自動用登入的帳號當寄件人）。 */
    static String build(String from, String to, String subject, String body) {
        String b64 = java.util.Base64.getMimeEncoder(76, "\r\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(body.getBytes(StandardCharsets.UTF_8));
        return (valid(from) ? "From: <" + from + ">\r\n" : "") + "To: <" + to + ">\r\nSubject: =?UTF-8?B?"
                + java.util.Base64.getEncoder().encodeToString(subject.getBytes(StandardCharsets.UTF_8)) + "?=\r\n"
                + "MIME-Version: 1.0\r\nContent-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n" + b64 + "\r\n";
    }
}
