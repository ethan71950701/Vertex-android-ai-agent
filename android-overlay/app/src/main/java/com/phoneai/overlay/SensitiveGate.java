package com.phoneai.overlay;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 遠端要點的元件是不是敏感操作（付款、傳送、刪除、安裝…）。純 Java，可單元測試；元件資料由 ElementList 讀好傳進來。
 * 以前只看「名稱裡有沒有這個字」：資料夾「待刪除」、分類「安裝檔案」、輸入框裡的字都會跳確認。現在另外看：
 * ① 這個字是不是名詞或狀態的一部分（待刪除、已安裝、安裝檔案） ② 點的是輸入框，還是清單裡的一個檔案。
 * 分不出來就當敏感（寧可多問）；文字剛好就是一個動作（「刪除」「永久刪除」「刪除 3 個項目」）的，在哪裡都問。
 */
final class SensitiveGate {
    private SensitiveGate() { }

    static final String[] WORDS = {"付款", "支付", "轉帳", "转账", "匯款", "汇款", "購買", "购买", "下單", "下单", "訂購", "刪除", "删除",
            "清除全部", "安裝", "安装", "訂閱", "订阅", "傳送", "发送", "發送", "確認訂單",
            "pay", "buy", "purchase", "send", "delete", "install", "subscribe", "transfer", "remove all", "checkout"};

    /** 一個元件給判斷用的資料。 */
    static final class Target {
        String label = "";                                   // 顯示用的名稱（可能截短）；自己沒有文字時是裡面第一個文字
        final List<String> texts = new ArrayList<>();        // 自己的文字、無障礙描述、裡面不能單獨點的文字
        boolean editable;                                    // 輸入框
        boolean inList;                                      // 在清單或格狀清單裡
        boolean fileApp;                                     // 前景是檔案管理 App
    }

    private static final Set<String> FILE_APPS = new HashSet<>(Arrays.asList("com.sec.android.app.myfiles", "com.google.android.apps.nbu.files",
            "com.google.android.documentsui", "com.android.documentsui", "bin.mt.plus", "bin.mt.plus.canary"));

    static boolean isFileApp(String pkg) { return pkg != null && FILE_APPS.contains(pkg); }

    private static final Pattern SPLIT = Pattern.compile("[,，、;；|·•\\n:：>›/\\\\「」『』“”\"()（）\\[\\]]+");
    /** 狀態，不是動作：待刪除、最近刪除、已安裝…（要在這一段的開頭；「確認已…」不算）。付款和傳送不放：「已付款」「未傳送」有時是真的按鈕。 */
    private static final Pattern STATE = Pattern.compile("^(待|已|未|最近)(刪除|删除|安裝|安装)");
    private static final Pattern STATE_EN = Pattern.compile("(?<![a-z])(recently deleted|deleted|installed)(?![a-z])");
    /** 名詞：安裝檔案、安裝檔、安裝包（後面還接著字的不算，例如「安裝檔案管理員」）。 */
    private static final Pattern NOUN = Pattern.compile("(安裝|安装)(檔案|文件|檔|包)(?![\\p{IsHan}A-Za-z])");
    private static final Pattern NOUN_EN = Pattern.compile("(?<![a-z])installation files?(?![a-z])");
    private static final Pattern FILE_NAME = Pattern.compile("(?i).+\\.(apks?|xapk|apkm|zip|rar|7z|tar|gz|pdf|docx?|xlsx?|pptx?|txt|log|csv|json|xml|html?|md|jpe?g|png|gif|webp|heic|bmp|svg"
            + "|mp4|mkv|mov|avi|webm|mp3|m4a|wav|flac|ogg|opus|epub|iso|img|bin|exe|msi|bat|db|bak|tmp|ttf|psd|srt)$");
    /** 檔案列上的大小、項目數、日期。 */
    private static final Pattern FILE_INFO = Pattern.compile("(?i)^(\\d+([.,]\\d+)?\\s*(b|kb|mb|gb|tb|位元組|字节)|\\d+\\s*(個|个)?\\s*(項目|项目|檔案|文件|資料夾|文件夹|項|项|items?|files?|folders?)"
            + "|(\\d{4}\\s*[年./-]\\s*)?\\d{1,2}\\s*[月./-]\\s*\\d{1,2}\\s*日?.*|[a-z]{3,9}\\.? \\d{1,2}.*)$");
    private static final Pattern FILLER = Pattern.compile("確認|确认|確定|确定|立即|立刻|馬上|马上|現在|现在|全部|永久|直接|一鍵|解除|移除|選取的|选取的|所選|所选|項目|项目|檔案|文件|資料夾|文件夹|訊息|消息|信息|按鈕|按钮|並|并|和|及|與|与|項|项|個|个|元|此|這|这"
            + "|(?<![a-z])(now|confirm|all|permanently|yes|ok|and|items?|files?|folders?|messages?|selected|forever|button|btn|this|the|un|re|nt|usd|twd|hkd|rmb)(?![a-z])");
    private static final Pattern REST = Pattern.compile("[\\s\\d\\p{Punct}\\p{S}？！。．…～－–—]+");

    /** 拿掉「名詞或狀態」裡的敏感字，剩下的才拿去比對。 */
    static String strip(String text) {
        if (text == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String s : segments(text)) sb.append(stripSegment(s)).append('\n');
        return sb.toString();
    }

    /** 名稱含敏感字（名詞、狀態不算）。只有文字、不知道是什麼元件時用。 */
    static boolean hasWord(String text) { return contains(strip(text)); }

    /** 整段文字就是一個敏感動作：「刪除」「永久刪除」「刪除 3 個項目」「付款 NT$300」。 */
    static boolean isAction(String segment) {
        String s = stripSegment(segment);
        if (!contains(s)) return false;
        for (String w : WORDS) s = s.replace(w, " ");
        return REST.matcher(FILLER.matcher(s).replaceAll(" ")).replaceAll("").isEmpty();
    }

    /** 要不要先問使用者：回傳確認框上要顯示的文字；不用問回 null。 */
    static String judge(Target t) {
        if (t.editable) return null;   // 點輸入框只是把游標放進去；送出要另外按（Enter 和按鈕各自會問）
        // 元件裡任何一段文字剛好就是敏感動作：一定問。清單捲動、重新整理後，無障礙描述可能還是上一個項目的，不能只看描述
        for (String x : t.texts) for (String s : segments(x)) if (isAction(s)) return s.trim();
        if (AgentLoop.isStatusLabel(t.label)) return null;
        for (String s : segments(t.label)) {
            if (!contains(stripSegment(s))) continue;
            if (isAction(s)) return t.label;
            if (t.inList && isFile(t, s)) continue;
            return t.label;
        }
        return null;
    }

    /** 清單裡的一個檔案或資料夾：敏感字只是它的名字。 */
    private static boolean isFile(Target t, String segment) {
        String s = segment.trim();
        if (FILE_NAME.matcher(s).matches() && (t.fileApp || !startsWithAction(s))) return true;   // 別的 App 裡「Send invoice.pdf」「刪除report.pdf」可能是按鈕，照樣問
        if (!t.fileApp) return false;
        for (String x : t.texts) {
            if (!x.trim().equals(s) && FILE_INFO.matcher(x.trim()).matches()) return true;
            for (String o : segments(x)) if (!o.trim().equals(s) && FILE_INFO.matcher(o.trim()).matches()) return true;
        }
        return false;
    }

    private static boolean startsWithAction(String s) {
        String l = s.toLowerCase(Locale.ROOT);
        for (String w : WORDS) if (l.startsWith(w) && (w.charAt(0) > 127 || l.startsWith(w + " "))) return true;
        return false;
    }

    private static List<String> segments(String text) {
        return text == null || text.isEmpty() ? Collections.emptyList() : Arrays.asList(SPLIT.split(text));
    }

    private static String stripSegment(String s) {
        String l = s.trim().toLowerCase(Locale.ROOT);
        l = STATE.matcher(l).replaceFirst(" ");
        l = NOUN.matcher(l).replaceAll(" ");
        l = STATE_EN.matcher(l).replaceAll(" ");
        return NOUN_EN.matcher(l).replaceAll(" ");
    }

    private static boolean contains(String lower) {
        for (String w : WORDS) if (lower.contains(w)) return true;
        return false;
    }
}
