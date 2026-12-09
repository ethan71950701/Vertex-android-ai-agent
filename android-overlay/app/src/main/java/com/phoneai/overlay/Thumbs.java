package com.phoneai.overlay;

import android.graphics.Bitmap;
import android.media.ThumbnailUtils;
import android.os.CancellationSignal;
import android.util.Size;

import java.io.ByteArrayOutputStream;
import java.io.File;

/** 互傳伺服器做縮圖：對方瀏覽這支手機時，圖片與影片回一張小 JPEG（系統的縮圖工具，會照 EXIF 轉正、支援 HEIC）。 */
final class Thumbs {
    private Thumbs() { }

    /** 長邊不超過 max 像素的 JPEG；不是圖片或影片、讀不出來回 null。 */
    static byte[] make(File f, int max) {
        String n = f.getName();
        Bitmap b = null;
        try {
            Size sz = new Size(max, max);
            if (BrowseSort.isImage(n)) b = ThumbnailUtils.createImageThumbnail(f, sz, new CancellationSignal());
            else if (BrowseSort.isVideo(n)) b = ThumbnailUtils.createVideoThumbnail(f, sz, new CancellationSignal());
            if (b == null) return null;
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.JPEG, max > 512 ? 85 : 75, bo);
            return bo.toByteArray();
        } catch (Exception | OutOfMemoryError e) {
            return null;
        } finally {
            if (b != null) b.recycle();
        }
    }
}
