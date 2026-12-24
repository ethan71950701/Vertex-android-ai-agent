package com.phoneai.overlay;

/**
 * 背景螢幕上按了 Claude Duet 的送出鍵之後，從一次次截圖認字的結果判斷有沒有送出去。純 Java，可單元測試。
 * 三種結論：DONE 確定送出；NOT_SENT 分享卡片還在，確定沒送；UNKNOWN 看不出來（可能送了，不能再送一次）。
 */
final class SendCheck {
    enum Result { DONE, NOT_SENT, UNKNOWN }

    private final boolean hadCard;   // 按之前認得出分享卡片
    private final int keyBefore;     // 按之前我們那句話的位置（-1＝沒看到）
    private int gone;                // 連續幾次讀得到字、但沒有卡片
    private Boolean cardLast;        // 最後一次讀得到字時，卡片還在不在
    private boolean done;

    SendCheck(boolean hadCard, int keyBefore) { this.hadCard = hadCard; this.keyBefore = keyBefore; }

    /** 一次截圖的結果；lines＝認到幾行字（0 表示這次沒認到，不算數）。回傳 true 表示已經確定送出，不用再看。 */
    boolean feed(int lines, boolean card, int keyPos) {
        if (lines == 0) return done;   // 認字失敗或畫面還沒好：以前這種會被當成「卡片不見了＝送出了」
        cardLast = card;
        gone = card ? 0 : gone + 1;
        if (hadCard) done = !card && (keyPos >= 0 || gone >= 2);
        else done = !card && keyPos >= 0 && keyPos != keyBefore;
        return done;
    }

    Result result() {
        if (done) return Result.DONE;
        return Boolean.TRUE.equals(cardLast) ? Result.NOT_SENT : Result.UNKNOWN;
    }
}
