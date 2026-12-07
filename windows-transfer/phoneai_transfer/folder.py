"""傳整個資料夾（跟手機版 FolderTransfer.java 同一個做法）。

逐檔傳，不打包 zip：沿用單檔的傳送與取回，先把資料夾展開成清單，再一個一個傳，並在對方那邊照原本的目錄結構放好。
- 送出：/v1/mkdir?fresh=1 開一個不重名的頂層資料夾，再為每個子資料夾（含空的）呼叫 /v1/mkdir，檔案用 /v1/put 帶 dir。
  舊版對方沒有 /v1/mkdir，會直接說要先更新，不會把檔案全攤平在收件匣。
- 取回：用 /v1/list 分頁一層一層列，再逐檔 /v1/file（舊版手機也能取）。
- 路徑安全：對方給的名稱只取最後一段，用 net.clean_segment 清理（擋 .、..、斜線，換掉 Windows 不能用的字元），
  每個目的地再確認真實路徑沒有跑出頂層資料夾。
"""
import os

from . import net

MAX_DEPTH = 32
MAX_ITEMS = 20000
MAX_LISTED = 5000      # 對方列一個資料夾最多回這麼多項
FIRST_PAGE, PAGE = 400, 1000


class Plan:
    def __init__(self, name):
        self.name = name
        self.items = []      # (rel, is_dir, size, src)；父資料夾排在它裡面的東西前面
        self.bytes = 0
        self.files = 0
        self.dirs = 0

    def add(self, rel, is_dir, size, src):
        if len(self.items) >= MAX_ITEMS:
            raise IOError(f"資料夾裡的東西太多（超過 {MAX_ITEMS} 個），請分批傳")
        self.items.append((rel, is_dir, size, src))
        if is_dir:
            self.dirs += 1
        else:
            self.files += 1
            self.bytes += size


def remote_name(path):
    """對方路徑的最後一段，清理成這台電腦能用的名稱；不能用回 None。"""
    p = (path or "").replace("\\", "/").rstrip("/")
    return net.clean_segment(p.rsplit("/", 1)[-1])


def _is_link(entry):
    try:
        if entry.is_symlink():
            return True
        j = getattr(entry, "is_junction", None)   # Python 3.12+：Windows 的目錄連結
        return bool(j and j())
    except OSError:
        return True


def scan_local(top):
    """本機資料夾：遞迴列出（不跟連結，讀不到的略過）。"""
    if not os.path.isdir(top):
        raise IOError("不是資料夾：" + top)
    plan = Plan(os.path.basename(os.path.normpath(top)) or "folder")
    _walk_local(plan, top, "", 0)
    return plan


def _walk_local(plan, folder, prefix, depth):
    try:
        with os.scandir(folder) as it:
            entries = sorted(it, key=lambda e: e.name.lower())
    except OSError:
        return
    subdirs = []
    for e in entries:
        if _is_link(e):
            continue
        rel = prefix + e.name
        try:
            if e.is_dir(follow_symlinks=False):
                if depth + 1 > MAX_DEPTH:
                    raise IOError(f"資料夾太深（超過 {MAX_DEPTH} 層）：{rel}")
                plan.add(rel, True, 0, e.path)
                subdirs.append(e)
            elif e.is_file(follow_symlinks=False):
                plan.add(rel, False, e.stat(follow_symlinks=False).st_size, e.path)
        except OSError:
            continue
    for d in subdirs:
        _walk_local(plan, d.path, prefix + d.name + "/", depth + 1)


def _load_all(client, path):
    raw = client.list_page(path, 0, FIRST_PAGE)
    rows, total = _rows(raw)
    if total < 0:
        return rows   # 舊版對方：一次就是完整份
    off = FIRST_PAGE
    while off < total:
        more, _ = _rows(client.list_page(path, off, PAGE))
        if not more:
            break
        rows += more
        off += PAGE
    return rows


def _rows(raw):
    rows, total = [], -1
    for line in (raw or "").splitlines():
        parts = line.split("\t", 3)
        if len(parts) == 2 and parts[0] == "#":
            try:
                total = int(parts[1])
            except ValueError:
                pass
        elif len(parts) == 4:
            try:
                rows.append((parts[0], int(parts[1]), parts[3]))
            except ValueError:
                pass
    return rows, total


def scan_remote(client, remote_dir):
    name = remote_name(remote_dir)
    if name is None:
        raise IOError("這個資料夾不能整個取回：" + remote_dir)
    plan = Plan(name)
    _walk_remote(plan, client, remote_dir, "", 0)
    return plan


def _walk_remote(plan, client, remote_dir, prefix, depth):
    rows = _load_all(client, remote_dir)
    if len(rows) >= MAX_LISTED:
        raise IOError(f"「{prefix or plan.name}」裡的項目太多（{MAX_LISTED} 個以上），對方一次列不完，請分批傳")
    used, subdirs = set(), []
    for kind, size, path in rows:
        n = remote_name(path)
        if n is None or n.lower() in used:
            continue
        used.add(n.lower())
        rel = prefix + n
        if kind == "D":
            if depth + 1 > MAX_DEPTH:
                raise IOError(f"資料夾太深（超過 {MAX_DEPTH} 層）：{rel}")
            plan.add(rel, True, 0, path)
            subdirs.append((path, rel))
        else:
            plan.add(rel, False, size, path)
    for path, rel in subdirs:
        _walk_remote(plan, client, path, rel + "/", depth + 1)


def _inside(top, p):
    return os.path.realpath(p).startswith(os.path.realpath(top) + os.sep)


def send(client, plan, tick=None):
    """把本機資料夾整個送到對方的收件匣。tick(名稱, 第幾個, 共幾個, 已傳位元組, 總位元組)。回傳 (頂層名稱, 檔案數, 位元組)。"""
    want = plan.name.lstrip(".") or "folder"   # 對方收件匣的頂層不收「.」開頭的名稱
    top = client.mkdir(want, fresh=True)
    before, index = 0, 0
    for rel, is_dir, size, src in plan.items:
        if is_dir:
            client.mkdir(top + "/" + rel)
            continue
        index += 1
        sub = rel.rsplit("/", 1)[0] if "/" in rel else ""
        folder = top + ("/" + sub if sub else "")
        if tick:
            tick(rel, index, plan.files, before, plan.bytes)
        base = before
        client.put(src, (lambda d, t, i=index, r=rel, b=base: tick(r, i, plan.files, b + d, plan.bytes)) if tick else None, folder=folder)
        before += size
    return top, plan.files, plan.bytes


def fetch(client, plan, dest_parent, tick=None):
    """從對方取回整個資料夾到 dest_parent 底下（頂層名稱不重複）。回傳 (本機資料夾, 檔案數, 位元組)。"""
    os.makedirs(dest_parent, exist_ok=True)
    top = net._unique_dir(dest_parent, plan.name)
    os.mkdir(top)
    before, index = 0, 0
    for rel, is_dir, size, src in plan.items:
        target = os.path.join(top, *rel.split("/"))
        if not _inside(top, target):
            raise IOError("路徑不安全：" + rel)
        if is_dir:
            os.makedirs(target, exist_ok=True)
            continue
        index += 1
        os.makedirs(os.path.dirname(target), exist_ok=True)
        if os.path.exists(target):
            target = net._unique(os.path.dirname(target), os.path.basename(target))
        if tick:
            tick(rel, index, plan.files, before, plan.bytes)
        base = before
        n = client.download(src, target, (lambda d, t, i=index, r=rel, b=base: tick(r, i, plan.files, b + d, plan.bytes)) if tick else None)
        before += n
    return top, plan.files, before
