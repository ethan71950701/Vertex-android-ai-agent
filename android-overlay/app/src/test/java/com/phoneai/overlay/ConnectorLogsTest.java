package com.phoneai.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.json.JSONObject;
import org.junit.Test;

public class ConnectorLogsTest {
    @Test public void onlyKnownPresetsPass() throws Exception {
        assertNull(ConnectorLogArgs.checkArgs(new JSONObject().put("preset", "logcat")));
        assertNull(ConnectorLogArgs.checkArgs(new JSONObject().put("preset", "tasks").put("lines", 2).put("filter", "tap")));
        assertNotNull(ConnectorLogArgs.checkArgs(new JSONObject()));
        assertNotNull(ConnectorLogArgs.checkArgs(new JSONObject().put("preset", "logcat; rm -rf /")));
        assertNotNull(ConnectorLogArgs.checkArgs(new JSONObject().put("preset", 3)));
        assertNotNull(ConnectorLogArgs.checkArgs(new JSONObject().put("preset", "logcat").put("lines", "all")));
        assertNotNull(ConnectorLogArgs.checkArgs(new JSONObject().put("preset", "logcat").put("filter", new String(new char[101]).replace('\0', 'a'))));
    }

    @Test public void lineCountsAreClamped() throws Exception {
        assertEquals(100, ConnectorLogArgs.lines(new JSONObject(), "logcat"));
        assertEquals(500, ConnectorLogArgs.lines(new JSONObject().put("lines", 99999), "logcat"));
        assertEquals(10, ConnectorLogArgs.lines(new JSONObject().put("lines", -5), "errors"));
        assertEquals(3, ConnectorLogArgs.lines(new JSONObject(), "tasks"));
        assertEquals(10, ConnectorLogArgs.lines(new JSONObject().put("lines", 50), "tasks"));
    }

    @Test public void filterAndTail() {
        List<String> l = Arrays.asList("a Tunnel up", "b nothing", "c tunnel down", "d x");
        assertEquals(Arrays.asList("a Tunnel up", "c tunnel down"), ConnectorLogs.filter(l, "TUNNEL"));
        assertEquals(l, ConnectorLogs.filter(l, " "));
        assertEquals(Arrays.asList("c tunnel down", "d x"), ConnectorLogs.tail(l, 2));
        assertEquals(l, ConnectorLogs.tail(l, 10));
    }

    @Test public void systemLinesKeepOnlyVertex() {
        List<String> l = Arrays.asList(
                "12-14 06:00:00.000 I/ActivityManager( 1500): Killing 4321:com.phoneai.overlay/u0a300 (adj 900): empty",
                "12-14 06:00:01.000 W/Chatty( 4321): something from vertex pid",
                "12-14 06:00:02.000 I/OtherApp( 4322): not ours",
                "12-14 06:00:03.000 I/ActivityManager( 1500): Start proc 999:com.other.app");
        List<String> out = ConnectorLogs.aboutVertex(l, Arrays.asList(4321));
        assertEquals(2, out.size());
        assertTrue(out.get(0).contains("Killing"));
        assertTrue(out.get(1).contains("vertex pid"));
    }

    @Test public void errorEntriesByTag() {
        String log = "=== 2026-12-14 10:00:00 · v1.0.1992 · WatchRelay\nboom\n\n=== 2026-12-14 10:01:00 · v1.0.1992 · Other\nnope\n\n=== 2026-12-14 10:02:00 · v1.0.1992 · DuetBg\nscreen off";
        List<String> out = ConnectorLogs.entriesMatching(log, "WatchRelay", "DuetBg");
        assertTrue(out.contains("boom"));
        assertTrue(out.contains("screen off"));
        assertFalse(out.contains("nope"));
    }

    @Test public void redactsKeysAndGivenSecrets() {
        String s = ConnectorLogs.redact("key sk-abcdefghijklmnop1234 and authtoken=2abcDEFghiJKLmnoPQR and raw 2zzSecretToken_99", "2zzSecretToken_99");
        assertFalse(s.contains("sk-abcdefghijklmnop1234"));
        assertFalse(s.contains("2abcDEFghiJKLmnoPQR"));
        assertFalse(s.contains("2zzSecretToken_99"));
        assertEquals("short", ConnectorLogs.redact("short", "abc"));   // 太短的不當成祕密
    }

    @Test public void capKeepsNewest() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 5000; i++) b.append("line ").append(i).append('\n');
        String c = ConnectorLogs.cap(b.toString(), 2000);
        assertTrue(c.length() <= 2100);
        assertTrue(c.contains("line 4999"));
        assertFalse(c.contains("line 10\n"));
        assertTrue(c.startsWith("[older lines cut"));
        assertEquals("tiny", ConnectorLogs.cap("tiny", 2000));
    }

    @Test public void toolIsListedReadOnlyWithPresetEnum() throws Exception {
        org.json.JSONArray t = McpServerCore.tools();
        JSONObject logs = null;
        for (int i = 0; i < t.length(); i++) if ("read_logs".equals(t.getJSONObject(i).getString("name"))) logs = t.getJSONObject(i);
        assertNotNull(logs);
        assertTrue(logs.getJSONObject("annotations").getBoolean("readOnlyHint"));
        assertEquals(ConnectorLogArgs.PRESETS.length, logs.getJSONObject("inputSchema").getJSONObject("properties").getJSONObject("preset").getJSONArray("enum").length());
        assertEquals("preset", logs.getJSONObject("inputSchema").getJSONArray("required").getString(0));
        assertNotNull(McpServerCore.checkArgs("read_logs", new JSONObject().put("preset", "shell")));
    }
}
