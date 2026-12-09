package com.phoneai.overlay;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 瀏覽對方資料夾時的縮圖：只載入畫面上（和下一個畫面）看得到的；最近排進來的先做（滑過去的不用等前面的）；
 * 同時最多 3 個請求，不會拖慢讀清單。記憶體暫存＋磁碟暫存（檔案的路徑、大小、時間沒變就不用再問對方）。
 * 對方是舊版（不認得 /v1/thumb）就整個停掉，只顯示圖示。
 */
final class BrowseThumbs {
    static final int SMALL = 256;
    private static final int MAX_DISK_FILES = 3000;

    interface ClientSource { TransferClient get(); }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final File dir;
    private final String peerId;
    private final ClientSource client;
    private final LruCache<String, Bitmap> mem;
    private final ThreadPoolExecutor pool;
    private final List<ImageView> waiting = new ArrayList<>();
    private volatile boolean unsupported;
    private volatile int gen;

    BrowseThumbs(Context c, String peerId, ClientSource client) {
        this.peerId = peerId;
        this.client = client;
        dir = new File(c.getCacheDir(), "browse_thumbs");
        int kb = (int) Math.min(32 * 1024, Runtime.getRuntime().maxMemory() / 1024 / 8);
        mem = new LruCache<String, Bitmap>(kb) {
            @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount() / 1024; }
        };
        LinkedBlockingDeque<Runnable> lifo = new LinkedBlockingDeque<Runnable>() {   // 後進先出：剛滑到的先做
            @Override public boolean offer(Runnable r) { return offerFirst(r); }
        };
        pool = new ThreadPoolExecutor(3, 3, 30, TimeUnit.SECONDS, lifo);
        pool.allowCoreThreadTimeOut(true);
        new Thread(this::trimDisk, "thumb-trim").start();
    }

    private static final class Req {
        final String path, key;
        final int gen;
        Req(String path, String key, int gen) { this.path = path; this.key = key; this.gen = gen; }
    }

    static String keyOf(String peerId, String[] r) {
        return TransferCrypto.hex(sha1(peerId + "\n" + r[2] + "\n" + r[1] + "\n" + (r.length > 3 ? r[3] : "")));
    }

    private static byte[] sha1(String s) {
        try {
            return java.security.MessageDigest.getInstance("SHA-1").digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            return s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    /** 換資料夾、重畫清單：之前排隊的都不要了。 */
    void reset() {
        gen++;
        waiting.clear();
        pool.getQueue().clear();
    }

    /** 這個 ImageView 要顯示 r 的縮圖：記憶體有就馬上放，沒有就等它出現在畫面上（pump）再去拿。 */
    void bind(ImageView iv, String[] r) {
        if (unsupported) return;
        Req q = new Req(r[2], keyOf(peerId, r), gen);
        iv.setTag(q);
        Bitmap b = mem.get(q.key);
        if (b != null) { iv.setImageBitmap(b); return; }
        waiting.add(iv);
    }

    /** 記憶體裡已經有的縮圖（預覽大圖時先放它，大圖來了再換）。 */
    Bitmap cached(String[] r) { return mem.get(keyOf(peerId, r)); }

    /** 捲動、畫完一批之後叫：把看得到（含往下一個畫面）的排進去做。 */
    void pump() {
        if (unsupported || waiting.isEmpty()) return;
        int screen = Math.max(1, waiting.get(0).getResources().getDisplayMetrics().heightPixels);
        int[] loc = new int[2];
        for (Iterator<ImageView> it = waiting.iterator(); it.hasNext(); ) {
            ImageView iv = it.next();
            if (!(iv.getTag() instanceof Req) || ((Req) iv.getTag()).gen != gen) { it.remove(); continue; }
            if (!iv.isAttachedToWindow()) continue;
            iv.getLocationOnScreen(loc);
            if (iv.getHeight() == 0 && loc[1] == 0) continue;   // 還沒排版好
            if (loc[1] > screen * 2 || loc[1] + iv.getHeight() < -screen) continue;
            it.remove();
            final Req q = (Req) iv.getTag();
            pool.execute(() -> fetch(iv, q));
        }
    }

    private void fetch(ImageView iv, Req q) {
        if (q.gen != gen || unsupported || iv.getTag() != q) return;
        Bitmap b = null;
        File f = new File(dir, q.key + ".jpg");
        if (f.isFile()) {
            b = BitmapFactory.decodeFile(f.getPath());
            if (b != null) f.setLastModified(System.currentTimeMillis());
        }
        if (b == null) {
            TransferClient cl = client.get();
            if (cl == null) { ui.post(() -> { if (q.gen == gen && iv.getTag() == q) waiting.add(iv); }); return; }
            try {
                byte[] jpg = cl.thumb(q.path, SMALL);
                b = BitmapFactory.decodeByteArray(jpg, 0, jpg.length);
                if (b != null) {
                    dir.mkdirs();
                    try (FileOutputStream o = new FileOutputStream(f)) { o.write(jpg); } catch (Exception ignored) { }
                }
            } catch (java.io.IOException e) {
                if (String.valueOf(e.getMessage()).startsWith("404 unknown")) unsupported = true;   // 對方是舊版：不要再一張一張問
                return;
            }
        }
        if (b == null) return;
        final Bitmap bm = b;
        mem.put(q.key, bm);
        ui.post(() -> { if (iv.getTag() == q) iv.setImageBitmap(bm); });
    }

    /** 預覽大圖（不存磁碟）。背景執行緒呼叫；失敗丟例外。 */
    Bitmap large(String path, int max) throws java.io.IOException {
        TransferClient cl = client.get();
        if (cl == null) throw new java.io.IOException(L.t("還沒連上對方"));
        byte[] jpg = cl.thumb(path, max);
        Bitmap b = BitmapFactory.decodeByteArray(jpg, 0, jpg.length);
        if (b == null) throw new java.io.IOException(L.t("圖片讀不出來"));
        return b;
    }

    boolean unsupported() { return unsupported; }

    void close() {
        reset();
        pool.shutdownNow();
    }

    /** 磁碟暫存太多就刪掉最久沒用的一半。 */
    private void trimDisk() {
        File[] fs = dir.listFiles();
        if (fs == null || fs.length <= MAX_DISK_FILES) return;
        Arrays.sort(fs, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (int i = 0; i < fs.length / 2; i++) fs[i].delete();
    }
}
