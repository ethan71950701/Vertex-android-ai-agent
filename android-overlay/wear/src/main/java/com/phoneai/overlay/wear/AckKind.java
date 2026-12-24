package com.phoneai.overlay.wear;

/**
 * 送出結果分成幾種：送出中、送到了、要你自己處理、失敗。失敗和要你處理的才顯示文字。
 * 手機把種類接在文字後面（看不見的 U+2063，種類＋1 個；見手機的 AckKind）；舊版手機沒有接，才從文字猜。純 Java，可單元測試。
 */
final class AckKind {
    private AckKind() { }

    static final int PROGRESS = 0, OK = 1, INFO = 2, FAIL = 3;
    private static final char MARK = '\u2063';

    static String encode(int kind, String text) {
        StringBuilder sb = new StringBuilder(text);
        for (int i = 0; i <= kind; i++) sb.append(MARK);
        return sb.toString();
    }

    static String text(String s) {
        int e = s.length();
        while (e > 0 && s.charAt(e - 1) == MARK) e--;
        return s.substring(0, e);
    }

    static int of(String s) {
        int n = s.length() - text(s).length();
        return n >= 1 && n <= FAIL + 1 ? n - 1 : guess(s);
    }

    /** 舊版手機傳來的：從文字猜。 */
    private static int guess(String t) {
        if (t.matches("(?s).*(沒送出|沒成功|出錯|找不到|無法|失敗|沒有收到|沒有裝|沒開|不接受|看不出|截不到|Failed|failed|Could not|couldn't).*")) return FAIL;
        if (t.contains("按送出")) return INFO;
        if (t.contains("正在") || t.endsWith("…")) return PROGRESS;
        return OK;
    }
}
