"""收檔位置：「每次都詢問」要問的項目怎麼歸類、什麼時候問，以及把收到的東西搬到使用者選的資料夾。
純邏輯（不需要 tkinter），可單元測試；手機版的 SaveDest.java 規則相同。"""
import os
import shutil
import threading

from . import net

QUIET_SECONDS = 3.0   # 同一台裝置這麼久沒有新的收檔動靜，才當作「這一批收完了」再問（資料夾是很多個請求組成的）


def top_item(inbox, path):
    """收到的 path 在收件匣裡屬於哪個頂層項目（檔案本身，或傳整個資料夾時的頂層資料夾）；不在收件匣裡回 None。"""
    if not path:
        return None
    root = os.path.abspath(inbox)
    p = os.path.abspath(path)
    try:
        rel = os.path.relpath(p, root)
    except ValueError:   # Windows：不同磁碟
        return None
    if rel == "." or rel == os.pardir or rel.startswith(os.pardir + os.sep):
        return None
    first = rel.split(os.sep, 1)[0]
    return os.path.join(root, first)


class AskBatcher:
    """把同一台裝置連續收到的項目收成一批：有收檔進度就延後，安靜 QUIET_SECONDS 秒後 due() 才交出來（一批只問一次）。"""

    def __init__(self, quiet=QUIET_SECONDS):
        self.quiet = quiet
        self._lock = threading.Lock()
        self._items = {}    # 裝置 id → [項目路徑]（照收到的順序，不重複）
        self._last = {}     # 裝置 id → 最近一次有動靜的時間

    def add(self, peer_id, item, now):
        if not item:
            return
        with self._lock:
            lst = self._items.setdefault(peer_id, [])
            if item not in lst:
                lst.append(item)
            self._last[peer_id] = now

    def touch(self, peer_id, now):
        """還在收（進度更新）：這台的一批先不要問。"""
        with self._lock:
            if peer_id in self._items:
                self._last[peer_id] = now

    def due(self, now):
        """回傳已經安靜夠久的 [(裝置 id, [項目])]，並從等待清單拿掉。"""
        out = []
        with self._lock:
            for peer_id in list(self._items):
                if now - self._last.get(peer_id, 0) >= self.quiet:
                    out.append((peer_id, self._items.pop(peer_id)))
                    self._last.pop(peer_id, None)
        return out


def move_into(src, dest_dir):
    """把檔案或資料夾 src 搬進 dest_dir；同名已存在就用「名稱 (1)」。回傳搬過去後的路徑（本來就在那裡就原樣回傳）。"""
    if not os.path.exists(src):
        raise IOError("找不到：" + src)
    os.makedirs(dest_dir, exist_ok=True)
    if os.path.normcase(os.path.abspath(os.path.dirname(src))) == os.path.normcase(os.path.abspath(dest_dir)):
        return src
    src_abs = os.path.abspath(src)
    if os.path.isdir(src) and os.path.normcase(os.path.abspath(dest_dir) + os.sep).startswith(os.path.normcase(src_abs + os.sep)):
        raise IOError("不能把資料夾搬進它自己裡面")
    name = os.path.basename(src_abs)
    dest = net._unique_dir(dest_dir, name) if os.path.isdir(src) else net._unique(dest_dir, name)
    shutil.move(src_abs, dest)
    return dest
