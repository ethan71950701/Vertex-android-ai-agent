package com.phoneai.overlay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 讓已配對的電腦遠端操作這支手機（MCP）：電腦端的橋接程式（windows-transfer --mcp）經過互傳檔案的連線送來 MCP 訊息，
 * 這裡執行讀螢幕、截圖、點擊、滑動、輸入、按鍵、開 App、整個任務（run_task）。
 * 安全：①「設定 → 執行任務時」的開關，預設關；關著伺服器回 403。②只有配對過的裝置連得進來（互傳的簽章＋加密）。
 * ③每次遠端動作都記進互傳紀錄，並跳一則通知，上面有「停止遠端操作」（直接關掉開關，正在跑的任務也停）。
 * ④受保護的 App（銀行、支付、密碼管理）與登入頁：先在手機上問；點到看起來敏感的按鈕（付款、傳送、刪除…）每次都問；
 * 輸入框有字時按 Enter（可能送出訊息）要問。確認框沒回應＝不同意。
 * 使用者可以在「遠端 AI 能用的功能」打開「不再詢問」（預設關）：④和改檔案的確認都不跳，直接做；run_task 照樣問，擋掉的檔案照樣擋。
 * Claude 連接器（ClaudeConnector／ConnectorServer，經通道從網路連進來、OAuth 驗證）也走這裡，對方編號是 CONNECTOR，
 * 開關、停止鍵與同意紀錄跟電腦的分開，確認規則完全一樣。
 */
final class RemoteControl {
    private RemoteControl() { }

    static final String PREF = "remote_mcp_on";
    static final String ACTION_OFF = "com.phoneai.overlay.REMOTE_MCP_OFF";
    /** Claude 連接器的對方編號（不是配對的裝置）。 */
    static final String CONNECTOR = "claude-connector";
    private static final String CHANNEL = "remote_mcp";
    private static final int NOTIF_ID = 7303;
    private static final long APPROVAL_MS = 10 * 60_000L;   // 「不再問」的有效時間（對同一台電腦、同一類）

    /** 對方編號|類別（套件名稱、enter）→ 同意到什麼時候。 */
    private static final Map<String, Long> APPROVED = new ConcurrentHashMap<>();
    private static volatile String remoteTask;   // 正在跑遠端叫的 run_task：是誰叫的（沒有＝null）

    /** 「不再詢問」總開關（預設關）。只有使用者能在 McpToolsActivity 打開；那一頁開著時，遠端和手機自己的 AI 的觸控一律不執行。 */
    static final String PREF_NEVER_ASK = "mcp_never_ask";

    static boolean neverAsk(Context c) { return cfg(c).getBoolean(PREF_NEVER_ASK, false); }

    static void setNeverAsk(Context c, boolean on) {
        cfg(c).edit().putBoolean(PREF_NEVER_ASK, on).apply();
        TransferStore.log(c, on ? L.t("已開啟：遠端操作不再詢問") : L.t("已關閉：遠端操作不再詢問"));
    }

    /** 遠端單一動作的確認。「不再詢問」開著就直接同意，並記進紀錄。 */
    private static int askTri(Context c, String msg, boolean offerSkip) {
        if (!neverAsk(c)) return ConfirmActivity.askTri(c, msg, offerSkip);
        TransferStore.log(c, L.t("「不再詢問」開著：上面這個動作本來會先問你"));   // 不記內容：確認文字裡可能有輸入框的字或檔案內容
        return 1;
    }

    private static boolean ask(Context c, String msg) { return askTri(c, msg, false) >= 1; }

    private static SharedPreferences cfg(Context c) { return c.getSharedPreferences("cfg", Context.MODE_PRIVATE); }

    /** 開關開著、而且互傳也開著（遠端操作走互傳的連線）。 */
    static boolean enabled(Context c) { return cfg(c).getBoolean(PREF, false) && TransferStore.enabled(c); }

    static boolean switchOn(Context c) { return cfg(c).getBoolean(PREF, false); }

    static void setEnabled(Context c, boolean on) {
        cfg(c).edit().putBoolean(PREF, on).apply();
        APPROVED.clear();
        if (on) {
            if (!TransferStore.enabled(c)) TransferStore.setEnabled(c, true);   // 遠端操作走互傳的連線：一起打開
            else TransferService.start(c);
            TransferStore.log(c, L.t("已開啟：讓電腦遠端操作這支手機"));
        } else {
            stopTaskOf(null);
            cancelNotice(c);
            TransferStore.log(c, L.t("已關閉：讓電腦遠端操作這支手機"));
        }
        TransferService.refreshNotice(c);
    }

    /** 伺服器收到一則 MCP 訊息（已驗證的對方）。遠端操作沒開回 null。 */
    static String handle(Context c, String peer, String body) {
        if (CONNECTOR.equals(peer) || !enabled(c)) return null;
        return McpServerCore.handle(body, peer, (p, name, args) -> call(c, p, name, args), off(c), phone(c));
    }

    /** Claude 連接器送來一則 MCP 訊息（OAuth 已驗過）。連接器沒開回 null。 */
    static String handleConnector(Context c, String body) {
        if (!ClaudeConnector.enabled(c)) return null;
        return McpServerCore.handle(body, CONNECTOR, (p, name, args) -> call(c, CONNECTOR, name, args), off(c), phone(c));
    }

    /** 報給 AI 的手機名稱。沒在互傳檔案取過名字，就用系統設定裡的裝置名稱。 */
    static String phone(Context c) {
        String n = TransferStore.myName(c);
        if (n.equals(android.os.Build.MODEL)) {
            String sys = android.provider.Settings.Global.getString(c.getContentResolver(), android.provider.Settings.Global.DEVICE_NAME);
            if (sys != null && !sys.trim().isEmpty()) n = sys;
        }
        return McpServerCore.phoneLabel(n, android.os.Build.MANUFACTURER, android.os.Build.MODEL);
    }

    /** 使用者在「遠端 AI 能用的功能」關掉的工具（電腦和連接器共用）。 */
    private static Set<String> off(Context c) { return McpToolSet.off(cfg(c)::getBoolean); }

    /** 這個對方的開關開著嗎（電腦看「讓已配對的電腦遠端操作」，連接器看自己的開關）。 */
    private static boolean on(Context c, String peer) { return CONNECTOR.equals(peer) ? ClaudeConnector.enabled(c) : enabled(c); }

    /** 停掉遠端叫的任務：peer＝只停連接器叫的（CONNECTOR）；null＝只停電腦叫的。 */
    static void stopTaskOf(String peer) {
        String t = remoteTask;
        if (t == null) return;
        if (CONNECTOR.equals(peer) == CONNECTOR.equals(t)) AgentLoop.cancel();
    }

    /** 清掉某個對方的「不再問」紀錄（開關重開時）。 */
    static void forget(String peer) {
        for (String k : APPROVED.keySet()) if (k.startsWith(peer + "|")) APPROVED.remove(k);
    }

    private static McpServerCore.Result call(Context c, String peer, String name, JSONObject a) throws Exception {
        if (!on(c, peer)) return McpServerCore.Result.fail("Remote control was turned off on the phone.");
        // 手機上有確認框在等使用者回答：一律不執行。不然遠端可以從另一條連線點「是」，自己同意自己剛要求的敏感操作。
        if (ConfirmActivity.anyOpen()) return McpServerCore.Result.fail("The phone is waiting for the user to answer a confirmation. Wait for that answer, then try again.");
        String who = CONNECTOR.equals(peer) ? L.t("Claude（連接器）") : TransferStore.nameOf(c, peer);
        notice(c, peer, who, what(name, a));
        TransferStore.log(c, String.format(L.t("「%s」遠端操作：%s"), who, what(name, a)));
        if ("list_apps".equals(name)) return McpServerCore.Result.ok(listApps(c));
        if ("run_task".equals(name)) return runTask(c, peer, who, a.optString("task").trim());
        if ("run_termux".equals(name) || "run_adb".equals(name) || "run_root".equals(name)) return terminal(c, peer, who, name, a);
        if (PhoneFileOps.handles(name)) return changeFiles(c, peer, who, name, a);
        if ("list_files".equals(name) || "read_file".equals(name) || "find_files".equals(name)) return files(c, peer, who, name, a);
        if ("send_to_watch".equals(name)) return toWatch(c, a.optString("text").trim());
        if ("read_logs".equals(name)) return ConnectorLogs.read(c, a);
        // 手錶傳話正在用它自己的背景螢幕送字：別的遠端動作等它做完，不然會點到它的畫面或把它關掉
        if (AgentLoop.heldByWatch()) return McpServerCore.Result.fail("The phone is passing a watch message to Claude Duet right now. Try again in about 20 seconds.");
        if (AgentLoop.busy()) return McpServerCore.Result.fail("The phone is busy with another automated task. Try again later.");
        String lostNote = "";
        if (BgDisplay.remoteLost) switch (RemoteGuard.afterLost(name)) {
            case BLOCK: return McpServerCore.Result.fail("Not done: the background screen has closed (it closes after " + BgDisplay.REMOTE_KEEP_S + " seconds without a call, or when the phone needs it for something else). This action would have landed on the user's main screen. "
                    + "Call open_app with background=true to continue in the background, or call screen_read first if you really mean the main screen.");
            case NOTE:   // 看過主畫面就知道自己在哪了，之後的動作不再擋
                BgDisplay.remoteLost = false;
                lostNote = "Note: the background screen has closed. This is the user's MAIN screen.\n";
                break;
            default: break;
        }
        if (BgDisplay.remote) BgDisplay.keepRemote(); else BgDisplay.stopIfLingering();   // 遠端開的背景螢幕：讀畫面也算有在用，延長保留時間
        if ("close_background".equals(name)) return run(c, new JSONObject().put("action", "close_background"), null);

        ElementList.fresh();   // 讀現在的畫面，不要用快取裡的舊文字判斷
        String fg = ElementList.foregroundPackage();
        Set<String> ok = approvedFor(peer);
        String[] sens = ProtectedApps.sensitive(c, fg, ok);   // 金融／支付／密碼管理，或畫面有密碼輸入框
        if (sens != null) {
            int ans = askTri(c, String.format(L.t("「%s」想遠端讀取或操作這支手機。"), who) + "\n" + sens[1], true);
            if (ans == 0) return declined();
            if (ans == 2) approve(peer, sens[0]);
        }
        int[] wh = AgentLoop.screenSize();
        if (sens == null) {   // 讀不到畫面就認不出銀行 App 和「付款」按鈕：以前會直接做，現在先問
            String blind = RemoteGuard.blindKey(name, a.optString("key"), fg, ElementList.collect(wh[0], wh[1]).isEmpty());
            if (blind != null && !ok.contains(blind)) {
                int ans = askTri(c, String.format(L.t("「%s」想遠端操作這支手機（%s），但 Vertex 現在讀不到畫面上的內容（無障礙沒開，或這個 App 不給讀），沒辦法判斷是不是銀行、付款或傳送。要允許嗎？"), who, what(name, a)), true);
                if (ans == 0) return declined();
                if (ans == 2) approve(peer, blind);
            }
        }
        switch (name) {
            case "screen_read":
                return McpServerCore.Result.ok(lostNote + screenText(c, fg, wh));
            case "screenshot": {
                int width = Math.max(240, Math.min(1080, a.optInt("width", 720)));
                String b64 = AgentLoop.screenshot(width);
                if (b64 == null) return McpServerCore.Result.fail("Screenshot failed (no root/Shizuku permission, or the accessibility service is off).");
                return McpServerCore.Result.image(lostNote + "Screenshot of " + appName(c, fg) + ", " + width + " px wide. Coordinates for actions are 0-1000.", b64);
            }
            case "tap": case "long_press": {
                double x = a.optDouble("x"), y = a.optDouble("y");
                ElementList.fresh();   // 上面可能等使用者回答等了一陣子，畫面已經變了
                ElementList.Spot spot = ElementList.at((int) Math.round(x * wh[0] / 1000.0), (int) Math.round(y * wh[1] / 1000.0), wh[1]);
                String label = spot.label;
                if (spot.sensitive != null && !ask(c, String.format(L.t("「%s」要遠端點「%s」，看起來是敏感操作（付款、傳送、刪除…）。要允許嗎？"), who, spot.sensitive)))
                    return declined();
                JSONObject act = new JSONObject().put("action", "tap".equals(name) ? "tap" : "longpress").put("x", x).put("y", y);
                if (a.has("ms")) act.put("ms", a.optInt("ms"));
                return run(c, act, label.isEmpty() ? null : label);
            }
            case "swipe":
                return run(c, new JSONObject().put("action", "swipe").put("x1", a.optDouble("x1")).put("y1", a.optDouble("y1"))
                        .put("x2", a.optDouble("x2")).put("y2", a.optDouble("y2")).put("ms", a.optInt("ms", 300)), null);
            case "type_text":
                return run(c, new JSONObject().put("action", "type").put("text", a.optString("text")).put("clear", a.optBoolean("clear", true)), null);
            case "press_key": {
                String k = a.optString("key");
                if ("enter".equals(k)) {
                    String typed = focusedText(wh);
                    if (!typed.isEmpty() && !ok.contains("enter")) {   // 輸入框有字：按 Enter 可能就把訊息送出去了
                        int ans = askTri(c, String.format(L.t("「%s」要遠端按 Enter，可能會送出輸入框裡的「%s」。要允許嗎？"), who, typed), true);
                        if (ans == 0) return declined();
                        if (ans == 2) approve(peer, "enter");
                    }
                }
                return run(c, new JSONObject().put("action", k), null);
            }
            case "open_app": {
                String n = a.optString("name").trim();
                String pkg = n.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+") && installed(c, n) ? n : AgentLoop.findPackage(c, n);
                if (pkg == null) return McpServerCore.Result.fail("No installed app named \"" + n + "\". Call list_apps to see the names.");
                if (ProtectedApps.isProtected(c, pkg) && !ok.contains(pkg)) {
                    int ans = askTri(c, String.format(L.t("「%s」想遠端開啟「%s」（金融／支付類，或你標記保護的 App）。要允許嗎？"), who, ProtectedApps.label(c, pkg)), true);
                    if (ans == 0) return declined();
                    if (ans == 2) approve(peer, pkg);
                }
                return run(c, new JSONObject().put("action", "open").put("pkg", pkg).put("background", a.optBoolean("background")), null);
            }
            default:
                return McpServerCore.Result.fail("Unknown tool: " + name);
        }
    }

    /** 把文字傳到配對的手錶（Vertex 手錶 App 顯示成 Claude 的回覆）。 */
    private static McpServerCore.Result toWatch(Context c, String text) {
        if (!WatchExt.on) return McpServerCore.Result.fail("The watch extension is not installed on this phone (Vertex > Functions > Extensions).");
        int n = WatchRelay.toWatch(c, text);
        if (n == -2) return McpServerCore.Result.ok("Already on the watch: your chat reply started with \u231A, so the phone forwarded it from the notification. Nothing more was sent.");
        if (n < 0) return McpServerCore.Result.fail("Could not reach the watch connection on the phone.");
        if (n == 0) return McpServerCore.Result.fail("No watch is connected to the phone right now (Bluetooth off, or the watch is out of range).");
        return McpServerCore.Result.ok("Shown on the watch.");
    }

    /** 交給自動操作的執行函式（跟 root／Shizuku／無障礙三種模式一樣的做法）。 */
    private static McpServerCore.Result run(Context c, JSONObject act, String label) {
        String r = AgentLoop.executeRemote(c, act);
        if (r == null) return McpServerCore.Result.fail("The phone is busy with another automated task. Try again later.");
        boolean bad = r.startsWith("做不到") || r.startsWith("錯誤") || r.startsWith("找不到") || r.startsWith("打不開") || r.startsWith("沒有");
        String text = r + (label == null ? "" : "（" + label + "）");
        return bad ? McpServerCore.Result.fail(text) : McpServerCore.Result.ok(text);
    }

    private static McpServerCore.Result runTask(Context c, String peer, String who, String task) {
        if (AgentLoop.busy()) return McpServerCore.Result.fail("The phone is busy with another automated task. Try again later.");
        AgentLoop.Ui ui = new AgentLoop.Ui() {
            @Override public void hide() { }
            @Override public void status(String text) { notice(c, peer, who, "run_task：" + text); }
            @Override public boolean confirm(String msg) { return ConfirmActivity.ask(c, String.format(L.t("（「%s」遠端叫的任務）"), who) + msg); }
            @Override public int confirm3(String msg, boolean offerSkip) { return ConfirmActivity.askTri(c, String.format(L.t("（「%s」遠端叫的任務）"), who) + msg, offerSkip); }
        };
        remoteTask = peer;
        try {
            String open = null, macroTask = null;
            try {   // 跟定時自動操作一樣：先用路由判斷要開哪個 App
                Router.Decision d = Router.decide(c, task);
                if (d != null && Router.AGENT.equals(d.kind)) { open = Router.isSystemInfoQuestion(task) ? null : d.openPkg; macroTask = d.macroTask; }
            } catch (Throwable ignored) { }
            String res = AgentLoop.run(c, task, ui, open, macroTask);
            if (!on(c, peer)) return McpServerCore.Result.fail("Stopped: remote control was turned off on the phone. " + (res == null ? "" : res));
            return McpServerCore.Result.ok(res == null || res.trim().isEmpty() ? "Done (no text result)." : res);
        } finally {
            remoteTask = null;
        }
    }

    /** 唯讀看手機檔案（共用儲存空間）。同一個對方第一次看檔案先問使用者；選「不再問」10 分鐘內不再問。 */
    private static McpServerCore.Result files(Context c, String peer, String who, String name, JSONObject a) {
        if (!TransferStore.hasAllFiles())
            return McpServerCore.Result.fail("Vertex doesn't have the \"All files access\" permission yet. Ask the user to allow it on the phone (Settings → Apps → Vertex → All files access), then try again.");
        java.io.File root = TransferStore.root();
        String path = a.optString("path", "");
        PhoneFiles.Resolved r = PhoneFiles.resolve(root, path);
        if (r.error != null) return McpServerCore.Result.fail("Error: " + r.error);
        if (!approvedFor(peer).contains("files")) {
            int ans = askTri(c, String.format(L.t("「%s」想讀取這支手機的檔案：%s\n只能看、不能改；App 私人資料、聊天資料庫、密碼與金鑰檔不給看。要允許嗎？"), who, PhoneFiles.shown(root, r.file)), true);
            if (ans == 0) return declined();
            if (ans == 2) approve(peer, "files");
        }
        try {
            if ("find_files".equals(name)) {
                String out = PhoneFiles.find(root, path, a.optString("query"));
                return out.startsWith("Error:") ? McpServerCore.Result.fail(out) : McpServerCore.Result.ok(out);
            }
            if ("list_files".equals(name)) {
                String out = PhoneFiles.list(root, path);
                return out.startsWith("Error:") ? McpServerCore.Result.fail(out) : McpServerCore.Result.ok(out);
            }
            java.io.File f = r.file;
            if (!f.exists()) return McpServerCore.Result.fail("Error: not found: " + PhoneFiles.shown(root, f) + ". Use list_files to find the file.");
            if (f.isDirectory()) return McpServerCore.Result.fail("Error: that is a folder. Use list_files.");
            if (PhoneFiles.isImage(f.getName())) {
                if (f.length() > PhoneFiles.MAX_IMAGE_BYTES) return McpServerCore.Result.fail("Error: image is too large (" + PhoneFiles.size(f.length()) + ").");
                byte[] jpg = Thumbs.make(f, 1280);
                if (jpg == null) return McpServerCore.Result.fail("Error: this image can't be opened.");
                return McpServerCore.Result.image("Image " + PhoneFiles.shown(root, f) + " (" + PhoneFiles.size(f.length()) + "), scaled to at most 1280 px.",
                        android.util.Base64.encodeToString(jpg, android.util.Base64.NO_WRAP));
            }
            String out = PhoneFiles.readText(root, f, (int) Math.min(Integer.MAX_VALUE, Math.max(0, a.optLong("offset", 0))));
            return out.startsWith("Error:") ? McpServerCore.Result.fail(out) : McpServerCore.Result.ok(out);
        } catch (Exception e) {
            return McpServerCore.Result.fail("Error: can't read this file (" + e.getClass().getSimpleName() + ").");
        }
    }

    /**
     * 執行終端命令（Termux、adb 身分、root 各一個工具）。命令可以做任何事，看不出安不安全，所以每次都把完整命令給使用者看，
     * 沒有「不再問 10 分鐘」；總開關「不再詢問」開著就直接執行（使用者 2026-12-30 選的）。
     */
    private static McpServerCore.Result terminal(Context c, String peer, String who, String name, JSONObject a) {
        boolean termux = "run_termux".equals(name), root = "run_root".equals(name);
        String why = termux ? TermuxRun.notReady(c) : ShellRun.notReady(root);
        if (why != null) return McpServerCore.Result.fail(why);
        String cmd = a.optString("command");
        String msg = termux ? L.t("「%s」要在 Termux 執行這條命令，看不懂就按「否」：") : root ? L.t("「%s」要用 root 執行這條命令。root 可以改掉或弄壞任何東西，看不懂就按「否」：")
                : L.t("「%s」要用 ADB 權限執行這條命令，看不懂就按「否」：");
        if (!ask(c, String.format(msg, who) + "\n\n" + cmd)) return declined();
        if (!on(c, peer)) return McpServerCore.Result.fail("Remote control was turned off on the phone.");
        if (off(c).contains(name)) return McpServerCore.switchedOff(name);
        if (!termux && McpToolsActivity.isOpenOn(android.view.Display.DEFAULT_DISPLAY))   // adb／root 的 input 命令可以點畫面：這一頁只有使用者能改
            return McpServerCore.Result.fail("Not run: the user has the \"Features the remote AI can use\" page open, and only the user may act there. Try again after they leave it.");
        int s = a.optInt("timeout_s", TermuxRun.DEFAULT_S);
        return termux ? TermuxRun.run(c, cmd, s) : ShellRun.run(c, root, cmd, s);
    }

    /**
     * 改手機檔案（搬移、複製、建資料夾、寫文字檔、刪除）。先算好要做什麼、目的地在哪，再問使用者；
     * 刪除和覆寫每次都問，其他可以選「不再問」（10 分鐘，跟讀檔案的同意分開）。搬移、改名不問（使用者要的）：不會蓋掉檔案，搬得回來；搬進垃圾桶等於刪除，照樣問。
     */
    private static McpServerCore.Result changeFiles(Context c, String peer, String who, String name, JSONObject a) {
        if (!TransferStore.hasAllFiles())
            return McpServerCore.Result.fail("Vertex doesn't have the \"All files access\" permission yet. Ask the user to allow it on the phone (Settings → Apps → Vertex → All files access), then try again.");
        java.io.File root = TransferStore.root();
        PhoneFileOps.Plan p = PhoneFileOps.plan(root, PhoneFileOps.opOf(name), a.optString("from"), a.optString("to"), a.optString("path"), a.optString("text"), PhoneFileOps.modeOf(name));
        if (p.error != null) return McpServerCore.Result.fail("Error: " + p.error);
        String msg = String.format(L.t("「%s」想改這支手機的檔案。"), who) + "\n\n" + describe(root, p);
        if ("delete_file".equals(name) || p.replaces || p.toTrash()) {
            if (!ask(c, msg)) return declined();
        } else if (!"move_file".equals(name) && !approvedFor(peer).contains("files_write")) {
            int ans = askTri(c, msg + "\n\n" + L.t("選「不再問」的話，10 分鐘內複製、建立資料夾、寫新檔和接在後面寫都不再問；刪除和換掉內容還是每次問。"), true);
            if (ans == 0) return declined();
            if (ans == 2) approve(peer, "files_write");
        }
        if (!on(c, peer)) return McpServerCore.Result.fail("Remote control was turned off on the phone.");   // 等確認的時候可能被關掉了
        if (off(c).contains(name)) return McpServerCore.switchedOff(name);
        PhoneFileOps.Done d = PhoneFileOps.run(p);
        if (d.touched.length > 0) {   // 相簿、音樂 App 才會看到新位置
            String[] paths = new String[d.touched.length];
            for (int i = 0; i < paths.length; i++) paths[i] = d.touched[i].getPath();
            try { android.media.MediaScannerConnection.scanFile(c.getApplicationContext(), paths, null, null); } catch (Throwable ignored) { }
        }
        TransferStore.log(c, d.text);
        return d.error ? McpServerCore.Result.fail(d.text) : McpServerCore.Result.ok(d.text);
    }

    /** 確認框上的說明：要動哪個檔案、會變成什麼樣子。 */
    private static String describe(java.io.File root, PhoneFileOps.Plan p) {
        String src = p.src == null ? "" : PhoneFiles.shown(root, p.src) + (p.src.isDirectory() ? L.t("（整個資料夾）") : "");
        String dst = p.dst == null ? "" : PhoneFiles.shown(root, p.dst);
        switch (p.op) {
            case "move_file": return L.t("移動或改名：") + "\n" + src + "\n→ " + dst;
            case "copy_file": return L.t("複製：") + "\n" + src + "\n→ " + dst;
            case "create_folder": return L.t("建立資料夾：") + "\n" + dst;
            case "delete_file": return L.t("刪除（移到 Vertex_Trash，救得回來）：") + "\n" + src;
            default: {
                String head = p.text.length() > 120 ? p.text.substring(0, 120) + "…" : p.text;
                String what = p.replaces ? L.t("換掉整個檔案的內容（舊的放進 Vertex_Trash）：") : p.append ? L.t("接在檔案後面寫：") : L.t("新增檔案：");
                return what + "\n" + dst + "\n" + String.format(L.t("內容（%d 個字）："), p.text.length()) + "\n" + head;
            }
        }
    }

    private static McpServerCore.Result declined() {
        return McpServerCore.Result.fail("The user declined on the phone (or did not answer within 2 minutes). Do not retry the same action; ask the user what to do.");
    }

    // ---------- 讀畫面 ----------

    private static String screenText(Context c, String fg, int[] wh) {
        List<JSONObject> els = ElementList.collect(wh[0], wh[1], true);
        String mark = neverAsk(c) ? " [sensitive: the phone will NOT ask; make sure the user wants this]" : " [sensitive: phone will ask the user]";
        StringBuilder sb = new StringBuilder();
        sb.append("App: ").append(appName(c, fg)).append('\n');
        if (BgDisplay.active && BgDisplay.remote) sb.append("Where: background screen (the user watches it in a small preview window; call close_background when done)\n");
        sb.append("Screen: ").append(wh[0]).append('x').append(wh[1]).append(" px; coordinates below are 0-1000 (element centers)\n");
        if (els.isEmpty()) return sb.append("(No readable elements. The accessibility service may be off, or this is a game/canvas: use screenshot.)").toString();
        for (JSONObject o : els) {
            String k = o.optString("k");
            String kind = "輸入框".equals(k) ? "input" : "按鈕".equals(k) ? "button" : "text";
            String t = o.optString("t");
            sb.append(o.optInt("n")).append(". ").append(kind).append(o.optBoolean("f") ? " (focused)" : "")
                    .append(" \"").append(t).append("\" @").append(o.optInt("x")).append(',').append(o.optInt("y"));
            if (o.optBoolean("s")) sb.append(mark);
            sb.append('\n');
        }
        return sb.toString();
    }

    /** 已聚焦的輸入框裡的字（沒有回空字串）。 */
    private static String focusedText(int[] wh) {
        for (JSONObject o : ElementList.collect(wh[0], wh[1]))
            if ("輸入框".equals(o.optString("k")) && o.optBoolean("f")) return o.optString("t").trim();
        return "";
    }

    private static String listApps(Context c) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : Router.apps(c).entrySet()) {
            if (sb.length() > 12000) { sb.append("…"); break; }
            sb.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
        }
        return sb.length() == 0 ? "(no apps found)" : sb.toString();
    }

    private static boolean installed(Context c, String pkg) {
        try {
            return c.getPackageManager().getLaunchIntentForPackage(pkg) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String appName(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) return "(unknown)";
        return ProtectedApps.label(c, pkg) + " (" + pkg + ")";
    }

    // ---------- 同意紀錄 ----------

    private static Set<String> approvedFor(String peer) {
        Set<String> s = new HashSet<>();
        long now = System.currentTimeMillis();
        for (Map.Entry<String, Long> e : APPROVED.entrySet()) {
            if (e.getValue() < now) { APPROVED.remove(e.getKey()); continue; }
            if (e.getKey().startsWith(peer + "|")) s.add(e.getKey().substring(peer.length() + 1));
        }
        return s;
    }

    private static void approve(String peer, String what) { APPROVED.put(peer + "|" + what, System.currentTimeMillis() + APPROVAL_MS); }

    // ---------- 通知 ----------

    private static String tail(String p) { return p.length() > 60 ? "…" + p.substring(p.length() - 60) : p; }

    /** 給紀錄與通知看的一行說明。 */
    static String what(String name, JSONObject a) {
        switch (name) {
            case "tap": case "long_press": return name + " " + a.optInt("x") + "," + a.optInt("y");
            case "swipe": return name + " " + a.optInt("x1") + "," + a.optInt("y1") + " → " + a.optInt("x2") + "," + a.optInt("y2");
            case "type_text": return name + "（" + a.optString("text").length() + L.t(" 個字") + "）";
            case "press_key": return name + " " + a.optString("key");
            case "move_file": case "copy_file": return name + " " + tail(a.optString("from")) + " → " + tail(a.optString("to"));
            case "create_folder": case "write_file": case "append_file": case "overwrite_file": case "delete_file": return name + " " + tail(a.optString("path"));
            case "run_termux": case "run_adb": case "run_root": {
                String t = a.optString("command").replace('\n', ' ');
                return name + "：" + (t.length() > 100 ? t.substring(0, 100) + "…" : t);
            }
            case "find_files": return name + " \"" + a.optString("query") + "\"";
            case "list_files": case "read_file": {
                String p = a.optString("path");
                return name + " " + (p.isEmpty() ? "/sdcard" : tail(p));
            }
            case "open_app": return name + " " + a.optString("name") + (a.optBoolean("background") ? L.t("（背景螢幕，預覽小窗）") : "");
            case "send_to_watch": return name + "（" + a.optString("text").length() + L.t(" 個字") + "）";
            case "read_logs": return name + " " + a.optString("preset") + (a.optString("filter").isEmpty() ? "" : " \"" + a.optString("filter") + "\"");
            case "run_task": {
                String t = a.optString("task");
                return name + "：" + (t.length() > 40 ? t.substring(0, 40) + "…" : t);
            }
            default: return name;
        }
    }

    /** 「某某正在遠端操作」通知，附「停止遠端操作」；一分鐘沒有新動作就自己消失。 */
    private static void notice(Context c, String peer, String who, String what) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, L.t("遠端操作"), NotificationManager.IMPORTANCE_DEFAULT));
            PendingIntent off = CONNECTOR.equals(peer) ? ClaudeConnector.offIntent(c)
                    : PendingIntent.getService(c, 31, new Intent(c, TransferService.class).setAction(ACTION_OFF),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification n = new Notification.Builder(c, CHANNEL).setSmallIcon(android.R.drawable.ic_menu_view)
                    .setContentTitle(String.format(L.t("「%s」正在遠端操作這支手機"), who))
                    .setContentText(what)
                    .setOnlyAlertOnce(true)
                    .setTimeoutAfter(60_000)
                    .addAction(new Notification.Action.Builder(null, L.t("停止遠端操作"), off).build())
                    .build();
            nm.notify(NOTIF_ID, n);
        } catch (Throwable ignored) { }
    }

    static void cancelNotice(Context c) {
        try {
            ((NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(NOTIF_ID);
        } catch (Throwable ignored) { }
    }
}
