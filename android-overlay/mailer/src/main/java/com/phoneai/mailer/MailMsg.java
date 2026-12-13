package com.phoneai.mailer;

import java.nio.charset.StandardCharsets;

/** 組出一封信（RFC 2822）：主旨與本文都用 UTF-8，本文用 base64，中文不會亂碼；有附件時是 multipart/mixed。 */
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

    /** 一個附件：檔名只用英數（例如 img3.jpg），內容是位元組。 */
    static final class Att {
        final String name, mime;
        final byte[] data;
        Att(String name, String mime, byte[] data) { this.name = name; this.mime = mime; this.data = data; }
    }

    private static String b64(byte[] b) { return java.util.Base64.getMimeEncoder(76, "\r\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(b); }

    /** 有附件的信：第一段是純文字本文，後面每個附件一段。沒有附件就跟 build 一樣。 */
    static String build(String from, String to, String subject, String body, java.util.List<Att> atts) {
        if (atts == null || atts.isEmpty()) return build(from, to, subject, body);
        String boundary = "vertex_" + Long.toHexString(System.nanoTime()) + "_" + Integer.toHexString(body.hashCode());
        StringBuilder sb = new StringBuilder();
        if (valid(from)) sb.append("From: <").append(from).append(">\r\n");
        sb.append("To: <").append(to).append(">\r\nSubject: =?UTF-8?B?")
                .append(java.util.Base64.getEncoder().encodeToString(subject.getBytes(StandardCharsets.UTF_8))).append("?=\r\n")
                .append("MIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=\"").append(boundary).append("\"\r\n\r\n");
        sb.append("--").append(boundary).append("\r\nContent-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n")
                .append(b64(body.getBytes(StandardCharsets.UTF_8))).append("\r\n");
        for (Att a : atts) {
            String name = a.name.replaceAll("[^A-Za-z0-9._-]", "_");
            sb.append("--").append(boundary).append("\r\nContent-Type: ").append(a.mime).append("; name=\"").append(name).append("\"\r\n")
                    .append("Content-Disposition: attachment; filename=\"").append(name).append("\"\r\nContent-Transfer-Encoding: base64\r\n\r\n")
                    .append(b64(a.data)).append("\r\n");
        }
        sb.append("--").append(boundary).append("--\r\n");
        return sb.toString();
    }
}
