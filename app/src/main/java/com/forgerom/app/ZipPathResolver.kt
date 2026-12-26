package com.forgerom.app

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File
import java.io.InputStream

data class LocalZipSelection(
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long?,
    val resolvedPath: String?,
    val isZipHeaderValid: Boolean?
)

/** Resolves SAF content:// URIs to filesystem paths usable by TWRP / OrangeFox OpenRecoveryScript. */
object ZipPathResolver {

    fun inspect(context: Context, uri: Uri): LocalZipSelection {
        val (name, size) = readMeta(context, uri)
        val path = resolvePath(context, uri, name, size)?.let { normalizeToSdcard(it) }
        val validHeader = checkZipMagic(context, uri)
        return LocalZipSelection(
            uri = uri,
            displayName = name ?: path?.substringAfterLast('/') ?: "update.zip",
            sizeBytes = size,
            resolvedPath = path,
            isZipHeaderValid = validHeader
        )
    }

    /** Normalizes /storage/emulated/0/... to /sdcard/... which TWRP & OrangeFox understand consistently. */
    fun normalizeToSdcard(path: String): String {
        val trimmed = path.trim()
        return when {
            trimmed.startsWith("/storage/emulated/0/") -> "/sdcard/" + trimmed.removePrefix("/storage/emulated/0/")
            trimmed == "/storage/emulated/0" -> "/sdcard"
            else -> trimmed
        }
    }

    private fun readMeta(context: Context, uri: Uri): Pair<String?, Long?> {
        var name: String? = null
        var size: Long? = null
        try {
            val cursor: Cursor? = context.contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null
            )
            cursor?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) name = c.getString(nameIdx)?.takeIf { it.isNotBlank() }
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) {
                        val s = c.getLong(sizeIdx)
                        if (s > 0) size = s
                    }
                }
            }
        } catch (e: Exception) {
            // Best-effort metadata read
        }
        return name to size
    }

    private fun checkZipMagic(context: Context, uri: Uri): Boolean? = try {
        context.contentResolver.openInputStream(uri)?.use { input: InputStream ->
            val buf = ByteArray(2)
            if (input.read(buf) < 2) false
            else buf[0] == 'P'.code.toByte() && buf[1] == 'K'.code.toByte()
        }
    } catch (e: Exception) {
        null
    }

    private fun resolvePath(context: Context, uri: Uri, displayName: String?, sizeBytes: Long?): String? {
        if (uri.scheme == "file") return uri.path

        if (DocumentsContract.isDocumentUri(context, uri)) {
            val docId = try { DocumentsContract.getDocumentId(uri) } catch (e: Exception) { null } ?: return null
            when (uri.authority) {
                "com.android.externalstorage.documents" -> {
                    val split = docId.split(":", limit = 2)
                    if (split.size == 2) {
                        val type = split[0]
                        val rel = split[1].trimStart('/')
                        return if (type.equals("primary", ignoreCase = true)) {
                            "/sdcard/$rel"
                        } else {
                            "/storage/$type/$rel"
                        }
                    }
                }
                "com.android.providers.downloads.documents" -> {
                    if (docId.startsWith("raw:")) {
                        return docId.removePrefix("raw:")
                    }
                    // On Android 10+, DownloadManager/SAF may return "msf:<id>"
                    val queried = queryDataColumn(context, uri)
                    if (!queried.isNullOrBlank()) return queried
                    if (!displayName.isNullOrBlank()) {
                        val candidate = File("/storage/emulated/0/Download", displayName)
                        if (candidate.exists() && (sizeBytes == null || candidate.length() == sizeBytes)) {
                            return candidate.absolutePath
                        }
                        return "/sdcard/Download/$displayName"
                    }
                }
                "com.android.providers.media.documents" -> {
                    val split = docId.split(":", limit = 2)
                    if (split.size == 2) {
                        val id = split[1]
                        val contentUri = MediaStore.Files.getContentUri("external")
                        val data = queryDataColumn(context, contentUri, "_id=?", arrayOf(id))
                        if (!data.isNullOrBlank()) return data
                    }
                }
            }
        }

        val queried = queryDataColumn(context, uri)
        if (!queried.isNullOrBlank()) return queried
        if (!displayName.isNullOrBlank()) {
            val candidate = File("/storage/emulated/0/Download", displayName)
            if (candidate.exists() && (sizeBytes == null || candidate.length() == sizeBytes)) {
                return candidate.absolutePath
            }
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun queryDataColumn(
        context: Context,
        uri: Uri,
        selection: String? = null,
        selectionArgs: Array<String>? = null
    ): String? = try {
        context.contentResolver.query(
            uri, arrayOf(MediaStore.MediaColumns.DATA), selection, selectionArgs, null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                if (idx >= 0) cursor.getString(idx)?.takeIf { it.startsWith("/") } else null
            } else null
        }
    } catch (e: Exception) {
        null
    }
}
