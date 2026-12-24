package com.phoneai.overlay;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 手錶傳話在背景螢幕上用的「看圖」做法。
 * Claude Duet 是 Jetpack Compose 畫的，放在背景螢幕（虛擬螢幕）上時無障礙服務讀到的元件是空的，
 * 所以改成：root 截背景螢幕的圖 → 用手機上的文字辨識（Google ML Kit 中文模型，由 Play 服務下載一次，之後離線、不花錢、不上傳）讀字；
 * 送出鍵用固定座標（設定裡可以自己填），沒填就在右下角找最亮的那顆圓鈕。
 */
final class DuetOcr {
    private DuetOcr() { }

    /** 辨識到的一行字和它在截圖上的位置。 */
    static final class Line {
        final String text;
        final Rect box;
        Line(String text, Rect box) { this.text = text; this.box = box; }
    }

    private static TextRecognizer recognizer;

    /** 辨識器；模型由 Google Play 服務提供，開啟手錶傳話時才下載（WatchExt）。 */
    static TextRecognizer newRecognizer() { return TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build()); }

    private static synchronized TextRecognizer rec() {
        if (recognizer == null) recognizer = newRecognizer();
        return recognizer;
    }

    /** 截某個螢幕的圖（0 = 主螢幕，其他 = 背景螢幕）。失敗回 null。 */
    static Bitmap shot(int vd) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                String cmd = vd > 0 ? "screencap -d " + BgDisplay.sf + " -p" : "screencap -p";
                Process p = new ProcessBuilder(Root.su(), "-c", cmd).redirectErrorStream(false).start();
                p.getOutputStream().close();
                ProcRun.Bytes pr = ProcRun.drainBytes(p, 15_000, 64 * 1024 * 1024);   // 有逾時：手錶傳話只有一條執行緒，卡住的話後面全部都不會動
                byte[] png = pr.ok() ? pr.data : new byte[0];
                Bitmap b = png.length < 100 ? null : BitmapFactory.decodeByteArray(png, 0, png.length);
                if (b != null) return b;
            } catch (Throwable ignored) { }
            if (vd > 0) BgDisplay.refreshSf();   // 截圖編號可能換了，更新一次再試
        }
        return null;
    }

    /** 文字辨識，回傳由上到下排好的每一行。 */
    static List<Line> read(Bitmap bmp) {
        List<Line> out = new ArrayList<>();
        if (bmp == null) return out;
        try {
            Text t = Tasks.await(rec().process(InputImage.fromBitmap(bmp, 0)), 15, TimeUnit.SECONDS);
            for (Text.TextBlock b : t.getTextBlocks())
                for (Text.Line l : b.getLines()) {
                    Rect r = l.getBoundingBox();
                    String s = l.getText() == null ? "" : l.getText().trim();
                    if (r != null && !s.isEmpty()) out.add(new Line(s, r));
                }
        } catch (Throwable e) {
            CrashLog.w("DuetOcr", e);
        }
        Collections.sort(out, (a, b) -> a.box.top != b.box.top ? Integer.compare(a.box.top, b.box.top) : Integer.compare(a.box.left, b.box.left));
        return out;
    }

    static List<String> texts(List<Line> lines) {
        List<String> s = new ArrayList<>();
        for (Line l : lines) s.add(l.text);
        return s;
    }

    /** 比對用：去掉空白和標點，辨識結果常常多空格或標點認錯。 */
    static String norm(String s) {
        return s == null ? "" : s.replaceAll("[\\s\\p{P}\\p{S}]", "");
    }

    /** 這些字裡有沒有我們那句話（取前面 6 個字比對，辨識偶爾認錯後面的字）。 */
    static boolean hasKey(List<Line> lines, String text) {
        String k = norm(text);
        if (k.isEmpty()) return false;
        if (k.length() > 6) k = k.substring(0, 6);
        for (Line l : lines) if (norm(l.text).contains(k)) return true;
        return false;
    }

    /** 我們那句話最後出現的那一行的底邊；沒有回 -1。 */
    static int keyBottom(List<Line> lines, String text) {
        String k = norm(text);
        if (k.length() > 6) k = k.substring(0, 6);
        int b = -1;
        if (!k.isEmpty()) for (Line l : lines) if (norm(l.text).contains(k)) b = Math.max(b, l.box.bottom);
        return b;
    }

    static final String CHROME = "(?s).*(傳送訊息|传送讯息|發送訊息|发送消息|Message Claude|Reply to Claude|從其他應用程式|从其他应用|Claude 可能會出錯|Claude can make mistakes).*";

    /** 輸入框（含分享卡片）的上緣；找不到就當作畫面下面 15%。 */
    static int composerTop(List<Line> lines, int h) {
        int top = (int) (h * 0.85f);
        for (Line l : lines) if (l.text.matches(CHROME) && l.box.top > h / 2) top = Math.min(top, l.box.top);
        return top;
    }

    // ---------- 送出鍵 ----------

    /** 設定裡填的送出鍵位置（背景螢幕上的像素 x,y）；沒填回 null。 */
    static int[] savedSend(Context c) {
        String v = c.getSharedPreferences("cfg", Context.MODE_PRIVATE).getString("duet_send_xy", "");
        return parseXy(v);
    }

    static int[] parseXy(String v) {
        if (v == null) return null;
        String[] p = v.trim().split("[,，\\s]+");
        if (p.length != 2) return null;
        try {
            int x = Integer.parseInt(p[0].trim()), y = Integer.parseInt(p[1].trim());
            return x >= 0 && y >= 0 && x < 4000 && y < 4000 ? new int[]{x, y} : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 在右下角找送出鍵：Claude Duet 的送出鍵是深色底上的一顆淺色圓鈕（中間有箭頭），
     * 找右下區域裡亮度很高的像素，取它們的中心。找不到回 null。
     */
    static int[] findSend(Bitmap b) {
        if (b == null) return null;
        int w = b.getWidth(), h = b.getHeight();
        int x0 = (int) (w * 0.72f), y0 = (int) (h * 0.70f);
        long sx = 0, sy = 0, n = 0;
        int bgLum = lum(b.getPixel(w / 2, h - 4));   // 底部背景的亮度，用來判斷是深色還是淺色主題
        boolean dark = bgLum < 128;
        for (int y = y0; y < h; y += 2)
            for (int x = x0; x < w; x += 2) {
                int L = lum(b.getPixel(x, y));
                boolean hit = dark ? L > 215 : (L < 70);
                if (hit) { sx += x; sy += y; n++; }
            }
        if (n < 40) return null;   // 太少：大概沒有送出鍵（或是一點雜訊）
        return new int[]{(int) (sx / n), (int) (sy / n)};
    }

    private static int lum(int c) {
        return (((c >> 16) & 0xff) * 299 + ((c >> 8) & 0xff) * 587 + (c & 0xff) * 114) / 1000;
    }

    /** 送出鍵位置：有填就用填的，沒填就自動找，都沒有就用預設（背景螢幕 720x1200 的右下角）。 */
    static int[] sendPoint(Context c, Bitmap b) {
        int[] p = savedSend(c);
        if (p != null) return p;
        p = findSend(b);
        if (p != null) return p;
        int w = b == null ? BgDisplay.W : b.getWidth(), h = b == null ? BgDisplay.H : b.getHeight();
        return new int[]{w - 70, h - 75};
    }

    /** 用 root 在某個螢幕上點一下。 */
    static void tap(int vd, int[] p) {
        Maintenance.suRun("input -d " + vd + " tap " + p[0] + " " + p[1]);
    }

    /** 在截圖上畫一個紅點（設定頁「看位置」用）；auto 是自動找到的位置，畫藍點。 */
    static Bitmap mark(Bitmap b, int[] p, int[] auto) {
        Bitmap m = b.copy(Bitmap.Config.ARGB_8888, true);
        Canvas cv = new Canvas(m);
        Paint pt = new Paint(Paint.ANTI_ALIAS_FLAG);
        pt.setStyle(Paint.Style.STROKE);
        pt.setStrokeWidth(6);
        if (auto != null) { pt.setColor(0xFF4FA3FF); cv.drawCircle(auto[0], auto[1], 34, pt); }
        if (p != null) { pt.setColor(0xFFFF3B30); cv.drawCircle(p[0], p[1], 22, pt); cv.drawLine(p[0] - 30, p[1], p[0] + 30, p[1], pt); cv.drawLine(p[0], p[1] - 30, p[0], p[1] + 30, pt); }
        return m;
    }

    // ---------- 除錯 ----------

    /** 失敗時把截圖和辨識結果存到「下載」，方便看哪裡出問題。 */
    static void dump(Bitmap b, List<Line> lines, String why, int[] tapped) {
        try {
            StringBuilder sb = new StringBuilder("# ").append(why).append(" display=").append(DuetBg.display).append(' ').append(new java.util.Date()).append('\n');
            if (tapped != null) sb.append("tap ").append(tapped[0]).append(',').append(tapped[1]).append('\n');
            if (lines != null) for (Line l : lines) sb.append(l.box.toShortString()).append(' ').append(l.text).append('\n');
            File dir = App.ctx.getCacheDir();
            File txt = new File(dir, "duet_ocr.txt");
            try (FileOutputStream o = new FileOutputStream(txt)) { o.write(sb.toString().getBytes("UTF-8")); }
            String cmd = "cp " + txt.getAbsolutePath() + " /storage/emulated/0/Download/vertex_duet_dump.txt; chmod 666 /storage/emulated/0/Download/vertex_duet_dump.txt";
            if (b != null) {
                File png = new File(dir, "duet_ocr.png");
                try (FileOutputStream o = new FileOutputStream(png)) { mark(b, tapped, null).compress(Bitmap.CompressFormat.PNG, 100, o); }
                cmd += "; cp " + png.getAbsolutePath() + " /storage/emulated/0/Download/vertex_duet_shot.png; chmod 666 /storage/emulated/0/Download/vertex_duet_shot.png";
            }
            Maintenance.suRun(cmd);
        } catch (Throwable ignored) { }
    }

    // ---------- 設定頁「看位置」 ----------

    static volatile Bitmap lastPreview;

    /** 在背景螢幕開 Claude Duet、分享一段測試文字（不會送出），截圖並標出送出鍵位置，然後收掉。回傳給人看的說明。 */
    static String preview(Context c) {
        lastPreview = null;
        if (!Root.isRoot()) return L.t("需要 root。");
        String comp = DuetBg.shareComponent();
        if (comp == null) return L.t("Claude Duet 不接受分享文字");
        if (DuetBg.userIsInDuet(c)) return L.t("你正開著 Claude Duet，先離開它再試");
        if (!AgentLoop.holdForWatch()) return L.t("背景螢幕正在用，等一下再試");
        try {
            return BgDisplay.active ? L.t("背景螢幕正在用，等一下再試") : previewHeld(c, comp);
        } finally {
            AgentLoop.releaseWatch();
        }
    }

    private static String previewHeld(Context c, String comp) {
        Maintenance.suRun("am force-stop " + DuetBg.DUET);
        if (!BgDisplay.start(c, DuetBg.DUET, true)) return L.t("背景螢幕建立失敗");
        try {
            Maintenance.suRun("am start --display " + BgDisplay.id + " -f 0x18000000 -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT " + DuetBg.quote(L.t("（Vertex 測試，不會送出）")) + " -n " + comp);
            Thread.sleep(5000);
            Bitmap b = shot(BgDisplay.id);
            if (b == null) return L.t("截不到背景螢幕的畫面");
            int[] auto = findSend(b);
            int[] p = sendPoint(c, b);
            lastPreview = mark(b, p, auto);
            int[] saved = savedSend(c);
            return L.t("紅色十字＝會按的位置") + "（" + p[0] + "," + p[1] + "）" + (saved != null ? L.t("，用的是你填的") : L.t("，自動找的")) +
                    (auto != null ? "\n" + L.t("藍圈＝自動找到的送出鍵") + "（" + auto[0] + "," + auto[1] + "）" : "\n" + L.t("沒有自動找到送出鍵")) +
                    "\n" + L.t("畫面大小") + " " + b.getWidth() + "x" + b.getHeight();
        } catch (Throwable e) {
            return L.t("檢查出錯：") + e;
        } finally {
            Maintenance.suRun("am force-stop " + DuetBg.DUET);
            BgDisplay.stop();
        }
    }
}
