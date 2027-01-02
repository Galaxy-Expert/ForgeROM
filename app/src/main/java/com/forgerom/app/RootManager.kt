package com.forgerom.app

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
 * Handles root checks via topjohnwu's libsu (Magisk, KernelSU, KernelSU Next, APatch, SukiSU),
 * OpenRecoveryScript queuing for TWRP/OrangeFox, and rebooting into recovery.
 * Never wipes or formats data unless the user explicitly opts into `wipe data`.
 */
object RootManager {

    private const val SHELL_TIMEOUT_SECONDS = 60L

    private val ORS_DIRS = listOf(
        "/cache/recovery",
        "/data/cache/recovery"
    )

    private val ROOT_MANAGER_PACKAGES = listOf(
        "com.topjohnwu.magisk" to "Magisk",
        "me.weishu.kernelsu" to "KernelSU",
        "com.rifsxd.ksunext" to "KernelSU Next",
        "me.bmax.apatch" to "APatch",
        "com.sukisu.ultra" to "SukiSU Ultra"
    )

    @Volatile
    private var configured = false

    @Synchronized
    private fun ensureConfigured() {
        if (!configured && Shell.getCachedShell() == null) {
            try {
                Shell.enableVerboseLogging = false
                Shell.setDefaultBuilder(
                    Shell.Builder.create()
                        .setFlags(Shell.FLAG_REDIRECT_STDERR)
                        .setTimeout(SHELL_TIMEOUT_SECONDS)
                )
            } catch (_: IllegalStateException) {
                // Main shell was already initialized elsewhere.
            }
            configured = true
        }
    }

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

    /** Returns the installed root manager label (e.g. Magisk, KernelSU) or null if hidden/absent. */
    fun findRootManagerLabel(context: Context): String? {
        val pm = context.packageManager
        for ((pkg, label) in ROOT_MANAGER_PACKAGES) {
            if (pm.getLaunchIntentForPackage(pkg) != null) return label
        }
        return null
    }

    /** Opens the first detected root manager app. Returns true if a manager activity was launched. */
    fun openRootManager(context: Context): Boolean {
        val pm = context.packageManager
        for ((pkg, _) in ROOT_MANAGER_PACKAGES) {
            val intent = pm.getLaunchIntentForPackage(pkg) ?: continue
            return try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            } catch (_: Exception) {
                false
            }
        }
        return false
    }

    /**
     * Requests or re-checks root access through libsu's persistent shell.
     * Closes any previously cached non-root shell so granting permission in Magisk takes effect immediately.
     */
    suspend fun checkRoot(): RootCheckResult = withContext(Dispatchers.IO) {
        ensureConfigured()
        try {
            val cached = Shell.getCachedShell()
            if (cached != null && !cached.isRoot) {
                runCatching { cached.close() }
            }

            val startMs = SystemClock.elapsedRealtime()
            val shell = Shell.getShell()
            val elapsedMs = SystemClock.elapsedRealtime() - startMs

            if (shell.isRoot) {
                val out = ArrayList<String>()
                val err = ArrayList<String>()
                val idRes = shell.newJob().add("id").to(out, err).exec()
                val text = (out + err).joinToString("\n").trim()
                if (idRes.isSuccess && text.contains("uid=0")) {
                    return@withContext RootCheckResult(RootStatus.GRANTED, "libsu", text)
                }
                return@withContext RootCheckResult(
                    RootStatus.DENIED,
                    "libsu",
                    text.ifBlank { "id exit=${idRes.code}" }
                )
            }

            if (elapsedMs >= (SHELL_TIMEOUT_SECONDS - 2) * 1000L) {
                return@withContext RootCheckResult(
                    RootStatus.TIMEOUT,
                    null,
                    "Timed out after ${elapsedMs / 1000}s waiting for superuser response (status=${shell.status})"
                )
            }

            val suDetected = detectSuBinaryWithoutPrompt(shell)
            if (!suDetected.first) {
                RootCheckResult(
                    RootStatus.NOT_FOUND,
                    null,
                    "No su binary detected (libsu status=${shell.status})"
                )
            } else {
                RootCheckResult(
                    RootStatus.DENIED,
                    suDetected.second,
                    "Denied by root manager or stale Deny rule (su=${suDetected.second}, status=${shell.status})"
                )
            }
        } catch (e: Exception) {
            RootCheckResult(RootStatus.ERROR, null, e.message ?: e.javaClass.simpleName)
        }
    }

    /** Checks PATH and common su locations inside a non-root shell without invoking su. */
    private fun detectSuBinaryWithoutPrompt(nonRootShell: Shell): Pair<Boolean, String?> {
        return try {
            val out = ArrayList<String>()
            val cmd = "(command -v su || for p in /system/bin/su /system/xbin/su /sbin/su /debug_ramdisk/su /vendor/bin/su; do [ -e \"\$p\" ] && echo \"\$p\" && break; done)"
            nonRootShell.newJob().add(cmd).to(out, ArrayList()).exec()
            val found = out.firstOrNull { it.trim().startsWith("/") || it.trim() == "su" }?.trim()
            (found != null) to found
        } catch (_: Exception) {
            false to null
        }
    }

    /** Backward-compatible boolean helper. */
    suspend fun requestRoot(): Boolean = checkRoot().granted

    /** Executes a shell command on the active libsu root shell with optional OS-level timeout. */
    private suspend fun runRoot(command: String, timeoutSeconds: Long = 15): ExecResult = withContext(Dispatchers.IO) {
        ensureConfigured()
        try {
            val cached = Shell.getCachedShell()
            val shell = if (cached != null && cached.isRoot) cached else Shell.getShell()
            if (!shell.isRoot) {
                return@withContext ExecResult(exitCode = 13, output = "Permission denied (non-root shell)", timedOut = false)
            }
            val wrapped = if (timeoutSeconds > 0) {
                "if command -v timeout >/dev/null 2>&1; then timeout $timeoutSeconds sh -c ${shellQuote(command)}; else $command; fi"
            } else {
                command
            }
            val out = ArrayList<String>()
            val err = ArrayList<String>()
            val res = shell.newJob().add(wrapped).to(out, err).exec()
            val combined = buildString {
                for (line in out) {
                    if (length < 16_384) append(line).append('\n')
                }
                for (line in err) {
                    if (length < 16_384) append(line).append('\n')
                }
            }
            ExecResult(
                exitCode = res.code,
                output = combined,
                timedOut = res.code == 124
            )
        } catch (e: Exception) {
            ExecResult(exitCode = -1, output = e.message ?: e.javaClass.simpleName, timedOut = false)
        }
    }

    /** Detects a writable directory for OpenRecoveryScript (/cache/recovery or /data/cache/recovery). */
    suspend fun probeOpenRecoveryScript(): OrsProbe = withContext(Dispatchers.IO) {
        val script = buildString {
            append("(for d in /cache/recovery /data/cache/recovery; do ")
            append("parent=\$(dirname \"\$d\"); ")
            append("if [ -d \"\$parent\" ]; then ")
            append("mkdir -p \"\$d\" 2>/dev/null; ")
            append("if [ -d \"\$d\" ] && [ -w \"\$d\" ]; then ")
            append("echo \"DIR:\$d\"; ")
            append("if [ -f \"\$d/openrecoveryscript\" ]; then echo \"HAS_SCRIPT:1\"; fi; ")
            append("break; ")
            append("fi; fi; done)")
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
     * Writes an OpenRecoveryScript containing `install <zipPath>`, plus `wipe data` after install
     * ONLY when [wipeData] is explicitly true (so a failed install never leaves data wiped).
     * Never writes `format data`.
     */
    suspend fun queueZipInstall(zipPath: String, rebootNow: Boolean, wipeData: Boolean = false): RootActionResult {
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
        val installLine = "install $cleanPath"
        val args = if (wipeData) {
            "${shellQuote(installLine)} ${shellQuote("wipe data")}"
        } else {
            shellQuote(installLine)
        }
        val writeCmd = "mkdir -p ${shellQuote(dir)} && printf '%s\\n' $args > ${shellQuote(scriptPath)} && chmod 644 ${shellQuote(scriptPath)} && sync && cat ${shellQuote(scriptPath)}"
        val writeRes = runRoot(writeCmd, timeoutSeconds = 12)
        val hasWipe = !wipeData || writeRes.output.lineSequence().any { it.trim() == "wipe data" }
        if (writeRes.timedOut || writeRes.exitCode != 0 || !writeRes.output.contains(installLine) || !hasWipe) {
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
}
