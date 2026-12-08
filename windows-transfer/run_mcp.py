"""MCP 服務專用的入口，打包成「主控台程式」PhoneAI-MCP.exe（CI 用 --console）。

為什麼另外一個 exe：PhoneAI.exe 是視窗程式（--windowed）＋單檔（--onefile），Windows 上被 Claude Code／Claude Desktop
用管線（pipe）啟動時，標準輸入輸出不一定能接到真正執行 Python 的子行程，用戶端就看到「Connection closed」。
主控台程式的 stdin／stdout 一定接得上；被 MCP 用戶端從背景啟動時也不會跳出黑色視窗。

用法：PhoneAI-MCP.exe [--device 手機名稱]（多帶一個 --mcp 也可以，會忽略）
"""
import sys

if __name__ == "__main__":
    from phoneai_transfer import mcp_bridge
    mcp_bridge.main([a for a in sys.argv[1:] if a != "--mcp"])
