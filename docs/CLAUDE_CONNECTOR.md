# 讓 Claude（網頁版、手機 App）透過連接器操作手機

> 狀態（2026-12-13）：已實作，單元測試通過（`ConnectorAuthTest`、`ConnectorServerTest`）；手機實機、Claude 實際連線未測。

使用者要求（2026-12-13）：「有什麼辦法可以讓你操控或調用 Vertex？」「我們本身就有做 MCP，只是沒有做外網的 HTTPS」。
原本的 MCP 服務（`docs/MCP_SERVER.md`）只走電腦互傳的連線（stdio 橋接），claude.ai 的「自訂連接器」連不到：它要一個公開的 HTTPS 網址。

## 怎麼連
```
Claude（claude.ai／手機 App／Claude Code）
   │ HTTPS，Streamable HTTP（POST /mcp）＋OAuth
Cloudflare 等通道服務（公開網址，憑證由它處理）
   │
Termux 裡的 cloudflared（同一支手機）
   │ http://127.0.0.1:47323
Vertex 的 ConnectorServer（只聽本機）→ RemoteControl → McpServerCore（工具跟電腦版一樣）
```
- App 不碰 HTTPS 憑證，也不開對外的埠：只聽 127.0.0.1，外面只能經過使用者自己開的通道進來。
- 工具、參數檢查、確認框、通知、紀錄都沿用 `RemoteControl`（對方編號 `RemoteControl.CONNECTOR`，名稱「Claude（連接器）」）。
- `tools/call` 用 SSE 回應：先回標頭、每 15 秒送一行 `: keepalive`，做完再送結果。確認框最多等 2 分鐘、`run_task` 可能好幾分鐘，Cloudflare 對「100 秒沒回標頭」會直接斷線（524）。
- 例外：Cloudflare 快速通道（`*.trycloudflare.com`）官方說明不支援 SSE，所以從這種網址來的請求一律回普通 JSON。代價是超過 100 秒的工具呼叫（例如確認框放著不按、很長的 `run_task`）會被斷線；一般讀畫面、點擊都很快，不受影響。

## 驗證（為什麼要 OAuth）
網址是公開的，任何人知道就能連；能點螢幕、能叫整個任務的端點不能沒有驗證。Claude 自訂連接器支援的方式：OAuth（DCR／CIMD）、固定標頭（Beta，只給部分組織的擁有者）、不驗證。所以用 OAuth：
1. **動態註冊**（`/register`，RFC 7591）只收 Claude 的回呼網址：`https://claude.ai/api/mcp/auth_callback`、`https://claude.com/api/mcp/auth_callback`、Claude Code 的 `http://localhost:任意埠/callback`／`http://127.0.0.1:任意埠/callback`。別人的網站拿不到授權碼。
2. **授權頁要輸入手機通知上的 6 位數驗證碼**：只有拿著這支手機的人看得到。網頁上不會出現驗證碼。每筆請求最多錯 5 次，一小時總共錯 20 次就鎖住（重開開關解鎖）；10 分鐘內最多 10 筆連線請求（每筆都會跳通知，免得被洗版）。
3. 一定要 PKCE S256；授權碼 5 分鐘、只能用一次；存取權杖 1 小時；更新權杖 30 天、每次換新。只存 SHA-256 雜湊。
4. 開關預設關，關著時 `/mcp` 與 `/authorize` 回 503。設定頁有「撤銷所有連線」。
5. 授權頁不能被嵌入（`X-Frame-Options: DENY`、CSP `frame-ancestors 'none'`）；`/mcp` 有 `Origin` 的話只收 claude.ai／claude.com／自己的網址。

取捨：比「網址裡藏一串密碼」多一步（第一次連線要輸入驗證碼），但網址外流也沒用，Claude 那邊也會自動換新權杖。

## 端點
| 路徑 | 用途 |
|---|---|
| `POST /mcp` | MCP（JSON-RPC，一次一則；不支援批次）。沒權杖回 401＋`WWW-Authenticate: Bearer resource_metadata=…` |
| `GET /.well-known/oauth-protected-resource[/mcp]` | RFC 9728，`resource`＝`https://<Host>/mcp` |
| `GET /.well-known/oauth-authorization-server` | RFC 8414 |
| `POST /register` | 動態註冊 |
| `GET/POST /authorize` | 授權頁（輸入驗證碼） |
| `POST /token` | 授權碼換權杖、更新權杖 |

公開網址取自通道送來的 `Host` 標頭（`https://` 加上它）；`localhost`／`127.0.0.1` 用 `http://`，方便在手機上直接測。

## 通道怎麼選
| 方式 | 網址 | 備註 |
|---|---|---|
| Cloudflare 快速通道 | 每次重開都換（`*.trycloudflare.com`） | 免帳號，Termux `pkg install cloudflared` 就有，最適合先測。換網址就要在 Claude 重新加連接器；不支援 SSE（見上），沒有穩定性保證 |
| Cloudflare 具名通道 | 固定 | 要一個放在 Cloudflare 的網域（要買） |
| ngrok | 固定（免費送一個網域） | Termux 沒有套件，要自己下載 arm64 版；免費版用瀏覽器開授權頁時會先跳一頁警告，按「Visit Site」 |
| Tailscale Funnel | 固定 | Android 版 Tailscale App 不確定能不能開 Funnel；一般的 Tailscale 網址 Claude 連不到（雲端不在你的網路裡） |

## 使用者步驟（簡短版）
1. Vertex「設定 → 執行任務時」打開「讓 Claude 透過連接器操作這支手機（MCP）」，下面那行要顯示「執行中」。
2. Termux：`pkg install cloudflared`，再 `cloudflared tunnel --url http://127.0.0.1:47323`，記下印出來的 `https://….trycloudflare.com`。
3. Claude「設定 → Plugins（或 Connections）」最底下「新增自訂連接器」，網址填 `https://….trycloudflare.com/mcp`。
4. 按連線 → 開出授權頁 → 手機通知有 6 位數驗證碼 → 輸入 → 允許。

## 限制
- `cloudflared` 印出 `quick tunnel provisioning failed with status 429` 表示 Cloudflare 這次沒發網址（被限流），不是手機的問題：等幾分鐘再試、換 Wi-Fi／行動網路，或改用 ngrok。`~/.cloudflared/` 裡有 `config.yml`／`config.yaml` 時快速通道也不能用，先改名。
- 網址要用 `cloudflared` 印的 `https://….trycloudflare.com` 那一行；同一段訊息裡的 `cloudflare.com` 條款、說明連結不是通道網址。
- Termux 和 cloudflared 要一直開著；手機休眠可能被系統殺掉（可以先 `termux-wake-lock`）。
- 手機重開機後要打開 Vertex 一次，本機伺服器才會再開（跟電腦版遠端操作一樣）。
- 手機正在自動操作時，遠端動作回「忙碌」（共用 `AgentLoop.GATE`）。

## 一鍵公網（要 root）

設定 → 執行任務時 → Claude 連接器 → 「開公網」。第一次會問要不要下載 cloudflared（固定版本 2026.12.0、約 36 MB、核對 SHA-256），之後 App 用 root 執行 `cloudflared tunnel --no-autoupdate --url http://127.0.0.1:47323`，從輸出抓 `https://xxx.trycloudflare.com` 顯示在設定頁和常駐通知，「複製網址」會複製「網址/mcp」。按過一次之後，開連接器就自動開通道；按「關公網」或關掉連接器就收掉。快速通道每次網址都會換，換了要到 Claude 重加連接器。沒有 root 照舊用 Termux。

## 查日誌（read_logs）

連線的 AI 只能選固定的預設，不能下任意 shell 指令；篩選字串在 Java 裡比對，不進 shell。輸出遮蔽金鑰（含使用者的 ngrok 金鑰原文），最多 2 萬字（留最新的）。

| 預設 | 內容 | 需要 root |
|---|---|---|
| overview | 版本、裝置、執行模式、無障礙、通知存取、連接器／通道、手錶傳話狀態 | 否 |
| logcat | Vertex 自己的 logcat（系統只給自己的輸出） | 否 |
| system | 系統 logcat 最近 5000 行裡提到 Vertex 套件名或 Vertex 程序的行（被殺、ANR、權限被擋） | 是 |
| crash | 系統當機緩衝區（只有 Vertex 的） | 否 |
| errors | app_errors.log | 否 |
| connector | 連接器與通道狀態＋transfer.log（連接器、遠端操作、互傳紀錄） | 否 |
| watch | 手錶傳話狀態＋WatchRelay／DuetBg 的錯誤與 logcat | 否 |
| lifecycle | LifeLog（離開／回來、記憶體回收、螢幕開關） | 否 |
| tasks | 最近 1～10 筆任務的每一步 | 否 |

參數：`preset`（必填）、`lines`（10～500，預設 100；tasks 是筆數 1～10，預設 3）、`filter`（選填，最多 100 字）。
