# PhoneAI 互傳檔案（Windows 版）

與手機版 App 的「互傳檔案」互通，協定與加密格式相同（見 `docs/FILE_TRANSFER.md`）。

## 執行（開發用）
```
pip install -r requirements.txt
python run_app.py
```

## 測試
```
python -m unittest discover -s tests -v
```
`tests/test_interop.py` 會用 `javac` 編譯手機版的 Java 程式碼，跟 Python 雙向互通測試；沒有 javac 會跳過。

## 打包成 .exe
GitHub Actions 的 `.github/workflows/android.yml`（`windows` job）會在 Windows 機器上打包，產物是 `PhoneAI互傳.exe`；發布時改名成 `PhoneAI.exe`，跟手機 APK 放在同一個 Release。

## 讓 AI 工具操作手機（MCP）
手機先打開「設定 → 執行任務時 → 讓已配對的電腦遠端操作這支手機」，電腦跟手機配對好之後，在 Claude Desktop 的設定檔加：
```json
{"mcpServers": {"vertex-phone": {"command": "C:\\路徑\\PhoneAI-MCP.exe"}}}
```
Claude Code：`claude mcp add vertex-phone -- C:\路徑\PhoneAI-MCP.exe`。`PhoneAI-MCP.exe` 跟 `PhoneAI.exe` 放在同一個 Release；它是主控台程式（`run_mcp.py`），視窗版 `PhoneAI.exe --mcp` 被 MCP 用戶端用管線啟動時可能接不上 stdio（Connection closed）。
配對了好幾台就加 `"--device", "手機名稱"`。詳細見 `docs/MCP_SERVER.md`。

## 資料位置
- 設定、已配對裝置與金鑰：`%APPDATA%\PhoneAI互傳\config.json`（只存在這台電腦）
- 收到的檔案：`下載\PhoneAI`
