package com.phoneai.mailer;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** 最小的 Gmail SMTP 寄信（SSL 465、AUTH PLAIN）。純 Java、沒有第三方函式庫，可以用假伺服器測。 */
final class SmtpMail {
    private SmtpMail() { }

    static final String HOST = "smtp.gmail.com";
    static final int PORT = 465;

    static boolean valid(String addr) { return addr != null && addr.matches("[^\\s@<>\"',;:]+@[^\\s@<>\"',;:]+\\.[^\\s@<>\"',;:]+"); }

    static void send(String user, String pw, String to, String subject, String body) throws Exception {
        javax.net.ssl.SSLSocket s = (javax.net.ssl.SSLSocket) javax.net.ssl.SSLSocketFactory.getDefault().createSocket();
        try {
            s.connect(new java.net.InetSocketAddress(HOST, PORT), 15_000);
            s.setSoTimeout(20_000);
            s.startHandshake();
            converse(new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8)), s.getOutputStream(), user, pw, to, message(user, to, subject, body));
        } finally {
            try { s.close(); } catch (Exception ignored) { }
        }
    }

    // ---- SMTP（純文字協定，沒有第三方函式庫；可以用假伺服器測） ----

    static String message(String from, String to, String subject, String body) {
        String b64 = java.util.Base64.getMimeEncoder(76, "\r\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(body.getBytes(StandardCharsets.UTF_8));
        return "From: <" + from + ">\r\nTo: <" + to + ">\r\nSubject: =?UTF-8?B?"
                + java.util.Base64.getEncoder().encodeToString(subject.getBytes(StandardCharsets.UTF_8)) + "?=\r\n"
                + "MIME-Version: 1.0\r\nContent-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n" + b64 + "\r\n";
    }

    private static String reply(BufferedReader in, String expect, int pwLen) throws Exception {
        String line, last;
        do {   // 多行回應：前面幾行是「250-」，最後一行是「250 」
            line = in.readLine();
            if (line == null) throw new java.io.IOException("伺服器中斷連線");
            last = line;
        } while (line.length() >= 4 && line.charAt(3) == '-');
        if (!last.startsWith(expect)) {
            if (last.startsWith("535")) throw new java.io.IOException("Gmail 拒絕登入：帳號或應用程式密碼不對（目前密碼 " + pwLen + " 碼，應該是 16 碼；寄信帳號要開兩步驟驗證才能產生應用程式密碼）");
            throw new java.io.IOException("SMTP 回應錯誤：" + (last.length() > 80 ? last.substring(0, 80) : last));
        }
        return last;
    }

    private static void cmd(OutputStream out, String s) throws Exception {
        out.write((s + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    static void converse(BufferedReader in, OutputStream out, String user, String pw, String to, String msg) throws Exception {
        reply(in, "220", pw.length());
        cmd(out, "EHLO vertex.local"); reply(in, "250", pw.length());
        String auth = java.util.Base64.getEncoder().encodeToString(("\0" + user + "\0" + pw).getBytes(StandardCharsets.UTF_8));
        cmd(out, "AUTH PLAIN " + auth); reply(in, "235", pw.length());
        cmd(out, "MAIL FROM:<" + user + ">"); reply(in, "250", pw.length());
        cmd(out, "RCPT TO:<" + to + ">"); reply(in, "250", pw.length());
        cmd(out, "DATA"); reply(in, "354", pw.length());
        out.write(dotStuff(msg).getBytes(StandardCharsets.UTF_8));
        cmd(out, "."); reply(in, "250", pw.length());
        try { cmd(out, "QUIT"); } catch (Exception ignored) { }
    }

    /** SMTP 規定：本文裡以「.」開頭的行要多加一個「.」。 */
    static String dotStuff(String s) { return s.replaceAll("(?m)^\\.", ".."); }
}
