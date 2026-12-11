package com.phoneai.overlay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;

import java.io.File;

/**
 * 裝置之間互傳檔案的前景服務：「設定 → 互傳檔案」的總開關開著時，才在區網上提供伺服器與裝置探索，
 * 並在通知列顯示。每次有檔案被取走或收到，記錄並發通知。設計見 docs/FILE_TRANSFER.md。
 */
public class TransferService extends Service {
    private static final String CHANNEL = "transfer";
    private static final int NOTIF_ID = 7301;

    /** 配對視窗到什麼時候（毫秒時間戳）；沒開就是 0。 */
    static volatile long pairUntil;

    /** 有裝置想配對時的待處理資料；使用者核對確認碼後按允許或拒絕。 */
    static final class Pending {
        String peerId, name, sas;
        byte[] key;
        volatile String state = "waiting";
        final long at = System.currentTimeMillis();
    }

    /** 一筆等待核對的配對請求，最多保留這麼久；過期後才讓新的請求取代它。 */
    static final long PENDING_TTL_MS = 120_000L;

    /**
     * 新的配對請求要不要取代目前這一筆：目前沒有、已經答過、或等太久才取代。
     * 等待核對中的請求不能被取代：不然同一個 Wi-Fi 裡的人可以在使用者按「相符」前，把等待中的金鑰換成自己的。
     */
    static boolean mayReplace(Pending cur, long now) {
        return cur == null || !"waiting".equals(cur.state) || now - cur.at > PENDING_TTL_MS;
    }

    static volatile Pending pending;
    static volatile boolean running;
    static volatile String lastError = "";
    /** 「每次都詢問」：對方傳來、收好了但還沒問過要存到哪的項目（同一台的一批收完才問一次）。 */
    static final SaveDest.AskBatcher ASKS = new SaveDest.AskBatcher(SaveDest.QUIET_MS);
    private static final android.os.Handler MAIN = new android.os.Handler(android.os.Looper.getMainLooper());
    private static final java.util.concurrent.atomic.AtomicBoolean ASK_SCHEDULED = new java.util.concurrent.atomic.AtomicBoolean();

    private android.net.wifi.WifiManager.MulticastLock mlock;
    private TransferServer server;
    private TransferDiscovery.Responder responder;

    static void start(Context c) {
        try {
            c.startForegroundService(new Intent(c, TransferService.class));
        } catch (Throwable t) {
            lastError = t.toString();
        }
    }

    static void stop(Context c) {
        if (RemoteControl.enabled(c)) return;   // 開著「讓電腦遠端操作」：伺服器要一直在，電腦才連得進來
        c.stopService(new Intent(c, TransferService.class));
    }

    /** 遠端操作開關改了：更新常駐通知的文字；關掉時，沒人在用互傳就把伺服器停掉。 */
    static void refreshNotice(Context c) {
        if (!running) return;
        if (!RemoteControl.enabled(c) && !TransferActivity.onScreen && !TransferNotify.active()) { stop(c); return; }
        try { c.startForegroundService(new Intent(c, TransferService.class).setAction(ACTION_REFRESH)); } catch (Throwable ignored) { }
    }

    static final String ACTION_REFRESH = "com.phoneai.overlay.TRANSFER_REFRESH";

    private Notification buildNotice() {
        boolean remote = RemoteControl.enabled(this);
        Notification.Builder b = new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentTitle(remote ? L.t("互傳檔案與遠端操作已開啟") : L.t("互傳檔案已開啟"))
                .setContentText(remote ? L.t("已配對的電腦可以遠端操作這支手機；到「設定 → 執行任務時」可以關閉")
                        : L.t("已配對的裝置可以在同一個 Wi-Fi 取檔案；到「設定 → 互傳檔案」可以關閉"))
                .setOngoing(true);
        if (remote) {
            PendingIntent off = PendingIntent.getService(this, 31, new Intent(this, TransferService.class).setAction(RemoteControl.ACTION_OFF),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            b.addAction(new Notification.Action.Builder(null, L.t("停止遠端操作"), off).build());
        }
        return b.build();
    }

    /** 開一段時間的配對視窗（其他裝置才能對我發起配對）。 */
    static void openPairing(int seconds) {
        pending = null;
        pairUntil = System.currentTimeMillis() + seconds * 1000L;
    }

    /** 配對頁開著時持續保持配對視窗（不清掉等待核對的請求）。 */
    static void keepPairing() {
        pairUntil = System.currentTimeMillis() + 15000;
    }

    static void closePairing() {
        pairUntil = 0;
    }

    /** 使用者核對確認碼相符：存下這個裝置與長期金鑰。只接受畫面上顯示的那一筆（shown），不是按下去當下 pending 裡的東西。 */
    static void acceptPending(Context c, Pending shown) {
        Pending p = pending;
        if (p == null || p != shown || !"waiting".equals(p.state)) return;
        TransferStore.Peer peer = new TransferStore.Peer();
        peer.id = p.peerId;
        peer.name = p.name;
        peer.key = p.key;
        TransferStore.addPeer(c, peer);
        TransferStore.log(c, L.t("已配對") + " " + p.name);
        p.state = "accepted";
        closePairing();
    }

    static void rejectPending(Pending shown) {
        if (shown != null) shown.state = "rejected";
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && TransferNotify.ACTION_STOP.equals(intent.getAction())) {
            TransferNotify.requestStop();
            return START_STICKY;
        }
        if (intent != null && RemoteControl.ACTION_OFF.equals(intent.getAction())) {   // 通知上的「停止遠端操作」
            RemoteControl.setEnabled(this, false);
            if (!running) stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_REFRESH.equals(intent.getAction()) && running) {
            startForeground(NOTIF_ID, buildNotice(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            return START_STICKY;
        }
        try {
            return startUp();
        } catch (Throwable t) {
            lastError = t.toString();
            TransferStore.log(this, L.t("互傳檔案伺服器啟動失敗：") + t);
            stopSelf();
            return START_NOT_STICKY;
        }
    }

    private int startUp() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, L.t("互傳檔案"), NotificationManager.IMPORTANCE_LOW));
        startForeground(NOTIF_ID, buildNotice(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        if (!TransferStore.enabled(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startServers();
        return START_STICKY;
    }

    private void startServers() {
        if (server != null) return;
        final Context c = getApplicationContext();
        server = new TransferServer(new TransferServer.Host() {
            @Override public String myId() { return TransferStore.myId(c); }
            @Override public String myName() { return TransferStore.myName(c); }
            @Override public byte[] keyOf(String peerId) { return TransferStore.keyOf(c, peerId); }
            @Override public File root() { return TransferStore.root(); }
            @Override public File inbox() { return TransferStore.inbox(); }
            @Override public boolean pairingOpen() { return System.currentTimeMillis() < pairUntil; }

            @Override
            public void pairRequest(String peerId, String peerName, byte[] key, String sas) {
                Pending p = new Pending();
                p.peerId = peerId;
                p.name = peerName;
                p.key = key;
                p.sas = sas;
                synchronized (TransferService.class) {   // 兩個請求同時進來時，檢查與設定要一起做
                    if (mayReplace(pending, System.currentTimeMillis())) pending = p;   // 等待核對中的請求不給後來的覆蓋
                }
            }

            @Override
            public String pairState(String peerId) {
                Pending p = pending;
                return p != null && p.peerId.equals(peerId) ? p.state : "none";
            }

            @Override public String myFcmToken() { return FcmLab.myToken(c); }

            @Override public String mcp(String peerId, String body) { return RemoteControl.handle(c, peerId, body); }

            @Override public byte[] thumb(File f, int max) { return Thumbs.make(f, max); }

            @Override public void serverError(String peerId, String what) {
                TransferStore.log(c, TransferStore.nameOf(c, peerId) + " → " + what);
                LifeLog.add(c, "互傳伺服器出錯：" + what);
            }

            @Override public boolean fcmSetupOffer(String peerId, String configJson, String keyJson) {
                String who = TransferStore.nameOf(c, peerId);
                boolean yes = ConfirmActivity.ask(c, L.t("「") + who + L.t("」想把推播喚醒的設定（Firebase 設定檔和發送金鑰）傳給這支手機。接受後，這支手機就能叫醒、也能被它叫醒。要接受嗎？"));
                if (!yes) return false;
                String e1 = FcmLab.storeAuto(c, configJson);
                if (e1 != null) { TransferStore.log(c, L.t("收到的推播設定存不進去：") + e1); return false; }
                String e2 = FcmLab.storeAuto(c, keyJson);
                if (e2 != null) { TransferStore.log(c, L.t("收到的推播設定存不進去：") + e2); return false; }
                FcmLab.init(c);
                FcmLab.refreshMyToken(c);
                TransferStore.log(c, L.t("已接受「") + who + L.t("」傳來的推播喚醒設定"));
                return true;
            }

            @Override public void peerFcm(String peerId, String token) {
                TransferStore.setFcmToken(c, peerId, token);
                TransferStore.log(c, "已收到「" + TransferStore.nameOf(c, peerId) + "」的推播 token");
            }

            @Override
            public void progress(String peerId, boolean toPeer, String name, long done, long total) {
                String who = TransferStore.nameOf(c, peerId);
                try {
                    if (toPeer) TransferNotify.progress(c, L.t("正在傳給 ") + who, L.t("傳到：") + who, name, done, total);
                    else {
                        ASKS.touch(peerId, System.currentTimeMillis());
                        TransferNotify.progress(c, L.t("正在收 ") + who + L.t(" 傳來的檔案"), L.t("存到：") + TransferStore.inboxLabel(), name, done, total);
                    }
                } catch (TransferNotify.Stopped s) {
                    if (!toPeer) throw new TransferServer.Aborted(false);   // 收檔時被按停止：告訴對方，並刪掉半成品
                    throw s;
                } catch (TransferNotify.Paused pz) {
                    if (!toPeer) throw new TransferServer.Aborted(true);
                    throw pz;
                }
            }

            @Override
            public void received(String peerId, File f) {
                if (!TransferStore.askDest(c)) return;
                ASKS.add(peerId, SaveDest.topItem(TransferStore.inbox(), f), System.currentTimeMillis());
                scheduleAsk(c);
            }

            @Override
            public void peerSeen(String peerId, String ip) {
                TransferStore.updateAddress(c, peerId, ip, TransferServer.PORT);
                FcmLab.healOnInbound(c, peerId, ip);   // 對方連進來：順便反過來互換 token（每台 10 分鐘最多一次）
            }

            @Override
            public void transferEnded() {
                TransferNotify.cancel(c);
            }

            @Override
            public void peerName(String peerId, String name) {
                TransferStore.updateName(c, peerId, name);
            }

            @Override
            public void event(String peerId, String kind, String what, long size) {
                String who = TransferStore.nameOf(c, peerId);
                String sz = size > 0 ? "（" + TransferStore.size(size) + "）" : "";
                switch (kind) {
                    case "get":
                        note(c, who + L.t(" 取走了：") + what + sz);
                        break;
                    case "put": {
                        String text = who + L.t(" 傳來了：") + what + sz;
                        TransferStore.log(c, text);
                        TransferNotify.finishFile(c, text, new File(TransferStore.root(), what));   // 點通知就開啟這個檔案
                        break;
                    }
                    case "list":
                        TransferStore.log(c, who + L.t(" 查看了資料夾：") + (what.isEmpty() ? "/" : what));
                        break;
                    default:
                        TransferStore.log(c, who + L.t(" 搜尋了檔案：") + what);
                }
            }
        });
        try {
            server.start(TransferServer.PORT);
            responder = new TransferDiscovery.Responder(new TransferDiscovery.Self() {
                @Override public String id() { return TransferStore.myId(c); }
                @Override public String name() { return TransferStore.myName(c); }
                @Override public int tcpPort() { return TransferServer.PORT; }
            });
            responder.start(TransferDiscovery.PORT);
            try {   // 沒有這個鎖，很多手機會把收到的廣播封包丟掉
                android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) c.getSystemService(Context.WIFI_SERVICE);
                mlock = wm.createMulticastLock("phoneai-transfer");
                mlock.setReferenceCounted(false);
                mlock.acquire();
            } catch (Exception ignored) { }
            running = true;
            lastError = "";
        } catch (Throwable e) {
            lastError = e.toString();
            TransferStore.log(c, L.t("互傳檔案伺服器啟動失敗：") + e);
            stopSelf();
        }
    }

    /** 等這一批收完（一段時間沒有新的收檔動靜）再問要存到哪；還在收就晚一點再看。 */
    static void scheduleAsk(Context c) {
        if (!ASK_SCHEDULED.compareAndSet(false, true)) return;   // 已經排了一次檢查：不要每收一個檔案就多排一條
        MAIN.postDelayed(() -> {
            ASK_SCHEDULED.set(false);
            for (java.util.Map.Entry<String, java.util.List<File>> e : ASKS.due(System.currentTimeMillis()).entrySet())
                SaveAsActivity.ask(c, TransferStore.nameOf(c, e.getKey()), e.getValue());
            if (ASKS.pending()) scheduleAsk(c);
        }, SaveDest.QUIET_MS + 300);
    }

    /** 記錄並發通知：每次有檔案被取走或收到，使用者都看得到。 */
    private static void note(Context c, String text) {
        TransferStore.log(c, text);
        TransferNotify.finish(c, text);
    }

    @Override
    public void onDestroy() {
        running = false;
        closePairing();
        if (server != null) server.stop();
        if (responder != null) responder.stop();
        try { if (mlock != null && mlock.isHeld()) mlock.release(); } catch (Exception ignored) { }
        mlock = null;
        server = null;
        responder = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
