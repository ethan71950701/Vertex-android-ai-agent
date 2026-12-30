package com.phoneai.overlay;

import java.util.HashSet;
import java.util.Set;
import java.util.function.BiPredicate;

/**
 * 遠端 AI（Claude 連接器、已配對電腦的 MCP）能用哪些工具：每個工具一個開關，兩種連線共用。
 * 關掉的工具不會列給 AI，硬叫也會被擋。會改檔案的和終端命令預設關。純 Java（開關值從外面傳進來），畫面是 McpToolsActivity。
 * title／summary 存中文原文，顯示時才 L.t。send_to_watch 跟著「擴展」頁的手錶傳話走，不在這裡。
 */
final class McpToolSet {
    private McpToolSet() { }

    static final class Item {
        final String name, icon, title, summary; final boolean def;
        Item(String name, String icon, String title, String summary, boolean def) {
            this.name = name; this.icon = icon; this.title = title; this.summary = summary; this.def = def;
        }
        String pref() { return "mcp_tool_" + name; }
    }

    static final class Group {
        final String title; final Item[] items;
        Group(String title, Item... items) { this.title = title; this.items = items; }
    }

    static final Group[] GROUPS = {
        new Group("改檔案（預設關）",
            new Item("move_file", "transfer", "移動、改名", "把檔案或資料夾搬到別的位置，或改名字。不會蓋掉已有的檔案，做之前不會再問", false),
            new Item("copy_file", "list", "複製", "複製檔案或資料夾，一次最多 2000 個檔案、2 GB", false),
            new Item("create_folder", "list", "建立資料夾", "建立新的資料夾", false),
            new Item("write_file", "note", "新增文字檔", "只能建立新檔案，不會動到已有的", false),
            new Item("append_file", "note", "接在文字檔後面寫", "在已有的文字檔最後面加內容，原本的內容不變", false),
            new Item("overwrite_file", "note", "換掉文字檔內容", "換掉整個檔案的內容。每次都問，舊的會放進 Vertex_Trash", false),
            new Item("delete_file", "shield", "刪除（移到垃圾桶）", "每次都問。只會移到內部儲存空間的 Vertex_Trash 資料夾，要真的刪掉得自己清空", false)),
        new Group("終端命令（預設關）",
            new Item("run_termux", "monitor", "在 Termux 執行命令", "讓 AI 在 Termux 跑命令並看結果。每一條都會先把完整命令顯示給你，按「是」才執行；開了「不再詢問」就直接執行", false),
            new Item("run_adb", "monitor", "用 ADB 權限執行命令", "能改系統設定、管理 App，也能模擬點擊，等於不受下面幾個開關限制。讀不到 API Key。要 Shizuku 或 root", false),
            new Item("run_root", "shield", "用 root 執行命令", "最危險：能改掉或弄壞任何東西，也讀得到 Vertex 存的 API Key 和其他 App 的資料，還能改這一頁的開關。只在需要時打開", false)),
        new Group("看檔案",
            new Item("list_files", "list", "列出資料夾", "看資料夾裡有哪些檔案", true),
            new Item("find_files", "search", "找檔案", "用檔名找檔案", true),
            new Item("read_file", "note", "讀檔案", "讀文字檔和圖片的內容", true)),
        new Group("看手機",
            new Item("screen_read", "monitor", "讀畫面文字", "讀目前畫面上的文字和按鈕", true),
            new Item("screenshot", "monitor", "截圖", "拍下目前的畫面", true),
            new Item("list_apps", "list", "列出 App", "看手機裝了哪些 App", true),
            new Item("read_logs", "note", "讀 Vertex 日誌", "出問題時查 Vertex 自己的紀錄", true)),
        new Group("操作手機",
            new Item("tap", "check_circle", "點擊", "點畫面上的位置", true),
            new Item("long_press", "check_circle", "長按", "長按畫面上的位置", true),
            new Item("swipe", "wave", "滑動", "滑動或捲動畫面", true),
            new Item("type_text", "note", "輸入文字", "在輸入框打字", true),
            new Item("press_key", "power", "按鍵", "返回、主畫面、Enter", true),
            new Item("open_app", "window", "開 App", "打開 App，包含在背景螢幕開", true),
            new Item("run_task", "sparkle", "做整個任務", "交給手機自己的 AI 一次做完。它會自己點擊和打字，不受上面幾個開關限制", true)),
    };

    /** 關掉的工具名稱。get＝讀開關值（key、預設值）。 */
    static Set<String> off(BiPredicate<String, Boolean> get) {
        Set<String> s = new HashSet<>();
        for (Group g : GROUPS) for (Item i : g.items) if (!get.test(i.pref(), i.def)) s.add(i.name);
        if (s.contains("open_app")) s.add("close_background");   // 背景螢幕只有 open_app 開得起來
        return s;
    }

    static int count() {
        int n = 0;
        for (Group g : GROUPS) n += g.items.length;
        return n;
    }
}
