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
 * 結果用 /vertex/ack 回給手錶；之後 30 分鐘內 Claude Duet 的新通知（Claude 的回覆）用 /vertex/reply 轉給手錶顯示。
 * 只有同一把金鑰簽名、同一個套件名稱的手錶 App 才收得到／傳得進來（Data Layer 的規定），所以不用另外配對。
 */
public class WatchRelay extends WearableListenerService {
    static final String ASK = "/vertex/ask", ACK = "/vertex/ack", REPLY = "/vertex/reply";
    static final String DUET = "com.anthropic.aibo";
    static final long FORWARD_MS = 30 * 60 * 1000L;   // 手錶問完後多久內，把 Claude Duet 的通知轉到手錶
    static final int MAX_REPLY = 4000;
    static final int FORWARD_WAIT_S = 2;    // ⌚ 開頭的通知不再變動後等多久才轉（回覆還在寫時通知會一直更新）

    private static final ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor();
    private static final Map<String, ScheduledFuture<?>> pending = new HashMap<>();
    private static final Map<String, String> lastSent = new HashMap<>();

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("watch_relay", MODE_PRIVATE); }

    @Override
    public void onMessageReceived(MessageEvent e) {
        if (WatchSchedule.REFRESH.equals(e.getPath())) {   // 手錶的課表磚塊要新資料
            final Context app = getApplicationContext();
            exec.execute(() -> WatchSchedule.push(app));
            return;
        }
        if (!ASK.equals(e.getPath())) return;
        final String text = new String(e.getData(), StandardCharsets.UTF_8).trim();
        final String node = e.getSourceNodeId();
        final Context c = getApplicationContext();
        exec.execute(() -> {
            // 前面加 ⌚：主聊天室的 Claude 看到就知道這句是從手錶來的，會用連接器的 send_to_watch 把回覆傳回手錶
            String msg = text.isEmpty() ? text : WATCH_MARK + text;
            String r;
            int kind;   // 送出結果的種類，明講給手錶（不讓手錶從文字猜）
            DuetBg.Sent bg = null;
            try {
                // 送出前就記下時間：Claude 回得快時，回覆的通知可能比「送出成功」的確認還早到
                if (!text.isEmpty()) prefs(c).edit().putLong("last_ask", System.currentTimeMillis()).putString("last_ask_text", msg).apply();
                if (!text.isEmpty() && c.getPackageManager().getLaunchIntentForPackage(DUET) != null && DuetBg.usable(c)) {
                    // 主要做法：背景螢幕＋分享＋按送出（你的畫面不動）。回覆不再讀畫面，由 Claude 透過連接器傳回來
                    send(c, node, ACK, AckKind.encode(AckKind.PROGRESS, L.t("收到，正在背景送進 Claude Duet…")));
                    bg = DuetBg.send(c, msg);
                    DuetBg.finish();
                }
                if (bg != null && bg.ok) {
                    kind = bg.front ? AckKind.INFO : AckKind.OK;
                    r = bg.note + (bg.front ? "" : L.t("Claude 回覆後會直接傳到手錶。"));
                } else if (bg != null && bg.maybe) {   // 可能送了：再用通知送一次會重複，還可能送到別的對話
                    kind = AckKind.INFO;
                    r = bg.note;
                } else {
                    Delivered d = deliver(c, msg);
                    kind = d.ok ? AckKind.OK : AckKind.FAIL;
                    r = d.note;
                    if (bg != null) r = L.t("背景送出沒成功（") + bg.note + L.t("），改用其他方式：") + r;
                }
            } catch (Throwable t) { kind = AckKind.FAIL; r = L.t("送出時出錯：") + t; CrashLog.w("WatchRelay", t); DuetBg.finish(); }
            send(c, node, ACK, AckKind.encode(kind, r));
        });
    }

    static final String WATCH_MARK = "\u231A ";
    /** 連接器的 send_to_watch、⌚ 通知最後一次傳到手錶的時間（只給 read_logs 看）。 */
    static volatile long lastToolReply, lastNotifForward;
    /** 已經傳到手錶的回覆（通知轉的和連接器送的都記）。 */
    private static final WatchDedup dedup = new WatchDedup();
    private static final Map<String, String> pendingText = new HashMap<>();   // 正在等 2 秒的通知內容；跟 pending 一起用同一把鎖

    /** 這次問題之後，同樣的內容已經傳到手錶了（或通知正在等 2 秒就要轉）。內容不同就不算，例如先回「我查一下」、後面才是答案。 */
    static boolean alreadyForwarded(Context c, String text) {
        if (dedup.seen(text, prefs(c).getLong("last_ask", 0))) return true;
        synchronized (pending) { for (String p : pendingText.values()) if (WatchDedup.covers(p, text)) return true; }
        return false;
    }

    /** 連接器的 send_to_watch：傳到所有連著的手錶。回傳送到幾支手錶；連不上回 -1；同樣的內容已經從通知轉過去回 -2。只在背景執行緒呼叫。 */
    static int toWatch(Context c, String text) {
        if (alreadyForwarded(c, text)) return -2;
        String msg = text.length() > MAX_REPLY ? text.substring(0, MAX_REPLY) + "…" : text;
        dedup.add(text, System.currentTimeMillis());   // 先記再送：這段時間到的通知才知道不用再轉
        int n = 0;
        try {
            List<Node> nodes = Tasks.await(Wearable.getNodeClient(c).getConnectedNodes(), 10, TimeUnit.SECONDS);
            for (Node nd : nodes) if (send(c, nd.getId(), REPLY, msg)) n++;
        } catch (Exception e) { CrashLog.w("WatchRelay", e); n = -1; }
        if (n <= 0) dedup.remove(text); else lastToolReply = System.currentTimeMillis();
        return n;
    }

    /** deliver 的結果：有沒有送出去，和給手錶看的說明。 */
    static final class Delivered {
        final boolean ok;
        final String note;
        Delivered(boolean ok, String note) { this.ok = ok; this.note = note; }
    }

    /** 把文字送進 Claude Duet，回傳給手錶看的結果說明。只在背景執行緒呼叫。 */
    static Delivered deliver(Context c, String text) {
        if (text.isEmpty()) return new Delivered(false, L.t("沒有收到文字。"));
        if (c.getPackageManager().getLaunchIntentForPackage(DUET) == null) return new Delivered(false, L.t("這支手機沒有裝 Claude Duet。"));

        String viaNotif = replyByNotification(c, text);
        if (viaNotif != null) return new Delivered(true, viaNotif);

        // 以前這裡會把 Claude Duet 叫到主螢幕前面打字送出：會搶你的畫面，而且 Claude Duet 的輸入框讀不到，拿掉了
        if (RippleAccessibilityService.instance == null) return new Delivered(false, L.t("Claude Duet 現在沒有可以回覆的通知，而 Vertex 的無障礙服務沒開，所以送不出去。"));
        return new Delivered(false, L.t("沒送出：Claude Duet 現在沒有可以回覆的通知。"));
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

    /**
     * NotifListener 收到新通知時呼叫：Claude Duet 的通知內容是 ⌚ 開頭，就是主聊天室的 Claude 在回手錶的話，
     * 2 秒沒再變動就轉給手錶（去掉 ⌚）。不是 ⌚ 開頭的通知（其他對話、提醒）一律不轉。
     */
    static void onNotificationPosted(Context c, StatusBarNotification sbn) {
        if (!DUET.equals(sbn.getPackageName())) return;
        long last = prefs(c).getLong("last_ask", 0);
        if (System.currentTimeMillis() - last > FORWARD_MS) return;
        Notification n = sbn.getNotification();
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        String text = textOf(n);
        if (!isWatchMarked(text)) return;
        if (text.equals(prefs(c).getString("last_ask_text", null))) return;   // 你自己從手錶問的那句，不是回覆
        String body = stripMark(text);
        if (body.isEmpty()) return;
        final String key = sbn.getKey();
        final String msg = body.length() > MAX_REPLY ? body.substring(0, MAX_REPLY) + "…" : body;
        final Context app = c.getApplicationContext();
        synchronized (pending) {
            // 同一則通知可能一直更新（回覆還在寫）：等 2 秒沒有再變才送，送過一樣的就不送
            ScheduledFuture<?> f = pending.remove(key);
            if (f != null) f.cancel(false);
            pendingText.put(key, msg);
            pending.put(key, exec.schedule(() -> {
                synchronized (pending) {
                    pending.remove(key);
                    pendingText.remove(key);
                    if (msg.equals(lastSent.get(key))) return;
                    lastSent.put(key, msg);
                    if (lastSent.size() > 50) lastSent.clear();
                    if (dedup.seen(msg, prefs(app).getLong("last_ask", 0))) return;   // 連接器的 send_to_watch 已經送過同樣的內容
                    dedup.add(msg, System.currentTimeMillis());
                }
                if (broadcast(app, REPLY, msg)) lastNotifForward = System.currentTimeMillis(); else dedup.remove(msg);
            }, FORWARD_WAIT_S, TimeUnit.SECONDS));
        }
    }

    static boolean isWatchMarked(String t) { return t != null && t.trim().startsWith("\u231A"); }

    /** 去掉開頭的 ⌚（和後面可能跟著的 emoji 變體符號、空白）。 */
    static String stripMark(String t) {
        String s = t.trim();
        if (s.startsWith("\u231A")) s = s.substring(1);
        if (s.startsWith("\uFE0F")) s = s.substring(1);
        return s.trim();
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

    /** 傳給所有連著的手錶；至少有一支送到回 true。 */
    static boolean broadcast(Context c, String path, String msg) {
        boolean any = false;
        try {
            List<Node> nodes = Tasks.await(Wearable.getNodeClient(c).getConnectedNodes(), 10, TimeUnit.SECONDS);
            for (Node n : nodes) any |= send(c, n.getId(), path, msg);
        } catch (Exception e) { CrashLog.w("WatchRelay", e); }
        return any;
    }

    static boolean send(Context c, String node, String path, String msg) {
        try {
            Tasks.await(Wearable.getMessageClient(c).sendMessage(node, path, msg.getBytes(StandardCharsets.UTF_8)), 10, TimeUnit.SECONDS);
            return true;
        } catch (Exception e) { CrashLog.w("WatchRelay", e); return false; }
    }

    private static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) { } }
}
