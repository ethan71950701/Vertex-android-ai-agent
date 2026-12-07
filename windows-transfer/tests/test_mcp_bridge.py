"""MCP 橋接（--mcp）：選手機、initialize 不用連手機、手機連不上時的回應、stdio 一行一則。"""
import io
import json
import os
import sys
import tempfile
import time
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from phoneai_transfer import mcp_bridge, net  # noqa: E402


class FakePhone:
    def __init__(self, fail=None):
        self.fail = fail
        self.sent = []

    def send(self, line):
        self.sent.append(json.loads(line))
        if self.fail:
            raise self.fail
        msg = json.loads(line)
        if msg["method"] == "tools/list":
            return json.dumps({"jsonrpc": "2.0", "id": msg["id"], "result": {"tools": [{"name": "tap"}]}})
        return json.dumps({"jsonrpc": "2.0", "id": msg["id"], "result": {"content": [{"type": "text", "text": "ok"}], "isError": False}})


class PickPeer(unittest.TestCase):
    peers = [{"id": "aa11", "name": "Pixel"}, {"id": "bb22", "name": "Galaxy S25"}]

    def test_none_paired(self):
        p, why = mcp_bridge.pick_peer([])
        self.assertIsNone(p)
        self.assertIn("配對", why)

    def test_single_is_default(self):
        p, _ = mcp_bridge.pick_peer(self.peers[:1])
        self.assertEqual("aa11", p["id"])

    def test_several_need_device(self):
        p, why = mcp_bridge.pick_peer(self.peers)
        self.assertIsNone(p)
        self.assertIn("Galaxy S25", why)

    def test_by_name_or_id_case_insensitive(self):
        self.assertEqual("bb22", mcp_bridge.pick_peer(self.peers, "galaxy s25")[0]["id"])
        self.assertEqual("aa11", mcp_bridge.pick_peer(self.peers, "AA11")[0]["id"])
        self.assertIsNone(mcp_bridge.pick_peer(self.peers, "iPhone")[0])


class BridgeHandle(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.cache = os.path.join(self.tmp, "tools.json")

    def test_initialize_and_ping_are_local(self):
        ph = FakePhone(fail=IOError("asleep"))
        b = mcp_bridge.Bridge(ph, self.cache)
        r = json.loads(b.handle('{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05"}}'))
        self.assertEqual("2024-11-05", r["result"]["protocolVersion"])
        self.assertIn("tools", r["result"]["capabilities"])
        self.assertEqual({}, json.loads(b.handle('{"jsonrpc":"2.0","id":2,"method":"ping"}'))["result"])
        self.assertEqual([], ph.sent)

    def test_notifications_and_garbage(self):
        b = mcp_bridge.Bridge(FakePhone(), self.cache)
        self.assertIsNone(b.handle('{"jsonrpc":"2.0","method":"notifications/initialized"}'))
        self.assertEqual(-32700, json.loads(b.handle("{oops"))["error"]["code"])
        self.assertEqual(-32600, json.loads(b.handle("[1,2]"))["error"]["code"])

    def test_tools_list_is_cached_for_when_phone_is_away(self):
        mcp_bridge.Bridge(FakePhone(), self.cache).handle('{"jsonrpc":"2.0","id":1,"method":"tools/list"}')
        b = mcp_bridge.Bridge(FakePhone(fail=IOError("asleep")), self.cache)
        r = json.loads(b.handle('{"jsonrpc":"2.0","id":2,"method":"tools/list"}'))
        self.assertEqual("tap", r["result"]["tools"][0]["name"])

    def test_tools_list_without_cache_is_error(self):
        b = mcp_bridge.Bridge(FakePhone(fail=IOError("asleep")), self.cache)
        r = json.loads(b.handle('{"jsonrpc":"2.0","id":2,"method":"tools/list"}'))
        self.assertIn("asleep", r["error"]["message"])

    def test_call_errors_are_tool_errors_with_reason(self):
        b = mcp_bridge.Bridge(FakePhone(fail=net.HttpError("403 remote control off")), self.cache)
        r = json.loads(b.handle('{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"tap","arguments":{"x":1,"y":2}}}'))
        self.assertTrue(r["result"]["isError"])
        self.assertIn("遠端操作", r["result"]["content"][0]["text"])

    def test_explain(self):
        self.assertIn("更新", mcp_bridge.explain(net.HttpError("404 unknown")))
        self.assertIn("重新配對", mcp_bridge.explain(net.HttpError("401 unauthorized")))
        self.assertEqual("timed out", mcp_bridge.explain(OSError("timed out")))


class Serve(unittest.TestCase):
    def test_one_line_per_message(self):
        lines = [
            '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}',
            '{"jsonrpc":"2.0","method":"notifications/initialized"}',
            '{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"tap","arguments":{"x":1,"y":2}}}',
        ]
        rin = io.BytesIO(("\n".join(lines) + "\n").encode())
        out = io.BytesIO()
        mcp_bridge.serve(mcp_bridge.Bridge(FakePhone(), None), rin, out)
        for _ in range(50):   # 每則請求在自己的執行緒：等兩則回應都寫出來
            if out.getvalue().count(b"\n") >= 2:
                break
            time.sleep(0.02)
        got = sorted(json.loads(l)["id"] for l in out.getvalue().decode().splitlines())
        self.assertEqual([1, 2], got)


if __name__ == "__main__":
    unittest.main()
