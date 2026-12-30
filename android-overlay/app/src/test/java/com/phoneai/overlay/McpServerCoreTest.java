package com.phoneai.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class McpServerCoreTest {
    private final List<String> calls = new ArrayList<>();

    private final McpServerCore.Tools fake = (peer, name, args) -> {
        calls.add(peer + ":" + name + ":" + args);
        if ("screenshot".equals(name)) return McpServerCore.Result.image("shot", "AAAA");
        if ("open_app".equals(name)) throw new IllegalStateException("boom");
        return McpServerCore.Result.ok("did " + name);
    };

    private JSONObject call(String body) throws Exception {
        return new JSONObject(McpServerCore.handle(body, "pc1", fake));
    }

    private static String toolsCall(int id, String name, String args) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/call\",\"params\":{\"name\":\"" + name + "\",\"arguments\":" + args + "}}";
    }

    @Test public void initializeEchoesKnownVersionAndFallsBack() throws Exception {
        JSONObject r = call("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-03-26\"}}").getJSONObject("result");
        assertEquals("2025-03-26", r.getString("protocolVersion"));
        assertTrue(r.getJSONObject("capabilities").has("tools"));
        r = call("{\"jsonrpc\":\"2.0\",\"id\":\"a\",\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"1999-01-01\"}}").getJSONObject("result");
        assertEquals(McpServerCore.PROTOCOLS[0], r.getString("protocolVersion"));
    }

    /** 接了好幾支手機時，AI 要從說明、工具描述、每次結果都看得出是哪一支。 */
    @Test public void phoneNameIsEverywhere() throws Exception {
        java.util.Set<String> none = java.util.Collections.emptySet();
        String ph = McpServerCore.phoneLabel("我的 S25", "samsung", "SM-S9360");
        assertEquals("我的 S25 (samsung SM-S9360)", ph);
        JSONObject r = new JSONObject(McpServerCore.handle("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}", "p", fake, none, ph)).getJSONObject("result");
        assertTrue(r.getString("instructions").contains(ph));
        assertTrue(r.getJSONObject("serverInfo").getString("title").contains(ph));
        JSONArray t = new JSONObject(McpServerCore.handle("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}", "p", fake, none, ph)).getJSONObject("result").getJSONArray("tools");
        for (int i = 0; i < t.length(); i++) assertTrue(t.getJSONObject(i).getString("description").startsWith("[" + ph + "] "));
        for (String tool : new String[]{"list_apps", "screenshot", "open_app", "run_task"}) {   // 成功、有圖、失敗、參數不對都要有
            JSONArray c = new JSONObject(McpServerCore.handle(toolsCall(3, tool, "{}"), "p", fake, none, ph)).getJSONObject("result").getJSONArray("content");
            assertEquals("[Phone: " + ph + "]", c.getJSONObject(c.length() - 1).getString("text"));
        }
        assertEquals("samsung SM-S9360", McpServerCore.phoneLabel("SM-S9360", "samsung", "SM-S9360"));
        assertEquals("a b (x y)", McpServerCore.phoneLabel("a\n]\"b", "x", "y"));
    }

    @Test public void notificationsGetNoReply() {
        assertEquals("", McpServerCore.handle("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", "pc1", fake));
    }

    @Test public void listsAllToolsWithSchemas() throws Exception {
        JSONArray tools = call("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}").getJSONObject("result").getJSONArray("tools");
        List<String> names = new ArrayList<>();
        for (int i = 0; i < tools.length(); i++) {
            JSONObject t = tools.getJSONObject(i);
            names.add(t.getString("name"));
            assertEquals("object", t.getJSONObject("inputSchema").getString("type"));
        }
        for (String n : new String[]{"screen_read", "screenshot", "tap", "long_press", "swipe", "type_text", "press_key", "open_app", "close_background", "list_apps", "run_task", "list_files", "read_file", "read_logs"})
            assertTrue(n, names.contains(n));
        assertFalse(names.contains("send_to_watch"));   // 手錶擴展沒開就不列
    }

    @Test public void openAppHasOptionalBackground() throws Exception {
        JSONArray tools = call("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}").getJSONObject("result").getJSONArray("tools");
        for (int i = 0; i < tools.length(); i++) {
            JSONObject t = tools.getJSONObject(i);
            if (!"open_app".equals(t.getString("name"))) continue;
            JSONObject s = t.getJSONObject("inputSchema");
            assertEquals("boolean", s.getJSONObject("properties").getJSONObject("background").getString("type"));
            assertEquals("[\"name\"]", s.getJSONArray("required").toString());
            return;
        }
        fail("no open_app");
    }

    @Test public void callPassesPeerAndReturnsContent() throws Exception {
        JSONObject r = call(toolsCall(3, "tap", "{\"x\":500,\"y\":120}")).getJSONObject("result");
        assertFalse(r.getBoolean("isError"));
        assertEquals("did tap", r.getJSONArray("content").getJSONObject(0).getString("text"));
        assertTrue(calls.get(0).startsWith("pc1:tap:"));
    }

    @Test public void screenshotIsImageContent() throws Exception {
        JSONArray c = call(toolsCall(4, "screenshot", "{}")).getJSONObject("result").getJSONArray("content");
        assertEquals("image", c.getJSONObject(1).getString("type"));
        assertEquals("image/jpeg", c.getJSONObject(1).getString("mimeType"));
        assertEquals("AAAA", c.getJSONObject(1).getString("data"));
    }

    @Test public void badArgumentsNeverReachThePhone() throws Exception {
        for (String args : new String[]{"{\"x\":1001,\"y\":5}", "{\"x\":-1,\"y\":5}", "{\"x\":\"5\",\"y\":5}", "{\"y\":5}"}) {
            JSONObject r = call(toolsCall(5, "tap", args)).getJSONObject("result");
            assertTrue(args, r.getBoolean("isError"));
        }
        assertTrue(call(toolsCall(6, "press_key", "{\"key\":\"power\"}")).getJSONObject("result").getBoolean("isError"));
        assertTrue(call(toolsCall(7, "type_text", "{\"text\":\"\"}")).getJSONObject("result").getBoolean("isError"));
        assertTrue(call(toolsCall(8, "run_task", "{\"task\":\"  \"}")).getJSONObject("result").getBoolean("isError"));
        assertTrue(call(toolsCall(8, "read_file", "{\"path\":\" \"}")).getJSONObject("result").getBoolean("isError"));
        assertTrue(call(toolsCall(8, "read_file", "{\"path\":\"a.txt\",\"offset\":-1}")).getJSONObject("result").getBoolean("isError"));
        assertTrue(call(toolsCall(8, "list_files", "{\"path\":5}")).getJSONObject("result").getBoolean("isError"));
        assertTrue(calls.isEmpty());
    }

    @Test public void unknownToolAndMethodAreProtocolErrors() throws Exception {
        assertEquals(-32602, call(toolsCall(9, "shell", "{}")).getJSONObject("error").getInt("code"));
        assertEquals(-32601, call("{\"jsonrpc\":\"2.0\",\"id\":10,\"method\":\"resources/list\"}").getJSONObject("error").getInt("code"));
        JSONObject e = call("not json");
        assertEquals(-32700, e.getJSONObject("error").getInt("code"));
        assertTrue(e.isNull("id"));
        assertTrue(calls.isEmpty());
    }

    @Test public void toolExceptionBecomesErrorResult() throws Exception {
        JSONObject r = call(toolsCall(11, "open_app", "{\"name\":\"LINE\"}")).getJSONObject("result");
        assertTrue(r.getBoolean("isError"));
        assertTrue(r.getJSONArray("content").getJSONObject(0).getString("text").contains("boom"));
    }

    @Test public void checkArgsAcceptsValid() throws Exception {
        assertNull(McpServerCore.checkArgs("swipe", new JSONObject().put("x1", 0).put("y1", 1000).put("x2", 500.5).put("y2", 0)));
        assertNull(McpServerCore.checkArgs("press_key", new JSONObject().put("key", "enter")));
        assertNull(McpServerCore.checkArgs("screen_read", new JSONObject()));
        assertNull(McpServerCore.checkArgs("list_files", new JSONObject()));
        assertNull(McpServerCore.checkArgs("read_file", new JSONObject().put("path", "/sdcard/Download/a.txt").put("offset", 20000)));
        assertNull(McpServerCore.checkArgs("send_to_watch", new JSONObject().put("text", "明天 8 點考英文")));
        assertNotNull(McpServerCore.checkArgs("send_to_watch", new JSONObject().put("text", "  ")));
        assertNotNull(McpServerCore.checkArgs("send_to_watch", new JSONObject().put("text", 5)));
        assertNotNull(McpServerCore.checkArgs("send_to_watch", new JSONObject().put("text", new String(new char[4001]).replace('\0', 'a'))));
    }
}
