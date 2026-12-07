"""收檔位置：自訂收件匣、「每次都詢問」的分批與搬移（不需要 tkinter）。"""
import os
import shutil
import sys
import tempfile
import time
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from phoneai_transfer import folder, net, savedest  # noqa: E402
from phoneai_transfer.store import Store  # noqa: E402

sys.path.insert(0, os.path.dirname(__file__))
from test_service import Pc  # noqa: E402


def write(path, data=b"x"):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(data)


class TopItem(unittest.TestCase):
    def test_file_and_folder(self):
        inbox = os.path.abspath("/tmp/inbox")
        self.assertEqual(os.path.join(inbox, "a.jpg"), savedest.top_item(inbox, os.path.join(inbox, "a.jpg")))
        self.assertEqual(os.path.join(inbox, "相簿"), savedest.top_item(inbox, os.path.join(inbox, "相簿", "子", "b.jpg")))
        self.assertEqual(os.path.join(inbox, "相簿"), savedest.top_item(inbox, os.path.join(inbox, "相簿")))

    def test_outside_inbox(self):
        inbox = os.path.abspath("/tmp/inbox")
        self.assertIsNone(savedest.top_item(inbox, inbox))
        self.assertIsNone(savedest.top_item(inbox, os.path.abspath("/tmp/other/a.jpg")))
        self.assertIsNone(savedest.top_item(inbox, os.path.abspath("/tmp/inbox2/a.jpg")))
        self.assertIsNone(savedest.top_item(inbox, ""))


class Batcher(unittest.TestCase):
    def test_waits_for_quiet_and_groups_by_peer(self):
        b = savedest.AskBatcher(quiet=3)
        b.add("p1", "/i/A", 0)
        b.add("p1", "/i/A", 1)   # 同一個資料夾的下一個檔案：不重複
        b.add("p2", "/i/x.jpg", 1)
        b.touch("p1", 2)          # p1 還在收
        self.assertEqual([], b.due(3.5))
        self.assertEqual([("p2", ["/i/x.jpg"])], b.due(4))
        self.assertEqual([("p1", ["/i/A"])], b.due(5))
        self.assertEqual([], b.due(100))   # 交出去就不再問

    def test_touch_without_items_does_nothing(self):
        b = savedest.AskBatcher(quiet=1)
        b.touch("p1", 0)
        self.assertEqual([], b.due(10))

    def test_none_item_ignored(self):
        b = savedest.AskBatcher(quiet=1)
        b.add("p1", None, 0)
        self.assertEqual([], b.due(10))


class MoveInto(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def test_file_gets_number_when_name_taken(self):
        src = os.path.join(self.tmp, "inbox", "a.txt")
        write(src, b"new")
        dest = os.path.join(self.tmp, "dest")
        write(os.path.join(dest, "a.txt"), b"old")
        out = savedest.move_into(src, dest)
        self.assertEqual(os.path.join(dest, "a (1).txt"), out)
        self.assertFalse(os.path.exists(src))
        with open(os.path.join(dest, "a.txt"), "rb") as f:
            self.assertEqual(b"old", f.read())   # 舊檔不會被蓋掉

    def test_folder_moves_whole_tree(self):
        src = os.path.join(self.tmp, "inbox", "相簿")
        write(os.path.join(src, "子", "b.jpg"))
        dest = os.path.join(self.tmp, "dest")
        os.makedirs(os.path.join(dest, "相簿"))
        out = savedest.move_into(src, dest)
        self.assertEqual(os.path.join(dest, "相簿 (1)"), out)
        self.assertTrue(os.path.isfile(os.path.join(out, "子", "b.jpg")))

    def test_same_folder_is_noop(self):
        src = os.path.join(self.tmp, "inbox", "a.txt")
        write(src)
        self.assertEqual(src, savedest.move_into(src, os.path.join(self.tmp, "inbox")))
        self.assertTrue(os.path.exists(src))

    def test_into_itself_refused(self):
        src = os.path.join(self.tmp, "inbox", "A")
        os.makedirs(src)
        with self.assertRaises(IOError):
            savedest.move_into(src, os.path.join(src, "inner"))

    def test_missing_source(self):
        with self.assertRaises(IOError):
            savedest.move_into(os.path.join(self.tmp, "nope"), self.tmp)


class StoreSettings(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def test_default_custom_and_reset(self):
        cfg = os.path.join(self.tmp, "cfg")
        default = os.path.join(self.tmp, "inbox")
        s = Store(cfg, inbox=default)
        self.assertEqual(default, s.inbox())
        self.assertIsNone(s.custom_inbox())
        self.assertFalse(s.ask_dest())
        mine = os.path.join(self.tmp, "我的資料夾")
        s.set_inbox(mine)
        s.set_ask_dest(True)
        again = Store(cfg, inbox=default)   # 重開還記得
        self.assertEqual(mine, again.inbox())
        self.assertTrue(again.ask_dest())
        again.set_inbox(None)
        self.assertEqual(default, Store(cfg, inbox=default).inbox())


class ReceiveFlow(unittest.TestCase):
    """真的透過伺服器收檔：收件匣跟著設定走；開了「每次都詢問」，一批收完才交出要問的項目。"""

    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.a = Pc(os.path.join(self.tmp, "a"), "電腦A")
        self.b_id, self.b_key = "phone-b", os.urandom(32)
        self.a.store.add_peer(self.b_id, "手機B", self.b_key)
        self.a.svc.asks.quiet = 0.3
        self.client = net.Client("127.0.0.1", self.a.port, self.b_id, "手機B", self.b_key)

    def tearDown(self):
        self.a.close()
        shutil.rmtree(self.tmp, ignore_errors=True)

    def _due(self):
        for _ in range(40):
            got = self.a.svc.due_asks()
            if got:
                return got
            time.sleep(0.05)
        return []

    def test_custom_inbox_receives_file(self):
        mine = os.path.join(self.tmp, "自訂收件匣")
        self.a.store.set_inbox(mine)
        src = os.path.join(self.tmp, "share", "data.bin")
        write(src, os.urandom(1000))
        self.assertEqual("data.bin", self.client.put(src))
        self.assertTrue(os.path.isfile(os.path.join(mine, "data.bin")))
        self.assertEqual([], self._due())   # 沒開「每次都詢問」：不問

    def test_ask_file_then_move(self):
        self.a.store.set_ask_dest(True)
        src = os.path.join(self.tmp, "share", "data.bin")
        write(src, os.urandom(1000))
        self.client.put(src)
        got = self._due()
        landed = os.path.join(self.a.store.inbox(), "data.bin")
        self.assertEqual([(self.b_id, [landed])], got)
        dest = os.path.join(self.tmp, "選的資料夾")
        write(os.path.join(dest, "data.bin"))
        moved = self.a.svc.save_to(got[0][1], dest)
        self.assertEqual([os.path.join(dest, "data (1).bin")], moved)
        self.assertFalse(os.path.exists(landed))

    def test_ask_folder_is_one_item(self):
        self.a.store.set_ask_dest(True)
        src = os.path.join(self.tmp, "share", "相簿")
        write(os.path.join(src, "a.jpg"), os.urandom(500))
        write(os.path.join(src, "子", "b.jpg"), os.urandom(500))
        os.makedirs(os.path.join(src, "空的"))
        top, files, _ = folder.send(self.client, folder.scan_local(src), lambda *a: None)
        self.assertEqual(2, files)
        got = self._due()
        self.assertEqual([(self.b_id, [os.path.join(self.a.store.inbox(), top)])], got)


if __name__ == "__main__":
    unittest.main()
