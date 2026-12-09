"""網路層：客戶端（取檔、傳檔、配對）、伺服器（給手機取檔、收手機傳來的檔）、區網探索。
協定與手機版 TransferClient／TransferServer／TransferDiscovery 相同，見 docs/FILE_TRANSFER.md。"""
import ipaddress
import os
import socket
import struct
import threading
import time
from urllib.parse import parse_qsl, quote_plus, unquote_plus

from . import crypto

PORT = 47321          # 內容伺服器（TCP）
DISCOVERY_PORT = 47322  # 找裝置（UDP）
SIG_WINDOW = 60       # 簽章的時間窗（秒）
MAX_FAILS = 10


def _enc(s):
    return quote_plus(s, safe="")


def local_tailnet_ip():
    """本機在 Tailscale（100.64.0.0/10）裡的位址；沒有就回 None。Windows 用 ipconfig 找。"""
    import re
    import subprocess
    try:
        cmd = ["ipconfig"] if os.name == "nt" else ["ip", "-4", "addr"]
        out = subprocess.run(cmd, capture_output=True, text=True, timeout=5).stdout
    except (OSError, subprocess.SubprocessError):
        return None
    for ip in re.findall(r"\b(\d{1,3}(?:\.\d{1,3}){3})\b", out):
        if _is_tailnet_str(ip):
            return ip
    return None


def _local_ips():
    ips = []
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if ip not in ips and not ip.startswith("127."):
                ips.append(ip)
    except OSError:
        pass
    return ips


TAILNET = ipaddress.ip_network("100.64.0.0/10")   # Tailscale 的位址範圍（也是 CGNAT 範圍，Python 不算 private）


def _allowed(ip):
    """只服務區網與 Tailscale（外網連線）；其他位址一律拒絕。"""
    a = ipaddress.ip_address(ip)
    return a.is_private or a.is_loopback or a.is_link_local or a in TAILNET


class HttpError(IOError):
    pass


def _read_line(f):
    line = f.readline(8193)
    if not line:
        return None
    return line.rstrip(b"\r\n").decode("latin-1")


def _read_headers(f):
    h = {}
    while True:
        line = _read_line(f)
        if line is None or line == "":
            break
        i = line.find(":")
        if i > 0:
            h[line[:i].strip().lower()] = line[i + 1:].strip()
    return h


class Client:
    """對一台已配對裝置發請求。同步呼叫，要在背景執行緒用。"""

    def __init__(self, ip, port, my_id, my_name, key):
        self.ip, self.port, self.my_id, self.my_name, self.key = ip, port, my_id, my_name, key

    def _open(self):
        s = socket.create_connection((self.ip, self.port), timeout=4)
        s.settimeout(20)
        return s

    def _head(self, method, target):
        target = crypto.with_dk(target)   # 請對方用另一把金鑰回應（見 crypto.resp_key）
        ts = str(int(time.time()))
        nonce = crypto.hexs(crypto.random_bytes(12))
        sig = crypto.sign(self.key, method, target, ts, nonce)
        tailnet = local_tailnet_ip()   # 自己的 Tailscale 位址，對方記下來，換網路後也連得回來
        extra = f"\r\nX-Tailnet: {tailnet}" if tailnet else ""
        return nonce, (f"{method} {target} HTTP/1.1\r\nHost: phoneai\r\nX-Id: {self.my_id}\r\nX-Ts: {ts}\r\nX-Nonce: {nonce}"
                       f"\r\nX-Name: {_enc(self.my_name)}\r\nX-Sig: {sig}{extra}\r\nConnection: close\r\n\r\n").encode("latin-1")

    def _resp_key(self, h, nonce):
        """回應的解密金鑰：對方回了 X-Dk: 1 是新版的回應金鑰，沒回（舊版）就跟請求本文同一把。"""
        return crypto.resp_key(self.key, nonce) if h.get("x-dk") == "1" else crypto.enc_key(self.key, nonce)

    @staticmethod
    def _status(f):
        line = _read_line(f)
        if line is None:
            raise HttpError("對方沒有回應")
        parts = line.split(" ")
        code = int(parts[1]) if len(parts) > 1 else 0
        h = _read_headers(f)
        if code != 200:
            n = min(int(h.get("content-length", "0") or 0), 1024)
            body = f.read(n) or b""
            raise HttpError(f"{code} {body.decode('utf-8', 'replace')}")
        return h

    def _get_text(self, target):
        return self._get_bytes(target).decode("utf-8")

    def _get_bytes(self, target):
        s = self._open()
        try:
            nonce, head = self._head("GET", target)
            s.sendall(head)
            f = s.makefile("rb")
            h = self._status(f)
            return crypto.SealedReader(f, self._resp_key(h, nonce)).read()
        finally:
            s.close()

    def thumb(self, path, max_side=256):
        """對方圖片的縮圖（JPEG bytes）。舊版對方丟「404 unknown」，不是圖片丟「404 no thumb」。"""
        return self._get_bytes("/v1/thumb?path=" + _enc(path) + f"&s={max_side}")

    def ping(self):
        t = self._get_text("/v1/ping")
        return t[3:] if t.startswith("ok\t") else t

    def list(self, path):
        return self._get_text("/v1/list?path=" + _enc(path))

    def list_page(self, path, off, n):
        """分頁列目錄：第 off 項起 n 項，最後多一行「#\t總數」；舊版對方不認得 off／n，會一次回完整份（沒有那一行）。"""
        return self._get_text("/v1/list?path=" + _enc(path) + f"&off={off}&n={n}")

    def mkdir(self, d, fresh=False):
        """在對方的收件匣建資料夾（傳整個資料夾用），回傳對方實際建好的相對路徑。fresh＝頂層：同名已存在就改用「名稱 (1)」。"""
        try:
            r = self._get_text("/v1/mkdir?dir=" + _enc(d) + ("&fresh=1" if fresh else ""))
        except HttpError as e:
            if str(e).startswith("404"):
                raise HttpError(OLD_PEER_FOLDER) from e
            raise
        parts = r.strip().split("\t", 1)
        if len(parts) < 2 or parts[0] != "ok" or not parts[1]:
            raise HttpError("對方沒有建好資料夾：" + r.strip())
        return parts[1]

    def find(self, name):
        return self._get_text("/v1/find?name=" + _enc(name))

    def download(self, remote_path, dest, progress=None):
        """從對方取檔案到 dest（先寫 .part，完整收到才改名）。失敗或停止都會刪掉未完成的檔案。"""
        s = self._open()
        tmp = dest + ".part"
        try:
            nonce, head = self._head("GET", "/v1/file?path=" + _enc(remote_path))
            s.sendall(head)
            f = s.makefile("rb")
            h = self._status(f)
            total = int(h.get("x-size", "0") or 0)
            done = 0
            reader = crypto.SealedReader(f, self._resp_key(h, nonce))
            with open(tmp, "wb") as out:
                while True:
                    chunk = reader.read(32 * 1024)
                    if not chunk:
                        break
                    out.write(chunk)
                    done += len(chunk)
                    if progress:
                        progress(done, total)
            os.replace(tmp, dest)
            return done
        except BaseException:
            try:
                os.remove(tmp)
            except OSError:
                pass
            raise
        finally:
            s.close()

    def put_pack(self, folder, items, total, tick=None):
        """把一批小檔案串成一條連線送到對方收件匣裡已建好的資料夾（見 Server._receive_pack）。items＝[(相對路徑, 大小, 本機路徑)]。
        舊版對方（沒有這個端點）丟 HttpError(OLD_PEER_FOLDER)。回傳對方收下的檔案數。"""
        s = self._open()
        try:
            nonce, head = self._head("PUT", f"/v1/packput?dir={_enc(folder)}&size={total}")
            s.sendall(head)
            wf = s.makefile("wb")
            sealed = crypto.SealedWriter(wf, crypto.enc_key(self.key, nonce))
            done = 0
            for rel, size, path in items:
                nm = rel.encode("utf-8")
                sealed.write(b"\x01" + struct.pack(">i", len(nm)) + nm + struct.pack(">q", size))
                if tick:
                    tick(rel, done)
                left = size
                with open(path, "rb") as fin:
                    while left > 0:
                        chunk = fin.read(min(32 * 1024, left))
                        if not chunk:
                            raise IOError("來源檔案比一開始短（檔案被改過？）：" + rel)
                        sealed.write(chunk)
                        left -= len(chunk)
                        done += len(chunk)
                        if tick:
                            tick(rel, done)
            sealed.write(b"\x00")
            sealed.close()
            wf.flush()
            rf = s.makefile("rb")
            try:
                h = self._status(rf)
            except HttpError as e:
                if str(e).startswith("404"):
                    raise HttpError(OLD_PEER_FOLDER) from e
                raise
            body = crypto.SealedReader(rf, self._resp_key(h, nonce)).read().decode("utf-8")
            parts = body.split("\t")
            return int(parts[1]) if len(parts) > 1 and parts[1].strip().isdigit() else len(items)
        finally:
            s.close()

    def get_pack(self, remote_dir, max_size, open_file, progress=None):
        """向對方要資料夾裡所有小於 max_size 的檔案，一條連線收完。open_file(相對路徑, 大小) 回要寫入的檔案物件；不要這個檔案回 None（內容會被跳過）。
        寫完會關閉；回傳 on_done 要的事由 open_file 回傳的物件自己處理。舊版對方丟 HttpError(OLD_PEER_FOLDER)。"""
        s = self._open()
        try:
            nonce, head = self._head("GET", f"/v1/pack?path={_enc(remote_dir)}&max={max_size}")
            s.sendall(head)
            f = s.makefile("rb")
            try:
                h = self._status(f)
            except HttpError as e:
                if str(e).startswith("404"):
                    raise HttpError(OLD_PEER_FOLDER) from e
                raise
            r = crypto.SealedReader(f, self._resp_key(h, nonce))

            def need(n):
                b = r.read(n)
                if len(b) != n:
                    raise IOError("資料不完整（連線被切斷）")
                return b
            while need(1) == b"\x01":
                (ln,) = struct.unpack(">i", need(4))
                if ln <= 0 or ln > 4096:
                    raise IOError("資料格式不對")
                rel = need(ln).decode("utf-8")
                (size,) = struct.unpack(">q", need(8))
                if size < 0:
                    raise IOError("資料格式不對")
                out = open_file(rel, size)
                ok = False
                try:
                    left = size
                    while left > 0:
                        chunk = need(min(32 * 1024, left))
                        if out is not None:
                            out.write(chunk)
                        left -= len(chunk)
                        if progress and out is not None:
                            progress(rel, size - left)
                    ok = True
                finally:
                    if out is not None:
                        out.close(ok)
        finally:
            s.close()

    def put(self, src, progress=None, folder=""):
        """把本機檔案送到對方的收件匣；回傳對方存成的檔名。folder＝收件匣裡的子資料夾（傳整個資料夾用，要先用 mkdir 建好）。"""
        size = os.path.getsize(src)
        target = f"/v1/put?name={_enc(os.path.basename(src))}&size={size}" + (f"&dir={_enc(folder)}" if folder else "")
        s = self._open()
        try:
            nonce, head = self._head("PUT", target)
            s.sendall(head)
            wf = s.makefile("wb")
            sealed = crypto.SealedWriter(wf, crypto.enc_key(self.key, nonce))
            done = 0
            with open(src, "rb") as fin:
                while True:
                    chunk = fin.read(32 * 1024)
                    if not chunk:
                        break
                    sealed.write(chunk)
                    done += len(chunk)
                    if progress:
                        progress(done, size)
            sealed.close()
            wf.flush()
            rf = s.makefile("rb")
            h = self._status(rf)
            body = crypto.SealedReader(rf, self._resp_key(h, nonce)).read().decode("utf-8")
            parts = body.split("\t")
            return parts[1] if len(parts) > 1 else os.path.basename(src)
        finally:
            s.close()


    def mcp(self, message, timeout=15 * 60):
        """把一則 MCP（JSON-RPC）訊息送到手機的 /v1/mcp，回傳手機的回應文字（通知回空字串）。
        手機上的遠端操作沒開會丟 HttpError("403 ...")；run_task 可能要做好幾分鐘，所以讀回應的逾時拉長。"""
        body = message.encode("utf-8") if isinstance(message, str) else message
        s = self._open()
        try:
            nonce, head = self._head("POST", f"/v1/mcp?size={len(body)}")
            s.sendall(head)
            wf = s.makefile("wb")
            sealed = crypto.SealedWriter(wf, crypto.enc_key(self.key, nonce))
            sealed.write(body)
            sealed.close()
            wf.flush()
            s.settimeout(timeout)
            rf = s.makefile("rb")
            h = self._status(rf)
            return crypto.SealedReader(rf, self._resp_key(h, nonce)).read().decode("utf-8")
        finally:
            s.close()


def parse_listing(text):
    """伺服器回的清單（每行 類型\t大小\t時間\t路徑）換成 (類型, 大小, 路徑) 的列表。"""
    out = []
    for line in text.splitlines():
        parts = line.split("\t", 3)
        if len(parts) == 4:
            try:
                out.append((parts[0], int(parts[1]), parts[3]))
            except ValueError:
                pass
    return out


def _plain(ip, port, method, target, body=None):
    s = socket.create_connection((ip, port), timeout=4)
    try:
        s.settimeout(15)
        data = body or b""
        s.sendall(f"{method} {target} HTTP/1.1\r\nHost: phoneai\r\nContent-Length: {len(data)}\r\nConnection: close\r\n\r\n".encode("latin-1") + data)
        f = s.makefile("rb")
        line = _read_line(f)
        if line is None:
            raise HttpError("對方沒有回應")
        code = int(line.split(" ")[1])
        _read_headers(f)
        return code, f.read().decode("utf-8")
    finally:
        s.close()


class Offer:
    def __init__(self, peer_id, peer_name, key, sas_code):
        self.peer_id, self.peer_name, self.key, self.sas = peer_id, peer_name, key, sas_code


def pair_start(ip, port, my_id, my_name):
    """發起配對：送出自己的暫時公開金鑰，算出確認碼與長期金鑰（金鑰要等使用者核對確認碼相符才存）。"""
    pair = crypto.Pair()
    body = f"id={my_id}\nname={my_name.replace(chr(10), ' ')}\npub={crypto.hexs(pair.public)}".encode("utf-8")
    code, text = _plain(ip, port, "POST", "/v1/pair/start", body)
    if code != 200:
        raise HttpError(f"{code} {text}")
    m = dict(l.split("=", 1) for l in text.split("\n") if "=" in l)
    their_pub = crypto.unhex(m["pub"])
    shared = pair.shared(their_pub)
    tr = crypto.transcript(my_id, pair.public, m["id"], their_pub)
    return Offer(m["id"], m.get("name", m["id"]), crypto.pair_key(shared, tr), crypto.sas(shared, tr))


def pair_status(ip, port, my_id):
    code, text = _plain(ip, port, "GET", "/v1/pair/status?id=" + _enc(my_id))
    return text.strip() if code == 200 else "none"


# ---------- 伺服器 ----------

class Server:
    """給手機（或其他裝置）取檔案、收檔案。host 介面見 app.py 的 Host 實作。"""

    def __init__(self, host):
        self.host = host
        self._sock = None
        self._seen = {}
        self._fails = {}
        self._lock = threading.Lock()
        self._dk_local = threading.local()   # 每條連線（執行緒）自己的「對方是不是新版」：回應金鑰要不要分開
        self.running = False

    def start(self, port=PORT):
        s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        if hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
            # Windows：SO_REUSEADDR 會讓兩個程式同時綁同一個埠、都不報錯，連線隨機被其中一個接走
            # （舊程式還留著舊的配對資料，結果配對後還是 401）；改成獨占，第二個程式啟動時會明確失敗
            s.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        else:
            s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)   # Linux／Mac：重啟時才不會卡在 TIME_WAIT
        s.bind(("", port))
        s.listen(16)
        self._sock = s
        self.running = True
        threading.Thread(target=self._loop, daemon=True).start()

    def stop(self):
        self.running = False
        if self._sock:
            try:   # 先 shutdown 叫醒卡在 accept() 的執行緒：只 close 的話，Linux 上它會一直卡著，檔案代號被新的伺服器重用時還會搶走新伺服器的連線
                self._sock.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            try:
                self._sock.close()
            except OSError:
                pass
            self._sock = None

    def _loop(self):
        while self.running:
            try:
                conn, addr = self._sock.accept()
            except OSError:
                return
            threading.Thread(target=self._serve, args=(conn, addr[0]), daemon=True).start()

    def _serve(self, conn, ip):
        try:
            with conn:
                if not _allowed(ip):
                    return
                conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)   # 回應不要等合併，減少每次點擊的延遲
                conn.settimeout(20)
                f = conn.makefile("rb")
                if self._blocked(ip):
                    self._reply(conn, 429, "too many failures")
                    return
                line = _read_line(f)
                if not line:
                    return
                parts = line.split(" ")
                if len(parts) < 2:
                    return
                method, target = parts[0], parts[1]
                h = _read_headers(f)
                path, _, query = target.partition("?")
                params = dict(parse_qsl(query, keep_blank_values=True))
                if path.startswith("/v1/pair/"):
                    self._pair(conn, f, path, params, h)
                    return
                peer, why = self._authenticate(method, target, h, ip)
                if peer is None:
                    self._fail(ip)
                    note = getattr(self.host, "auth_failed", None)
                    if note:
                        note(h.get("x-id", ""), ip, why)
                    if why.startswith("clock:"):
                        self._reply(conn, 401, f"unauthorized: clocks differ by {why[6:]} s")
                    else:
                        self._reply(conn, 401, "unauthorized")
                    return
                name = h.get("x-name")
                if name:
                    name = unquote_plus(name).strip()
                    if 0 < len(name) <= 40:
                        self.host.peer_name(peer[0], name)
                self.host.peer_address(peer[0], ip)   # 已驗證：記下對方的來源位址，之後我們也能連回去
                mine = h.get("x-tailnet", "")
                if mine and _is_tailnet_str(mine):
                    self.host.peer_address(peer[0], mine)   # 對方自己的 Tailscale 位址
                dk = params.get("dk") == "1"   # dk 在網址裡，已被簽章涵蓋：新版對方，回應用另一把金鑰
                self._route(conn, f, method, path, params, peer + (dk,))
        except Exception:
            pass  # 單一連線出錯不影響伺服器

    def _route(self, conn, f, method, path, params, peer):
        peer_id, key, nonce, dk = peer
        self._dk_local.value = dk
        if path == "/v1/ping":
            self._send_text(conn, key, nonce, "ok\t" + self.host.my_name())
        elif path == "/v1/list":
            d = params.get("path", "")
            off, n = _int_param(params.get("off")), _int_param(params.get("n"))
            if off == 0:
                self.host.event(peer_id, "list", d, 0)   # 分頁讀取只記第一頁
            self._send_text(conn, key, nonce, _listing(d, off, n))
        elif path == "/v1/thumb":   # 手機瀏覽電腦時的縮圖與預覽：一張小 JPEG，不記紀錄
            p = _resolve(params.get("path", ""))
            if not os.path.isfile(p):
                self._reply(conn, 404, "not a file")
                return
            jpg = make_thumb(p, max(64, min(2048, _int_param(params.get("s"), 256))))
            if jpg is None:
                self._reply(conn, 404, "no thumb")
                return
            self._send_bytes(conn, key, nonce, jpg)
        elif path == "/v1/find":
            q = params.get("name", "")
            self.host.event(peer_id, "find", q, 0)
            self._send_text(conn, key, nonce, _find_everywhere(q))
        elif path == "/v1/file":
            p = _resolve(params.get("path", ""))
            if not os.path.isfile(p):
                self._reply(conn, 404, "not a file")
                return
            try:
                self._send_file(conn, key, nonce, peer_id, p)
            finally:
                self.host.transfer_ended()
        elif path == "/v1/mkdir":   # 傳整個資料夾：先建好資料夾（含空資料夾），檔案再用 /v1/put 帶 dir 放進去
            made = self._mkdir(params.get("dir"), params.get("fresh") == "1")
            if made is None:
                self._reply(conn, 400, "bad dir")
            else:
                if params.get("fresh") == "1":
                    self._received(peer_id, os.path.join(self.host.inbox(), made))   # 新的頂層資料夾：之後的檔案都在它底下
                self._send_text(conn, key, nonce, "ok\t" + made)
        elif path == "/v1/pack":   # 傳整個資料夾：把資料夾裡的小檔案串成一條連線送出
            d = _resolve(params.get("path", ""))
            if not os.path.isdir(d):
                self._reply(conn, 404, "not a dir")
                return
            try:
                self._send_pack(conn, key, nonce, peer_id, d, _int_param(params.get("max"), 4 * 1024 * 1024))
            finally:
                self.host.transfer_ended()
        elif path == "/v1/packput":
            try:
                self._receive_pack(conn, f, key, nonce, peer_id, params.get("dir", ""), params.get("size", ""))
            finally:
                self.host.transfer_ended()
        elif path == "/v1/put":
            try:
                self._receive(conn, f, key, nonce, peer_id, params.get("name", ""), params.get("size", "0"), params.get("dir", ""))
            finally:
                self.host.transfer_ended()
        else:
            self._reply(conn, 404, "unknown")

    def _resp(self, key, nonce):
        """這個連線的回應金鑰與要多加的標頭（看對方是不是新版，見 crypto.resp_key）。"""
        if getattr(self._dk_local, "value", False):
            return crypto.resp_key(key, nonce), "X-Dk: 1\r\n"
        return crypto.enc_key(key, nonce), ""

    def _send_text(self, conn, key, nonce, text):
        self._send_bytes(conn, key, nonce, text.encode("utf-8"))

    def _send_bytes(self, conn, key, nonce, body):
        rk, extra = self._resp(key, nonce)
        conn.sendall(f"HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n{extra}Connection: close\r\n\r\n".encode("latin-1"))
        w = conn.makefile("wb")
        sealed = crypto.SealedWriter(w, rk)
        sealed.write(body)
        sealed.close()
        w.flush()

    def _send_file(self, conn, key, nonce, peer_id, path):
        size = os.path.getsize(path)
        rk, extra = self._resp(key, nonce)
        conn.sendall(f"HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nX-Size: {size}\r\n{extra}Connection: close\r\n\r\n".encode("latin-1"))
        w = conn.makefile("wb")
        sealed = crypto.SealedWriter(w, rk)
        done = 0
        with open(path, "rb") as fin:
            while True:
                chunk = fin.read(32 * 1024)
                if not chunk:
                    break
                sealed.write(chunk)
                done += len(chunk)
                self.host.progress(peer_id, True, os.path.basename(path), done, size)
        sealed.close()
        w.flush()
        self.host.event(peer_id, "get", path, done)

    def _send_pack(self, conn, key, nonce, peer_id, top, max_size):
        """送出 top 底下所有小於 max_size 位元組的檔案（不跟連結，最多 32 層、2 萬個）。串流格式見 TransferServer.sendPack。"""
        rk, extra = self._resp(key, nonce)
        conn.sendall(f"HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n{extra}Connection: close\r\n\r\n".encode("latin-1"))
        w = conn.makefile("wb")
        sealed = crypto.SealedWriter(w, rk)
        count = [0]

        def walk(folder, prefix, depth):
            try:
                with os.scandir(folder) as it:
                    entries = sorted(it, key=lambda e: e.name.lower())
            except OSError:
                return
            subs = []
            for e in entries:
                try:
                    if e.is_symlink() or (getattr(e, "is_junction", None) and e.is_junction()):
                        continue
                    if e.is_dir(follow_symlinks=False):
                        if depth + 1 <= MAX_DIR_DEPTH:
                            subs.append(e)
                        continue
                    if not e.is_file(follow_symlinks=False) or "/" in e.name or "\\" in e.name:
                        continue
                    size = e.stat(follow_symlinks=False).st_size
                except OSError:
                    continue
                count[0] += 1
                if size >= max_size or count[0] > 20000:
                    continue
                nm = (prefix + e.name).encode("utf-8")
                sealed.write(b"\x01" + struct.pack(">i", len(nm)) + nm + struct.pack(">q", size))
                left = size
                with open(e.path, "rb") as fin:
                    while left > 0:
                        chunk = fin.read(min(32 * 1024, left))
                        if not chunk:
                            raise IOError("file shrank while packing: " + e.name)   # 少寫會讓對方整串錯位：寧可整條中斷
                        sealed.write(chunk)
                        left -= len(chunk)
                self.host.progress(peer_id, True, e.name, size, size)
            for e in subs:
                walk(e.path, prefix + e.name + "/", depth + 1)
        walk(top, "", 0)
        sealed.write(b"\x00")
        sealed.close()
        w.flush()
        self.host.event(peer_id, "get", top + "/", 0)

    def _receive_pack(self, conn, f, key, nonce, peer_id, folder, size):
        """收一批打包的小檔案，放進收件匣裡已經用 /v1/mkdir 建好的資料夾 folder（子資料夾也要先建好）。"""
        try:
            expect = int(size)
        except ValueError:
            self._reply(conn, 411, "size required")
            return
        inbox = self.host.inbox()
        r = inbox_subdir(inbox, folder) if folder else None
        if r is None or not os.path.isdir(r[0]):
            self._reply(conn, 400, "bad dir")
            return
        top_rel = r[1]
        reader = crypto.SealedReader(f, crypto.enc_key(key, nonce))

        def need(n):
            b = reader.read(n)
            if len(b) != n:
                raise IOError("資料不完整（連線被切斷）")
            return b
        tmp = None
        total = files = 0
        try:
            while need(1) == b"\x01":
                (ln,) = struct.unpack(">i", need(4))
                if ln <= 0 or ln > 4096:
                    raise IOError("bad name length")
                rel = need(ln).decode("utf-8")
                (fsize,) = struct.unpack(">q", need(8))
                if fsize < 0 or total + fsize > expect:
                    raise IOError("pack larger than declared")
                parent, _, base = rel.rpartition("/")
                base = clean_segment(base)
                sub = inbox_subdir(inbox, top_rel + ("/" + parent if parent else "")) if base else None
                if sub is None or not os.path.isdir(sub[0]):
                    raise IOError("bad path in pack")
                dest = _unique(sub[0], base)
                tmp = os.path.join(sub[0], "." + os.path.basename(dest) + ".part")
                left = fsize
                with open(tmp, "wb") as out:
                    while left > 0:
                        chunk = need(min(32 * 1024, left))
                        out.write(chunk)
                        left -= len(chunk)
                        total += len(chunk)
                        self.host.progress(peer_id, False, base, total, expect)
                os.replace(tmp, dest)
                tmp = None
                files += 1
        except Exception as e:
            if tmp:
                try:
                    os.remove(tmp)
                except OSError:
                    pass
            self._reply(conn, 500, str(e))
            return
        self.host.event(peer_id, "put", os.path.join(inbox, *top_rel.split("/")) + f" ({files})", total)
        self._received(peer_id, os.path.join(inbox, *top_rel.split("/")))
        self._send_text(conn, key, nonce, f"saved\t{files}\t{total}")

    def _received(self, peer_id, path):
        """收好一個檔案（或一批打包的檔案）：告訴 host 實際存在哪（「每次都詢問」要用）。舊的 host 沒有這個方法就略過。"""
        cb = getattr(self.host, "received", None)
        if cb:
            try:
                cb(peer_id, path)
            except Exception:
                pass

    def _mkdir(self, d, fresh):
        """在收件匣建資料夾，回傳建好的相對路徑（/ 分隔，名稱已換成 Windows 能用的）；不合法回 None。
        fresh＝頂層（只能一段）：同名已存在就改名「名稱 (1)」，不混進舊的同名資料夾。不是 fresh 的要在已經存在的頂層底下。"""
        if d is None:
            return None
        inbox = self.host.inbox()
        os.makedirs(inbox, exist_ok=True)
        if fresh:
            c = clean_segment(d)
            if c is None or c.startswith(".") or "/" in d:
                return None
            with _MKDIR_LOCK:
                dest = _unique_dir(inbox, c)
                try:
                    os.mkdir(dest)
                except OSError:
                    return None
            return os.path.basename(dest)
        r = inbox_subdir(inbox, d)
        if r is None or r[1] == "":
            return None
        p, rel = r
        if not os.path.isdir(os.path.join(inbox, rel.split("/")[0])):
            return None
        try:
            os.makedirs(p, exist_ok=True)
        except OSError:
            return None
        return rel if inbox_subdir(inbox, rel) is not None else None   # 建完再確認一次（中間不能是指到外面的連結）

    def _receive(self, conn, f, key, nonce, peer_id, name, size, folder=""):
        base = clean_segment(os.path.basename(name.replace("\\", "/")))
        if base is None:
            self._reply(conn, 400, "bad name")
            return
        inbox = self.host.inbox()
        os.makedirs(inbox, exist_ok=True)
        r = inbox_subdir(inbox, folder or "")
        if r is None or not os.path.isdir(r[0]):
            self._reply(conn, 400, "bad dir")
            return
        dest_dir, rel_dir = r
        dest = _unique(dest_dir, base)
        tmp = os.path.join(dest_dir, "." + os.path.basename(dest) + ".part")
        try:
            expect = int(size or 0)
        except ValueError:
            expect = 0
        total = 0
        try:
            reader = crypto.SealedReader(f, crypto.enc_key(key, nonce))
            with open(tmp, "wb") as out:
                while True:
                    chunk = reader.read(32 * 1024)
                    if not chunk:
                        break
                    out.write(chunk)
                    total += len(chunk)
                    self.host.progress(peer_id, False, base, total, expect)
            os.replace(tmp, dest)
        except BaseException:
            try:
                os.remove(tmp)
            except OSError:
                pass
            raise
        self.host.event(peer_id, "put", dest, total)
        self._received(peer_id, dest)
        saved = (rel_dir + "/" if rel_dir else "") + os.path.basename(dest)
        self._send_text(conn, key, nonce, f"saved\t{saved}\t{total}")

    def _reply(self, conn, code, msg):
        b = msg.encode("utf-8")
        conn.sendall(f"HTTP/1.1 {code} X\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: {len(b)}\r\nConnection: close\r\n\r\n".encode("latin-1") + b)

    def _pair(self, conn, f, path, params, h):
        if not self.host.pairing_open():
            self._reply(conn, 403, "pairing closed")
            return
        if path == "/v1/pair/hello":
            self._reply(conn, 200, f"PHONEAI\t{self.host.my_id()}\t{self.host.my_name().replace(chr(9), ' ')}\t{PORT}")
            return
        if path == "/v1/pair/status":
            self._reply(conn, 200, self.host.pair_state(params.get("id", "")))
            return
        if path != "/v1/pair/start":
            self._reply(conn, 404, "unknown")
            return
        try:
            n = int(h.get("content-length", "0"))
        except ValueError:
            n = 0
        if n <= 0 or n > 2048:
            self._reply(conn, 400, "bad body")
            return
        body = f.read(n)
        m = dict(l.split("=", 1) for l in body.decode("utf-8", "replace").split("\n") if "=" in l)
        pid, pname, pub = m.get("id", ""), m.get("name", ""), m.get("pub", "")
        if not pid or len(pid) > 64 or not pub:
            self._reply(conn, 400, "bad body")
            return
        their_pub = crypto.unhex(pub)
        pair = crypto.Pair()
        shared = pair.shared(their_pub)
        tr = crypto.transcript(pid, their_pub, self.host.my_id(), pair.public)
        self.host.pair_request(pid, pname or pid, crypto.pair_key(shared, tr), crypto.sas(shared, tr))
        self._reply(conn, 200, f"id={self.host.my_id()}\nname={self.host.my_name()}\npub={crypto.hexs(pair.public)}")

    def _authenticate(self, method, target, h, ip):
        """驗證請求；失敗回 (None, 原因)。原因只寫進電腦版的記錄，只有「時鐘差太多」會告訴對方（那是對方自己的時間，不洩漏配對資訊）。"""
        peer_id, ts, nonce, sig = h.get("x-id"), h.get("x-ts"), h.get("x-nonce"), h.get("x-sig")
        if not (peer_id and ts and nonce and sig) or len(nonce) > 64 or len(peer_id) > 64:
            return None, "bad_request"
        try:
            t = int(ts)
        except ValueError:
            return None, "bad_request"
        skew = int(time.time() - t)
        if abs(skew) > SIG_WINDOW:
            return None, f"clock:{skew}"
        key = self.host.key_of(peer_id)
        if key is None:
            return None, "unknown_device"
        if not crypto.same_hex(crypto.sign(key, method, target, ts, nonce), sig):
            return None, "bad_signature"
        with self._lock:
            now = time.time()
            self._seen = {k: v for k, v in self._seen.items() if now - v < 600}
            if peer_id + nonce in self._seen:
                return None, "replay"   # 同一個請求被重送
            self._seen[peer_id + nonce] = now
        return (peer_id, key, nonce), ""

    def _blocked(self, ip):
        with self._lock:
            f = self._fails.get(ip)
            if not f:
                return False
            if time.time() - f[1] > 300:
                self._fails.pop(ip, None)
                return False
            return f[0] >= MAX_FAILS

    def _fail(self, ip):
        with self._lock:
            now = time.time()
            f = self._fails.get(ip)
            if not f or now - f[1] > 300:
                self._fails[ip] = [1, now]
            else:
                f[0] += 1


def _is_tailnet_str(ip):
    try:
        return ipaddress.ip_address(ip) in TAILNET
    except ValueError:
        return False


OLD_PEER_FOLDER = "對方的 App 版本太舊，不支援收整個資料夾，請先更新對方的 App"
MAX_DIR_DEPTH = 32
_MKDIR_LOCK = threading.Lock()
_BAD_CHARS = set('<>:"|?*')
_RESERVED = {"CON", "PRN", "AUX", "NUL"} | {f"COM{i}" for i in range(1, 10)} | {f"LPT{i}" for i in range(1, 10)}


def clean_segment(s):
    """一段名稱換成 Windows 能用的：控制字元與 <>:"|?* 換成 _、去掉結尾的空白與句點、保留字（CON、NUL…）前面加 _。
    空的、.、..、有斜線的回 None（防止 ../ 跳出去）。"""
    if s is None or "/" in s or "\\" in s:
        return None
    s = "".join("_" if (ord(ch) < 32 or ord(ch) == 127 or ch in _BAD_CHARS) else ch for ch in s).rstrip(" .")
    if s in ("", ".", ".."):
        return None
    if s.split(".")[0].upper() in _RESERVED:
        s = "_" + s
    return s[:255]


def inbox_subdir(inbox, rel):
    """收件匣底下的子資料夾 rel（「A/B」）：回傳 (實際路徑, 清理過的相對路徑)；空字串是收件匣本身。
    有不合法的段、太深，或真實路徑跑出收件匣（例如經過連結）回 None。"""
    if not rel:
        return inbox, ""
    if len(rel) > 4096:
        return None
    segs = rel.split("/")
    if len(segs) > MAX_DIR_DEPTH + 1:
        return None
    clean = []
    for seg in segs:
        c = clean_segment(seg)
        if c is None:
            return None
        clean.append(c)
    p = os.path.join(inbox, *clean)
    root = os.path.realpath(inbox)
    if not os.path.realpath(p).startswith(root + os.sep):
        return None
    return p, "/".join(clean)


def _unique_dir(folder, name):
    dest = os.path.join(folder, name)
    i = 1
    while os.path.exists(dest):
        dest = os.path.join(folder, f"{name} ({i})")
        i += 1
    return dest


def _unique(folder, name):
    dest = os.path.join(folder, name)
    if not os.path.exists(dest):
        return dest
    stem, ext = os.path.splitext(name)
    for i in range(1, 1000):
        dest = os.path.join(folder, f"{stem} ({i}){ext}")
        if not os.path.exists(dest):
            return dest
    return os.path.join(folder, f"{stem}-{int(time.time())}{ext}")


THUMB_EXT = {".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".tif", ".tiff"}


def make_thumb(path, max_side):
    """圖片的縮圖（JPEG bytes，長邊不超過 max_side，照 EXIF 轉正）；不是圖片或讀不出來回 None。"""
    if os.path.splitext(path)[1].lower() not in THUMB_EXT:
        return None
    try:
        import io
        from PIL import Image, ImageOps
        with Image.open(path) as im:
            im.draft("RGB", (max_side, max_side))   # JPEG 直接用縮小的解碼，大照片也快
            im = ImageOps.exif_transpose(im)
            im.thumbnail((max_side, max_side))
            if im.mode not in ("RGB", "L"):
                bg = Image.new("RGB", im.size, (255, 255, 255))
                rgba = im.convert("RGBA")
                bg.paste(rgba, mask=rgba.split()[3])
                im = bg
            out = io.BytesIO()
            im.save(out, "JPEG", quality=85 if max_side > 512 else 75)
            return out.getvalue()
    except Exception:
        return None


def _resolve(path):
    """電腦版：路徑可以是任何資料夾（整台電腦都開放）。空字串列出磁碟；相對路徑從使用者資料夾算起。"""
    p = path.replace("\\", "/")
    if p == "":
        return ""
    if not os.path.isabs(p):
        p = os.path.join(os.path.expanduser("~"), p)
    return os.path.normpath(p)


def _entry(path):
    try:
        st = os.stat(path)
    except OSError:
        return None
    is_dir = os.path.isdir(path)
    size = 0 if is_dir else st.st_size
    return f"{'D' if is_dir else 'F'}\t{size}\t{int(st.st_mtime * 1000)}\t{path.replace(os.sep, '/')}\n"


def drives():
    if os.name == "nt":
        import string
        return [f"{d}:/" for d in string.ascii_uppercase if os.path.exists(f"{d}:\\")]
    return ["/"]


def _entry_of(e):
    """用 scandir 拿到的 DirEntry 組一行；Windows 上 DirEntry.stat() 不用再開檔案，所以很快。"""
    try:
        st = e.stat(follow_symlinks=False)
    except OSError:
        return None
    is_dir = e.is_dir(follow_symlinks=False)
    size = 0 if is_dir else st.st_size
    return f"{'D' if is_dir else 'F'}\t{size}\t{int(st.st_mtime * 1000)}\t{e.path.replace(os.sep, '/')}\n"


LIST_CAP = 5000   # 分頁列目錄最多回這麼多項（沒有分頁時照舊 500）


def _listing(path, off=0, n=0):
    """列出一個資料夾（只看第一層，不往下讀）：資料夾在前，再依名稱排序。
    沒有分頁（n＝0，舊版手機）：最多 500 筆。
    分頁（n＞0）：第 off 項起 n 項，最後多一行「#\t總數」（手機的瀏覽頁靠它知道還有沒有下一頁，排序在手機那邊做）。"""
    if path == "":
        return "".join(e for e in (_entry(d) for d in drives()) if e)
    try:
        with os.scandir(path) as it:
            entries = list(it)
    except OSError:
        return ""
    entries.sort(key=lambda e: (not e.is_dir(follow_symlinks=False), e.name.lower()))
    if n <= 0:
        return "".join(e for e in (_entry_of(x) for x in entries[:500]) if e)
    entries = entries[:LIST_CAP]
    off = max(0, off)
    page = "".join(e for e in (_entry_of(x) for x in entries[off:off + min(n, 1000)]) if e)
    return page + f"#\t{len(entries)}\n"


def _int_param(v, default=0):
    try:
        return int(v)
    except (TypeError, ValueError):
        return default


SKIP_DIRS = {"windows", "$recycle.bin", "system volume information", "programdata", "program files",
             "program files (x86)", "recovery", "perflogs"}


def _find_everywhere(query, limit_s=12.0, max_visit=400000):
    """找整台電腦的檔案：所有磁碟一層一層（廣度優先）輪流找，這樣每個磁碟都有機會被找到。
    跳過 Windows 系統資料夾；整體最多 12 秒（手機那邊最多等 20 秒），回傳最新的 30 個。"""
    q = query.lower().strip()
    if not q:
        return ""
    home = os.path.expanduser("~")
    deadline = time.time() + limit_s
    downloads = os.path.join(home, "Downloads")
    # 第一步：先找「下載」（大部分檔案都在這裡）；找到就直接回傳
    hits = _search([(downloads, 0)], q, deadline, max_visit)
    if not hits:
        # 第二步：其他地方，所有磁碟輪流找
        others = [home] + [d for d in drives() if os.path.normcase(d[:2]) != os.path.normcase(home[:2])]
        hits = _search([(d, 0) for d in others], q, deadline, max_visit)
    hits.sort(key=lambda p: os.path.getmtime(p) if os.path.exists(p) else 0, reverse=True)
    return "".join(e for e in (_entry(p) for p in hits[:30]) if e)


def _search(queue, q, deadline, max_visit):
    """廣度優先搜尋，回傳符合的完整路徑。"""
    visited = 0
    hits = []
    i = 0
    while i < len(queue) and visited < max_visit and time.time() < deadline and len(hits) < 200:
        d, depth = queue[i]
        i += 1
        try:
            names = os.listdir(d)
        except OSError:
            continue
        for n in names:
            visited += 1
            if n.startswith("."):
                continue
            p = os.path.join(d, n)
            if q in n.lower():
                hits.append(p)
            if depth < 12 and os.path.isdir(p) and not os.path.islink(p):
                if depth == 0 and n.lower() in SKIP_DIRS:
                    continue
                queue.append((p, depth + 1))
    return hits


# ---------- 區網探索 ----------

class Found:
    def __init__(self, peer_id, name, ip, port):
        self.id, self.name, self.ip, self.port = peer_id, name, ip, port


def _broadcast_targets():
    targets = {"255.255.255.255"}
    for ip in _local_ips():
        parts = ip.split(".")
        targets.add(".".join(parts[:3] + ["255"]))
    return targets


def scan(target_id, timeout=2.0, extra=()):
    """廣播找裝置；target_id 是 '*' 就收集全部回應，否則找到那台就提早結束。"""
    found = {}
    q = f"PHONEAI?|{target_id}".encode("utf-8")
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        s.settimeout(0.3)
        for t in list(_broadcast_targets()) + list(extra):
            try:
                s.sendto(q, (t, DISCOVERY_PORT))
            except OSError:
                pass
        end = time.time() + timeout
        while time.time() < end:
            try:
                data, addr = s.recvfrom(512)
            except socket.timeout:
                continue
            except OSError:
                break
            parts = data.decode("utf-8", "replace").split("|", 3)
            if len(parts) < 4 or parts[0] != "PHONEAI!":
                continue
            try:
                port = int(parts[3].strip())
            except ValueError:
                continue
            found[parts[1]] = Found(parts[1], parts[2], addr[0], port)
            if target_id != "*":
                break
    return found


def sweep(port=PORT):
    """廣播收不到時的備案：逐一試同網段位址的 hello（只有配對視窗開著的裝置會回應）。"""
    import concurrent.futures
    targets = []
    for ip in _local_ips():
        pre = ip.rsplit(".", 1)[0]
        targets += [f"{pre}.{i}" for i in range(1, 255) if f"{pre}.{i}" != ip]

    def hello(ip):
        try:
            code, text = _plain(ip, port, "GET", "/v1/pair/hello")
        except OSError:
            return None
        parts = text.strip().split("\t")
        if code != 200 or len(parts) < 4 or parts[0] != "PHONEAI":
            return None
        return Found(parts[1], parts[2], ip, int(parts[3]))

    out = {}
    with concurrent.futures.ThreadPoolExecutor(max_workers=48) as ex:
        for f in ex.map(hello, targets):
            if f:
                out[f.id] = f
    return out


class Responder:
    """UDP 回應：別人廣播找我時，回我的 id、名稱與 TCP 埠。"""

    def __init__(self, get_id, get_name):
        self.get_id, self.get_name = get_id, get_name
        self._sock = None

    def start(self, port=DISCOVERY_PORT):
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        s.bind(("", port))
        self._sock = s
        threading.Thread(target=self._loop, daemon=True).start()

    def stop(self):
        if self._sock:
            try:
                self._sock.close()
            except OSError:
                pass
            self._sock = None

    def _loop(self):
        while self._sock:
            try:
                data, addr = self._sock.recvfrom(512)
            except OSError:
                return
            msg = data.decode("utf-8", "replace")
            if not msg.startswith("PHONEAI?|"):
                continue
            target = msg[9:].strip()
            if target not in ("*", self.get_id()):
                continue
            reply = f"PHONEAI!|{self.get_id()}|{self.get_name().replace('|', ' ')}|{PORT}".encode("utf-8")
            try:
                self._sock.sendto(reply, addr)
            except OSError:
                pass
