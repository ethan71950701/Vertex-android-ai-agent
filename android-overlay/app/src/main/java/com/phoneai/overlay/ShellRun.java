package com.phoneai.overlay;

import android.content.Context;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import rikka.shizuku.Shizuku;

/**
 * 手機內建終端的命令（MCP 的 run_adb、run_root）。跟 run_termux 分成三個工具，手機和平台兩邊才能各自開關。
 * run_adb＝adb（shell，uid 2000）身分：優先用 Shizuku，沒有就用 root 降成 shell；執行前核對身分，不是 2000 就不跑，
 * 所以讀不到 Vertex 的私有資料夾。run_root＝root，什麼都碰得到，包括 API Key（使用者 2026-12-30 知道並選了要）。
 */
final class ShellRun {
    private ShellRun() { }

    private static final int WRONG_UID = 97, MAX_BYTES = 2 * 1024 * 1024;

    private static boolean shizukuShell() {
        try { return ShizukuBackend.ready() && Shizuku.getUid() == 2000; } catch (Throwable t) { return false; }   // Shizuku 也可能是用 root 啟動的（uid 0），那就不算
    }

    /** 還不能用的原因（給 AI 看）；可以用回 null。 */
    static String notReady(boolean root) {
        if (root) return Root.isRoot() ? null : "Root is not available: the phone isn't rooted, Vertex wasn't granted root, or Vertex isn't in root mode.";
        return shizukuShell() || Root.isRoot() ? null : "No adb-level access: it needs Shizuku running (started over adb) with Vertex allowed, or root mode.";
    }

    static String quote(String s) { return "'" + s.replace("'", "'\\''") + "'"; }

    /** 包好的命令：先核對身分，再限時執行；錯誤輸出併進標準輸出，沒有標準輸入。 */
    static String wrap(int uid, String command, int seconds) {
        return "[ \"$(id -u)\" = " + uid + " ] || exit " + WRONG_UID + "; exec timeout -k 5 " + seconds + " sh -c " + quote(command) + " </dev/null 2>&1";
    }

    /** 執行並等結果（背景執行緒）。使用者已經同意才呼叫。 */
    static McpServerCore.Result run(Context c, boolean root, String command, int seconds) {
        String w = wrap(root ? 0 : 2000, command, seconds);
        try {
            Process p;
            if (root) p = new ProcessBuilder(Root.su(), "-c", w).redirectErrorStream(true).start();
            else if (shizukuShell()) p = ShizukuBackend.start(new String[]{"sh", "-c", w});
            else p = new ProcessBuilder(Root.su(), "2000", "-c", w).redirectErrorStream(true).start();
            p.getOutputStream().close();
            ProcRun.Text t = ProcRun.drain(p, (seconds + 10) * 1000L, MAX_BYTES);
            if (t.code == WRONG_UID && t.text.trim().isEmpty()) return McpServerCore.Result.fail("Not run: the phone could not switch to the " + (root ? "root" : "adb shell") + " user.");
            if (t.code == ProcRun.TIMED_OUT) return McpServerCore.Result.fail("No result in time. The command may still be running, so don't just repeat it.\n" + clean(c, t.text));
            return TermuxRun.format(t.code, clean(c, t.text), null, seconds);
        } catch (Exception e) {
            CrashLog.w("ShellRun", e);
            return McpServerCore.Result.fail("Could not run the command (" + e.getClass().getSimpleName() + ").");
        }
    }

    /** 輸出裡剛好出現存著的 API Key 原文就遮住。只防不小心印出來；root 命令換個編碼就擋不住，畫面上有講。 */
    private static String clean(Context c, String s) {
        List<String> keys = new ArrayList<>();
        File[] fs = c.getFilesDir().listFiles((d, n) -> n.equals("claude_key") || n.equals("openai_key") || n.startsWith("key_"));
        if (fs != null) for (File f : fs) try { keys.add(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim()); } catch (Exception ignored) { }
        keys.add(ConnectorLogs.ngrokToken(c));
        return ConnectorLogs.redact(s, keys.toArray(new String[0]));
    }
}
