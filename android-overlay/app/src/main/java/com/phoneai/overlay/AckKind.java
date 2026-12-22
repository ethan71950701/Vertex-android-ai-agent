package com.phoneai.overlay;

/**
 * 手機回報給手錶的送出結果種類。直接接在文字後面傳（看不見的 U+2063，種類＋1 個），手錶不用再從文字猜；
 * 舊版手錶 App 收到也只是照常顯示文字。手錶那邊對應的是 wear 的 AckKind，兩邊要一致。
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
}
