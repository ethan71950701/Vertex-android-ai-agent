package com.phoneai.overlay;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Parcelable;
import android.os.PowerManager;
import android.service.notification.StatusBarNotification;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.MessageEvent;
import com.google.android.gms.wearable.Node;
import com.google.android.gms.wearable.Wearable;
import com.google.android.gms.wearable.WearableListenerService;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 手錶傳話（Galaxy Watch 上的「Vertex 手錶」App ↔ 手機上的 Claude Duet）。
 * 手錶用 Wear OS Data Layer 的 MessageClient 把講的話傳來（路徑 /vertex/ask），這裡把文字送進 Claude Duet：
 *   1. 有 root 和無障礙服務：在背景螢幕上用分享打開 Claude Duet 送出，直接讀回覆（DuetBg，你的畫面不動）；
 *   2. 不行就找 Claude Duet 通知上的「回覆」按鈕（RemoteInput），手機鎖著也能送；
 *   3. 再不行就用無障礙服務打開 Claude Duet、填進輸入框、按送出（手機要解鎖）。
 * 結果用 /vertex/ack 回給手錶；之後 30 分鐘內 Claude Duet 的新通知（Claude 的回覆）用 /vertex/reply 轉給手錶顯示。
 * 只有同一把金鑰簽名、同一個套件名稱的手錶 App 才收得到／傳得進來（Data Layer 的規定），所以不用另外配對。
 */
public class WatchRelay extends WearableListenerService {
    static final String ASK = "/vertex/ask", ACK = "/vertex/ack", REPLY = "/vertex/reply";
    static final String DUET = "com.anthropic.aibo";
    static final long FORWARD_MS = 30 * 60 * 1000L;   // 手錶問完後多久內，把 Claude Duet 的通知轉到手錶
    static final int MAX_REPLY = 4000;

    private static final ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor();
    private static final Map<String, ScheduledFuture<?>> pending = new HashMap<>();
    private static final Map<String, String> lastSent = new HashMap<>();
    private static volatile long lastScreenReply;   // 剛從背景螢幕讀到回覆的時間：之後一小段時間不再轉同一則回覆的通知

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("watch_relay", MODE_PRIVATE); }

    @Override
    public void onMessageReceived(MessageEvent e) {
        if (!ASK.equals(e.getPath())) return;
        final String text = new String(e.getData(), StandardCharsets.UTF_8).trim();
        final String node = e.getSourceNodeId();
        final Context c = getApplicationContext();
        exec.execute(() -> {
            String r;
            DuetBg.Sent bg = null;
            try {
                if (!text.isEmpty() && c.getPackageManager().getLaunchIntentForPackage(DUET) != null && DuetBg.usable(c)) {
                    // 主要做法：背景螢幕＋分享，送出後直接讀畫面上的回覆（你的畫面不動）
                    send(c, node, ACK, L.t("收到，正在背景送進 Claude Duet…"));
                    bg = DuetBg.send(c, text);
                }
                if (bg != null && bg.ok) r = bg.note;
                else {
                    r = deliver(c, text);
                    if (bg != null) r = L.t("背景送出沒成功（") + bg.note + L.t("），改用其他方式：") + r;
                }
            } catch (Throwable t) { r = L.t("送出時出錯：") + t; CrashLog.w("WatchRelay", t); DuetBg.finish(); }
            send(c, node, ACK, r);
            if (bg != null && bg.ok) {
                String reply;
                try { reply = DuetBg.awaitReply(bg); } catch (Throwable t) { reply = null; CrashLog.w("WatchRelay", t); DuetBg.finish(); }
                if (reply != null) {
                    lastScreenReply = System.currentTimeMillis();
                    send(c, node, REPLY, reply);
                } else send(c, node, ACK, L.t("等不到 Claude 的回覆，請在手機上看。"));
            }
        });
    }

    /** 把文字送進 Claude Duet，回傳給手錶看的結果說明。只在背景執行緒呼叫。 */
    static String deliver(Context c, String text) {
        if (text.isEmpty()) return L.t("沒有收到文字。");
        if (c.getPackageManager().getLaunchIntentForPackage(DUET) == null) return L.t("這支手機沒有裝 Claude Duet。");
        prefs(c).edit().putLong("last_ask", System.currentTimeMillis()).apply();

        String viaNotif = replyByNotification(c, text);
        if (viaNotif != null) return viaNotif;

        // 退路：打開 Claude Duet 打字送出（手機要解鎖、無障礙服務要開）
        if (RippleAccessibilityService.instance == null) return L.t("Claude Duet 現在沒有可以回覆的通知，而 Vertex 的無障礙服務沒開，所以沒辦法打開 App 幫你打字。");
        KeyguardManager km = c.getSystemService(KeyguardManager.class);
        PowerManager pm = c.getSystemService(PowerManager.class);
        if (km != null && km.isKeyguardLocked()) return L.t("手機鎖著，而且 Claude Duet 沒有可以回覆的通知，所以送不出去。解鎖手機後再講一次。");
        if (pm != null && !pm.isInteractive() && Root.available()) Maintenance.suRun("input keyevent KEYCODE_WAKEUP");
        if (!Phone.launch(c, DUET)) return L.t("打不開 Claude Duet。");
        boolean front = false;
        for (int i = 0; i < 25 && !front; i++) {
            sleep(200);
            front = DUET.equals(RippleAccessibilityService.foregroundPackage());
        }
        if (!front) return L.t("Claude Duet 沒有跑到前景，沒送出。");
        sleep(700);
        boolean typed = false;
        for (int i = 0; i < 3 && !typed; i++) { typed = RippleAccessibilityService.setFocusedText(text, false); if (!typed) sleep(500); }
        if (!typed) return L.t("找不到 Claude Duet 的輸入框，沒送出。");
        sleep(400);
        if (clickSend() || RippleAccessibilityService.imeEnter()) return L.t("已打開 Claude Duet 幫你送出。");
        return L.t("字已經打進 Claude Duet，但找不到送出鍵，請在手機上按一下送出。");
    }

    /** 用 Claude Duet 最新一則有「回覆」按鈕的通知送出；沒有這種通知回 null。 */
    static String replyByNotification(Context c, String text) {
        NotifListener nl = NotifListener.instance;
        if (nl == null && Root.available()) { NotifListener.ensure(c); nl = NotifListener.instance; }
        if (nl == null) return null;
        StatusBarNotification[] all;
        try { all = nl.getActiveNotifications(); } catch (Exception e) { return null; }
        if (all == null) return null;
        java.util.Arrays.sort(all, (a, b) -> Long.compare(b.getPostTime(), a.getPostTime()));
        for (StatusBarNotification sbn : all) {
            if (!DUET.equals(sbn.getPackageName())) continue;
            Notification n = sbn.getNotification();
            Notification.Action a = replyAction(n);
            if (a == null) continue;
            try {
                RemoteInput[] ris = a.getRemoteInputs();
                Bundle results = new Bundle();
                for (RemoteInput ri : ris) results.putCharSequence(ri.getResultKey(), text);
                Intent fill = new Intent();
                RemoteInput.addResultsToIntent(ris, fill, results);
                a.actionIntent.send(c, 0, fill);
                CharSequence title = n.extras.getCharSequence(Notification.EXTRA_TITLE);
                return L.t("已用 Claude Duet 的通知回覆送出") + (title == null ? "。" : "（" + title + "）。");
            } catch (PendingIntent.CanceledException e) {
                // 這則通知的按鈕失效了：試下一則
            } catch (Exception e) {
                CrashLog.w("WatchRelay", e);
            }
        }
        return null;
    }

    /** 通知上可以直接打字回覆的按鈕（有 RemoteInput 且允許自由輸入）。 */
    static Notification.Action replyAction(Notification n) {
        if (n.actions == null) return null;
        for (Notification.Action a : n.actions) {
            RemoteInput[] ris = a.getRemoteInputs();
            if (ris == null || a.actionIntent == null) continue;
            for (RemoteInput ri : ris) if (ri.getAllowFreeFormInput()) return a;
        }
        return null;
    }

    /** 給診斷用：Claude Duet 目前的通知各有哪些按鈕。 */
    static String describeDuetNotifications() {
        NotifListener nl = NotifListener.instance;
        if (nl == null) return "沒有通知存取權限";
        StringBuilder sb = new StringBuilder();
        try {
            for (StatusBarNotification sbn : nl.getActiveNotifications()) {
                if (!DUET.equals(sbn.getPackageName())) continue;
                Notification n = sbn.getNotification();
                sb.append("• ").append(n.extras.getCharSequence(Notification.EXTRA_TITLE)).append("：");
                if (n.actions == null || n.actions.length == 0) sb.append("沒有按鈕");
                else for (Notification.Action a : n.actions) sb.append("[").append(a.title).append(a.getRemoteInputs() != null ? "（可打字）" : "").append("] ");
                sb.append('\n');
            }
        } catch (Exception e) { return "讀不到：" + e; }
        return sb.length() == 0 ? "Claude Duet 目前沒有通知" : sb.toString().trim();
    }

    /** 在 Claude Duet 的畫面上找「送出」鈕並按下（最靠下的那個）。 */
    private static boolean clickSend() {
        RippleAccessibilityService s = RippleAccessibilityService.instance;
        if (s == null) return false;
        List<AccessibilityWindowInfo> wins;
        try { wins = s.getWindows(); } catch (Exception e) { return false; }
        if (wins == null) return false;
        AccessibilityNodeInfo best = null;
        int bestTop = -1;
        android.graphics.Rect r = new android.graphics.Rect();
        for (AccessibilityWindowInfo w : wins) {
            AccessibilityNodeInfo root = w.getRoot();
            if (root == null || !DUET.equals(String.valueOf(root.getPackageName()))) continue;
            java.util.ArrayDeque<AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
            q.add(root);
            int visited = 0;
            while (!q.isEmpty() && visited++ < 3000) {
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
        }
        return best != null && best.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    /** NotifListener 收到新通知時呼叫：手錶剛問過，就把 Claude Duet 的新內容（Claude 的回覆）轉給手錶。 */
    static void onNotificationPosted(Context c, StatusBarNotification sbn) {
        if (!DUET.equals(sbn.getPackageName())) return;
        long last = prefs(c).getLong("last_ask", 0);
        if (System.currentTimeMillis() - last > FORWARD_MS) return;
        if (BgDisplay.active && DuetBg.duetRoot() != null) return;   // 正在背景螢幕上讀回覆：不用再轉通知
        if (System.currentTimeMillis() - lastScreenReply < 60_000) return;
        Notification n = sbn.getNotification();
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        String text = textOf(n);
        if (text.isEmpty()) return;
        final String key = sbn.getKey();
        final String msg = text.length() > MAX_REPLY ? text.substring(0, MAX_REPLY) + "…" : text;
        final Context app = c.getApplicationContext();
        synchronized (pending) {
            // 同一則通知可能一直更新（回覆還在寫）：等 2 秒沒有再變才送，送過一樣的就不送
            ScheduledFuture<?> f = pending.remove(key);
            if (f != null) f.cancel(false);
            pending.put(key, exec.schedule(() -> {
                synchronized (pending) {
                    pending.remove(key);
                    if (msg.equals(lastSent.get(key))) return;
                    lastSent.put(key, msg);
                    if (lastSent.size() > 50) lastSent.clear();
                }
                broadcast(app, REPLY, msg);
            }, 2, TimeUnit.SECONDS));
        }
    }

    /** 通知的內容：對話式通知取最後一則訊息，不然用大字或一般內文。 */
    static String textOf(Notification n) {
        Bundle x = n.extras;
        Parcelable[] msgs = x.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable.class);
        if (msgs != null && msgs.length > 0 && msgs[msgs.length - 1] instanceof Bundle) {
            CharSequence t = ((Bundle) msgs[msgs.length - 1]).getCharSequence("text");
            if (t != null && t.length() > 0) return t.toString().trim();
        }
        CharSequence t = x.getCharSequence(Notification.EXTRA_BIG_TEXT);
        if (t == null) t = x.getCharSequence(Notification.EXTRA_TEXT);
        return t == null ? "" : t.toString().trim();
    }

    static void broadcast(Context c, String path, String msg) {
        try {
            List<Node> nodes = Tasks.await(Wearable.getNodeClient(c).getConnectedNodes(), 10, TimeUnit.SECONDS);
            for (Node n : nodes) send(c, n.getId(), path, msg);
        } catch (Exception e) { CrashLog.w("WatchRelay", e); }
    }

    static void send(Context c, String node, String path, String msg) {
        try {
            Tasks.await(Wearable.getMessageClient(c).sendMessage(node, path, msg.getBytes(StandardCharsets.UTF_8)), 10, TimeUnit.SECONDS);
        } catch (Exception e) { CrashLog.w("WatchRelay", e); }
    }

    private static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) { } }
}
