package com.forgerom.app

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest

enum class DownloadPhase { PENDING, RUNNING, PAUSED, SUCCESSFUL, FAILED }

enum class HashStatus { NONE, VERIFYING, VERIFIED, MISMATCH, UNAVAILABLE, ERROR }

data class DownloadSnapshot(
    val phase: DownloadPhase,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val reason: Int,
    val localUri: String?
) {
    val progress: Float?
        get() = if (totalBytes > 0 && downloadedBytes >= 0) {
            (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else null
}

data class EnqueueResult(
    val id: Long,
    val targetPath: String,
    val usedExternalSd: Boolean,
    val fellBackToInternal: Boolean
)

/** Hands ROM files to Android's DownloadManager, tracks progress, and verifies SHA-256 digests. */
object Downloader {

    private val ALLOWED_DOMAINS = setOf(
        "lineageos.org",
        "evolution-x.org",
        "pixelos.net",
        "sourceforge.net",
        "crdroid.net",
        "orangefox.download",
        "twrp.me",
        "github.com",
        "githubusercontent.com",
        "osdn.net"
    )

    /** Only HTTPS downloads from trusted official ROM / recovery hosts are allowed. */
    fun isAllowed(url: String): Boolean {
        val uri = try { Uri.parse(url.trim()) } catch (e: Exception) { return false }
        val scheme = uri.scheme?.lowercase() ?: return false
        val host = uri.host?.lowercase() ?: return false
        if (scheme != "https") return false
        return ALLOWED_DOMAINS.any { domain -> host == domain || host.endsWith(".$domain") }
    }

    fun safeFileName(name: String): String {
        val cleaned = name.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.')
        return cleaned.ifBlank { "rom.zip" }
    }

    /** Public Downloads path where DownloadManager saves [fileName]. */
    fun publicDownloadPath(fileName: String): String {
        val safe = safeFileName(fileName)
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val raw = File(dir, safe).absolutePath
        return ZipPathResolver.normalizeToSdcard(raw)
    }

    /**
     * Enqueues a download into public Downloads or, when [externalSdDir] is supplied (e.g. encrypted device
     * with a mounted microSD card), into that card's app-specific Downloads folder with safe fallback.
     */
    fun enqueueTo(
        context: Context,
        url: String,
        fileName: String,
        externalSdDir: File? = null
    ): EnqueueResult? {
        if (!isAllowed(url)) return null
        val safe = safeFileName(fileName)
        val manager = try {
            context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        } catch (_: Exception) {
            return null
        }

        if (externalSdDir != null) {
            try {
                if (!externalSdDir.exists()) externalSdDir.mkdirs()
                val destFile = File(externalSdDir, safe)
                val sdRequest = DownloadManager.Request(Uri.parse(url.trim()))
                    .setTitle(safe)
                    .setDescription("ForgeROM")
                    .setAllowedOverMetered(true)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationUri(Uri.fromFile(destFile))
                val id = manager.enqueue(sdRequest)
                return EnqueueResult(
                    id = id,
                    targetPath = ZipPathResolver.normalizeToSdcard(destFile.absolutePath),
                    usedExternalSd = true,
                    fellBackToInternal = false
                )
            } catch (_: Exception) {
                // OEM Scoped Storage restrictions may block secondary SD URIs; fall back to Downloads below.
            }
        }

        return try {
            val request = DownloadManager.Request(Uri.parse(url.trim()))
                .setTitle(safe)
                .setDescription("ForgeROM")
                .setAllowedOverMetered(true)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safe)
            val id = manager.enqueue(request)
            EnqueueResult(
                id = id,
                targetPath = publicDownloadPath(safe),
                usedExternalSd = false,
                fellBackToInternal = externalSdDir != null
            )
        } catch (_: Exception) {
            null
        }
    }

    /** Starts a download into public Downloads and returns its DownloadManager ID, or null on failure. */
    fun enqueue(context: Context, url: String, fileName: String): Long? =
        enqueueTo(context, url, fileName, null)?.id

    /** Backward-compatible helper returning true when the download started. */
    fun start(context: Context, url: String, fileName: String): Boolean = enqueue(context, url, fileName) != null

    /** Queries the current status and byte progress of [downloadId], or null if missing. */
    fun query(context: Context, downloadId: Long): DownloadSnapshot? {
        return try {
            val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val cursor = manager.query(DownloadManager.Query().setFilterById(downloadId)) ?: return null
            cursor.use { c ->
                if (!c.moveToFirst()) return null
                val statusIdx = c.getColumnIndex(DownloadManager.COLUMN_STATUS)
                val dlIdx = c.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                val totalIdx = c.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                val reasonIdx = c.getColumnIndex(DownloadManager.COLUMN_REASON)
                val uriIdx = c.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)

                val rawStatus = if (statusIdx >= 0) c.getInt(statusIdx) else DownloadManager.STATUS_PENDING
                val phase = when (rawStatus) {
                    DownloadManager.STATUS_PENDING -> DownloadPhase.PENDING
                    DownloadManager.STATUS_RUNNING -> DownloadPhase.RUNNING
                    DownloadManager.STATUS_PAUSED -> DownloadPhase.PAUSED
                    DownloadManager.STATUS_SUCCESSFUL -> DownloadPhase.SUCCESSFUL
                    DownloadManager.STATUS_FAILED -> DownloadPhase.FAILED
                    else -> DownloadPhase.PENDING
                }
                DownloadSnapshot(
                    phase = phase,
                    downloadedBytes = if (dlIdx >= 0) c.getLong(dlIdx) else 0L,
                    totalBytes = if (totalIdx >= 0) c.getLong(totalIdx) else -1L,
                    reason = if (reasonIdx >= 0) c.getInt(reasonIdx) else 0,
                    localUri = if (uriIdx >= 0) c.getString(uriIdx) else null
                )
            }
        } catch (e: Exception) {
            null
        }
    }

    /** Streams SHA-256 for a file created by DownloadManager (works with Scoped Storage on API 29+). */
    fun sha256ForDownload(context: Context, downloadId: Long, fallbackUri: String? = null, fallbackPath: String? = null): String? {
        try {
            val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            manager.openDownloadedFile(downloadId)?.use { pfd ->
                FileInputStream(pfd.fileDescriptor).use { input ->
                    return sha256Stream(input)
                }
            }
        } catch (_: Exception) {
            // Fall through to ContentResolver / File / root
        }
        if (!fallbackUri.isNullOrBlank()) {
            try {
                context.contentResolver.openInputStream(Uri.parse(fallbackUri))?.use { input ->
                    return sha256Stream(input)
                }
            } catch (_: Exception) {
                // Fall through
            }
        }
        if (!fallbackPath.isNullOrBlank()) {
            try {
                val f = File(fallbackPath)
                if (f.canRead() && f.isFile) {
                    FileInputStream(f).use { input -> return sha256Stream(input) }
                }
            } catch (_: Exception) {
                // Fall through
            }
        }
        return null
    }

    fun sha256ForUri(context: Context, uri: Uri): String? = try {
        context.contentResolver.openInputStream(uri)?.use { sha256Stream(it) }
    } catch (_: Exception) {
        null
    }

    fun sha256Stream(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        BufferedInputStream(input, buffer.size).use { bis ->
            while (true) {
                val read = bis.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun looksLikeZip(context: Context, downloadId: Long): Boolean? = try {
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        manager.openDownloadedFile(downloadId)?.use { pfd ->
            FileInputStream(pfd.fileDescriptor).use { input ->
                val head = ByteArray(2)
                if (input.read(head) < 2) false else head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
            }
        }
    } catch (_: Exception) {
        null
    }

    fun remove(context: Context, downloadId: Long) {
        try {
            val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            manager.remove(downloadId)
        } catch (_: Exception) {
            // Ignore cleanup failures
        }
    }
}
