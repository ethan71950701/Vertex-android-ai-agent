package com.phoneai.overlay;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BrowseSortTest {
    @Test
    public void imagesAndVideosByExtension() {
        assertTrue(BrowseSort.isImage("IMG_0001.JPG"));
        assertTrue(BrowseSort.isImage("a.b.heic"));
        assertTrue(BrowseSort.isVideo("clip.MP4"));
        assertFalse(BrowseSort.isImage("notes.txt"));
        assertFalse(BrowseSort.isImage("jpg"));
        assertFalse(BrowseSort.isImage("trailing."));
        assertFalse(BrowseSort.isVideo(null));
    }

    @Test
    public void foldersNeverGetThumbs() {
        assertFalse(BrowseSort.hasThumb(new String[]{"D", "0", "C:/Photos.jpg", "0"}));
        assertTrue(BrowseSort.hasThumb(new String[]{"F", "123", "DCIM/Camera/a.png", "0"}));
        assertFalse(BrowseSort.hasThumb(new String[]{"F", "123", "Download/a.pdf", "0"}));
    }
}
