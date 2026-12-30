package com.phoneai.overlay;

/** 遠端操作（RemoteControl）的兩個安全判斷，純 Java，可單元測試。 */
final class RemoteGuard {
    private RemoteGuard() { }

    /** 背景螢幕自己關掉之後（閒置太久、使用者關掉預覽…），下一個工具該怎麼辦。 */
    enum AfterLost {
        BLOCK,   // 不執行：不然點擊、打字會落在使用者的主畫面
        NOTE,    // 照做（只是看），但要講清楚現在看到的是主畫面
        CLEAR,   // 照做：重新開 App 或收掉背景螢幕，都表示對方知道現在在哪個畫面
        IGNORE   // 跟畫面無關
    }

    static AfterLost afterLost(String tool) {
        switch (tool) {
            case "tap": case "long_press": case "swipe": case "type_text": case "press_key": return AfterLost.BLOCK;
            case "screen_read": case "screenshot": return AfterLost.NOTE;
            case "open_app": case "close_background": return AfterLost.CLEAR;
            default: return AfterLost.IGNORE;
        }
    }

    /** 這個動作會不會碰到畫面上的東西（點、滑、打字、Enter…）。只列出不會的，其他一律算會。 */
    static boolean touches(String action) {
        switch (action) {
            case "back": case "home": case "open": case "close_background": case "wait": return false;
            default: return true;
        }
    }

    /**
     * 讀不到畫面時（無障礙沒開、讀不到前景 App、或畫面上一個元件都沒有），程式認不出銀行 App 和「付款」「傳送」這類按鈕，
     * 所以會看到或改變畫面的動作要先問使用者。返回、回桌面不會送出東西，不用問。回傳「不再問」紀錄用的類別；不用問回 null。
     */
    static String blindKey(String tool, String key, String fg, boolean noElements) {
        boolean noApp = fg == null || fg.isEmpty();
        if (!noApp && !noElements) return null;
        switch (tool) {
            case "screenshot": case "tap": case "long_press": case "swipe": case "type_text": break;
            case "press_key": if ("enter".equals(key)) break; return null;
            default: return null;
        }
        return noApp ? "blind" : "blind:" + fg;
    }
}
