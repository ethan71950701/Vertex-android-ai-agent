# Vertex 通知信：在 Google Cloud 建立 OAuth 用戶端

「Vertex 通知信」（`VertexMailer.apk`）用 Google OAuth 寄信，只授權「寄信」（`gmail.send`），讀不了信箱。
Google 不允許 App 內建共用的 Client ID，所以每個人要在自己的 Google Cloud 建一個（免費，一次性，約 10 分鐘）。**用寄信的那個專用帳號登入 Google Cloud。**

1. 打開 <https://console.cloud.google.com/>，用寄信帳號登入，同意服務條款。
2. 上方專案選單 → 「新增專案」→ 名稱 `Vertex Mailer` → 建立，並確認已切換到這個專案。
3. 左側選單「API 和服務」→「程式庫」→ 搜尋 `Gmail API` → 「啟用」。
4. 「API 和服務」→「OAuth 同意畫面」（新版叫「Google Auth Platform」）→ 開始設定：
   - 應用程式名稱 `Vertex Mailer`，使用者支援電子郵件選寄信帳號。
   - 對象選「外部」，聯絡資訊填寄信帳號，同意政策，建立。
5. 在同一處的「資料存取」→ 新增範圍 → 勾 `.../auth/gmail.send`（寄信）→ 儲存。
6. 在「目標對象」（Audience）→ **發布應用程式**（把狀態從「測試中」改成「正式版」）。
   - 停在「測試中」的話，授權每 7 天失效一次，要重新登入。
   - 正式版沒經 Google 審核，登入時會看到「Google 尚未驗證這個應用程式」，點「進階」→「前往 Vertex Mailer（不安全）」即可；這是你自己的專案，只有你自己用。
7. 「用戶端」（Clients）→「建立用戶端」→ 應用程式類型選 **桌面應用程式**（Desktop app）→ 名稱隨意 → 建立。
8. 畫面會顯示「用戶端 ID」與「用戶端密鑰」，複製起來。

回到 Vertex 通知信：貼上 Client ID 與 Client Secret、填收件信箱 → 按「2. 用 Google 登入」→ 瀏覽器裡用寄信帳號登入並按「允許」→ 回 App 按「3. 寄一封測試信」→ 成功後按「4. 開啟並儲存」。

注意：
- Client Secret 與長期授權（refresh token）只存在 App 私有資料夾；不要貼到聊天或公開的地方。
- 要撤銷：<https://myaccount.google.com/permissions> 移除 Vertex Mailer 即可。
- 登入失敗常見原因：用戶端類型不是「桌面應用程式」、Gmail API 沒啟用、同意畫面還在「測試中」且登入的帳號沒被加為測試使用者。
