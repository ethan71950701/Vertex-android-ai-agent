package com.phoneai.overlay;

import android.net.DnsResolver;
import android.os.CancellationSignal;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 幫 cloudflared 查 DNS。Cloudflare 發布的 cloudflared 是給一般 Linux 的版本，查網址時自己讀 /etc/resolv.conf；
 * Android 沒有這個檔案，它就去問本機 127.0.0.1:53／[::1]:53，沒人回答（connection refused），要不到通道網址就結束。
 * 通道開著時：App 在本機 PORT 收 DNS 問題，用系統的 DnsResolver（手機現在的 DNS，私人 DNS 也算）查好回給它；
 * root 用 iptables／ip6tables 只把 root 程序（cloudflared 用 root 跑）送往本機 53 的 UDP 轉到 PORT。關通道就把規則拿掉。
 */
final class DnsRelay {
    private DnsRelay() { }

    static final int PORT = 47353;

    private static DatagramSocket sock4, sock6;
    private static ExecutorService pool;

    /** 開始代查並加上轉向規則。成功回 null，失敗回原因（通道還是會試著開）。 */
    static synchronized String start() {
        stop();
        try {
            pool = Executors.newFixedThreadPool(4);
            sock4 = new DatagramSocket(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT));
            listen(sock4);
            try {
                sock6 = new DatagramSocket(new InetSocketAddress(InetAddress.getByName("::1"), PORT));
                listen(sock6);
            } catch (Exception e) {
                sock6 = null;   // 沒有 IPv6 本機位址也沒關係
            }
        } catch (Exception e) {
            stop();
            return L.t("DNS 代查開不起來：") + e.getMessage();
        }
        Maintenance.suRun(rules("-D") + " 2>/dev/null; " + rules("-I"));
        return null;
    }

    static synchronized void stop() {
        Maintenance.suRun(rules("-D") + " 2>/dev/null");
        if (sock4 != null) sock4.close();
        if (sock6 != null) sock6.close();
        sock4 = null;
        sock6 = null;
        if (pool != null) pool.shutdownNow();
        pool = null;
    }

    /** 只轉 root（uid 0）送往本機 53 的 UDP；其他 App 不受影響。 */
    static String rules(String op) {
        String r4 = "iptables -t nat " + op + " OUTPUT -p udp -d 127.0.0.1 --dport 53 -m owner --uid-owner 0 -j REDIRECT --to-ports " + PORT;
        String r6 = "ip6tables -t nat " + op + " OUTPUT -p udp -d ::1 --dport 53 -m owner --uid-owner 0 -j REDIRECT --to-ports " + PORT;
        return r4 + "; " + r6;
    }

    private static void listen(DatagramSocket s) {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[4096];
            while (!s.isClosed()) {
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    s.receive(p);
                    byte[] q = new byte[p.getLength()];
                    System.arraycopy(p.getData(), p.getOffset(), q, 0, q.length);
                    InetAddress from = p.getAddress();
                    int port = p.getPort();
                    ExecutorService ex = pool;
                    if (ex != null) ex.execute(() -> answer(s, q, from, port));
                } catch (Exception e) {
                    if (s.isClosed()) return;
                }
            }
        }, "dns-relay");
        t.setDaemon(true);
        t.start();
    }

    private static void answer(DatagramSocket s, byte[] q, InetAddress to, int port) {
        byte[] a = resolve(q);
        if (a == null || a.length < 2) return;
        a[0] = q[0];   // 交易編號照問題的
        a[1] = q[1];
        try { s.send(new DatagramPacket(a, a.length, to, port)); } catch (Exception ignored) { }
    }

    /** 用系統 DNS 查原始 DNS 封包；5 秒沒回就放棄。 */
    static byte[] resolve(byte[] q) {
        if (q.length < 12) return null;
        final byte[][] out = new byte[1][];
        CountDownLatch done = new CountDownLatch(1);
        try {
            DnsResolver.getInstance().rawQuery(null, q, DnsResolver.FLAG_EMPTY, Runnable::run, new CancellationSignal(),
                    new DnsResolver.Callback<byte[]>() {
                        @Override public void onAnswer(byte[] answer, int rcode) { out[0] = answer; done.countDown(); }
                        @Override public void onError(DnsResolver.DnsException e) { done.countDown(); }
                    });
            done.await(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            return null;
        }
        return out[0];
    }
}
