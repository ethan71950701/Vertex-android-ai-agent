package com.phoneai.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class McpToolSetTest {
    private static Set<String> names(JSONArray a) {
        Set<String> s = new HashSet<>();
        for (int i = 0; i < a.length(); i++) s.add(a.optJSONObject(i).optString("name"));
        return s;
    }

    /** 每個工具都要有開關（新加工具忘了放進清單就會失敗）；close_background 跟著 open_app。 */
    @Test public void everyToolHasASwitch() {
        Set<String> s = new HashSet<>();
        for (McpToolSet.Group g : McpToolSet.GROUPS) for (McpToolSet.Item i : g.items) assertTrue(i.name, s.add(i.name));
        assertEquals(McpToolSet.count(), s.size());
        s.add("close_background");
        assertEquals(names(McpServerCore.tools()), s);
    }

    @Test public void onlyFileChangingAndTerminalToolsAreOffByDefault() {
        Set<String> off = McpToolSet.off((k, d) -> d);
        for (String n : names(McpServerCore.tools())) assertEquals(n, PhoneFileOps.handles(n) || java.util.Arrays.asList("run_termux", "run_adb", "run_root").contains(n), off.contains(n));
        assertEquals(names(McpServerCore.tools()), McpToolSet.off((k, d) -> false));
        assertTrue(McpToolSet.off((k, d) -> true).isEmpty());
        assertTrue(McpToolSet.off((k, d) -> !k.equals("mcp_tool_open_app")).contains("close_background"));
    }

    @Test public void switchedOffToolsAreHiddenAndRefused() throws Exception {
        final List<String> calls = new ArrayList<>();
        McpServerCore.Tools fake = (p, n, a) -> { calls.add(n); return McpServerCore.Result.ok("ok"); };
        Set<String> off = new HashSet<>();
        off.add("delete_file");
        String list = McpServerCore.handle("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}", "p", fake, off);
        Set<String> shown = names(new JSONObject(list).getJSONObject("result").getJSONArray("tools"));
        assertFalse(shown.contains("delete_file"));
        assertTrue(shown.contains("move_file"));
        String call = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"%s\",\"arguments\":{\"path\":\"a.txt\"}}}";
        JSONObject r = new JSONObject(McpServerCore.handle(String.format(call, "delete_file"), "p", fake, off)).getJSONObject("result");
        assertTrue(r.getBoolean("isError"));
        assertTrue(r.toString().contains("switched delete_file off"));
        assertTrue(calls.isEmpty());
        McpServerCore.handle(String.format(call, "read_file"), "p", fake, off);
        assertEquals(1, calls.size());
    }

    @Test public void fileArgumentsAreChecked() throws Exception {
        assertEquals("from is empty", McpServerCore.checkArgs("move_file", new JSONObject().put("to", "x")));
        assertEquals("to is empty", McpServerCore.checkArgs("copy_file", new JSONObject().put("from", "x").put("to", 3)));
        assertEquals("path is empty", McpServerCore.checkArgs("delete_file", new JSONObject().put("path", " ")));
        assertEquals("text must be a string", McpServerCore.checkArgs("write_file", new JSONObject().put("path", "a")));
        assertTrue(McpServerCore.checkArgs("write_file", new JSONObject().put("path", "a").put("text", "").put("mode", "overwrite")).contains("overwrite_file"));
        for (String n : new String[]{"append_file", "overwrite_file"}) {
            assertEquals("path is empty", McpServerCore.checkArgs(n, new JSONObject().put("text", "x")));
            assertEquals(null, McpServerCore.checkArgs(n, new JSONObject().put("path", "a").put("text", "x")));
        }
        assertEquals(null, McpServerCore.checkArgs("write_file", new JSONObject().put("path", "a").put("text", "x")));
        assertEquals("query is empty", McpServerCore.checkArgs("find_files", new JSONObject()));
    }

    /** 平台靠這兩個標記分組：只讀的、會改的、可能弄掉東西的。 */
    @Test public void hintsSeparateReadWriteAndDestructive() {
        Set<String> destructive = new HashSet<>();
        JSONArray t = McpServerCore.tools();
        for (int i = 0; i < t.length(); i++) {
            JSONObject h = t.optJSONObject(i).optJSONObject("annotations");
            assertFalse(h.optBoolean("readOnlyHint") && h.optBoolean("destructiveHint"));
            if (h.optBoolean("destructiveHint")) destructive.add(t.optJSONObject(i).optString("name"));
        }
        assertEquals(new HashSet<>(java.util.Arrays.asList("tap", "long_press", "swipe", "type_text", "press_key", "run_task", "overwrite_file", "delete_file", "run_termux", "run_adb", "run_root")), destructive);
    }

    @Test public void termuxCommandIsCheckedAndFormatted() throws Exception {
        assertEquals(null, McpServerCore.checkArgs("run_termux", new JSONObject().put("command", "cd ~ && ls -la\n\techo 你好 😀").put("timeout_s", 600)));
        assertEquals("command is empty", McpServerCore.checkArgs("run_termux", new JSONObject().put("command", " ")));
        for (String s : new String[]{"ls \u202Etxt", "ls\u200B", "ls\r", "ls\u001B[2K", "a\u2028b"})   // 確認框上看不出來的字元
            assertTrue(McpServerCore.checkArgs("run_termux", new JSONObject().put("command", s)).contains("invisible"));
        for (Object t : new Object[]{0, 601, "5"}) assertTrue(McpServerCore.checkArgs("run_termux", new JSONObject().put("command", "ls").put("timeout_s", t)).startsWith("timeout_s"));
        McpServerCore.Result ok = TermuxRun.format(0, "hi\nkey sk-ant-0123456789abcdefghij", "", 60);
        assertFalse(ok.error);
        assertTrue(ok.text.contains("hi") && !ok.text.contains("0123456789abcdefghij") && !ok.text.contains("stderr"));
        assertTrue(TermuxRun.format(0, null, null, 60).text.contains("no output"));
        McpServerCore.Result bad = TermuxRun.format(124, "", "x", 60);
        assertTrue(bad.error && bad.text.contains("60 s limit") && bad.text.contains("--- stderr ---\nx"));
    }

    @Test public void shellWrapperKeepsTheCommandIntactAndChecksTheUser() throws Exception {
        String uid = out(new ProcessBuilder("id", "-u")).trim();
        String cmd = "printf '%s|' \"it's\" '$HOME' \"a\\\\b\"; echo err >&2\necho 二; exit 3";
        Process p = new ProcessBuilder("sh", "-c", ShellRun.wrap(Integer.parseInt(uid), cmd, 5)).start();
        String o = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(3, p.waitFor());
        assertEquals("it's|$HOME|a\\b|err\n二\n", o);
        p = new ProcessBuilder("sh", "-c", ShellRun.wrap(Integer.parseInt(uid) + 1, "echo no", 5)).start();   // 身分不對：不執行
        assertEquals("", new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(97, p.waitFor());
        p = new ProcessBuilder("sh", "-c", ShellRun.wrap(Integer.parseInt(uid), "sleep 9", 1)).start();
        assertEquals(124, p.waitFor());
    }

    private static String out(ProcessBuilder b) throws Exception { return new String(b.start().getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8); }

    /** 標題與說明是顯示時才翻譯的，check_i18n.py 抓不到，在這裡查。 */
    @Test public void titlesHaveEnglish() {
        HashMap<String, String> en = new HashMap<>();
        LEn.fill(en);
        for (McpToolSet.Group g : McpToolSet.GROUPS) {
            assertTrue(g.title, en.containsKey(g.title));
            for (McpToolSet.Item i : g.items) assertTrue(i.name, en.containsKey(i.title) && en.containsKey(i.summary));
        }
    }
}
