package com.phoneai.overlay;

import org.json.JSONObject;

import java.util.Arrays;

/**
 * read_logs 的預設清單、說明與參數檢查。純 Java、沒有 Android 相依：McpServerCore 只用這一半，
 * 互傳的跨語言測試（windows-transfer/tests/test_interop.py）才能在電腦上用 javac 編譯。實際讀日誌在 {@link ConnectorLogs}。
 */
final class ConnectorLogArgs {
    private ConnectorLogArgs() { }

    static final String[] PRESETS = {"overview", "logcat", "system", "crash", "errors", "connector", "watch", "lifecycle", "tasks"};
    static final int MIN_LINES = 10, MAX_LINES = 500, DEFAULT_LINES = 100, MAX_TASKS = 10, DEFAULT_TASKS = 3, MAX_FILTER = 100;

    /** 給 MCP 工具說明用：每個預設一行。 */
    static final String HELP =
            "overview = app version, device, run mode, root, accessibility, notification access, connector/tunnel and watch-relay status (no lines); "
            + "logcat = Vertex's own logcat (only its own process); "
            + "system = system log lines that mention Vertex (process killed, ANR, permission denials; needs root); "
            + "crash = the system crash buffer for Vertex; "
            + "errors = Vertex's own error log (crashes and caught errors); "
            + "connector = connector and tunnel status plus the recent connector / remote-control / transfer activity log; "
            + "watch = watch relay status plus its errors and logcat lines; "
            + "lifecycle = recent app lifecycle events (left/returned, memory trims, screen on/off); "
            + "tasks = the last few agent tasks with each step (lines = how many tasks, 1-10, default 3).";

    static boolean known(String preset) { return Arrays.asList(PRESETS).contains(preset); }

    /** 參數檢查：有問題回原因，沒問題回 null。 */
    static String checkArgs(JSONObject a) {
        Object p = a.opt("preset");
        if (!(p instanceof String) || !known((String) p)) return "preset must be one of: " + String.join(", ", PRESETS);
        Object n = a.opt("lines");
        if (n != null && !(n instanceof Number)) return "lines must be a number";
        Object f = a.opt("filter");
        if (f != null && !(f instanceof String)) return "filter must be a string";
        if (f != null && ((String) f).length() > MAX_FILTER) return "filter too long (max " + MAX_FILTER + ")";
        return null;
    }

    static int lines(JSONObject a, String preset) {
        if ("tasks".equals(preset)) return clamp(a.optInt("lines", DEFAULT_TASKS), 1, MAX_TASKS);
        return clamp(a.optInt("lines", DEFAULT_LINES), MIN_LINES, MAX_LINES);
    }

    static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }
}
