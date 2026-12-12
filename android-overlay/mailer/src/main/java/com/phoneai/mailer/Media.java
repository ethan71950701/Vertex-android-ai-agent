package com.phoneai.mailer;

import android.app.Notification;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 信件附件用的圖片：通知裡的大圖（BigPicture）、聊天訊息裡的圖片網址，以及有 root 時從 LINE／IG 自己的資料夾找「時間對得上」的原圖。
 * 圖片一律縮到長邊 1280、轉成 JPEG 存在 App 私有資料夾 files/img/（檔名是內容的 SHA-1，同一張不存兩次），寄出後就刪。
 * 對別的 App 只讀：root 指令只有 find、stat、cat、content read，不寫、不刪、不改它們的任何檔案。
 */
final class Media {
    private Media() { }

    static final int MAX_SIDE = 1280, JPEG_Q = 78;
    /** 私有資料夾裡最多留多少圖片（超過先刪最舊的），以及一封信最多附多少。 */
    static final long DIR_CAP = 40L * 1024 * 1024, MAIL_CAP = 17L * 1024 * 1024;   // Gmail 一封 25 MB，base64 會多三分之一
    /** 文件附件上限：比這大的只寫檔名和大小。 */
    static final long FILE_CAP = 10L * 1024 * 1024;
    static final int MAIL_MAX_IMGS = 20;
    /** 從別的 App 讀一個檔案最多讀多大（原圖再大也只是縮圖用）。 */
    static final int MAX_READ = 25 * 1024 * 1024;

    /** 有 root 時去找原圖的 App 與資料夾（/data/media/0 是內部儲存空間的真實路徑，Android/data 在 Android 13 起要 root 才看得到）。 */
    static final String LINE = "jp.naver.line.android", IG = "com.instagram.android";

    static String[] dirsFor(String pkg) {
        return new String[]{"/data/data/" + pkg + "/cache", "/data/data/" + pkg + "/files", "/data/media/0/Android/data/" + pkg};
    }

    static boolean rootMediaApp(String pkg) { return LINE.equals(pkg) || IG.equals(pkg); }

    /**
     * 找原圖的資料夾。LINE 收到的圖放在共用空間 files/chats/&lt;對話&gt;/messages/ 下，同一張有 .thumb、無副檔名、.original 三份。
     * IG 的圖片快取（images.stash）混著動態和限時動態，靠時間猜會配錯，所以不猜。
     */
    static String[] photoDirsFor(String pkg) {
        if (LINE.equals(pkg)) return new String[]{"/data/media/0/Android/data/" + pkg + "/files/chats"};
        return new String[0];
    }

    /** 同一張圖有好幾份時只留最大那份：丟掉 .thumb，有 .original 就丟掉同名的其他份。 */
    static List<Hit> preferOriginals(List<Hit> hits) {
        java.util.Set<String> hasOrig = new java.util.HashSet<>();
        for (Hit h : hits) if (h.path.endsWith(".original")) hasOrig.add(h.path.substring(0, h.path.length() - ".original".length()));
        List<Hit> out = new ArrayList<>();
        for (Hit h : hits) {
            if (h.path.endsWith(".thumb")) continue;
            if (!h.path.endsWith(".original") && hasOrig.contains(h.path)) continue;
            out.add(h);
        }
        return out;
    }

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "img");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    // ---- 縮圖 ----

    static byte[] jpeg(Bitmap b) {
        if (b == null || b.getWidth() <= 0 || b.getHeight() <= 0) return null;
        int w = b.getWidth(), h = b.getHeight(), side = Math.max(w, h);
        Bitmap s = b;
        if (side > MAX_SIDE) {
            float r = MAX_SIDE / (float) side;
            s = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(w * r)), Math.max(1, Math.round(h * r)), true);
        }
        if (s.hasAlpha()) {   // PNG 透明的地方轉 JPEG 會變黑，先鋪白底
            Bitmap white = Bitmap.createBitmap(s.getWidth(), s.getHeight(), Bitmap.Config.RGB_565);
            Canvas cv = new Canvas(white);
            cv.drawColor(0xffffffff);
            cv.drawBitmap(s, 0, 0, null);
            s = white;
        }
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        s.compress(Bitmap.CompressFormat.JPEG, JPEG_Q, bo);
        return bo.toByteArray();
    }

    /** 任意圖片檔的位元組 → 縮過的 JPEG；不是圖片或解不開回傳 null。 */
    static byte[] shrink(byte[] raw) {
        if (raw == null || raw.length == 0) return null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            int sample = 1;
            while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2;
            BitmapFactory.Options d = new BitmapFactory.Options();
            d.inSampleSize = sample;
            return jpeg(BitmapFactory.decodeByteArray(raw, 0, raw.length, d));
        } catch (Throwable t) { return null; }
    }

    /** 通知的大圖（BigPictureStyle）；沒有就 null。頭像（large icon）不算，太多又沒用。 */
    static byte[] fromNotification(Context c, Notification n) {
        try {
            Bitmap b = n.extras.getParcelable(Notification.EXTRA_PICTURE, Bitmap.class);
            if (b != null) return jpeg(b);
            Icon ic = n.extras.getParcelable(Notification.EXTRA_PICTURE_ICON, Icon.class);
            if (ic != null) {
                Drawable dr = ic.loadDrawable(c);
                if (dr instanceof BitmapDrawable) return jpeg(((BitmapDrawable) dr).getBitmap());
                if (dr != null && dr.getIntrinsicWidth() > 0 && dr.getIntrinsicHeight() > 0) {
                    Bitmap bm = Bitmap.createBitmap(dr.getIntrinsicWidth(), dr.getIntrinsicHeight(), Bitmap.Config.ARGB_8888);
                    Canvas cv = new Canvas(bm);
                    dr.setBounds(0, 0, cv.getWidth(), cv.getHeight());
                    dr.draw(cv);
                    return jpeg(bm);
                }
            }
        } catch (Throwable ignored) { }
        return null;
    }

    /**
     * 聊天訊息裡的圖片網址（content://…）：先用一般方式讀（App 有授權給通知存取時讀得到），讀不到且有 root 再用 content read。
     * 回傳縮過的 JPEG，讀不到 null。
     */
    static byte[] fromUri(Context c, String uri, boolean root) {
        if (uri == null || uri.isEmpty()) return null;
        try (InputStream in = c.getContentResolver().openInputStream(Uri.parse(uri))) {
            byte[] b = readAll(in, MAX_READ);
            byte[] j = shrink(b);
            if (j != null) return j;
        } catch (Throwable ignored) { }
        if (!root || !uri.startsWith("content://") || !safeArg(uri)) return null;
        return shrink(su("content read --uri '" + uri + "'", 20, MAX_READ));
    }

    // ---- 存檔與清理 ----

    /** 存到 files/img/（同內容同檔名）；回傳檔名，失敗 null。存完若整個資料夾超過上限，從最舊的刪起。 */
    static String save(Context c, byte[] jpeg) {
        if (jpeg == null || jpeg.length == 0) return null;
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
            StringBuilder sb = new StringBuilder();
            for (byte x : md.digest(jpeg)) sb.append(String.format("%02x", x));
            String name = sb.substring(0, 16) + ".jpg";
            File f = new File(dir(c), name);
            if (!f.exists()) java.nio.file.Files.write(f.toPath(), jpeg);
            enforceCap(c);
            return f.exists() ? name : null;
        } catch (Throwable t) { return null; }
    }

    static void enforceCap(Context c) {
        File[] fs = dir(c).listFiles();
        if (fs == null) return;
        long total = 0;
        for (File f : fs) total += f.length();
        if (total <= DIR_CAP) return;
        java.util.Arrays.sort(fs, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (File f : fs) {
            if (total <= DIR_CAP) break;
            total -= f.length();
            f.delete();
        }
    }

    static byte[] read(Context c, String name) {
        if (name == null || !name.matches("[0-9a-f]{16}\\.(jpg|pdf|docx|xlsx|pptx|doc|zip)")) return null;
        try { return java.nio.file.Files.readAllBytes(new File(dir(c), name).toPath()); } catch (Throwable t) { return null; }
    }

    /** 刪掉沒有被待寄清單用到的圖片。 */
    static void prune(Context c, java.util.Set<String> keep) {
        File[] fs = dir(c).listFiles();
        if (fs == null) return;
        for (File f : fs) if (!keep.contains(f.getName())) f.delete();
    }

    static void clear(Context c) { prune(c, java.util.Collections.emptySet()); }

    // ---- root ----

    /** 給 su 的參數不能有單引號、換行（避免被當成指令）。 */
    static boolean safeArg(String s) { return s != null && s.indexOf('\'') < 0 && s.indexOf('\n') < 0 && s.indexOf('\r') < 0 && s.indexOf('\0') < 0; }

    /** 用 root 跑一個指令，回傳標準輸出的位元組（最多 max）；失敗或逾時回傳 null。要在背景執行緒呼叫。 */
    /**
     * 在「全系統」的掛載空間執行。Android 11 起每個 App 看到的 /data/data 只有自己（App 資料隔離），
     * su 預設沿用本 App 的掛載空間，所以 LINE／IG 的 /data/data 看起來不存在；用 nsenter 進到 init（PID 1）的掛載空間就看得到。
     * 沒有 nsenter 的機器照舊直接跑。
     */
    static String globalNs(String cmd) {
        String q = "'" + cmd.replace("'", "'\\''") + "'";
        return "if command -v nsenter >/dev/null 2>&1 && nsenter -t 1 -m -- true 2>/dev/null; then exec nsenter -t 1 -m -- /system/bin/sh -c " + q
                + "; else exec /system/bin/sh -c " + q + "; fi";
    }

    static byte[] su(String cmd, int timeoutSec, int max) {
        Process p = null;
        try {
            p = new ProcessBuilder("su", "-c", globalNs(cmd)).redirectErrorStream(false).start();
            try { p.getOutputStream().close(); } catch (Exception ignored) { }
            final Process proc = p;
            Thread dog = new Thread(() -> {
                try { if (!proc.waitFor(timeoutSec, java.util.concurrent.TimeUnit.SECONDS)) proc.destroy(); } catch (Exception ignored) { }
            }, "mailer-su-timeout");
            dog.setDaemon(true);
            dog.start();
            byte[] out;
            try (InputStream in = p.getInputStream()) { out = readAll(in, max); }
            return out;
        } catch (Throwable t) {
            if (p != null) p.destroy();
            return null;
        }
    }

    static byte[] readAll(InputStream in, int max) throws java.io.IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (bo.size() + n > max) return null;
            bo.write(buf, 0, n);
        }
        return bo.toByteArray();
    }

    /** 一個檔案：修改時間（毫秒）、大小、路徑。 */
    static final class Hit {
        final long mtime, size;
        final String path;
        String kind = "";
        Hit(long mtime, long size, String path) { this.mtime = mtime; this.size = size; this.path = path; }
    }

    /** 解析「修改時間秒 大小 路徑」一行一個的輸出。 */
    static List<Hit> parseHits(String out) {
        List<Hit> r = new ArrayList<>();
        if (out == null) return r;
        for (String line : out.split("\n")) {
            String[] p = line.trim().split(" ", 3);
            if (p.length < 3) continue;
            try { r.add(new Hit(Long.parseLong(p[0]) * 1000L, Long.parseLong(p[1]), p[2])); } catch (Exception ignored) { }
        }
        return r;
    }

    /** 解析「修改時間秒 大小 檔頭16進位 路徑」的輸出，只留檔頭看起來是圖片的。 */
    static List<Hit> parseImageHits(String out) {
        List<Hit> r = new ArrayList<>();
        if (out == null) return r;
        for (String line : out.split("\n")) {
            String[] p = line.trim().split(" ", 4);
            if (p.length < 4 || kindOfHex(p[2]).isEmpty()) continue;
            try { r.add(new Hit(Long.parseLong(p[0]) * 1000L, Long.parseLong(p[1]), p[3])); } catch (Exception ignored) { }
        }
        return r;
    }

    /** 檔頭（前 12 位元組的 16 進位）是哪種圖片；不是圖片回傳空字串。 */
    static String kindOfHex(String hex) {
        if (hex == null) return "";
        if (hex.startsWith("ffd8ff")) return "JPEG";
        if (hex.startsWith("89504e47")) return "PNG";
        if (hex.startsWith("52494646") && hex.length() >= 24 && hex.substring(16, 24).equals("57454250")) return "WebP";
        if (hex.startsWith("474946")) return "GIF";
        if (hex.length() >= 16 && hex.substring(8, 16).equals("66747970")) return "HEIC";
        return "";
    }

    /** root 找這些資料夾裡最近 minutes 分鐘內改過、大於 8 KB、檔頭是圖片的檔案（一次 su 做完，不用每個檔案各叫一次）。 */
    static List<Hit> recentImages(String[] dirs, int minutes) {
        StringBuilder sb = new StringBuilder();
        for (String d : dirs) {
            if (!safeArg(d)) continue;
            sb.append("[ -d '").append(d).append("' ] && find '").append(d).append("' -type f -size +8k -mmin -").append(minutes)
                    .append(" 2>/dev/null | head -n 2000 | while IFS= read -r f; do echo \"$(stat -c '%Y %s' \"$f\") $(head -c 12 \"$f\" | od -An -tx1 | tr -d ' \\n') $f\"; done; ");
        }
        sb.append("true");
        byte[] out = su(sb.toString(), 45, 4 * 1024 * 1024);
        return parseImageHits(out == null ? null : new String(out, java.nio.charset.StandardCharsets.UTF_8));
    }

    /** 檔頭看起來是不是圖片（JPEG、PNG、WebP、GIF、HEIC）。加密過的快取檔會被當成「不是」。 */
    static boolean looksLikeImage(byte[] b) {
        if (b == null || b.length < 12) return false;
        if ((b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8 && (b[2] & 0xff) == 0xff) return true;
        if ((b[0] & 0xff) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return true;
        if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return true;
        if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F') return true;
        return b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p';
    }

    /**
     * 幫一則「傳了照片」的訊息挑檔案：修改時間在訊息前 1 分鐘到後 10 分鐘之間、離訊息時間最近、還沒被別則用掉的。
     * 純邏輯（測試用）。回傳候選的順序（最可能的在前）。
     */
    static List<Hit> candidates(List<Hit> hits, long msgTime, java.util.Set<String> used) {
        List<Hit> r = new ArrayList<>();
        for (Hit h : hits) {
            if (used.contains(h.path)) continue;
            long d = h.mtime - msgTime;
            if (d >= -60_000L && d <= 10 * 60_000L) r.add(h);
        }
        r.sort((a, b) -> Long.compare(Math.abs(a.mtime - msgTime), Math.abs(b.mtime - msgTime)));
        return r;
    }

    // ---- 語音、文件 ----

    /** 檔頭是哪種語音或文件：PDF、ZIP（Word／Excel／PowerPoint 新格式）、DOC（舊 Office）、M4A、AAC、OGG、AMR；都不是回傳空字串。 */
    static String fileKindOfHex(String hex) {
        if (hex == null) return "";
        if (hex.startsWith("25504446")) return "PDF";
        if (hex.startsWith("504b0304")) return "ZIP";
        if (hex.startsWith("d0cf11e0")) return "DOC";
        if (hex.startsWith("4f676753")) return "OGG";
        if (hex.startsWith("2321414d52")) return "AMR";
        if (hex.startsWith("fff1") || hex.startsWith("fff9")) return "AAC";
        if (hex.length() >= 24 && hex.substring(8, 16).equals("66747970")) {
            String brand = hex.substring(16, 24);
            if (brand.equals("4d344120") || brand.equals("4d344220")) return "M4A";   // 'M4A ' 'M4B '
            if (brand.startsWith("6865") || brand.startsWith("6d696631") || brand.startsWith("61766966")) return "";   // heic／mif1／avif 是圖片
            return "MP4";   // isom、mp42、3gp…：可能是語音也可能是影片，要量了才知道
        }
        return "";
    }

    static boolean isAudioKind(String k) { return k.equals("M4A") || k.equals("MP4") || k.equals("AAC") || k.equals("OGG") || k.equals("AMR"); }
    static boolean isVideoKind(String k) { return k.equals("MP4"); }
    static boolean isDocKind(String k) { return k.equals("PDF") || k.equals("ZIP") || k.equals("DOC"); }

    static List<Hit> parseFileHits(String out) {
        List<Hit> r = new ArrayList<>();
        if (out == null) return r;
        for (String line : out.split("\n")) {
            String[] p = line.trim().split(" ", 4);
            if (p.length < 4) continue;
            String k = fileKindOfHex(p[2]);
            if (k.isEmpty() || p[3].endsWith(".thumb")) continue;
            try { Hit h = new Hit(Long.parseLong(p[0]) * 1000L, Long.parseLong(p[1]), p[3]); h.kind = k; r.add(h); } catch (Exception ignored) { }
        }
        return r;
    }

    /** root 找最近 minutes 分鐘內改過、檔頭是語音或文件的檔案。 */
    static List<Hit> recentFiles(String[] dirs, int minutes) {
        StringBuilder sb = new StringBuilder();
        for (String d : dirs) {
            if (!safeArg(d)) continue;
            sb.append("[ -d '").append(d).append("' ] && find '").append(d).append("' -type f -size +1k -mmin -").append(minutes)
                    .append(" 2>/dev/null | head -n 2000 | while IFS= read -r f; do echo \"$(stat -c '%Y %s' \"$f\") $(head -c 12 \"$f\" | od -An -tx1 | tr -d ' \\n') $f\"; done; ");
        }
        sb.append("true");
        byte[] out = su(sb.toString(), 45, 4 * 1024 * 1024);
        return parseFileHits(out == null ? null : new String(out, java.nio.charset.StandardCharsets.UTF_8));
    }

    /** ZIP 檔是 Word、Excel 還是 PowerPoint：看裡面的檔名。回傳副檔名。 */
    static String docExt(String kind, byte[] data) {
        if (kind.equals("PDF")) return "pdf";
        if (kind.equals("DOC")) return "doc";
        String s = data == null ? "" : new String(data, 0, Math.min(data.length, 64 * 1024), java.nio.charset.StandardCharsets.ISO_8859_1);
        if (s.contains("word/")) return "docx";
        if (s.contains("xl/")) return "xlsx";
        if (s.contains("ppt/")) return "pptx";
        return "zip";
    }

    static String mimeOf(String ext) {
        switch (ext) {
            case "pdf": return "application/pdf";
            case "doc": return "application/msword";
            case "docx": return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "xlsx": return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "pptx": return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
            case "zip": return "application/zip";
            default: return "image/jpeg";
        }
    }

    static String sizeText(long bytes) {
        if (bytes >= 1024 * 1024) return String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0);
        return Math.max(1, bytes / 1024) + " KB";
    }

    /** 文件存到 files/img/（跟圖片同一個資料夾、同樣寄出後就刪）。 */
    static String saveFile(Context c, byte[] data, String ext) {
        if (data == null || data.length == 0 || !ext.matches("pdf|docx|xlsx|pptx|doc|zip")) return null;
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
            StringBuilder sb = new StringBuilder();
            for (byte x : md.digest(data)) sb.append(String.format("%02x", x));
            String name = sb.substring(0, 16) + "." + ext;
            File f = new File(dir(c), name);
            if (!f.exists()) java.nio.file.Files.write(f.toPath(), data);
            enforceCap(c);
            return f.exists() ? name : null;
        } catch (Throwable t) { return null; }
    }

    /** 用 root 把 LINE 共用空間裡的一個檔案複製到本 App 的快取（只讀來源），回傳複本；失敗 null。用完要刪。 */
    static File copyToCache(Context c, String src) {
        if (!safeArg(src) || !src.startsWith("/data/media/0/Android/data/" + LINE + "/")) return null;
        File dst = new File(c.getCacheDir(), "media.tmp");
        dst.delete();
        String d = dst.getAbsolutePath();
        if (!safeArg(d)) return null;
        int uid = android.os.Process.myUid();
        su("cp '" + src + "' '" + d + "' && chown " + uid + ":" + uid + " '" + d + "' && chmod 600 '" + d + "'; restorecon '" + d + "' 2>/dev/null; true", 60, 1 << 16);
        return dst.length() > 0 ? dst : null;
    }

    /** 量語音或影片：{秒數（量不到 -1）, 有沒有畫面（1／0）}；有畫面時順便截一張（1 秒處，太短就第一格），縮成附件用的 JPEG 放在 frame[0]。 */
    static int[] probe(File f, byte[][] frame) {
        int[] r = {-1, 0};
        if (f == null) return r;
        android.media.MediaMetadataRetriever mr = new android.media.MediaMetadataRetriever();
        try {
            mr.setDataSource(f.getAbsolutePath());
            String d = mr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (d != null) r[0] = (int) Math.round(Long.parseLong(d) / 1000.0);
            r[1] = "yes".equals(mr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)) ? 1 : 0;
            if (r[1] == 1 && frame != null) {
                long at = r[0] >= 2 ? 1_000_000L : 0L;
                Bitmap b = mr.getFrameAtTime(at, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                frame[0] = jpeg(b);
            }
        } catch (Throwable ignored) {
        } finally {
            try { mr.release(); } catch (Throwable ignored) { }
        }
        return r;
    }

    /** 用 root 讀一個檔案（cat）；太大或失敗回傳 null。 */
    static byte[] catFile(String path) {
        if (!safeArg(path)) return null;
        return su("cat '" + path + "'", 20, MAX_READ);
    }
}
