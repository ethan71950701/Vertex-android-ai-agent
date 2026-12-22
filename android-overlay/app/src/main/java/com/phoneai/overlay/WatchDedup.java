package com.phoneai.overlay;

import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * 傳到手錶的回覆有兩條路（⌚ 開頭的通知、連接器的 send_to_watch），同一段話只送一次；內容不同的一定要送。
 * 只比內容，不看「這次問題有沒有送過東西」：Claude 常常先回一句「我查一下」，後面才是正式答案。純 Java，可單元測試。
 */
final class WatchDedup {
    private static final class Item {
        final String text; final long at;
        Item(String text, long at) { this.text = text; this.at = at; }
    }

    private static final int MAX = 40, MIN_PART = 6;
    private final ArrayDeque<Item> sent = new ArrayDeque<>();

    /** 比對用：去掉 ⌚、空白、標點（通知會把 Markdown 符號拿掉）；全是符號就用原文。 */
    static String norm(String s) {
        if (s == null) return "";
        String n = s.replaceAll("[\\s\\p{P}\\p{S}\\uFE0F]", "");
        return n.isEmpty() ? s.trim() : n;
    }

    /** already 已經把 text 的內容都講完了（一樣，或 text 是它的一部分）。反過來 text 比較長就不算，要送完整的。 */
    static boolean covers(String already, String text) {
        String a = norm(already), t = norm(text);
        if (t.isEmpty()) return false;
        return a.equals(t) || t.length() >= MIN_PART && a.contains(t);
    }

    /** since 之後已經送過這段話了嗎。 */
    synchronized boolean seen(String text, long since) {
        for (Item i : sent) if (i.at >= since && covers(i.text, text)) return true;
        return false;
    }

    synchronized void add(String text, long at) {
        sent.addLast(new Item(text, at));
        while (sent.size() > MAX) sent.removeFirst();
    }

    /** 沒送成功：拿掉，之後才送得出去。 */
    synchronized void remove(String text) {
        for (Iterator<Item> it = sent.descendingIterator(); it.hasNext(); ) if (it.next().text.equals(text)) { it.remove(); return; }
    }
}
