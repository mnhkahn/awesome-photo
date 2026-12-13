package com.awesomephoto.model

import android.os.Build
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryExportAlbumTest {
    @Test fun routesLandscapeAndPortraitToSeparateAlbums() {
        assertEquals(GalleryExportAlbum.LANDSCAPE, GalleryExportAlbum.targetFor(Orientation.LANDSCAPE))
        assertEquals(GalleryExportAlbum.PORTRAIT, GalleryExportAlbum.targetFor(Orientation.PORTRAIT))
        assertEquals("Pictures/AwesomePhoto-Landscape/", GalleryExportAlbum.LANDSCAPE.relativePath)
        assertEquals("Pictures/AwesomePhoto-Portrait/", GalleryExportAlbum.PORTRAIT.relativePath)
    }

    @Test fun excludesBothExportedAlbumsOnAndroidQAndAbove() {
        val (selection, args) = GalleryExportAlbum.combineWithExcludeExported(
            "date_modified BETWEEN ? AND ?",
            arrayOf("100", "200"),
            sdkInt = Build.VERSION_CODES.Q,
        )
        assertTrue(selection.startsWith("(date_modified BETWEEN ? AND ?) AND ("))
        assertTrue(selection.contains("IS NULL OR"))
        assertArrayEquals(
            arrayOf(
                "100",
                "200",
                "Pictures/AwesomePhoto-Landscape",
                "Pictures/AwesomePhoto-Landscape/%",
                "Pictures/AwesomePhoto-Portrait",
                "Pictures/AwesomePhoto-Portrait/%",
            ),
            args,
        )
    }

    @Test fun keepsSelectionUnchangedBelowAndroidQ() {
        val (selection, args) = GalleryExportAlbum.combineWithExcludeExported(
            "date_modified BETWEEN ? AND ?",
            arrayOf("100", "200"),
            sdkInt = Build.VERSION_CODES.P,
        )
        assertEquals("date_modified BETWEEN ? AND ?", selection)
        assertArrayEquals(arrayOf("100", "200"), args)
    }

    @Test fun dedupesMatchingNameAndSizeAndDisambiguatesDifferentSizes() {
        val existing = mapOf(
            "IMG_001.jpg" to setOf(1024L),
            "IMG_001-2.jpg" to setOf(2048L),
        )
        assertEquals(
            GalleryExportAlbum.ExportPlan.SkipDuplicate,
            GalleryExportAlbum.planExportName("IMG_001.jpg", 1024L, existing),
        )
        assertEquals(
            GalleryExportAlbum.ExportPlan.SkipDuplicate,
            GalleryExportAlbum.planExportName("IMG_001.jpg", 2048L, existing),
        )
        assertEquals(
            GalleryExportAlbum.ExportPlan.WriteAs("IMG_001-3.jpg"),
            GalleryExportAlbum.planExportName("IMG_001.jpg", 4096L, existing),
        )
        assertEquals(
            GalleryExportAlbum.ExportPlan.WriteAs("IMG_002.jpg"),
            GalleryExportAlbum.planExportName("IMG_002.jpg", 1024L, existing),
        )
    }

    @Test fun infersConcreteMimeTypes() {
        assertEquals("image/heic", GalleryExportAlbum.mimeTypeForName("photo.HEIC", "image/*"))
        assertEquals("image/png", GalleryExportAlbum.mimeTypeForName("shot.png", null))
        assertEquals("image/webp", GalleryExportAlbum.mimeTypeForName("pic.bin", "image/webp"))
        assertEquals("image/jpeg", GalleryExportAlbum.mimeTypeForName("unknown", null))
    }
}
