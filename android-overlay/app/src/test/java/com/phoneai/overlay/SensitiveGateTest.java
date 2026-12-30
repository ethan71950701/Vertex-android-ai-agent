package com.phoneai.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;

import org.junit.Test;

/** 遠端點擊的敏感判斷：檔案與資料夾不問，真的付款、傳送、刪除、安裝一定問。 */
public class SensitiveGateTest {
    private static SensitiveGate.Target t(String label, String... inner) {
        SensitiveGate.Target t = new SensitiveGate.Target();
        t.label = label;
        t.texts.add(label);
        t.texts.addAll(Arrays.asList(inner));
        return t;
    }

    private static SensitiveGate.Target row(String label, String... inner) {
        SensitiveGate.Target t = t(label, inner);
        t.inList = true;
        return t;
    }

    private static SensitiveGate.Target fileRow(String label, String... inner) {
        SensitiveGate.Target t = row(label, inner);
        t.fileApp = true;
        return t;
    }

    @Test public void foldersAndFilesDoNotAsk() {
        assertNull(SensitiveGate.judge(t("待刪除")));                                   // 路徑列、標題
        assertNull(SensitiveGate.judge(fileRow("待刪除", "3 個項目", "12月30日 11:38")));
        assertNull(SensitiveGate.judge(t("安裝檔案")));                                 // 「我的檔案」的分類
        assertNull(SensitiveGate.judge(t("安裝檔案, 12")));
        assertNull(SensitiveGate.judge(fileRow("安裝檔案, example-v2.0.apk")));         // 檔案列的無障礙描述：類型＋檔名
        assertNull(SensitiveGate.judge(row("安裝檔案, example-v2.0.apk", "example-v2.0.apk", "42 MB")));
        assertNull(SensitiveGate.judge(fileRow("刪除的照片", "8 個項目", "2026/12/1")));
        assertNull(SensitiveGate.judge(fileRow("付款收據.pdf", "1.2 MB")));
        assertNull(SensitiveGate.judge(row("2026付款收據.pdf")));
        assertNull(SensitiveGate.judge(row("send_log.txt")));
        assertNull(SensitiveGate.judge(t("最近刪除")));
        assertNull(SensitiveGate.judge(t("Recently deleted")));
        assertNull(SensitiveGate.judge(t("Installation files")));
        assertNull(SensitiveGate.judge(t("下載")));
    }

    @Test public void inputBoxesDoNotAsk() {
        SensitiveGate.Target t = t("刪除");
        t.editable = true;
        assertNull(SensitiveGate.judge(t));
        t = t("待刪除");
        t.editable = true;
        assertNull(SensitiveGate.judge(t));
    }

    @Test public void realActionsAlwaysAsk() {
        for (String s : new String[]{"刪除", "删除", "永久刪除", "全部刪除", "刪除 3 個項目", "刪除檔案", "確定刪除？", "安裝", "解除安裝", "付款", "確認付款", "付款 NT$300", "立即購買",
                "轉帳", "傳送", "傳送訊息", "確認訂單", "Delete", "Delete permanently", "Send", "Send message", "Install", "Uninstall", "Pay now", "Buy now", "Pay $5.00", "Checkout"}) {
            assertNotNull(s, SensitiveGate.judge(t(s)));
            assertNotNull(s + "（清單）", SensitiveGate.judge(row(s)));                    // 「更多」選單也是清單
            assertNotNull(s + "（檔案 App）", SensitiveGate.judge(fileRow(s, "12月30日")));
        }
    }

    @Test public void unclearLabelsStillAsk() {
        for (String s : new String[]{"從裝置刪除", "Delete from device", "傳送給小明", "使用信用卡支付", "Pay with PayPal", "Confirm payment", "我已付款", "確認已付款", "已付款", "未傳送",
                "刪除已安裝的應用程式", "安裝檔案管理員", "刪除安裝檔案", "已選取 3 項, 刪除", "刪除「待刪除」", "send_button"}) {
            assertNotNull(s, SensitiveGate.judge(t(s)));
            assertNotNull(s + "（清單）", SensitiveGate.judge(row(s)));
        }
        assertNotNull(SensitiveGate.judge(fileRow("從裝置刪除")));                        // 檔案 App 的選單：沒有大小、日期，不當成檔案
        assertNotNull(SensitiveGate.judge(row("Send invoice.pdf")));                      // 分享選單可能長這樣
        assertNotNull(SensitiveGate.judge(row("刪除report.pdf")));
        assertNotNull(SensitiveGate.judge(row("刪除的照片", "8 個項目")));                 // 不是檔案 App：分不出來就問
        assertNotNull(SensitiveGate.judge(t("付款收據.pdf")));
    }

    /** 清單重新整理後描述還是舊的：描述看起來沒事，但實際顯示的是敏感動作，也要問。 */
    @Test public void staleDescriptionCannotHideAnAction() {
        assertEquals("刪除", SensitiveGate.judge(fileRow("安裝檔案, example.apk", "刪除")));
        assertEquals("付款", SensitiveGate.judge(t("下一步", "NT$300", "付款")));
        assertNull(SensitiveGate.judge(fileRow("安裝檔案, old.apk", "new.zip", "3 MB")));   // 反過來：舊描述不會讓檔案變成要問
    }

    @Test public void statusTextIsNotAButton() {
        assertNull(SensitiveGate.judge(row("謝小明, 17分鐘前傳送")));
        assertNotNull(SensitiveGate.judge(row("謝小明, 17分鐘前傳送", "傳送")));
    }

    @Test public void plainTextCheckIgnoresNouns() {
        assertFalse(AgentLoop.isSensitiveLabel("待刪除"));
        assertFalse(AgentLoop.isSensitiveLabel("安裝檔案, example.apk"));
        assertTrue(AgentLoop.isSensitiveLabel("刪除"));
        assertTrue(AgentLoop.isSensitiveLabel("Install"));
        assertFalse(AgentLoop.isSensitiveLabel(""));
        assertFalse(AgentLoop.isSensitiveLabel(null));
    }

    @Test public void agentStillChecksLabelsAgainstTheTask() throws Exception {
        assertNull(AgentLoop.sensitiveLabel(new org.json.JSONObject().put("label", "待刪除"), "打開下載裡的資料夾"));
        assertEquals("刪除", AgentLoop.sensitiveLabel(new org.json.JSONObject().put("label", "刪除"), "打開下載裡的資料夾"));
        assertNull(AgentLoop.sensitiveLabel(new org.json.JSONObject().put("label", "刪除"), "刪除那張照片"));
    }

    /** 「遠端 AI 能用的功能」那一頁開著時，遠端和手機自己的 AI 都不能在上面點擊、打字。 */
    @Test public void userOnlyPageRefusesTouches() {
        for (String a : new String[]{"tap", "double_tap", "longpress", "swipe", "drag", "drag_start", "drag_end", "multitouch", "scroll", "enter", "type", ""}) assertTrue(a, RemoteGuard.touches(a));
        for (String a : new String[]{"back", "home", "open", "close_background", "wait"}) assertFalse(a, RemoteGuard.touches(a));
    }
}
