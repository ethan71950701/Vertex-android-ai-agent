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
 * 需要 root（建立背景螢幕）。背景螢幕上 Claude Duet 的元件無障礙讀不到，所以那裡改看截圖（DuetOcr）；你正開著 Claude Duet 時才用無障礙。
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
        boolean ocr;   // 背景螢幕：看截圖讀字（無障礙讀不到 Compose 畫面）
        boolean maybe; // 按了送出、但看不出有沒有送出去：不能改用別的方式再送一次，會重複
        boolean front; // 你正開著 Claude Duet：只把字放進去，送出留給你按
        Sent(boolean ok, String note, Set<String> before, String text) { this.ok = ok; this.note = note; this.before = before; this.text = text; }
    }

    /** 現在能不能用這個做法送（不會卡住太久；在背景執行緒呼叫）。背景螢幕正被 AI 任務用著時不碰它。 */
    static boolean usable(Context c) {
        return Root.available() && !BgDisplay.active && !AgentLoop.busy() && display < 0
                && WatchExt.ocrReady(c);   // 模型被系統清掉了就不要按：看不懂畫面，會分不出有沒有送出去
    }

    private static volatile boolean held;     // 這次佔住了 AgentLoop 的門，finish() 要放開
    static volatile int display = -1;         // 這次在哪個螢幕上操作 Claude Duet（0 = 主螢幕）；-1 = 沒在用
    static volatile boolean reading;          // 正在畫面上等 Claude 的回覆（通知那邊就不用再轉）
    static final String SHARE_LABEL = "(?s).*(從其他應用程式分享|从其他应用程序分享|從其他應用程式|Shared from|Share from).*";

    /**
     * 用分享把文字送進 Claude Duet 並按送出。分享進去的字不會進輸入框，而是變成輸入框上方一張「從其他應用程式分享」的卡片，按送出箭頭就送出。
     * 你正開著 Claude Duet：直接在主螢幕上送（看得到，但不搶別的畫面）。
     * 不然：先把 Claude Duet 關掉（它本來開在主螢幕上的話，系統會把整個 App 拉回主螢幕，不會在背景螢幕另開一個），再在背景螢幕上打開。
     * 成功或失敗後呼叫端都要呼叫 finish() 收掉背景螢幕。回覆由主聊天室的 Claude 用連接器的 send_to_watch 傳回手錶。
     */
    static Sent send(Context c, String text) {
        if (!AgentLoop.holdForWatch()) return new Sent(false, L.t("手機正在做別的自動操作"), null, text);
        held = true;   // 從這裡到 finish()，別的任務和遠端操作都進不來
        if (BgDisplay.active) return new Sent(false, L.t("背景螢幕正在用"), null, text);   // 佔住門之前剛好有人開了（或上一個任務還留著）
        String comp = shareComponent();
        if (comp == null) return new Sent(false, L.t("Claude Duet 不接受分享文字"), null, text);
        boolean front = userIsInDuet(c);
        int vd;
        if (front) {
            vd = 0;
        } else {
            Maintenance.suRun("am force-stop " + DUET);
            if (!BgDisplay.start(c, DUET, true)) return new Sent(false, L.t("背景螢幕建立失敗"), null, text);
            vd = BgDisplay.id;
        }
        display = vd;
        // 0x18000000 = NEW_TASK | MULTIPLE_TASK：開一個新的 Claude Duet，不要把主螢幕上那個拉過來
        Maintenance.suRun("am start --display " + vd + (front ? "" : " -f 0x18000000") + " -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT " + quote(text) + " -n " + comp);

        if (vd > 0) {
            wakeIfAsleep(c, vd);
            return sendOcr(c, text, vd);
        }
        // 你正開著 Claude Duet：主螢幕的元件一樣讀不到、座標也跟背景螢幕不同，亂按可能按錯。
        // 只把字放成輸入框上方的分享卡片，由你自己按送出（你本來就在看這個畫面）
        Sent f = new Sent(true, L.t("你正開著 Claude Duet，字已經放在輸入框上方，按送出就好。"), null, text);
        f.front = true;
        return f;
    }

    /** 舊的主螢幕做法（看無障礙元件）：Claude Duet 是 Compose 畫面讀不到，現在不用了，留著給之後參考。 */
    static Sent sendA11y(Context c, String text, int vd, boolean front) {
        if (RippleAccessibilityService.instance == null) { finish(); return new Sent(false, L.t("無障礙服務沒開"), null, text); }

        String key = keyOf(text);
        AccessibilityNodeInfo root = null;
        boolean card = false;
        for (int i = 0; i < 48 && !card; i++) {   // 最多等 12 秒：App 打開、分享卡片出現
            sleep(250);
            root = duetRoot();
            if (root == null) continue;
            // 卡片上的字是可點的短字（例如「從其他應用程式分享」），所以這裡要看全部的字，不能略過按鈕字
            List<String> t = allTexts(root);
            card = anyMatches(t, SHARE_LABEL) || containsKey(t, key);
        }
        if (root == null) { finish(); return new Sent(false, front ? L.t("Claude Duet 沒有出現") : L.t("背景螢幕上看不到 Claude Duet"), null, text); }
        if (!card) {
            // 沒認出分享卡片：先試著填進輸入框；填不進去也照樣按送出，最後再看我們的話有沒有出現在對話裡
            for (int i = 0; i < 2; i++) { if (RippleAccessibilityService.setFocusedText(text, false)) break; sleep(500); }
            sleep(400);
        }
        sleep(300);
        root = duetRoot();
        Set<String> before = new HashSet<>(texts(root));
        Set<String> beforeAll = new HashSet<>(allTexts(root));
        if (!clickSend(root, vd) && !RippleAccessibilityService.imeEnter()) { dump(root, "no-send"); finish(); return new Sent(false, L.t("找不到 Claude Duet 的送出鍵"), null, text); }

        // 確認送出：分享卡片不見了（或輸入框清空），而且我們的話還在畫面上（變成一則訊息）
        boolean confirmed = false;
        for (int i = 0; i < 30 && !confirmed; i++) {
            sleep(300);
            AccessibilityNodeInfo r = duetRoot();
            if (r == null) continue;
            List<String> t = allTexts(r);
            if (card) confirmed = !anyMatches(t, SHARE_LABEL) && containsKey(t, key);
            else confirmed = newTextWithKey(t, beforeAll, key);
        }
        if (!confirmed) { dump(duetRoot(), "not-confirmed"); finish(); return new Sent(false, L.t("按了送出，但看不出有送出去"), null, text); }
        reading = true;
        String where = title(duetRoot());
        String how = front ? L.t("已送進 Claude Duet") : L.t("已在背景送進 Claude Duet");
        return new Sent(true, how + (where.isEmpty() ? "。" : "（" + where + "）。"), before, text);
    }

    /**
     * 背景螢幕的做法：看截圖。Claude Duet 在背景螢幕上的元件無障礙讀不到（空的），所以用截圖加文字辨識認分享卡片，
     * 用固定座標（或自動找到的位置）按送出鍵，再看我們的話有沒有變成一則訊息。
     */
    static Sent sendOcr(Context c, String text, int vd) {
        android.graphics.Bitmap b = null;
        List<DuetOcr.Line> lines = new ArrayList<>();
        boolean card = false;
        for (int i = 0; i < 12 && !card; i++) {   // 最多等約 15 秒：App 打開、分享卡片出現
            sleep(1000);
            b = DuetOcr.shot(vd);
            if (b == null) continue;
            lines = DuetOcr.read(b);
            card = anyMatches(DuetOcr.texts(lines), SHARE_LABEL) || DuetOcr.hasKey(lines, text);
        }
        if (b == null) { finish(); return new Sent(false, L.t("截不到背景螢幕的畫面"), null, text); }
        if (!card) sleep(1500);   // 沒認出卡片也試著按（可能只是字沒認到），最後再確認
        b = DuetOcr.shot(vd);
        lines = DuetOcr.read(b);
        Set<String> before = new HashSet<>();
        for (DuetOcr.Line l : lines) before.add(DuetOcr.norm(l.text));
        int keyBefore = DuetOcr.keyBottom(lines, text);   // 卡片裡我們那句話的位置（送出後它會跑到對話裡）
        int[] p = DuetOcr.sendPoint(c, b);
        DuetOcr.tap(vd, p);

        SendCheck check = new SendCheck(card, keyBefore);
        boolean confirmed = false;
        List<DuetOcr.Line> after = lines;
        android.graphics.Bitmap ab = b;
        for (int i = 0; i < 8 && !confirmed; i++) {   // 最多看約 12 秒
            sleep(1200);
            android.graphics.Bitmap nb = DuetOcr.shot(vd);
            if (nb == null) continue;
            ab = nb;
            after = DuetOcr.read(nb);
            confirmed = check.feed(after.size(), anyMatches(DuetOcr.texts(after), SHARE_LABEL), DuetOcr.keyBottom(after, text));
        }
        if (!confirmed) {
            boolean notSent = check.result() == SendCheck.Result.NOT_SENT;
            DuetOcr.dump(ab, after, "ocr-not-confirmed card=" + card + " result=" + check.result(), p);
            finish();
            if (!notSent) {
                Sent m = new Sent(false, L.t("可能已經送出，但看不出來，所以沒有再送一次。請到 Claude Duet 看一下。"), null, text);
                m.maybe = true;
                return m;
            }
            return new Sent(false, L.t("按了送出鍵，但看不出有送出去（截圖存在「下載/vertex_duet_shot.png」）"), null, text);
        }
        reading = true;
        Sent s = new Sent(true, L.t("已在背景送進 Claude Duet。"), before, text);
        s.ocr = true;
        return s;
    }

    /** 看截圖等 Claude 寫完：我們那句話下面、輸入框上面，送出前沒有的字；連續幾次沒變就當作寫完。 */
    static String awaitReplyOcr(Sent s) {
        long until = System.currentTimeMillis() + REPLY_TIMEOUT_MS;
        String last = "";
        int stable = 0;
        android.graphics.Bitmap lastShot = null;
        List<DuetOcr.Line> lastLines = null;
        while (System.currentTimeMillis() < until) {
            sleep(2000);
            android.graphics.Bitmap b = DuetOcr.shot(display);
            if (b == null) continue;
            List<DuetOcr.Line> lines = DuetOcr.read(b);
            lastShot = b; lastLines = lines;
            String reply = replyFromOcr(lines, s, b.getHeight());
            if (!reply.isEmpty() && reply.equals(last)) {
                if (++stable >= 3) return reply;   // 約 6 秒沒變
            } else {
                stable = 0;
                last = reply;
            }
        }
        if (last.isEmpty()) DuetOcr.dump(lastShot, lastLines, "ocr-no-reply", null);
        return last.isEmpty() ? null : last + "\n" + L.t("（等太久，可能還沒寫完）");
    }

    static String replyFromOcr(List<DuetOcr.Line> lines, Sent s, int h) {
        int from = DuetOcr.keyBottom(lines, s.text);
        int to = DuetOcr.composerTop(lines, h);
        int top = (int) (h * 0.07f);   // 上面的標題列
        StringBuilder sb = new StringBuilder();
        for (DuetOcr.Line l : lines) {
            if (l.box.top <= from || l.box.top < top || l.box.bottom > to) continue;
            String n = DuetOcr.norm(l.text);
            if (n.isEmpty() || s.before.contains(n)) continue;   // 送出前就在畫面上的
            if (l.text.matches(DuetOcr.CHROME)) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(l.text);
        }
        String r = sb.toString().trim();
        return r.length() > WatchRelay.MAX_REPLY ? r.substring(0, WatchRelay.MAX_REPLY) + "…" : r;
    }

    /** Claude Duet 接收分享文字的畫面（套件/類別）；沒有回 null。 */
    static String shareComponent() {
        String out = Maintenance.suRun("cmd package query-activities --brief -a android.intent.action.SEND -t text/plain " + DUET + " 2>/dev/null");
        if (out != null) for (String line : out.split("\n")) {
            line = line.trim();
            if (line.startsWith(DUET + "/")) return line;
        }
        return null;
    }

    /** 你現在正開著 Claude Duet（螢幕亮著、沒鎖、它在主螢幕最前面）。 */
    static boolean userIsInDuet(Context c) {
        android.app.KeyguardManager km = c.getSystemService(android.app.KeyguardManager.class);
        android.os.PowerManager pm = c.getSystemService(android.os.PowerManager.class);
        if (km != null && km.isKeyguardLocked()) return false;
        if (pm != null && !pm.isInteractive()) return false;
        return DUET.equals(RippleAccessibilityService.foregroundPackage());
    }

    /** 等 Claude 寫完回覆，回傳回覆文字；等不到回 null。結束後收掉背景螢幕。 */
    static String awaitReply(Sent s) {
        if (s.ocr) {
            try { return awaitReplyOcr(s); } finally { finish(); }
        }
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

    /** 收尾：用的是背景螢幕就收掉（上面的 Claude Duet 一起消失）；主螢幕的不動。 */
    static volatile boolean woke;   // 這次是我們把睡著的手機叫醒的：做完要讓它睡回去
    private static volatile boolean wokeLocked;    // 叫醒時手機是鎖著的
    private static volatile String wokeApp;        // 叫醒時主螢幕最前面的 App
    private static final String PANEL_OFF = "panel_off";   // 主螢幕面板是我們關掉的：程序中途被殺掉的話，下次啟動要開回來

    /** 做完要不要讓手機睡回去：使用者在這段時間開始用手機了（解了鎖、換了 App，或自己按過電源鍵）就不要。 */
    static boolean shouldSleep(boolean interactive, boolean wasLocked, boolean nowLocked, String appBefore, String appNow) {
        if (!interactive) return false;   // 已經睡了
        if (wasLocked) return nowLocked;
        return nowLocked || appBefore == null || appNow == null || appBefore.equals(appNow);
    }

    private static boolean locked(Context c) {
        android.app.KeyguardManager km = c.getSystemService(android.app.KeyguardManager.class);
        return km != null && km.isKeyguardLocked();
    }

    /** App 啟動時：上次叫醒手機、關了面板之後程序就被殺掉的話，把面板開回來，不然螢幕會一直是黑的。 */
    static void recoverPanel(Context c) {
        if (!WatchRelay.prefs(c).getBoolean(PANEL_OFF, false)) return;
        new Thread(() -> panelOn(c), "duet-panel").start();
    }

    private static void panelOn(Context c) {
        String out = Maintenance.suRun("cmd display power-on 0");
        if (out == null || !out.startsWith("ERR:")) WatchRelay.prefs(c).edit().remove(PANEL_OFF).commit();
        else CrashLog.w("DuetBg", "panel on failed: " + out.trim());
    }

    /**
     * 手機螢幕關著（手機睡著）時，就算背景螢幕自己還開著，系統也不會讓上面的 App 重畫，分享卡片出不來、也點不到。
     * （1.0.1984 實測：背景螢幕狀態是開著，但等到你打開螢幕才送出。）
     * 所以只要手機睡著就叫醒它，再馬上把主螢幕的面板關掉（跟 scrcpy 關螢幕投影一樣），手機是醒的但畫面保持黑的；送完再睡回去。
     * 面板關不掉的話，鎖定畫面會亮到送完為止。
     */
    static void wakeIfAsleep(Context c, int vd) {
        woke = false;
        try {
            android.os.PowerManager pm = (android.os.PowerManager) c.getSystemService(Context.POWER_SERVICE);
            if (pm == null || pm.isInteractive()) return;
        } catch (Throwable t) { return; }
        wokeLocked = locked(c);
        wokeApp = RippleAccessibilityService.foregroundPackage();
        WatchRelay.prefs(c).edit().putBoolean(PANEL_OFF, true).commit();   // 先記下來再關
        String out = Maintenance.suRun("input keyevent KEYCODE_WAKEUP; cmd display power-off 0 2>&1");
        woke = true;
        CrashLog.w("DuetBg", "screen off (bg display " + vd + (displayOn(vd) ? " on" : " off") + "): woke phone, panel off: "
                + (out == null ? "" : out.trim()));
        sleep(800);
    }

    /** dumpsys display 的「Display States」裡，這個螢幕的狀態不是 OFF（只寫進紀錄方便查問題）。讀不到就當作開著。 */
    static boolean displayOn(int id) {
        String out = Maintenance.suRun("dumpsys display | grep -m1 -E 'Display Id=" + id + "[^0-9].*State='");
        if (out == null || !out.contains("State=")) return true;
        return !out.contains("State=OFF") && !out.contains("State=DOZE");
    }

    static void finish() {
        reading = false;
        if (woke) {
            woke = false;
            // 先把面板設回正常再讓手機睡回去，不然你下次按電源鍵可能是黑的
            Context c = App.ctx;
            android.os.PowerManager pm = c.getSystemService(android.os.PowerManager.class);
            boolean sleep = shouldSleep(pm == null || pm.isInteractive(), wokeLocked, locked(c), wokeApp, RippleAccessibilityService.foregroundPackage());
            panelOn(c);
            if (sleep) Maintenance.suRun("input keyevent KEYCODE_SLEEP");
        }
        int d = display;
        display = -1;
        // 連接器（遠端）正在用的背景螢幕不收，不然它接下來的點擊會落到你的主畫面上
        if (d > 0 && !BgDisplay.remote) try { BgDisplay.stop(); } catch (Throwable ignored) { }
        if (held) { held = false; AgentLoop.releaseWatch(); }   // 最後才放開：背景螢幕收掉之後，別的任務才能開始
    }

    // ---------- 讀畫面 ----------

    /** 這次操作的螢幕上 Claude Duet 的視窗根節點；沒有回 null。 */
    static AccessibilityNodeInfo duetRoot() {
        RippleAccessibilityService s = RippleAccessibilityService.instance;
        int d = display;
        if (s == null || d < 0) return null;
        try {
            android.util.SparseArray<List<AccessibilityWindowInfo>> all = s.getWindowsOnAllDisplays();
            List<AccessibilityWindowInfo> wins = all == null ? null : all.get(d);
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

    /** 畫面上所有看得到的字（含按鈕和可點的卡片上的字，不含輸入框）。 */
    static List<String> allTexts(AccessibilityNodeInfo root) {
        List<String> out = new ArrayList<>();
        if (root == null) return out;
        ArrayDeque<AccessibilityNodeInfo> stack = new ArrayDeque<>();
        stack.push(root);
        int visited = 0;
        while (!stack.isEmpty() && visited++ < 4000) {
            AccessibilityNodeInfo n = stack.pop();
            if (n == null) continue;
            if (n.isVisibleToUser() && !n.isEditable()) {
                CharSequence t = n.getText(), d = n.getContentDescription();
                if (t != null && t.toString().trim().length() > 0) out.add(t.toString().trim());
                if (d != null && d.toString().trim().length() > 0) out.add(d.toString().trim());
            }
            for (int i = n.getChildCount() - 1; i >= 0; i--) stack.push(n.getChild(i));
        }
        return out;
    }

    /** 畫面上多了一段（送出前沒有的）含我們那句話的字。 */
    static boolean newTextWithKey(List<String> now, Set<String> before, String key) {
        if (key.isEmpty()) return false;
        for (String v : now) if (!before.contains(v) && v.replace('\n', ' ').contains(key)) return true;
        return false;
    }

    /** 出問題時把 Claude Duet 的畫面結構存到「下載/vertex_duet_dump.txt」，方便看是哪裡認不出來（只存元件種類、字和位置）。 */
    static void dump(AccessibilityNodeInfo root, String why) {
        try {
            StringBuilder sb = new StringBuilder("# ").append(why).append(" display=").append(display).append(" ").append(new java.util.Date()).append('\n');
            if (root == null) sb.append("(no root)\n");
            else {
                Rect r = new Rect();
                ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
                q.add(root);
                int visited = 0;
                while (!q.isEmpty() && visited++ < 1500) {
                    AccessibilityNodeInfo n = q.poll();
                    if (n == null) continue;
                    n.getBoundsInScreen(r);
                    CharSequence t = n.getText(), d = n.getContentDescription();
                    sb.append(n.getClassName()).append(n.isClickable() ? " [click]" : "").append(n.isEditable() ? " [edit]" : "")
                      .append(n.isVisibleToUser() ? "" : " [hidden]").append(" ").append(r.toShortString())
                      .append(" t=").append(t == null ? "" : t.toString().replace('\n', ' '))
                      .append(" d=").append(d == null ? "" : d.toString().replace('\n', ' ')).append('\n');
                    for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
                }
            }
            java.io.File f = new java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "vertex_duet_dump.txt");
            java.io.File tmp = java.io.File.createTempFile("duet", ".txt", RippleAccessibilityService.instance.getCacheDir());
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(tmp)) { o.write(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
            Maintenance.suRun("cp '" + tmp.getAbsolutePath() + "' '" + f.getAbsolutePath() + "' && chmod 666 '" + f.getAbsolutePath() + "'");
            tmp.delete();
        } catch (Throwable ignored) { }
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
    static boolean clickSend(AccessibilityNodeInfo root, int vd) {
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
            if (n.isVisibleToUser() && n.isEnabled() && label.matches("(?is).*(send|submit|傳送|送出|发送|傳出|提交).*") && !label.matches("(?s).*(從其他|分享).*") && label.trim().length() <= 30) {
                AccessibilityNodeInfo target = n;
                while (target != null && !target.isClickable()) target = target.getParent();
                if (target != null) {
                    target.getBoundsInScreen(r);
                    if (r.top > bestTop) { bestTop = r.top; best = target; }
                }
            }
            for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
        }
        if (best == null) best = rightOfMic(root);   // 送出鈕沒有文字標籤：取麥克風右邊那顆
        if (best == null) best = rightOfInput(root); // 也沒有麥克風標籤：取輸入框那一列最右邊的按鈕
        if (best == null) return false;
        if (best.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
        // 無障礙點不動：用 root 直接在那個螢幕上點它的位置
        best.getBoundsInScreen(r);
        if (r.isEmpty()) return false;
        Maintenance.suRun("input -d " + vd + " tap " + r.centerX() + " " + r.centerY());
        return true;
    }

    /** 跟麥克風（語音輸入）鈕同一列、在它右邊最近的可點元件。 */
    static AccessibilityNodeInfo rightOfMic(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> clickable = new ArrayList<>();
        AccessibilityNodeInfo mic = null;
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int visited = 0;
        while (!q.isEmpty() && visited++ < 4000) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            if (n.isVisibleToUser() && n.isClickable()) {
                clickable.add(n);
                CharSequence d = n.getContentDescription(), t = n.getText();
                String label = (d == null ? "" : d.toString()) + " " + (t == null ? "" : t.toString());
                if (label.matches("(?is).*(mic|voice|dictat|語音|语音|麥克風|麦克风|聽寫|听写).*")) mic = n;
            }
            for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
        }
        if (mic == null) return null;
        Rect m = new Rect(), r = new Rect();
        mic.getBoundsInScreen(m);
        AccessibilityNodeInfo best = null;
        int bestLeft = Integer.MAX_VALUE;
        for (AccessibilityNodeInfo n : clickable) {
            n.getBoundsInScreen(r);
            if (Math.abs(r.centerY() - m.centerY()) <= m.height() / 2 && r.left >= m.right - 2 && r.left < bestLeft) { bestLeft = r.left; best = n; }
        }
        return best;
    }

    /** 跟輸入框同一列（或緊貼著它）、在它右半邊最右邊的可點元件。 */
    static AccessibilityNodeInfo rightOfInput(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> clickable = new ArrayList<>();
        AccessibilityNodeInfo input = null;
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int visited = 0;
        while (!q.isEmpty() && visited++ < 4000) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            if (n.isVisibleToUser()) {
                if (n.isEditable()) input = n;
                else if (n.isClickable() && n.isEnabled()) clickable.add(n);
            }
            for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
        }
        if (input == null) return null;
        Rect in = new Rect(), r = new Rect();
        input.getBoundsInScreen(in);
        int slack = Math.max(in.height(), 40);
        AccessibilityNodeInfo best = null;
        int bestRight = -1;
        for (AccessibilityNodeInfo n : clickable) {
            n.getBoundsInScreen(r);
            if (r.width() > in.width() / 2) continue;   // 太寬的是整列容器，不是按鈕
            if (r.centerX() < in.centerX()) continue;
            if (r.centerY() < in.top - slack || r.centerY() > in.bottom + slack) continue;
            if (r.right > bestRight) { bestRight = r.right; best = n; }
        }
        return best;
    }

    // ---------- 小工具 ----------

    /** 用來在畫面上認出我們那句話的一小段（前 20 個字，去掉頭尾空白）。 */
    static String keyOf(String text) {
        String t = text == null ? "" : text.trim().replace('\n', ' ');
        return t.length() > 20 ? t.substring(0, 20) : t;
    }

    static boolean anyMatches(List<String> all, String regex) {
        for (String v : all) if (v.matches(regex)) return true;
        return false;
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
