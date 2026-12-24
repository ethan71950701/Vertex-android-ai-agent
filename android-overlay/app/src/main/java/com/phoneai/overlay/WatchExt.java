package com.phoneai.overlay;

import android.content.ComponentName;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.provider.MediaStore;

import com.google.android.gms.common.moduleinstall.InstallStatusListener;
import com.google.android.gms.common.moduleinstall.ModuleInstall;
import com.google.android.gms.common.moduleinstall.ModuleInstallClient;
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest;
import com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.text.TextRecognizer;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 「手錶傳話」擴展的開關與下載。預設關閉：WatchRelay 服務在 AndroidManifest 是停用的，連接器也不列 send_to_watch。
 * 手機端的小程式一直在 Vertex 裡；按「下載並開啟」才下載兩樣大的東西：
 *   1. 文字辨識模型（Google Play 服務提供，只有有 root、會用背景螢幕送出時才需要）；
 *   2. 手錶 App（GitHub 最新 Release 的 VertexWatch.apk，一定要跟 SHA256SUMS.txt 相符），存到「下載/PhoneAI」。
 */
final class WatchExt {
    private WatchExt() { }

    static final String APK = "VertexWatch.apk";
    private static final String DIR = "Download/PhoneAI";

    static volatile boolean on;            // App 啟動時由 load() 讀進來
    static volatile boolean busy;
    static volatile String status = "";
    static volatile Runnable listener;     // 擴展頁開著時才有

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("watch_ext", Context.MODE_PRIVATE); }

    static void load(Context c) {
        on = prefs(c).getBoolean("on", false);
        McpServerCore.watch = on;
    }

    private static void setOn(Context c, boolean v) {
        c.getPackageManager().setComponentEnabledSetting(new ComponentName(c, WatchRelay.class),
                v ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP);
        prefs(c).edit().putBoolean("on", v).apply();
        on = v;
        McpServerCore.watch = v;
    }

    private static void say(String s) { status = s; ping(); }
    private static void ping() { Runnable l = listener; if (l != null) try { l.run(); } catch (Throwable ignored) { } }

    private interface Job { String run(Context c) throws Exception; }

    private static void async(Context a, Job job) {
        synchronized (WatchExt.class) { if (busy) return; busy = true; }
        final Context c = a.getApplicationContext();
        ping();
        new Thread(() -> {
            String end;
            try { end = job.run(c); }
            catch (Throwable t) { CrashLog.w("WatchExt", t); end = L.t("沒有完成：") + t.getMessage(); }
            busy = false;
            say(end);
        }, "watch-ext").start();
    }

    /** 下載需要的東西再開啟。模型沒下載好就不開；手錶 App 沒抓到仍然開啟（可能早就裝在手錶上了），之後可以單獨重抓。 */
    static void installAsync(Context a) {
        async(a, c -> {
            if (Root.available()) {
                say(L.t("正在下載文字辨識模型…"));
                installOcr(c);
            }
            setOn(c, true);
            String access = NotifListener.ensureQuiet(c) ? "" : "\n" + L.t("還要在系統設定允許 Vertex 讀通知，Claude 的回覆才傳得到手錶。");
            String apk;
            try { apk = downloadApk(c); }
            catch (Exception e) { CrashLog.w("WatchExt", e); apk = L.t("手錶 App 沒有下載成功：") + e.getMessage(); }
            return L.t("手錶傳話已開啟。") + "\n" + apk + access;
        });
    }

    static void downloadApkAsync(Context a) { async(a, WatchExt::downloadApk); }

    static void removeAsync(Context a) {
        async(a, c -> {
            if (AgentLoop.heldByWatch()) return L.t("手錶傳話正在送出，等一下再移除。");
            setOn(c, false);
            deleteApk(c);
            try (TextRecognizer r = DuetOcr.newRecognizer()) { Tasks.await(ModuleInstall.getClient(c).releaseModules(r), 15, TimeUnit.SECONDS); }   // 告訴 Play 服務不用再留著模型；真正刪除的時間由它決定
            catch (Throwable t) { CrashLog.w("WatchExt", t); }
            return L.t("已移除手錶傳話。");
        });
    }

    // ---------- 文字辨識模型 ----------

    /** 模型能不能馬上用（背景執行緒呼叫）。 */
    static boolean ocrReady(Context c) {
        try (TextRecognizer r = DuetOcr.newRecognizer()) {
            return Tasks.await(ModuleInstall.getClient(c).areModulesAvailable(r), 10, TimeUnit.SECONDS).areModulesAvailable();
        } catch (Throwable t) { CrashLog.w("WatchExt", t); return false; }
    }

    private static void installOcr(Context c) throws Exception {
        final CountDownLatch done = new CountDownLatch(1);
        final int[] state = {-1, 0};
        try (TextRecognizer r = DuetOcr.newRecognizer()) {
            ModuleInstallClient client = ModuleInstall.getClient(c);
            InstallStatusListener l = u -> {
                ModuleInstallStatusUpdate.ProgressInfo p = u.getProgressInfo();
                if (p != null && p.getTotalBytesToDownload() > 0)
                    say(L.t("正在下載文字辨識模型…") + " " + p.getBytesDownloaded() * 100 / p.getTotalBytesToDownload() + "%");
                int s = u.getInstallState();
                if (s == ModuleInstallStatusUpdate.InstallState.STATE_COMPLETED || s == ModuleInstallStatusUpdate.InstallState.STATE_FAILED
                        || s == ModuleInstallStatusUpdate.InstallState.STATE_CANCELED) {
                    state[0] = s;
                    state[1] = u.getErrorCode();
                    done.countDown();
                }
            };
            try {
                // 監聽器在背景執行緒收：不佔主執行緒
                boolean already = Tasks.await(client.installModules(ModuleInstallRequest.newBuilder().addApi(r).setListener(l, Runnable::run).build()), 60, TimeUnit.SECONDS).areModulesAlreadyInstalled();
                if (already) return;
                if (!done.await(5, TimeUnit.MINUTES)) throw new Exception(L.t("文字辨識模型下載太久，請檢查網路再試一次"));
                if (state[0] != ModuleInstallStatusUpdate.InstallState.STATE_COMPLETED)
                    throw new Exception(L.t("文字辨識模型下載失敗，錯誤碼 ") + state[1]);
            } finally { client.unregisterListener(l); }
        }
    }

    // ---------- 手錶 App ----------

    private static String downloadApk(Context c) throws Exception {
        say(L.t("正在找最新的手錶 App…"));
        String[] f = Updater.latestFile(APK);
        if (f == null) return L.t("最新版本裡還沒有手錶 App，之後再按「重新下載手錶 App」。");
        File tmp = new File(c.getCacheDir(), APK + ".part");
        try {
            final long[] last = {0};
            ParallelDownloader.download(f[0], tmp, 4, (got, total, bps, conns) -> {
                long now = System.currentTimeMillis();
                if (now - last[0] < 300) return;
                last[0] = now;
                say(L.t("正在下載手錶 App…") + (total > 0 ? " " + got * 100 / total + "%" : ""));
            });
            if (!Checksum.same(f[1], Checksum.sha256(tmp))) throw new Exception(L.t("下載的檔案校驗碼不符（可能不完整），已刪除，請再試一次"));
            deleteApk(c);   // 換掉上次下載的，不要留下「VertexWatch (1).apk」
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, APK);
            v.put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive");
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, DIR);
            Uri uri = c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new java.io.IOException(L.t("搬移檔案失敗"));
            prefs(c).edit().putString("apk_uri", uri.toString()).apply();
            try (InputStream in = new FileInputStream(tmp); OutputStream o = c.getContentResolver().openOutputStream(uri)) {
                if (o == null) throw new java.io.IOException(L.t("搬移檔案失敗"));
                in.transferTo(o);
            }
            return L.t("手錶 App 已存到「下載/PhoneAI/VertexWatch.apk」，照「怎麼裝到手錶」安裝。");
        } finally { tmp.delete(); }
    }

    private static void deleteApk(Context c) {
        String u = prefs(c).getString("apk_uri", null);
        if (u == null) return;
        try { c.getContentResolver().delete(Uri.parse(u), null, null); } catch (Throwable ignored) { }   // 使用者自己刪掉了也沒關係
        prefs(c).edit().remove("apk_uri").apply();
    }
}
