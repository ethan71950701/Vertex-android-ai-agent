package com.phoneai.overlay;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 元件清單（省錢實驗）：不截圖，改用無障礙服務讀目標 App 視窗裡的可點元件，編上號碼給 AI 選。
 * 每個元件是 {n: 編號, x, y: 中心的 0～1000 相對位置, t: 文字}；點擊時 AI 只要回編號。
 */
final class ElementList {
    private ElementList() { }

    private static final int MAX = 80;
    private static final int LABEL_MAX = 40;

    /** 畫面最上層、讀得到元件的視窗裡的元件；拿不到（無障礙沒開、沒有可讀的視窗）回空清單。 */
    static List<JSONObject> collect(int w, int h) { return collect(w, h, false); }

    /** judge＝每個元件多一個 s：點它會不會先問使用者（遠端操作的 screen_read 用，跟 at() 同一套判斷）。 */
    static List<JSONObject> collect(int w, int h, boolean judge) {
        List<JSONObject> out = new ArrayList<>();
        RippleAccessibilityService svc = RippleAccessibilityService.instance;
        if (svc == null) return out;
        for (AccessibilityNodeInfo root : candidateRoots(svc, h)) {
            walk(root, w, h, out, judge, SensitiveGate.isFileApp(String.valueOf(root.getPackageName())), false, null);
            if (!out.isEmpty()) return out;   // 最上層的視窗讀不到東西（例如收起來的通知欄），就換下一層
        }
        return out;
    }

    /**
     * 由上往下（依圖層）的候選視窗：別的 App 的應用程式視窗，以及佔螢幕四成以上高度的系統視窗（拉下來的通知欄、快速設定）。
     * 略過 Vertex 自己的視窗、鍵盤、無障礙懸浮層；狀態列、導覽列這種細長的系統視窗也略過。
     */
    private static List<AccessibilityNodeInfo> candidateRoots(RippleAccessibilityService svc, int h) {
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        List<AccessibilityWindowInfo> wins = windows(svc);
        if (wins == null) return roots;
        List<AccessibilityWindowInfo> sorted = new ArrayList<>(wins);
        sorted.sort((a, b) -> b.getLayer() - a.getLayer());
        Rect bounds = new Rect();
        for (AccessibilityWindowInfo win : sorted) {
            int type = win.getType();
            if (type == AccessibilityWindowInfo.TYPE_SYSTEM) {
                win.getBoundsInScreen(bounds);
                if (bounds.height() < h * 0.4) continue;
            } else if (type != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            AccessibilityNodeInfo r = win.getRoot();
            if (r == null || svc.getPackageName().equals(String.valueOf(r.getPackageName()))) continue;
            roots.add(r);
        }
        return roots;
    }

    /** 目前前景畫面有沒有看得到的「密碼輸入框」（登入頁）。讀不到回 false。最多看 400 個元件，很快。 */
    static boolean hasPasswordField() {
        RippleAccessibilityService svc = RippleAccessibilityService.instance;
        if (svc == null) return false;
        try {
            AccessibilityNodeInfo r = targetRoot(svc);
            if (r == null) return false;
            java.util.ArrayDeque<AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
            q.add(r);
            int seen = 0;
            while (!q.isEmpty() && seen < 400) {
                AccessibilityNodeInfo n = q.poll();
                seen++;
                if (n.isPassword() && n.isVisibleToUser()) return true;
                for (int i = 0; i < n.getChildCount(); i++) {
                    AccessibilityNodeInfo c = n.getChild(i);
                    if (c != null) q.add(c);
                }
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /** 要讀的螢幕上的視窗：背景模式（虛擬螢幕）讀背景螢幕（診斷實驗確認無障礙服務看得到它），否則讀主螢幕。 */
    private static List<AccessibilityWindowInfo> windows(RippleAccessibilityService svc) {
        if (BgDisplay.active) {
            try {
                android.util.SparseArray<List<AccessibilityWindowInfo>> all = svc.getWindowsOnAllDisplays();
                return all == null ? null : all.get(BgDisplay.id);
            } catch (Throwable t) { return null; }
        }
        return svc.getWindows();
    }

    /** 目前前景（目標）App 的套件名稱；讀不到回 null。經驗要記在哪個 App、要帶哪個 App 的經驗，都用它。 */
    static String foregroundPackage() {
        RippleAccessibilityService svc = RippleAccessibilityService.instance;
        if (svc == null) return null;
        AccessibilityNodeInfo r = targetRoot(svc);
        return r == null || r.getPackageName() == null ? null : r.getPackageName().toString();
    }

    /** 不是 Vertex 自己的應用程式視窗；優先取活動中的那個（助理面板也是 Vertex 的視窗，要略過）。 */
    private static AccessibilityNodeInfo targetRoot(RippleAccessibilityService svc) {
        AccessibilityNodeInfo fallback = null;
        List<AccessibilityWindowInfo> wins = windows(svc);
        if (wins == null) return null;
        for (AccessibilityWindowInfo win : wins) {
            if (win.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            AccessibilityNodeInfo r = win.getRoot();
            if (r == null) continue;
            if (svc.getPackageName().equals(String.valueOf(r.getPackageName()))) continue;
            if (win.isActive()) return r;
            if (fallback == null) fallback = r;
        }
        return fallback;
    }

    /** inList＝上層是清單；outer＝上層可點元件的判斷結果（沒有可點的上層是 null）。 */
    private static void walk(AccessibilityNodeInfo n, int w, int h, List<JSONObject> out, boolean judge, boolean fileApp, boolean inList, Boolean outer) {
        if (n == null || out.size() >= MAX) return;
        if (n.isVisibleToUser()) {
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            String label = label(n);
            boolean actionable = n.isClickable() || n.isLongClickable() || n.isCheckable() || n.isEditable();
            if (label.isEmpty() && actionable && !n.isEditable()) label = descendantText(n, 0);   // 可以點的整列（容器）自己沒有文字：用裡面第一個文字當名稱，AI 看得懂、巨集也記得下來
            if (judge && actionable) outer = SensitiveGate.judge(target(n, inList, fileApp)) != null;
            boolean onScreen = r.width() > 0 && r.height() > 0 && r.bottom > 0 && r.top < h && r.right > 0 && r.left < w;
            if (onScreen && (actionable || !label.isEmpty())) {
                String kind = n.isEditable() ? "輸入框" : actionable ? "按鈕" : "文字";
                JSONObject el = element(out.size() + 1, (r.centerX() * 1000) / w, (r.centerY() * 1000) / h, label, kind, n.isFocused());
                if (el != null) {
                    if (judge) try { el.put("s", outer != null ? outer : SensitiveGate.isAction(label)); } catch (org.json.JSONException ignored) { }   // 不能點的文字：點下去是點到外面那個可點的元件
                    out.add(el);
                }
            }
        }
        boolean list = inList || judge && isList(n);
        for (int i = 0; i < n.getChildCount() && out.size() < MAX; i++) walk(n.getChild(i), w, h, out, judge, fileApp, list, outer);
    }

    /** 螢幕上某一點的元件：label＝名稱；sensitive＝要先問使用者時，確認框上顯示的文字（不用問是 null）。 */
    static final class Spot {
        final String label, sensitive;
        Spot(String label, String sensitive) { this.label = label; this.sensitive = sensitive; }
    }

    /**
     * 螢幕像素座標 (px,py) 上最小的、可以點的元件（自己沒有文字就用裡面第一個文字當名稱）；點的地方沒有可點的元件，名稱是空字串。
     * 遠端操作（MCP）用：電腦端只給座標，要靠它知道點下去的是不是「付款」「傳送」這類按鈕。
     * 由上層視窗往下找：選單、對話框是另一個視窗，不能拿被它蓋住的元件來判斷。
     */
    static Spot at(int px, int py, int h) {
        RippleAccessibilityService svc = RippleAccessibilityService.instance;
        if (svc == null) return new Spot("", null);
        String plain = "";   // 點的地方沒有可點的元件時，那裡的文字（有些 App 的按鈕沒有標示成可以點）
        try {
            for (AccessibilityNodeInfo root : candidateRoots(svc, h)) {
                AccessibilityNodeInfo best = null, text = null;
                boolean bestInList = false;
                long bestArea = Long.MAX_VALUE, textArea = Long.MAX_VALUE;
                java.util.ArrayDeque<AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
                java.util.ArrayDeque<Boolean> lists = new java.util.ArrayDeque<>();   // 跟 q 同步：這個元件的上層是不是清單
                q.add(root);
                lists.add(false);
                int seen = 0;
                Rect b = new Rect();
                while (!q.isEmpty() && seen < 1500) {
                    AccessibilityNodeInfo n = q.poll();
                    boolean inList = lists.poll();
                    seen++;
                    if (!n.isVisibleToUser()) continue;
                    n.getBoundsInScreen(b);
                    if (!b.contains(px, py)) continue;
                    long area = (long) b.width() * b.height();
                    if (n.isClickable() || n.isLongClickable() || n.isCheckable() || n.isEditable()) {
                        if (area <= bestArea) { bestArea = area; best = n; bestInList = inList; }   // 一樣大就取裡面那個：觸控是它收到
                    } else if (area <= textArea && !label(n).isEmpty()) { textArea = area; text = n; }
                    boolean list = inList || isList(n);
                    for (int i = 0; i < n.getChildCount(); i++) {
                        AccessibilityNodeInfo c = n.getChild(i);
                        if (c != null) { q.add(c); lists.add(list); }
                    }
                }
                if (best != null) {
                    SensitiveGate.Target t = target(best, bestInList, SensitiveGate.isFileApp(String.valueOf(root.getPackageName())));
                    return new Spot(t.label, SensitiveGate.judge(t));
                }
                if (plain.isEmpty() && text != null) plain = label(text);
            }
        } catch (Throwable ignored) { }
        return new Spot("", SensitiveGate.isAction(plain) ? plain : null);
    }

    /** 丟掉無障礙的快取，下一次讀到的是 App 現在的畫面：清單重新整理後，快取裡的列可能還是上一個項目的文字。 */
    static void fresh() {
        RippleAccessibilityService svc = RippleAccessibilityService.instance;
        if (svc == null) return;
        try { svc.clearCache(); } catch (Throwable ignored) { }
    }

    private static boolean isList(AccessibilityNodeInfo n) {
        if (n.getCollectionInfo() != null) return true;
        String cls = String.valueOf(n.getClassName());
        return cls.endsWith("RecyclerView") || cls.endsWith("ListView") || cls.endsWith("GridView");
    }

    /** 給 SensitiveGate 判斷用的資料：自己的文字和描述都要，加上裡面不能單獨點的文字。 */
    private static SensitiveGate.Target target(AccessibilityNodeInfo n, boolean inList, boolean fileApp) {
        SensitiveGate.Target t = new SensitiveGate.Target();
        t.editable = n.isEditable();
        t.inList = inList;
        t.fileApp = fileApp;
        addText(t.texts, n.getText());
        addText(t.texts, n.getContentDescription());
        int own = t.texts.size();
        innerTexts(n, 0, t.texts);
        t.label = label(n);
        if (t.label.isEmpty()) t.label = t.texts.size() > own ? cut(t.texts.get(own)) : descendantText(n, 0);
        return t;
    }

    /** 裡面不能單獨點的文字（最多往下 5 層、12 段）。可以單獨點的按鈕不算：點外面這一塊不會按到它。 */
    private static void innerTexts(AccessibilityNodeInfo n, int depth, List<String> out) {
        for (int i = 0; depth < 5 && i < n.getChildCount() && i < 20 && out.size() < 12; i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c == null || !c.isVisibleToUser() || c.isClickable() || c.isLongClickable() || c.isEditable()) continue;
            addText(out, c.getText());
            addText(out, c.getContentDescription());
            innerTexts(c, depth + 1, out);
        }
    }

    private static void addText(List<String> out, CharSequence t) {
        if (t == null) return;
        String s = t.toString().trim();
        if (!s.isEmpty()) out.add(s.length() > 200 ? s.substring(0, 200) : s);
    }

    /** 容器底下第一個有文字的子元件的文字（最多往下 3 層、每層看前 6 個）；沒有回空字串。 */
    private static String descendantText(AccessibilityNodeInfo n, int depth) {
        if (n == null || depth > 3) return "";
        for (int i = 0; i < n.getChildCount() && i < 6; i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c == null) continue;
            String own = label(c);
            if (!own.isEmpty()) return own;
            String deeper = descendantText(c, depth + 1);
            if (!deeper.isEmpty()) return deeper;
        }
        return "";
    }

    private static String label(AccessibilityNodeInfo n) {
        CharSequence t = n.getText();
        if (t == null || t.toString().trim().isEmpty()) t = n.getContentDescription();
        if (t == null) return "";
        return cut(t.toString());
    }

    private static String cut(String t) {
        String s = t.trim().replace('\n', ' ');
        return s.length() > LABEL_MAX ? s.substring(0, LABEL_MAX) : s;
    }

    private static JSONObject element(int n, int x, int y, String t, String k, boolean focused) {
        try {
            return new JSONObject().put("n", n).put("x", x).put("y", y).put("t", t).put("k", k).put("f", focused);
        } catch (Exception e) {
            return null;
        }
    }

    /** 給 AI 看的清單：編號、種類（輸入框／按鈕／文字）、文字、大約位置（0～1000，只用來分辨上下左右；點擊仍用編號）。 */
    static String describe(List<JSONObject> els) {
        StringBuilder sb = new StringBuilder();
        for (JSONObject o : els) {
            sb.append(o.optInt("n")).append(". ").append(o.optString("k")).append(o.optBoolean("f") ? "（已聚焦）" : "").append('「')
                    .append(o.optString("t").isEmpty() ? "無文字" : o.optString("t")).append("」(")
                    .append(o.optInt("x")).append(',').append(o.optInt("y")).append(")\n");
        }
        return sb.toString();
    }

    /** 元件的比對鍵（種類＋文字）：判斷這一步有哪些元件是上一步沒有的。 */
    static String key(JSONObject o) { return o.optString("k") + "|" + o.optString("t"); }

    static java.util.Set<String> keys(List<JSONObject> els) {
        java.util.Set<String> s = new java.util.HashSet<>();
        for (JSONObject o : els) s.add(key(o));
        return s;
    }

    /**
     * 給 AI 看的清單，加兩種標記：「+」＝上一步的畫面沒有、這一步才出現的元件（一眼看出點了之後哪裡變了）；
     * 「⚠」＝敏感按鈕（付款、刪除、傳送…），點它程式會先問使用者。prev 是 null（第一步）時不標 +。
     */
    static String describeMarked(List<JSONObject> els, java.util.Set<String> prev) {
        StringBuilder sb = new StringBuilder();
        boolean any = false;
        for (JSONObject o : els) {
            boolean fresh = prev != null && !prev.contains(key(o));
            boolean warn = AgentLoop.isSensitiveLabel(o.optString("t"));
            any |= fresh || warn;
            sb.append(o.optInt("n")).append(". ").append(o.optString("k")).append(o.optBoolean("f") ? "（已聚焦）" : "").append('「')
                    .append(o.optString("t").isEmpty() ? "無文字" : o.optString("t")).append("」(")
                    .append(o.optInt("x")).append(',').append(o.optInt("y")).append(')').append(warn ? " ⚠" : "").append(fresh ? " +" : "").append('\n');
        }
        if (any) sb.append("（標記：+＝這一步新出現的；⚠＝敏感按鈕，點了程式會先問使用者）\n");
        return sb.toString();
    }

    /** 動作本身或 batch 裡每個子動作的 pick 都換成 x、y；有任何一個找不到編號就回 false。 */
    static boolean pickAll(JSONObject action, List<JSONObject> els) {
        if (action.has("pick") && !pick(action, els)) return false;
        org.json.JSONArray subs = action.optJSONArray("actions");
        for (int i = 0; subs != null && i < subs.length(); i++) {
            JSONObject sub = subs.optJSONObject(i);
            if (sub != null && sub.has("pick") && !pick(sub, els)) return false;
        }
        return true;
    }

    /** 把 action 裡的 pick（編號）換成 x、y；找不到編號回 false。 */
    static boolean pick(JSONObject action, List<JSONObject> els) {
        int n = action.optInt("pick", -1);
        for (JSONObject o : els) {
            if (o.optInt("n") != n) continue;
            try {
                action.put("x", o.optInt("x")).put("y", o.optInt("y")).put("label", o.optString("t"));
                return true;
            } catch (Exception e) {
                return false;
            }
        }
        return false;
    }
}
