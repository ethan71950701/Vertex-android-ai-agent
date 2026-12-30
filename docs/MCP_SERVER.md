# 讓電腦上的 AI 工具操作手機（MCP 服務）

> 狀態（2026-12-07）：已實作，單元測試與互通測試通過；手機與 Windows 實機未測。

使用者要求（2026-12-07）：「把我們的服務包裝成 MCP 在其他地方用」，先做低階操作（連同讀畫面與整個任務）。

## 怎麼連
```
Claude Desktop／Claude Code（MCP 用戶端）
   │ stdio（一行一則 JSON-RPC）
PhoneAI-MCP.exe（windows-transfer/run_mcp.py → phoneai_transfer/mcp_bridge.py）
   │ 互傳檔案的連線：POST /v1/mcp?size=N，配對過的長期金鑰簽章、本文與回應 AES-GCM 加密
手機 TransferServer → RemoteControl（Android）→ McpServerCore（純 Java：initialize、tools/list、tools/call）
```
- 不另外開 HTTP 埠、不需要公開網址：區網或 Tailscale，跟互傳檔案一樣。claude.ai 網頁版、手機 App 用的遠端連接器（公開 HTTPS＋OAuth）另外做了，見 [`CLAUDE_CONNECTOR.md`](CLAUDE_CONNECTOR.md)。
- 工具清單在手機上；電腦端只轉送。`initialize`／`ping` 電腦端自己回（手機睡著也能先接上）；`tools/list` 成功一次就存在 `%APPDATA%\PhoneAI互傳\mcp_tools_<手機編號>.json`，之後手機連不上時先給這份。
- 電腦端不寫 `config.json`（視窗版可能同時開著）。

## 設定
- 手機：「設定 → 執行任務時 → 讓已配對的電腦遠端操作這支手機（MCP）」，預設關。打開會一起打開互傳檔案，伺服器常駐（通知上有「停止遠端操作」）。
- 電腦：先用電腦版互傳跟手機配對。Claude Desktop 的 `claude_desktop_config.json`：
  ```json
  {"mcpServers": {"vertex-phone": {"command": "C:\\路徑\\PhoneAI-MCP.exe"}}}
  ```
  配對了好幾台時加 `"args": ["--device", "手機名稱"]`。Claude Code：`claude mcp add vertex-phone -- C:\路徑\PhoneAI-MCP.exe`。
- `PhoneAI-MCP.exe` 跟 `PhoneAI.exe` 在同一個 Release（第一次出現在加了它之後的那一版）。`PhoneAI.exe --mcp` 還留著，但它是視窗程式＋單檔，Windows 上被用管線啟動時 stdio 可能接不上，用戶端看到「Connection closed」（2026-12-08 使用者回報）。CI 會用管線送 `initialize` 測兩個 exe，主控台版沒回應就不發布。

## 工具（座標 0～1000）
`screen_read`（前景 App＋元件清單）、`screenshot`（JPEG）、`tap`、`long_press`、`swipe`、`type_text`、`press_key`（back／home／enter）、`open_app`（可加 `background`：開在背景螢幕，使用者看預覽小窗，之後的動作都做在背景螢幕，最後一次呼叫後 2 分鐘自動收掉；要 root）、`close_background`、`list_apps`、`run_task`（交給手機自己的自動操作做完整個任務，用手機上的 API Key）、`list_files`（列共用儲存空間的資料夾）、`read_file`（文字檔回文字，一次 20000 字、用 `offset` 翻頁；圖片回縮圖）。看檔案只能看 /sdcard 裡面，App 私人資料（Android/data、obb）、聊天資料庫與備份、資料庫／金鑰／密碼庫檔案不給看；同一個對方第一次看檔案會在手機上問。要「所有檔案存取」權限。

動檔案（2026-12-30，`PhoneFileOps`；預設關）：`find_files`（用檔名找，唯讀、預設開）、`move_file`（搬移、改名）、`copy_file`（最多 2000 個檔案、2 GB）、`create_folder`、`write_file`（只建新檔）、`append_file`（接在已有的檔案後面）、`overwrite_file`（換掉內容）（UTF-8，一次 60000 字；分成三個，平台上才能各自開關）、`delete_file`。
- 範圍跟看檔案一樣（只有 /sdcard，敏感檔不碰），另外整個 `Android/` 不能動，DCIM、Download 這類系統資料夾本身不能搬走或刪掉（裡面的可以）。
- 從不蓋掉已有的檔案。刪除和 `overwrite_file` 都是把舊的搬到 `/sdcard/Vertex_Trash/時間/原本的路徑`，只有使用者自己能清空。
- 先算好目的地（`plan`）再在手機上問：刪除、`overwrite_file` 每次都問；搬移、改名不問（使用者 2026-12-30 要的；搬進 `Vertex_Trash` 等於刪除，照樣問）；其他可選「不再問」10 分鐘，跟看檔案的同意分開。

每個工具一個開關（`McpToolSet`、`McpToolsActivity`）：「設定 → 執行任務時 → 遠端 AI 能用的功能」，電腦和 Claude 連接器共用，偏好鍵 `mcp_tool_<名稱>`。關掉的工具不列進 `tools/list`，叫了也會被擋。`close_background` 跟著 `open_app`；`send_to_watch` 看「擴展」頁。`run_task` 是手機自己的 AI 在操作，不受 `tap` 等開關限制。標記：`readOnlyHint`／`destructiveHint` 照實際行為標，平台會照它分組。加新工具要一起加進 `McpToolSet`（`McpToolSetTest` 會查）。

哪一支手機（2026-12-30，使用者：「他不知道哪一台手機」）：`RemoteControl.phone` ＝互傳檔案的裝置名稱（沒取過就用系統的裝置名稱）＋廠牌型號，加在 `initialize` 的說明與 `serverInfo.title`、每個工具描述最前面、每次 `tools/call` 結果最後（`[Phone: …]`）。三處都加，因為平台不一定會把說明給 AI 看，也不一定會重抓清單。

終端命令（2026-12-30，`TermuxRun`；預設關）：`run_termux`（`command` 最多 2000 字、`timeout_s` 1～600，預設 60）。走 Termux 官方 RUN_COMMAND 介面（`com.termux.app.RunCommandService`，結果用 PendingIntent 送回），以 Termux 自己的身分跑 `timeout … bash -c`。
- 終端分成三個工具（使用者 2026-12-30 選的，平台上才能各自開關），`ShellRun` 做另外兩個：`run_adb`（adb 身分，優先走 Shizuku，沒有就用 root 降成 uid 2000；執行前核對身分，讀不到 API Key）、`run_root`（root，讀得到 API Key；輸出裡剛好出現的金鑰原文會遮住，但擋不住刻意換編碼）。都預設關，確認規則跟 `run_termux` 一樣。
- `run_adb`／`run_root` 能模擬點擊、`run_root` 能改偏好設定，等於不受其他開關限制（畫面上有寫）；「遠端 AI 能用的功能」那一頁開著時不執行。
- 每次都顯示完整命令問使用者，沒有 10 分鐘「不再問」，但總開關「不再詢問」開著就直接執行；含看不見或會改變顯示順序的字元就拒絕。
- 需要：Termux 0.109 以上、`com.termux.permission.RUN_COMMAND`、`~/.termux/termux.properties` 的 `allow-external-apps=true`（畫面上「設定 Termux」有步驟）。
- Cloudflare 快速通道 100 秒就斷線，等確認加執行超過這個時間會拿不到結果；長命令用 ngrok。

沒有專門的工具：API Key、Vertex 的設定（但打開 `run_root` 就碰得到）。

## 安全
1. 開關預設關；關著 `/v1/mcp` 回 403。只有配對過的電腦連得進來。
2. 每個遠端動作都記進互傳紀錄，並跳「某某正在遠端操作」通知（一分鐘沒動作自動消失），上面有「停止遠端操作」：關掉開關、停掉遠端叫的任務。
3. 手機上確認（沒回應＝不同意，最多等 2 分鐘）：
   - 前景是受保護的 App（銀行、支付、密碼管理、使用者標記的）或登入頁（有密碼框）：讀畫面或操作前先問（可選「不再問」，對這台電腦有效 10 分鐘）。
   - `tap`／`long_press` 點到的元件（`ElementList.at` 由上層視窗往下找座標上最小的可點元件）是敏感操作（付款、傳送、刪除、安裝…）：每次都問。判斷在 `SensitiveGate`（純 Java，`SensitiveGateTest`）：名詞和狀態（待刪除、已安裝、安裝檔案）、輸入框、清單裡的檔案不算；元件裡任何一段文字剛好就是一個動作（「刪除」「永久刪除」）一定算；分不出來就問。`screen_read` 的 sensitive 標記用同一套判斷。判斷前先 `ElementList.fresh()` 丟掉無障礙快取，清單重新整理後才不會拿到上一個項目的文字。
   - 輸入框有字時 `press_key enter`（可能送出訊息）：問（可選 10 分鐘不再問）。
   - `open_app` 開受保護的 App：問。
   - `run_task` 照自動操作原本的規則問。
   - 「不再詢問」（`mcp_never_ask`，預設關，在「遠端 AI 能用的功能」最上面）：打開後以上除了 `run_task` 都不問（包括 `run_termux`，使用者 2026-12-30 選的），改檔案也不問；`screen_read` 的標記會改成提醒 Claude 手機不會問。只有使用者能打開：那一頁在哪個螢幕上開著，`AgentLoop.execute` 就不在那個螢幕執行任何觸控和打字（遠端、`run_task`、手機自己的 AI 都一樣），打開時的對話框也擋掉剛注入的觸控。擋掉的檔案、連接器登入、App 自己的「背景螢幕不開銀行 App」不受影響。
4. 跟手機上的自動操作共用同一道門（`AgentLoop.GATE`）：手機正在自動操作時遠端動作回「忙碌」。
5. 參數檢查在 `McpServerCore.checkArgs`（座標範圍、按鍵白名單、文字長度），不合法的不會送到執行函式。

## 限制
- 手機重開機後要打開 App 一次，伺服器才會再開起來。
- 低階動作沒有「任務」可以比對，所以敏感操作一律問（自動操作裡任務本身提到的字不會問）。
- 沒有文字也沒有描述的圖示按鈕（例如只有圖案的傳送鈕）認不出來，不會問。
- 視窗版 `PhoneAI.exe --mcp`：`mcp_bridge._std_streams` 在 `sys.stdin` 是 None 時直接拿 Windows 標準輸入輸出代碼，但單檔視窗版的子行程可能根本沒拿到管線；請用 `PhoneAI-MCP.exe`。
