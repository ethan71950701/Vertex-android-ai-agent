package com.phoneai.mailer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 雜訊過濾：使用者可在畫面上改的封鎖清單，一行一條：
 * <ul>
 *   <li>套件名稱（有點、沒有空白和冒號，例如 tv.danmaku.bili）：整個 App 都不記；結尾是點的（com.bilibili.）擋開頭相符的全部套件。</li>
 *   <li>「App 名稱或套件: 關鍵字」（例如 系統 UI: 充電）：那個 App 的標題或內容有這段字才不記。</li>
 *   <li>其他文字（例如 MediaOngoingActivity）：App 名稱剛好是這段字，或任何 App 的標題或內容有這段字，就不記。</li>
 * </ul>
 * 「#」開頭是註解。比對不分大小寫。純 Java，沒有 Android 相依，方便測試。
 */
final class Noise {
    private Noise() { }

    /** 預設清單：從實際寄出的信裡最常見的雜訊整理出來（B站、充電進度、媒體播放、Gmail 同步、備份進度）。 */
    static final String DEFAULT =
            "# 一行一條。套件名稱＝整個 App 不記；「App: 關鍵字」＝那個 App 有這段字才不記；其他文字＝任何通知有這段字就不記\n"
            + "tv.danmaku.bili\n"
            + "com.bilibili.\n"
            + "哔哩哔哩\n"
            + "嗶哩嗶哩\n"
            + "MediaOngoingActivity\n"
            + "com.android.systemui: 充電\n"
            + "com.android.systemui: 充电\n"
            + "com.android.systemui: charging\n"
            + "com.google.android.gm: 正在同步\n"
            + "com.google.android.gm: 正在检查\n"
            + "com.google.android.gm: Syncing\n"
            + "正在自動備份\n"
            + "正在备份\n"
            + "正在備份\n"
            + "Backing up\n";

    static final class Rule {
        final int kind;   // 0 套件、1 App+關鍵字、2 關鍵字
        final String who, word;
        Rule(int kind, String who, String word) { this.kind = kind; this.who = who; this.word = word; }
    }

    static final int PKG = 0, APP_WORD = 1, WORD = 2;

    static List<Rule> parse(String text) {
        List<Rule> out = new ArrayList<>();
        if (text == null) return out;
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int colon = indexOfColon(line);
            if (colon > 0) {
                String who = line.substring(0, colon).trim(), word = line.substring(colon + 1).trim();
                if (!who.isEmpty() && !word.isEmpty()) { out.add(new Rule(APP_WORD, low(who), low(word))); continue; }
            }
            if (line.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+\\.?")) out.add(new Rule(PKG, low(line), ""));
            else out.add(new Rule(WORD, "", low(line)));
        }
        return out;
    }

    /** 半形或全形冒號都可以；網址那種「://」不算。 */
    private static int indexOfColon(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c == ':' || c == '：') && !(i + 1 < s.length() && s.charAt(i + 1) == '/')) return i;
        }
        return -1;
    }

    private static String low(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT); }

    /** 這則通知要不要擋掉。 */
    static boolean blocked(List<Rule> rules, String app, String pkg, String title, String text) {
        String a = low(app), p = low(pkg), body = low(title) + "\n" + low(text);
        for (Rule r : rules) {
            switch (r.kind) {
                case PKG:
                    if (r.who.endsWith(".") ? p.startsWith(r.who) : p.equals(r.who)) return true;
                    break;
                case APP_WORD:
                    if ((a.equals(r.who) || p.equals(r.who)) && body.contains(r.word)) return true;
                    break;
                default:
                    if (a.equals(r.word) || body.contains(r.word)) return true;
            }
        }
        return false;
    }

    // ---- 照「類型」擋：不管是哪個 App，也不用一個個加進清單 ----

    private static final java.util.regex.Pattern CHARGE_WORD = java.util.regex.Pattern.compile(
            "充電|充电|快充|電池|电池|電量|电量|charging|charged|battery", java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern PERCENT = java.util.regex.Pattern.compile("\\d{1,3}\\s*[%％]");
    private static final java.util.regex.Pattern MEDIA_CHANNEL = java.util.regex.Pattern.compile(
            "playback|player|now_?playing|media_?(session|playback|control|notification|channel)|^media$|music|"
            + "背景播放|正在播放|播放控制|音樂播放|音乐播放|媒體播放|媒体播放|媒體控制|媒体控制",
            java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern CHARGE_CHANNEL = java.util.regex.Pattern.compile(
            "battery|charg|power_?(status|connected)|充電|充电|電池|电池", java.util.regex.Pattern.CASE_INSENSITIVE);

    /** 「正在充電 69%」「電池電量 80%」這種：有充電／電池字眼又有百分比。聊天 App 不套用（朋友說「充電到 80%」要留）。 */
    static boolean chargingText(String title, String text) {
        String t = (title == null ? "" : title) + "\n" + (text == null ? "" : text);
        return CHARGE_WORD.matcher(t).find() && PERCENT.matcher(t).find();
    }

    /** 通知管道的 ID 或名稱看得出是播放控制或充電／電池狀態。 */
    static boolean noiseChannel(String channelId, String channelName) {
        for (String s : new String[]{channelId, channelName}) {
            if (s == null || s.isEmpty()) continue;
            if (MEDIA_CHANNEL.matcher(s).find() || CHARGE_CHANNEL.matcher(s).find()) return true;
        }
        return false;
    }

    /** 正在通知列上的播放控制：帶媒體工作階段、用 MediaStyle 版型，或分類是「播放控制」。暫停時它不算常駐，所以要另外擋。 */
    static boolean mediaNotification(boolean hasMediaSession, String template, String category) {
        return hasMediaSession
                || (template != null && (template.contains("MediaStyle") || template.contains("MediaCustomViewStyle")))
                || "transport".equals(category);
    }

    /** 照類型該不該擋（充電進度、播放控制）。chat＝聊天 App，只看管道，不看文字。 */
    static boolean byType(boolean chat, String channelId, String channelName, String title, String text) {
        if (noiseChannel(channelId, channelName)) return !chat || isMediaOnly(channelId, channelName);
        return !chat && chargingText(title, text);
    }

    /** 聊天 App 的管道只在明確是播放類時才擋（例如 IG 的音樂），不因名稱裡有 battery 之類就擋掉訊息。 */
    private static boolean isMediaOnly(String channelId, String channelName) {
        for (String s : new String[]{channelId, channelName}) {
            if (s != null && !s.isEmpty() && MEDIA_CHANNEL.matcher(s).find()) return true;
        }
        return false;
    }
}
