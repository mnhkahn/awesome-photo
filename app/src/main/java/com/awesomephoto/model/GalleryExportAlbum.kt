package com.awesomephoto.model

import android.Manifest
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.annotation.RequiresApi
import java.util.Locale

object GalleryExportAlbum {
    data class AlbumTarget(val name: String, val relativePathNoSlash: String) {
        val relativePath: String get() = "$relativePathNoSlash/"
    }

    val LANDSCAPE = AlbumTarget("AwesomePhoto-Landscape", "Pictures/AwesomePhoto-Landscape")
    val PORTRAIT = AlbumTarget("AwesomePhoto-Portrait", "Pictures/AwesomePhoto-Portrait")
    val ALL_TARGETS = listOf(LANDSCAPE, PORTRAIT)

    data class ExportResult(
        val landscapeExported: Int,
        val portraitExported: Int,
        val skipped: Int,
    ) {
        val totalExported: Int get() = landscapeExported + portraitExported
    }

    sealed interface ExportPlan {
        data object SkipDuplicate : ExportPlan
        data class WriteAs(val displayName: String) : ExportPlan
    }

    fun targetFor(orientation: Orientation): AlbumTarget = when (orientation) {
        Orientation.PORTRAIT -> PORTRAIT
        Orientation.LANDSCAPE, Orientation.ALL -> LANDSCAPE
    }

    fun combineWithExcludeExported(
        baseSelection: String,
        baseArgs: Array<String>,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): Pair<String, Array<String>> {
        if (sdkInt < Build.VERSION_CODES.Q) return baseSelection to baseArgs
        val perTarget = ALL_TARGETS.joinToString(" AND ") {
            "${MediaStore.MediaColumns.RELATIVE_PATH} != ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} NOT LIKE ?"
        }
        val clause = "(${MediaStore.MediaColumns.RELATIVE_PATH} IS NULL OR ($perTarget))"
        val selection = if (baseSelection.isBlank()) clause else "($baseSelection) AND $clause"
        val excludeArgs = ALL_TARGETS.flatMap { listOf(it.relativePathNoSlash, "${it.relativePath}%") }.toTypedArray()
        return selection to (baseArgs + excludeArgs)
    }

    fun mimeTypeForName(displayName: String, resolvedMime: String? = null): String {
        val candidate = resolvedMime?.trim()?.lowercase(Locale.US)
        if (candidate != null && candidate.startsWith("image/") && candidate != "image/*") return candidate
        return when (displayName.substringAfterLast('.', "").lowercase(Locale.US)) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            "tif", "tiff" -> "image/tiff"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            else -> "image/jpeg"
        }
    }

    fun planExportName(
        requestedName: String,
        sourceSize: Long,
        existingByName: Map<String, Set<Long>>,
    ): ExportPlan {
        val cleanName = requestedName.trim().ifBlank { "photo.jpg" }
        val dot = cleanName.lastIndexOf('.')
        val stem = if (dot > 0) cleanName.substring(0, dot) else cleanName
        val extension = if (dot > 0) cleanName.substring(dot) else ""
        var index = 1
        while (true) {
            val candidate = if (index == 1) cleanName else "$stem-$index$extension"
            val existingSizes = existingByName[candidate]
            if (existingSizes.isNullOrEmpty()) return ExportPlan.WriteAs(candidate)
            if (sourceSize > 0L && sourceSize in existingSizes) return ExportPlan.SkipDuplicate
            index++
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    fun exportToGallery(context: Context, candidates: List<PhotoCandidate>): ExportResult {
        val resolver = context.contentResolver
        val existingByTarget = ALL_TARGETS.associateWith { loadExistingAlbumFiles(resolver, it) }
        val canReadOriginal = context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
        var landscapeExported = 0
        var portraitExported = 0
        var skipped = 0

        for (candidate in candidates) {
            val target = targetFor(candidate.orientation)
            val existingByName = existingByTarget.getValue(target)
            val sourceSize = querySourceSize(resolver, candidate.uri)
            val plan = planExportName(candidate.displayName, sourceSize, existingByName)
            if (plan is ExportPlan.SkipDuplicate) {
                skipped++
                continue
            }
            val targetName = (plan as ExportPlan.WriteAs).displayName
            val input = openSourceStream(resolver, candidate.uri, canReadOriginal) ?: continue
            input.use { source ->
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, targetName)
                    put(MediaStore.Images.Media.MIME_TYPE, mimeTypeForName(targetName, resolver.getType(candidate.uri)))
                    put(MediaStore.Images.Media.RELATIVE_PATH, target.relativePath)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                    if (candidate.dateMs > 0L) put(MediaStore.Images.Media.DATE_TAKEN, candidate.dateMs)
                }
                val targetUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return@use
                try {
                    val output = resolver.openOutputStream(targetUri)
                        ?: throw IllegalStateException("Cannot open output stream for $targetName")
                    val written = output.use { destination -> source.copyTo(destination) }
                    val publish = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                    resolver.update(targetUri, publish, null, null)
                    val recordedSize = if (sourceSize > 0L) sourceSize else written
                    existingByName.getOrPut(targetName) { mutableSetOf() }.add(recordedSize)
                    if (target == PORTRAIT) portraitExported++ else landscapeExported++
                } catch (error: Exception) {
                    resolver.delete(targetUri, null, null)
                    throw error
                }
            }
        }
        return ExportResult(
            landscapeExported = landscapeExported,
            portraitExported = portraitExported,
            skipped = skipped,
        )
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun loadExistingAlbumFiles(
        resolver: ContentResolver,
        target: AlbumTarget,
    ): MutableMap<String, MutableSet<Long>> {
        val existing = mutableMapOf<String, MutableSet<Long>>()
        val projection = arrayOf(MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.SIZE)
        val selection = "(${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR ${MediaStore.MediaColumns.RELATIVE_PATH} = ?) AND ${MediaStore.MediaColumns.IS_PENDING} = 0"
        val args = arrayOf(target.relativePath, target.relativePathNoSlash)
        resolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, projection, selection, args, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
            val sizeIdx = cursor.getColumnIndex(MediaStore.Images.Media.SIZE)
            if (nameIdx < 0 || sizeIdx < 0) return existing
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameIdx) ?: continue
                val size = cursor.getLong(sizeIdx)
                existing.getOrPut(name) { mutableSetOf() }.add(size)
            }
        }
        return existing
    }

    private fun querySourceSize(resolver: ContentResolver, uri: Uri): Long {
        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) return cursor.getLong(sizeIdx)
            }
        }
        return -1L
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun openSourceStream(resolver: ContentResolver, uri: Uri, canReadOriginal: Boolean) =
        if (canReadOriginal) {
            try {
                resolver.openInputStream(MediaStore.setRequireOriginal(uri))
            } catch (_: SecurityException) {
                resolver.openInputStream(uri)
            } catch (_: UnsupportedOperationException) {
                resolver.openInputStream(uri)
            }
        } else {
            resolver.openInputStream(uri)
        }
}
