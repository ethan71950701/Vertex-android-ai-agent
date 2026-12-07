"""傳整個資料夾（跟手機版 FolderTransfer.java 同一個做法）。

逐檔傳，不打包 zip：沿用單檔的傳送與取回，先把資料夾展開成清單，再一個一個傳，並在對方那邊照原本的目錄結構放好。
- 送出：/v1/mkdir?fresh=1 開一個不重名的頂層資料夾，再為每個子資料夾（含空的）呼叫 /v1/mkdir，檔案用 /v1/put 帶 dir。
  舊版對方沒有 /v1/mkdir，會直接說要先更新，不會把檔案全攤平在收件匣。
- 取回：用 /v1/list 分頁一層一層列，再逐檔 /v1/file（舊版手機也能取）。
- 速度：小檔案（< PACK_MIN）每個各連一次線很慢，所以串成一條連線一批一批送／收（/v1/packput、/v1/pack，同樣加密，不產生暫存 zip、不用壓縮）；
  大檔案單獨傳。對方是舊版（沒有打包端點）就自動改回逐檔。
- 路徑安全：對方給的名稱只取最後一段，用 net.clean_segment 清理（擋 .、..、斜線，換掉 Windows 不能用的字元），
  每個目的地再確認真實路徑沒有跑出頂層資料夾。
"""
import os

from . import net

MAX_DEPTH = 32
MAX_ITEMS = 20000
PACK_MIN = 4 * 1024 * 1024   # 比這小的檔案打包傳（跟手機版 FolderTransfer.RESUMABLE_MIN 一樣）
PACK_MAX_FILES = 2000
PACK_MAX_BYTES = 64 * 1024 * 1024
MAX_LISTED = 5000      # 對方列一個資料夾最多回這麼多項
FIRST_PAGE, PAGE = 400, 1000


class Plan:
    def __init__(self, name):
        self.name = name
        self.src = ""         # 對方那邊的資料夾路徑（取回用）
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
    plan.src = remote_dir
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
    for rel, is_dir, size, src in plan.items:
        if is_dir:
            client.mkdir(top + "/" + rel)   # 空資料夾也要建；先全部建好，檔案才有地方放
    small = [(r, sz, src) for r, d, sz, src in plan.items if not d and sz < PACK_MIN]
    big = [(r, sz, src) for r, d, sz, src in plan.items if not d and sz >= PACK_MIN]
    before = index = files = 0
    pack_ok = True
    i = 0
    while i < len(small) and pack_ok:
        batch, nbytes = [], 0
        while i < len(small) and len(batch) < PACK_MAX_FILES and (not batch or nbytes + small[i][1] <= PACK_MAX_BYTES):
            batch.append(small[i])
            nbytes += small[i][1]
            i += 1
        names = {r: k for k, (r, _, _) in enumerate(batch)}
        base_index, b0 = index, before

        def on(rel, done, base_index=base_index, b0=b0, names=names):
            if tick:
                tick(rel, base_index + names.get(rel, 0) + 1, plan.files, b0 + done, plan.bytes)
        try:
            client.put_pack(top, batch, nbytes, on)
        except net.HttpError as e:
            if str(e) != net.OLD_PEER_FOLDER or files:
                raise
            pack_ok = False   # 對方是舊版：全部逐檔送（第一批就被拒絕，什麼都還沒送出）
            break
        index += len(batch)
        before += nbytes
        files += len(batch)
    singles = big if pack_ok else small + big
    for rel, size, src in singles:
        index += 1
        sub = rel.rsplit("/", 1)[0] if "/" in rel else ""
        folder = top + ("/" + sub if sub else "")
        if tick:
            tick(rel, index, plan.files, before, plan.bytes)
        client.put(src, (lambda d, t, i=index, r=rel, b=before: tick(r, i, plan.files, b + d, plan.bytes)) if tick else None, folder=folder)
        before += size
        files += 1
    return top, files, before


class _Part:
    """打包收進來的一個檔案：先寫 .part，收完才改名（沒收完就刪掉）。"""

    def __init__(self, target):
        self.target = target
        self.tmp = os.path.join(os.path.dirname(target), "." + os.path.basename(target) + ".part")
        self.f = open(self.tmp, "wb")
        self.final = None

    def write(self, b):
        self.f.write(b)

    def close(self, ok=False):
        self.f.close()
        if ok:
            self.final = net._unique(os.path.dirname(self.target), os.path.basename(self.target)) if os.path.exists(self.target) else self.target
            os.replace(self.tmp, self.final)
        else:
            try:
                os.remove(self.tmp)
            except OSError:
                pass


def fetch(client, plan, dest_parent, tick=None):
    """從對方取回整個資料夾到 dest_parent 底下（頂層名稱不重複）。小檔案一條連線收完，大檔案（或打包漏掉的）再逐檔取。回傳 (本機資料夾, 檔案數, 位元組)。"""
    os.makedirs(dest_parent, exist_ok=True)
    top = net._unique_dir(dest_parent, plan.name)
    os.mkdir(top)
    for rel, is_dir, size, src in plan.items:
        if is_dir:
            d = os.path.join(top, *rel.split("/"))
            if not _inside(top, d):
                raise IOError("路徑不安全：" + rel)
            os.makedirs(d, exist_ok=True)
    want = {rel: size for rel, is_dir, size, src in plan.items if not is_dir and size < PACK_MIN}   # 打包只收清單裡的小檔案
    got = set()
    state = {"before": 0, "index": 0, "bytes": 0}
    parts = {}

    def open_file(rel, size):
        if rel not in want or rel in got or want[rel] != size:
            return None
        target = os.path.join(top, *rel.split("/"))
        if not _inside(top, target):
            return None
        part = _Part(target)
        parts[rel] = (part, size)
        if tick:
            tick(rel, state["index"] + 1, plan.files, state["before"], plan.bytes)
        return _Done(part, rel, size, got, state, tick, plan)

    if want:
        try:
            client.get_pack(plan.src, PACK_MIN, open_file)
        except (IOError, OSError):
            pass   # 打包失敗（舊版對方沒有這個端點、或中途斷線）：已收完的留著，其餘改成逐檔取（逐檔取連不上會丟真正的原因）
    for rel, is_dir, size, src in plan.items:
        if is_dir or rel in got:
            continue
        target = os.path.join(top, *rel.split("/"))
        if not _inside(top, target):
            raise IOError("路徑不安全：" + rel)
        os.makedirs(os.path.dirname(target), exist_ok=True)
        if os.path.exists(target):
            target = net._unique(os.path.dirname(target), os.path.basename(target))
        state["index"] += 1
        if tick:
            tick(rel, state["index"], plan.files, state["before"], plan.bytes)
        n = client.download(src, target, (lambda d, t, i=state["index"], r=rel, b=state["before"]: tick(r, i, plan.files, b + d, plan.bytes)) if tick else None)
        state["before"] += n
        state["bytes"] += n
        got.add(rel)
    return top, len(got), state["bytes"]


class _Done:
    """包住 _Part：寫完（ok）才記成「收到了」並更新進度。"""

    def __init__(self, part, rel, size, got, state, tick, plan):
        self.part, self.rel, self.size, self.got, self.state, self.tick, self.plan = part, rel, size, got, state, tick, plan
        self.n = 0

    def write(self, b):
        self.part.write(b)
        self.n += len(b)
        if self.tick:
            self.tick(self.rel, self.state["index"] + 1, self.plan.files, self.state["before"] + self.n, self.plan.bytes)

    def close(self, ok=False):
        self.part.close(ok)
        if ok:
            self.got.add(self.rel)
            self.state["index"] += 1
            self.state["before"] += self.size
            self.state["bytes"] += self.size
