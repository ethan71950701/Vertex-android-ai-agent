# 手錶傳話（Vertex 手錶）

在 Galaxy Watch（Wear OS 4 以上）上講一句話，手機上的 Vertex 把它送進 Claude Duet，Claude 的回覆再顯示在手錶上。

**這是擴展，預設沒有開。** 到「功能 → 擴展」按「下載並開啟」（`WatchExt`）：有 root 時先請 Google Play 服務下載中文文字辨識模型，再從最新的 GitHub Release 抓 `VertexWatch.apk`（核對 SHA256SUMS）存到「下載/PhoneAI」。按「移除」會停用 `WatchRelay` 並刪掉下載的檔案；手錶上的 App 要自己移除。

## 怎麼運作
1. 手錶 `wear` 模組的 `AskActivity`：打開（或長按 Home 鍵叫出）就開始語音辨識，文字用 Wear OS Data Layer 的 `MessageClient` 傳給手機，路徑 `/vertex/ask`。
2. 手機 `WatchRelay`（`WearableListenerService`）收到後：
   - 有 root 和無障礙服務、背景螢幕沒被 AI 任務佔用時（`DuetBg`）：用「分享文字」（`ACTION_SEND` text/plain）打開 Claude Duet。分享進去的字不會進輸入框，而是輸入框上方一張「從其他應用程式分享」的卡片，直接按送出箭頭（找不到文字標籤就按麥克風右邊那顆）。你正開著 Claude Duet 就在主螢幕上送；不然先 `am force-stop` Claude Duet（它本來開在主螢幕的話，系統會把整個 App 拉回主螢幕，不會在背景螢幕另開），再在 root 背景螢幕上打開。送出後每秒讀一次畫面，我們那句話之後的新文字連續 5 秒不變（而且沒有「停止」鈕）就當作 Claude 的回覆，用 `/vertex/reply` 傳回手錶，最後收掉背景螢幕；
   - 不行才找 Claude Duet（`com.anthropic.aibo`）的通知上有沒有「回覆」按鈕（RemoteInput），有就直接用它送出，手機鎖著也能送；
   - 結果用 `/vertex/ack` 回報給手錶。
3. 手錶問過之後 30 分鐘內，Claude Duet 的新通知（Claude 的回覆）會經 `NotifListener` → `/vertex/reply` 轉給手錶；手錶畫面沒開著就發一則手錶通知。

Data Layer 只讓「同一個套件名稱、同一把簽名金鑰」的手機 App 和手錶 App 互傳，所以手錶 App 的 applicationId 也是 `com.phoneai.overlay`，由 CI 用同一把金鑰簽名。

## 長按 Home 鍵叫出
手錶 App 宣告了 `VoiceInteractionService` 和 `ACTION_ASSIST`，可以選成手錶的預設數位助理：
1. 手錶「設定 → 應用程式 → 選擇預設應用程式 → 數位助理應用程式」選 Vertex。
2. 「設定 → 進階功能 → 自訂按鍵 → Home 鍵 → 按住」選「助理」（各版本 One UI Watch 的字可能略有不同）。
3. 長按 Home 鍵；第一次如果跳出選單，選 Vertex 再選「一律」。
不想改長按的話，「按兩下 Home 鍵」可以直接選 Vertex。

## 安裝到手錶（adb over Wi-Fi）
「功能 → 擴展 → 怎麼裝到手錶」有步驟：手錶開「開發人員選項 → ADB 偵錯、無線偵錯」，手機上用 Termux 的 adb 配對後 `adb install -r /sdcard/Download/PhoneAI/VertexWatch.apk`。手錶 App 不會跟著 Vertex 自動更新。

## 手錶上的紀錄
每次打開（或長按叫出）只留這次的對話；上一句還在等回覆（3 分鐘內）就先留著。點 Claude 回覆的通知打開不會清。
