package com.forgerom.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit

enum class RootStatus { UNKNOWN, GRANTED, DENIED, NOT_FOUND, TIMEOUT, ERROR }

data class RootCheckResult(
    val status: RootStatus,
    val suPath: String? = null,
    val detail: String = ""
) {
    val granted: Boolean get() = status == RootStatus.GRANTED
}

data class OrsProbe(
    val writableDir: String? = null,
    val queuedScript: String? = null,
    val detail: String = ""
) {
    val ready: Boolean get() = writableDir != null
}

data class RootActionResult(
    val ok: Boolean,
    val message: String = "",
    val errorCode: String = ""
)

/**
 * Handles root checks (Magisk, KernelSU, APatch...), OpenRecoveryScript queuing for TWRP/OrangeFox,
 * and rebooting into recovery. Never writes wipe/format commands automatically.
 */
object RootManager {

    private val SU_CANDIDATES = listOf(
        "su",
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/debug_ramdisk/su"
    )

    private val ORS_DIRS = listOf(
        "/cache/recovery",
        "/data/cache/recovery"
    )

    @Volatile
    private var lastSuPath: String = "su"

    /** POSIX single-quote escaping to prevent shell injection on file paths. */
    fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    /** Validates that [path] is safe to put on an OpenRecoveryScript `install` line. */
    fun isSafeZipPath(path: String): Boolean {
        val p = path.trim()
        if (!p.startsWith("/")) return false
        if (!p.lowercase().endsWith(".zip")) return false
        if (p.any { it == '\n' || it == '\r' || it == '\u0000' || it.code < 0x20 }) return false
        return true
    }

    /**
     * Checks whether superuser access works and reports why it failed if not.
     * Triggers the root manager permission prompt the first time.
     */
    suspend fun checkRoot(): RootCheckResult = withContext(Dispatchers.IO) {
        var sawBinary = false
        var lastError = ""
        for (bin in SU_CANDIDATES) {
            try {
                val res = exec(bin, "-c", "id", timeoutSeconds = 60)
                sawBinary = true
                if (res.timedOut) {
                    return@withContext RootCheckResult(RootStatus.TIMEOUT, bin, "Timed out waiting for superuser prompt")
                }
                if (res.output.contains("uid=0")) {
                    lastSuPath = bin
                    return@withContext RootCheckResult(RootStatus.GRANTED, bin, res.output.trim())
                }
                lastError = res.output.trim().ifBlank { "exit=${res.exitCode}" }
                // If `su` itself responded with denied, don't keep triggering repeated prompts.
                if (bin == "su" && res.exitCode != 127) {
                    return@withContext RootCheckResult(RootStatus.DENIED, bin, lastError)
                }
            } catch (e: IOException) {
                val msg = e.message.orEmpty()
                if (!msg.contains("ENOENT", ignoreCase = true) && !msg.contains("No such file", ignoreCase = true)) {
                    sawBinary = true
                    lastError = msg
                }
            } catch (e: Exception) {
                return@withContext RootCheckResult(RootStatus.ERROR, bin, e.message ?: e.javaClass.simpleName)
            }
        }
        if (!sawBinary) {
            RootCheckResult(RootStatus.NOT_FOUND, null, "No su binary found")
        } else {
            RootCheckResult(RootStatus.DENIED, null, lastError)
        }
    }

    /** Backward-compatible boolean helper. */
    suspend fun requestRoot(): Boolean = checkRoot().granted

    /** Runs a command through root with a strict timeout. */
    private suspend fun runRoot(command: String, timeoutSeconds: Long = 15): ExecResult = withContext(Dispatchers.IO) {
        try {
            exec(lastSuPath, "-c", command, timeoutSeconds = timeoutSeconds)
        } catch (e: Exception) {
            ExecResult(exitCode = -1, output = e.message ?: e.javaClass.simpleName, timedOut = false)
        }
    }

    /** Detects a writable directory for OpenRecoveryScript (/cache/recovery or /data/cache/recovery). */
    suspend fun probeOpenRecoveryScript(): OrsProbe = withContext(Dispatchers.IO) {
        val script = buildString {
            append("for d in /cache/recovery /data/cache/recovery; do ")
            append("parent=${'$'}(dirname \"${'$'}d\"); ")
            append("if [ -d \"${'$'}parent\" ]; then ")
            append("mkdir -p \"${'$'}d\" 2>/dev/null; ")
            append("if [ -d \"${'$'}d\" ] && [ -w \"${'$'}d\" ]; then ")
            append("echo \"DIR:${'$'}d\"; ")
            append("if [ -f \"${'$'}d/openrecoveryscript\" ]; then echo \"HAS_SCRIPT:1\"; fi; ")
            append("break; ")
            append("fi; fi; done")
        }
        val res = runRoot(script, timeoutSeconds = 10)
        if (res.timedOut) return@withContext OrsProbe(null, null, "timeout")
        var dir: String? = null
        var hasScript = false
        for (line in res.output.lineSequence()) {
            val t = line.trim()
            if (t.startsWith("DIR:")) dir = t.removePrefix("DIR:")
            if (t == "HAS_SCRIPT:1") hasScript = true
        }
        val queued = if (dir != null && hasScript) {
            val catRes = runRoot("cat ${shellQuote("$dir/openrecoveryscript")}", timeoutSeconds = 8)
            catRes.output.trim().takeIf { it.isNotBlank() && catRes.exitCode == 0 }
        } else null
        OrsProbe(writableDir = dir, queuedScript = queued, detail = res.output.trim())
    }

    /** Checks whether [path] exists and is non-empty from root context. */
    suspend fun verifyFileExists(path: String): RootActionResult {
        if (!isSafeZipPath(path)) return RootActionResult(false, "Invalid .zip path", "invalid_path")
        val q = shellQuote(path.trim())
        val res = runRoot("if [ -f $q ] && [ -s $q ]; then echo OK; else echo MISSING; fi", timeoutSeconds = 10)
        return when {
            res.timedOut -> RootActionResult(false, "Root command timed out", "timeout")
            res.output.lineSequence().any { it.trim() == "OK" } -> RootActionResult(true)
            else -> RootActionResult(false, res.output.trim().ifBlank { path }, "missing")
        }
    }

    /** Computes SHA-256 via root `sha256sum` when Android scoped storage blocks direct reads. */
    suspend fun sha256AsRoot(path: String): String? {
        if (!isSafeZipPath(path)) return null
        val q = shellQuote(path.trim())
        val res = runRoot("sha256sum $q", timeoutSeconds = 180)
        if (res.timedOut || res.exitCode != 0) return null
        val hash = res.output.trim().substringBefore(' ').substringBefore('\t').lowercase()
        return hash.takeIf { it.length == 64 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' } }
    }

    /**
     * Writes an OpenRecoveryScript containing ONLY `install <zipPath>` (never wipes or formats data)
     * and optionally reboots straight into recovery.
     */
    suspend fun queueZipInstall(zipPath: String, rebootNow: Boolean): RootActionResult {
        val cleanPath = zipPath.trim()
        if (!isSafeZipPath(cleanPath)) {
            return RootActionResult(false, "Invalid zip path", "invalid_path")
        }
        val exists = verifyFileExists(cleanPath)
        if (!exists.ok) {
            return RootActionResult(false, cleanPath, exists.errorCode.ifBlank { "missing" })
        }
        val probe = probeOpenRecoveryScript()
        val dir = probe.writableDir ?: return RootActionResult(false, "No writable recovery script directory", "no_ors_dir")
        val scriptPath = "$dir/openrecoveryscript"
        val line = "install $cleanPath"
        val writeCmd = "mkdir -p ${shellQuote(dir)} && printf '%s\\n' ${shellQuote(line)} > ${shellQuote(scriptPath)} && chmod 644 ${shellQuote(scriptPath)} && sync && cat ${shellQuote(scriptPath)}"
        val writeRes = runRoot(writeCmd, timeoutSeconds = 12)
        if (writeRes.timedOut || writeRes.exitCode != 0 || !writeRes.output.contains(line)) {
            return RootActionResult(false, writeRes.output.trim(), "write_failed")
        }
        if (rebootNow) {
            val rebootRes = rebootRecovery()
            if (!rebootRes.ok) return rebootRes
        }
        return RootActionResult(true, scriptPath)
    }

    /** Removes any queued OpenRecoveryScript file from standard locations. */
    suspend fun clearOpenRecoveryScript(): RootActionResult {
        val targets = ORS_DIRS.joinToString(" ") { shellQuote("$it/openrecoveryscript") }
        val res = runRoot("rm -f $targets && sync", timeoutSeconds = 10)
        return if (!res.timedOut && res.exitCode == 0) {
            RootActionResult(true)
        } else {
            RootActionResult(false, res.output.trim(), "clear_failed")
        }
    }

    /** Reboots the device into recovery mode using root. */
    suspend fun rebootRecovery(): RootActionResult {
        val res = runRoot("sync && (reboot recovery || svc power reboot recovery)", timeoutSeconds = 10)
        return if (!res.timedOut && res.exitCode == 0) {
            RootActionResult(true)
        } else if (res.timedOut) {
            RootActionResult(false, "Reboot command timed out", "timeout")
        } else {
            RootActionResult(false, res.output.trim(), "reboot_failed")
        }
    }

    private data class ExecResult(val exitCode: Int, val output: String, val timedOut: Boolean)

    private fun exec(binary: String, vararg args: String, timeoutSeconds: Long): ExecResult {
        val cmd = ArrayList<String>(1 + args.size)
        cmd += binary
        cmd.addAll(args)
        val process = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val buf = StringBuilder()
        val readerThread = Thread {
            try {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        if (buf.length < 16_384) {
                            buf.append(line).append('\n')
                        }
                    }
                }
            } catch (_: IOException) {
            }
        }
        readerThread.isDaemon = true
        readerThread.start()

        val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            process.waitFor(2, TimeUnit.SECONDS)
            readerThread.join(500)
            return ExecResult(exitCode = -1, output = buf.toString(), timedOut = true)
        }
        readerThread.join(1000)
        return ExecResult(exitCode = process.exitValue(), output = buf.toString(), timedOut = false)
    }
}
