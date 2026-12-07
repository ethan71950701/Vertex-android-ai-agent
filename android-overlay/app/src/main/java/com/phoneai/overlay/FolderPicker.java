package com.phoneai.overlay;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.EditText;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 選手機儲存空間裡的資料夾（互傳的收檔位置用）。直接列檔案系統（互傳本來就要「所有檔案存取」權限），
 * 不用系統的資料夾選擇器：那個在 Android 11 以後不能選「下載」資料夾本身。不能選 Android/ 底下。
 * 用一般的 AlertDialog，任何主題的 Activity 都能用。
 */
final class FolderPicker {
    private FolderPicker() { }

    /** 從 start 開始瀏覽；按「存到這裡」回傳選的資料夾，按取消、返回、點外面就呼叫 onCancel（可以是 null）。 */
    static void show(Activity a, String title, File start, Consumer<File> onPick, Runnable onCancel) {
        File root = TransferStore.root();
        File dir = start != null && start.isDirectory() && (start.equals(root) || FolderTransfer.inside(root, start)) ? start : root;
        open(a, title, root, dir, onPick, onCancel);
    }

    /**
     * 從別台取回東西之前決定放哪：開了「每次都詢問」就讓使用者選資料夾（取消＝不取回）；
     * 沒開就照舊問一聲、放收件匣（go 收到 null）。askTitle 是選資料夾時的標題，confirm 是確認框的內容，yes 是確認按鈕的字。
     */
    static void forFetch(Activity a, String askTitle, String confirm, String yes, Consumer<File> go) {
        if (TransferStore.askDest(a)) {
            show(a, askTitle, TransferStore.inbox(), go, null);
            return;
        }
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(a)
                .setMessage(confirm)
                .setPositiveButton(yes, (d, w) -> go.accept(null))
                .setNegativeButton(L.t("取消"), null).show();
    }

    private static void open(Activity a, String title, File root, File dir, Consumer<File> onPick, Runnable onCancel) {
        if (a.isFinishing() || a.isDestroyed()) return;
        boolean atRoot = dir.equals(root);
        List<String> names = SaveDest.subfolders(dir, atRoot);
        List<String> rows = new ArrayList<>();
        if (!atRoot) rows.add("⬆  " + L.t("上一層"));
        for (String n : names) rows.add("📁  " + n);
        final boolean[] handled = {false};
        AlertDialog.Builder b = new AlertDialog.Builder(a)
                .setTitle(title + "\n" + (atRoot ? L.t("儲存空間") : TransferStore.relOf(dir)))
                .setItems(rows.toArray(new String[0]), (d, which) -> {
                    handled[0] = true;
                    File next = !atRoot && which == 0 ? dir.getParentFile() : new File(dir, names.get(atRoot ? which : which - 1));
                    if (next == null || !(next.equals(root) || FolderTransfer.inside(root, next))) next = root;   // 不能跳出儲存空間（也不能跟著符號連結跑出去）
                    open(a, title, root, next, onPick, onCancel);
                })
                .setNegativeButton(L.t("取消"), (d, w) -> { handled[0] = true; if (onCancel != null) onCancel.run(); })
                .setNeutralButton(L.t("新資料夾"), (d, w) -> { handled[0] = true; newFolder(a, title, root, dir, onPick, onCancel); })
                .setOnCancelListener(d -> { if (!handled[0]) { handled[0] = true; if (onCancel != null) onCancel.run(); } });
        if (!atRoot) b.setPositiveButton(L.t("存到這裡"), (d, w) -> { handled[0] = true; onPick.accept(dir); });   // 根目錄不能當收件匣
        b.show();
    }

    private static void newFolder(Activity a, String title, File root, File dir, Consumer<File> onPick, Runnable onCancel) {
        EditText in = new EditText(a);
        in.setSingleLine(true);
        new AlertDialog.Builder(a).setTitle(L.t("新資料夾名稱")).setView(in)
                .setPositiveButton(L.t("建立"), (d, w) -> {
                    String n = in.getText().toString().trim();
                    File f = new File(dir, n);
                    if (!FolderTransfer.safeName(n) || n.startsWith(".") || !(f.isDirectory() || f.mkdir())) {
                        Toast.makeText(a, L.t("無法建立這個資料夾"), Toast.LENGTH_SHORT).show();
                        f = dir;
                    }
                    open(a, title, root, f, onPick, onCancel);
                })
                .setNegativeButton(L.t("取消"), (d, w) -> open(a, title, root, dir, onPick, onCancel))
                .setOnCancelListener(d -> open(a, title, root, dir, onPick, onCancel))
                .show();
    }
}
