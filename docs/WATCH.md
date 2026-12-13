# 手錶傳話（Vertex 手錶）

在 Galaxy Watch（Wear OS 4 以上）上講一句話，手機上的 Vertex 把它送進 Claude Duet，Claude 的回覆再顯示在手錶上。

## 怎麼運作
1. 手錶 `wear` 模組的 `AskActivity`：打開（或長按 Home 鍵叫出）就開始語音辨識，文字用 Wear OS Data Layer 的 `MessageClient` 傳給手機，路徑 `/vertex/ask`。
2. 手機 `WatchRelay`（`WearableListenerService`）收到後：
   - 有 root 和無障礙服務、背景螢幕沒被 AI 任務佔用時（`DuetBg`）：建立 root 背景螢幕，用「分享文字」（`ACTION_SEND` text/plain）在上面打開 Claude Duet，送出後每秒讀一次畫面，我們那句話之後的新文字連續 5 秒不變（而且沒有「停止」鈕）就當作 Claude 的回覆，用 `/vertex/reply` 傳回手錶，最後收掉背景螢幕。你的手機畫面不會動，Claude Duet 開在前面不發通知也沒關係；
   - 不行才找 Claude Duet（`com.anthropic.aibo`）的通知上有沒有「回覆」按鈕（RemoteInput），有就直接用它送出，手機鎖著也能送；
   - 沒有就用 Vertex 的無障礙服務打開 Claude Duet、填進輸入框、按送出（手機要解鎖）。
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
見 Release 說明或使用者教學：手錶開「開發人員選項 → ADB 偵錯、無線偵錯」，手機上用 Termux 的 adb 配對後 `adb install VertexWatch.apk`。
