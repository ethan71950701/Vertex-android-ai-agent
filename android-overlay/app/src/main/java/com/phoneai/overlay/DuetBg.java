package com.phoneai.overlay;

import android.content.Context;
import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 手錶傳話的主要做法：在 root 背景螢幕（虛擬螢幕，你的畫面不會動）上，用「分享文字」把手錶講的話送進 Claude Duet，
 * 按送出，再直接從那個畫面讀 Claude 的回覆。Claude Duet 開在前面時不會發通知，所以只靠通知抓不到回覆；這裡改成讀畫面。
 * 需要 root（建立背景螢幕）和 Vertex 的無障礙服務（讀寫背景螢幕上的畫面）。
 * 背景螢幕正被 AI 任務使用時不碰它，改走通知回覆。
 */
final class DuetBg {
    private DuetBg() { }

    static final String DUET = WatchRelay.DUET;
    static final long REPLY_TIMEOUT_MS = 180_000;   // 最多等 Claude 回覆多久
    static final int STABLE_ROUNDS = 5;            // 回覆連續幾次（每次 1 秒）沒變，就當作寫完了

    /** 送出的結果；ok = false 時 note 是原因（呼叫端改走其他做法）。 */
    static final class Sent {
        final boolean ok;
        final String note;
        final Set<String> before;
        final String text;
        Sent(boolean ok, String note, Set<String> before, String text) { this.ok = ok; this.note = note; this.before = before; this.text = text; }
    }

    /** 現在能不能用背景螢幕送（不會卡住太久；在背景執行緒呼叫）。 */
    static boolean usable(Context c) {
        return RippleAccessibilityService.instance != null && Root.available() && !BgDisplay.active && !AgentLoop.busy();
    }

    /** 建立背景螢幕、用分享打開 Claude Duet、送出。成功時背景螢幕保持開著，讀完回覆後呼叫 finish()。 */
    static Sent send(Context c, String text) {
        if (!BgDisplay.start(c, DUET)) return new Sent(false, L.t("背景螢幕建立失敗"), null, text);
        int vd = BgDisplay.id;
        String share = Maintenance.suRun("cmd package query-activities --brief -a android.intent.action.SEND -t text/plain " + DUET + " 2>/dev/null");
        String comp = null;
        if (share != null) for (String line : share.split("\n")) {
            line = line.trim();
            if (line.startsWith(DUET + "/")) { comp = line; break; }
        }
        if (comp != null) {
            Maintenance.suRun("am start --display " + vd + " -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT " + quote(text) + " -n " + comp);
        } else {
            Maintenance.suRun(BgDisplay.launch(DUET, vd));
        }

        AccessibilityNodeInfo root = null;
        for (int i = 0; i < 40 && root == null; i++) { sleep(250); root = duetRoot(); }
        if (root == null) { finish(); return new Sent(false, L.t("背景螢幕上看不到 Claude Duet"), null, text); }
        sleep(1200);   // 等畫面和分享進來的文字就緒

        root = duetRoot();
        Set<String> before = new HashSet<>(texts(root));
        String key = keyOf(text);
        String inInput = RippleAccessibilityService.focusedInputText();
        boolean alreadySent = (inInput == null || inInput.isEmpty()) && containsKey(texts(root), key);
        if (!alreadySent) {
            if (inInput == null || !inInput.contains(key)) {
                boolean typed = false;
                for (int i = 0; i < 3 && !typed; i++) { typed = RippleAccessibilityService.setFocusedText(text, false); if (!typed) sleep(500); }
                if (!typed) { finish(); return new Sent(false, L.t("找不到 Claude Duet 的輸入框"), null, text); }
                sleep(400);
            }
            boolean pressed = clickSend(duetRoot()) || RippleAccessibilityService.imeEnter();
            if (!pressed) { finish(); return new Sent(false, L.t("找不到 Claude Duet 的送出鍵"), null, text); }
        }
        // 確認送出：輸入框清空，或畫面上出現我們的話
        boolean confirmed = false;
        for (int i = 0; i < 20 && !confirmed; i++) {
            sleep(300);
            String now = RippleAccessibilityService.focusedInputText();
            confirmed = (now != null && !now.contains(key)) || containsKey(texts(duetRoot()), key);
        }
        if (!confirmed) { finish(); return new Sent(false, L.t("按了送出，但看不出有送出去"), null, text); }
        String where = title(duetRoot());
        return new Sent(true, L.t("已在背景送進 Claude Duet") + (where.isEmpty() ? "。" : "（" + where + "）。"), before, text);
    }

    /** 等 Claude 寫完回覆，回傳回覆文字；等不到回 null。結束後收掉背景螢幕。 */
    static String awaitReply(Sent s) {
        try {
            long until = System.currentTimeMillis() + REPLY_TIMEOUT_MS;
            String last = "";
            int stable = 0;
            String key = keyOf(s.text);
            while (System.currentTimeMillis() < until) {
                sleep(1000);
                AccessibilityNodeInfo root = duetRoot();
                if (root == null) continue;
                List<String> all = texts(root);
                String reply = replyFrom(all, s.before, key);
                boolean writing = hasStop(root);
                if (!reply.isEmpty() && reply.equals(last) && !writing) {
                    if (++stable >= STABLE_ROUNDS) return reply;
                } else {
                    stable = 0;
                    last = reply;
                }
            }
            return last.isEmpty() ? null : last + "\n" + L.t("（等太久，可能還沒寫完）");
        } finally {
            finish();
        }
    }

    static void finish() {
        try { BgDisplay.stop(); } catch (Throwable ignored) { }
    }

    // ---------- 讀畫面 ----------

    /** 背景螢幕上 Claude Duet 的視窗根節點；沒有回 null。 */
    static AccessibilityNodeInfo duetRoot() {
        RippleAccessibilityService s = RippleAccessibilityService.instance;
        if (s == null || !BgDisplay.active) return null;
        try {
            android.util.SparseArray<List<AccessibilityWindowInfo>> all = s.getWindowsOnAllDisplays();
            List<AccessibilityWindowInfo> wins = all == null ? null : all.get(BgDisplay.id);
            if (wins == null) return null;
            for (AccessibilityWindowInfo w : wins) {
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo r = w.getRoot();
                if (r != null && DUET.equals(String.valueOf(r.getPackageName()))) return r;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    /** 畫面上看得到的文字，依畫面順序（略過輸入框和短的按鈕字）。 */
    static List<String> texts(AccessibilityNodeInfo root) {
        List<String> out = new ArrayList<>();
        if (root == null) return out;
        ArrayDeque<AccessibilityNodeInfo> stack = new ArrayDeque<>();
        stack.push(root);
        int visited = 0;
        while (!stack.isEmpty() && visited++ < 4000) {
            AccessibilityNodeInfo n = stack.pop();
            if (n == null) continue;
            if (n.isVisibleToUser() && !n.isEditable()) {
                CharSequence t = n.getText();
                if (t == null || t.length() == 0) t = n.getContentDescription();
                String v = t == null ? "" : t.toString().trim();
                if (!v.isEmpty() && !(n.isClickable() && v.length() <= 20)) out.add(v);
            }
            for (int i = n.getChildCount() - 1; i >= 0; i--) stack.push(n.getChild(i));
        }
        return out;
    }

    /** 從畫面文字裡挑出 Claude 的回覆：我們那句話之後的文字；那句話已經捲出畫面，就用送出前沒有的文字。 */
    static String replyFrom(List<String> all, Set<String> before, String key) {
        int mine = -1;
        for (int i = 0; i < all.size(); i++) if (all.get(i).contains(key)) mine = i;
        StringBuilder sb = new StringBuilder();
        for (int i = mine + 1; i < all.size(); i++) {
            String v = all.get(i);
            if (before.contains(v)) continue;   // 送出前就在畫面上的（舊訊息、固定的說明文字）
            if (v.contains(key)) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(v);
        }
        String r = sb.toString().trim();
        return r.length() > WatchRelay.MAX_REPLY ? r.substring(0, WatchRelay.MAX_REPLY) + "…" : r;
    }

    /** 畫面上有「停止」鈕：Claude 還在寫。 */
    static boolean hasStop(AccessibilityNodeInfo root) {
        if (root == null) return false;
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int visited = 0;
        while (!q.isEmpty() && visited++ < 4000) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            if (n.isVisibleToUser() && n.isClickable()) {
                CharSequence d = n.getContentDescription(), t = n.getText();
                String label = ((d == null ? "" : d) + " " + (t == null ? "" : t)).trim();
                if (label.length() <= 20 && label.matches("(?is).*(stop|停止).*")) return true;
            }
            for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
        }
        return false;
    }

    /** 畫面最上面的一段文字（通常是對話標題），給手錶看送到哪裡。 */
    static String title(AccessibilityNodeInfo root) {
        if (root == null) return "";
        Rect r = new Rect();
        String best = "";
        int bestTop = Integer.MAX_VALUE;
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int visited = 0;
        while (!q.isEmpty() && visited++ < 4000) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            CharSequence t = n.getText();
            if (n.isVisibleToUser() && t != null && t.toString().trim().length() > 0 && !n.isEditable()) {
                n.getBoundsInScreen(r);
                if (r.top < bestTop) { bestTop = r.top; best = t.toString().trim(); }
            }
            for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
        }
        return best.length() > 30 ? best.substring(0, 30) + "…" : best;
    }

    /** 在 Claude Duet 的畫面上找「送出」鈕並按下（最靠下的那個）。 */
    static boolean clickSend(AccessibilityNodeInfo root) {
        if (root == null) return false;
        AccessibilityNodeInfo best = null;
        int bestTop = -1;
        Rect r = new Rect();
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int visited = 0;
        while (!q.isEmpty() && visited++ < 4000) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            CharSequence d = n.getContentDescription(), t = n.getText();
            String label = (d == null ? "" : d.toString()) + " " + (t == null ? "" : t.toString());
            if (n.isVisibleToUser() && n.isEnabled() && label.matches("(?is).*(send|傳送|送出|发送|傳出).*") && label.trim().length() <= 30) {
                AccessibilityNodeInfo target = n;
                while (target != null && !target.isClickable()) target = target.getParent();
                if (target != null) {
                    target.getBoundsInScreen(r);
                    if (r.top > bestTop) { bestTop = r.top; best = target; }
                }
            }
            for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
        }
        return best != null && best.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    // ---------- 小工具 ----------

    /** 用來在畫面上認出我們那句話的一小段（前 20 個字，去掉頭尾空白）。 */
    static String keyOf(String text) {
        String t = text == null ? "" : text.trim().replace('\n', ' ');
        return t.length() > 20 ? t.substring(0, 20) : t;
    }

    static boolean containsKey(List<String> all, String key) {
        if (key.isEmpty()) return false;
        for (String v : all) if (v.replace('\n', ' ').contains(key)) return true;
        return false;
    }

    /** shell 單引號字串。 */
    static String quote(String s) { return "'" + s.replace("'", "'\\''") + "'"; }

    private static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) { } }
}
