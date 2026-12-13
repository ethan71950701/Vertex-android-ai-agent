package com.phoneai.mailer;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 聊天通知（LINE、IG、Messenger…用 MessagingStyle 的）整串對話的整理：一則通知裡可能有好幾則訊息（發話人、時間、內容、圖片），
 * 每則訊息變成待寄清單的一項；用「套件＋訊息時間＋發話人＋內容」當鍵，通知每次更新時已經記過的訊息不會重複寄。
 * 純 Java（只用 org.json），Android 的部分（從 Bundle 讀出來）在 Mailer.capture。
 */
final class Chat {
    private Chat() { }

    /** 一則訊息。sender 是 null 代表自己（MessagingStyle 的規定）；mime／uri 是圖片訊息才有。 */
    static final class Msg {
        String text = "", sender, mime, uri;
        long time;
        Msg() { }
        Msg(String sender, long time, String text) { this.sender = sender; this.time = time; this.text = text == null ? "" : text; }
    }

    /** 「傳了一張照片」這類只說有圖、沒有文字的訊息（要去找原圖的）。貼圖不算。 */
    private static final Pattern PHOTO_TEXT = Pattern.compile(
            "傳送了(一張|\\d+張)?(照片|圖片|相片)|传送了(一张|\\d+张)?(照片|图片)|發送了(一張|\\d+張)?(照片|圖片|相片)|发送了(一张|\\d+张)?(照片|图片)"
                    + "|傳了(一張|\\d+張)?(照片|圖片|相片)|sent (a |an |\\d+ )?(photos?|images?|pictures?)"
                    + "|^\\s*\\[?(照片|圖片|相片|图片|Photo|Image)\\]?\\s*$",
            Pattern.CASE_INSENSITIVE);

    static boolean isPhotoText(String t) { return t != null && PHOTO_TEXT.matcher(t).find(); }

    /** 語音訊息（要去找檔案量秒數的）。 */
    private static final Pattern VOICE_TEXT = Pattern.compile(
            "語音|语音|錄音訊息|录音|voice (message|memo|note)|audio message|^\\s*\\[?(Voice|Audio)\\]?\\s*$", Pattern.CASE_INSENSITIVE);
    /** 傳了檔案／文件（要去找檔案附上的）。 */
    private static final Pattern FILE_TEXT = Pattern.compile(
            "(傳送|传送|發送|发送|傳)了(一個|一个|\\d+個|\\d+个)?(檔案|文件|档案)|^\\s*\\[?(檔案|文件|File)\\]?|sent (a |an |\\d+ )?files?"
                    + "|\\.(pdf|docx?|xlsx?|pptx?)\\b", Pattern.CASE_INSENSITIVE);

    /** 傳了影片（要去截一張畫面的）。 */
    private static final Pattern VIDEO_TEXT = Pattern.compile(
            "(傳送|传送|發送|发送|傳)了(一部|一段|一個|一个|\\d+部|\\d+段|\\d+個)?(影片|視訊|视频|視頻)|sent (a |an |\\d+ )?videos?|^\\s*\\[?(影片|视频|Video)\\]?\\s*$",
            Pattern.CASE_INSENSITIVE);

    static boolean isVoiceText(String t) { return t != null && VOICE_TEXT.matcher(t).find(); }
    static boolean isVideoText(String t) { return t != null && VIDEO_TEXT.matcher(t).find(); }
    static boolean isFileText(String t) { return t != null && !isVoiceText(t) && FILE_TEXT.matcher(t).find(); }

    /** 照片、語音、檔案的標記（給之後去 LINE 資料夾找檔案用）。 */
    static void markMedia(JSONObject o, String text) throws org.json.JSONException {
        if (isVoiceText(text)) o.put("voice", true);
        else if (isVideoText(text)) o.put("video", true);
        else if (isFileText(text)) o.put("file", true);
    }

    /** IG 這類訊息太多時通知只寫「N 則訊息」「傳送了一則訊息」、沒有內容：看到這種就要改從 App 的本機資料補。 */
    private static final Pattern COUNT_ONLY = Pattern.compile(
            "^\\s*(還有|还有)?\\s*\\d+\\+?\\s*(則|条|條|个|個)?\\s*(新)?(訊息|讯息|消息)\\s*$"
                    + "|^\\s*\\+?\\d+\\+?\\s+(more|new)?\\s*messages?\\s*$"
                    + "|傳送了(一|\\d+)則訊息|传送了(一|\\d+)条(消息|讯息)|发送了(一|\\d+)条消息|sent (you )?(a|\\d+) (new )?messages?",
            Pattern.CASE_INSENSITIVE);

    static boolean isCountOnly(String t) { return t != null && COUNT_ONLY.matcher(t).find(); }

    /** 一項的內容（可能是「某某：10+ 則新訊息」）去掉發話人後是不是只寫則數。 */
    static boolean bodyCountOnly(String body) {
        if (body == null) return false;
        if (isCountOnly(body)) return true;
        int i = Math.max(body.lastIndexOf('：'), body.lastIndexOf(": "));
        return i >= 0 && isCountOnly(body.substring(i + 1));
    }

    static String msgKey(String pkg, Msg m) {
        return "m|" + pkg + "|" + m.time + "|" + Integer.toHexString(((m.sender == null ? "" : m.sender) + "\n" + m.text).hashCode());
    }

    /** InboxStyle 的一行沒有時間：同一個對話同一行字當同一則。 */
    static String lineKey(String pkg, String conv, String line) {
        return "l|" + pkg + "|" + Integer.toHexString((conv == null ? "" : conv).hashCode()) + "|" + Integer.toHexString(line.hashCode());
    }

    /**
     * 把一則聊天通知轉成待寄的項目（每則訊息一項；已記過的、驗證碼遮蔽後沒字的略過）。
     * conv 是對話名稱（群組名；一對一常是對方名字），group 表示群組。標題用對話名稱，內容寫「發話人：訊息」（一對一且發話人就是對話名稱時只寫訊息）。
     * 圖片訊息的項目會帶 uri／mime（要讀圖用）與 photo＝true。
     */
    static List<JSONObject> items(String app, String pkg, String conv, boolean group, List<Msg> msgs, List<String> lines,
                                  long postTime, java.util.function.Predicate<String> seen) throws Exception {
        List<JSONObject> out = new ArrayList<>();
        String c = conv == null ? "" : conv;
        if (msgs != null) {
            for (Msg m : msgs) {
                if (m == null) continue;
                String k = msgKey(pkg, m);
                if (seen.test(k)) continue;
                boolean img = m.mime != null && m.mime.startsWith("image/");
                String text = m.text == null ? "" : m.text;
                if (text.trim().isEmpty() && img) text = "[圖片]";
                String who = m.sender == null ? "我" : m.sender;
                String title = c.isEmpty() ? who : c;
                String body = (!group && who.equals(title)) ? text : who + "：" + text;
                long t = m.time > 0 ? m.time : postTime;
                JSONObject o = Mailer.item(app, pkg, t, title, body);
                if (o == null) continue;
                o.put("k", k).put("conv", c).put("ct", Mailer.contentKey(pkg, m.text));
                if (m.sender == null) o.put("me", true);   // 自己說的（在通知上直接回覆、或 App 把你的回覆也放進對話）
                if (img && m.uri != null) o.put("uri", m.uri).put("mime", m.mime);
                if (img || isPhotoText(text)) o.put("photo", true);
                else markMedia(o, text);
                out.add(o);
            }
        }
        if (lines != null) {
            for (String line : lines) {
                if (line == null || line.trim().isEmpty()) continue;
                String k = lineKey(pkg, c, line);
                if (seen.test(k)) continue;
                JSONObject o = Mailer.item(app, pkg, postTime, c, line);
                if (o == null) continue;
                o.put("k", k).put("conv", c);
                if (isPhotoText(line)) o.put("photo", true);
                else markMedia(o, line);
                out.add(o);
            }
        }
        return out;
    }
}
