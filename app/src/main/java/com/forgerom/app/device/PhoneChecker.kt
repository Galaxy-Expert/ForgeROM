package com.forgerom.app.device

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.text.format.Formatter
import androidx.annotation.StringRes
import com.forgerom.app.R
import com.forgerom.app.RootManager
import com.forgerom.app.ai.UiText
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

enum class CheckStatus { OK, WARN, INFO, UNKNOWN }

enum class RomMatchType { SAME_ROM, DIFFERENT_ROM, UNKNOWN }

data class ExternalSdInfo(
    val rootPath: String,
    val downloadDir: File,
    val freeBytes: Long
)

data class PhoneCheck(
    @StringRes val title: Int,
    val status: CheckStatus,
    val value: UiText?,
    val hint: UiText? = null
)

data class PhoneInfo(
    val checks: List<PhoneCheck>,
    val technical: Map<String, String>,  // label/property -> value, in English, for copying and reports
    val isEncrypted: Boolean? = null,
    val cryptoState: String? = null,
    val cryptoType: String? = null,
    val currentRomFamily: String? = null,
    val currentRomLabel: String? = null,
    val externalSd: ExternalSdInfo? = null
) {
    val reportText: String get() = technical.entries.joinToString("\n") { "${it.key}: ${it.value}" }
}

/** Reads device readiness info without root (unless [checkRootRecovery] is explicitly requested). Never modifies anything. */
object PhoneChecker {
    private const val MIN_BATTERY = 80
    private const val MIN_FREE_BYTES = 8L * 1024 * 1024 * 1024

    suspend fun collect(context: Context, checkRootRecovery: Boolean = false): PhoneInfo {
        val checks = ArrayList<PhoneCheck>()
        val tech = LinkedHashMap<String, String>()
        tech["Model"] = Build.MODEL.orEmpty()
        tech["Device"] = Build.DEVICE.orEmpty()
        tech["Android"] = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"

        /** Reads a system property and records it in the technical list. */
        fun p(key: String): String? {
            val v = prop(key)
            tech[key] = v ?: "n/a"
            return v
        }
        fun yesNo(b: Boolean?) = UiText.res(
            when (b) {
                true -> R.string.value_yes
                false -> R.string.value_no
                null -> R.string.value_unknown
            }
        )
        fun onOff(b: Boolean?) = UiText.res(
            when (b) {
                true -> R.string.value_on
                false -> R.string.value_off
                null -> R.string.value_unknown
            }
        )

        // ---- Battery ----
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val percent = battery?.let {
            PhoneLogic.percent(it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), it.getIntExtra(BatteryManager.EXTRA_SCALE, -1))
        }
        val charging = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        if (percent == null) {
            checks += PhoneCheck(R.string.check_battery, CheckStatus.UNKNOWN, UiText.res(R.string.value_unknown))
        } else {
            val value = if (charging) UiText.res(R.string.value_charging, "$percent%") else UiText.raw("$percent%")
            checks += if (percent >= MIN_BATTERY) {
                PhoneCheck(R.string.check_battery, CheckStatus.OK, value)
            } else {
                PhoneCheck(R.string.check_battery, CheckStatus.WARN, value, UiText.res(R.string.hint_battery))
            }
        }
        tech["Battery"] = if (percent == null) "n/a" else "$percent%" + if (charging) " (charging)" else ""

        // ---- Free storage ----
        val free = try { StatFs(Environment.getDataDirectory().path).availableBytes } catch (e: Exception) { null }
        if (free == null) {
            checks += PhoneCheck(R.string.check_storage, CheckStatus.UNKNOWN, UiText.res(R.string.value_unknown))
        } else {
            val value = UiText.raw(Formatter.formatShortFileSize(context, free))
            checks += if (free >= MIN_FREE_BYTES) {
                PhoneCheck(R.string.check_storage, CheckStatus.OK, value)
            } else {
                PhoneCheck(R.string.check_storage, CheckStatus.WARN, value, UiText.res(R.string.hint_storage))
            }
        }
        tech["Free storage"] = free?.let { "${it / (1024 * 1024)} MB" } ?: "n/a"

        // ---- Removable microSD detection (rootless, app-specific Downloads folder) ----
        val externalSd = findExternalSd(context)
        tech["External SD"] = externalSd?.let { "${it.rootPath} (${it.freeBytes / (1024 * 1024)} MB free)" } ?: "none"

        // ---- Device encryption (rootless via getprop) ----
        val cryptoState = p("ro.crypto.state")
        val cryptoType = p("ro.crypto.type")
        val isEncrypted: Boolean? = when (cryptoState?.lowercase()) {
            "encrypted" -> true
            "unencrypted", "unsupported" -> false
            else -> null
        }
        checks += when (isEncrypted) {
            true -> {
                val label = when (cryptoType?.lowercase()) {
                    "file" -> UiText.res(R.string.value_encrypted_fbe)
                    "block" -> UiText.res(R.string.value_encrypted_fde)
                    else -> UiText.res(R.string.value_encrypted)
                }
                PhoneCheck(R.string.check_encryption, CheckStatus.WARN, label, UiText.res(R.string.hint_encrypted))
            }
            false -> PhoneCheck(R.string.check_encryption, CheckStatus.OK, UiText.res(R.string.value_unencrypted))
            null -> PhoneCheck(R.string.check_encryption, CheckStatus.UNKNOWN, UiText.res(R.string.value_unknown))
        }

        // ---- Developer options and USB debugging ----
        fun setting(name: String): Boolean? =
            try { Settings.Global.getInt(context.contentResolver, name) != 0 } catch (e: Exception) { null }

        val devOptions = setting(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED)
        checks += when (devOptions) {
            true -> PhoneCheck(R.string.check_devopts, CheckStatus.OK, onOff(true))
            false -> PhoneCheck(R.string.check_devopts, CheckStatus.WARN, onOff(false), UiText.res(R.string.hint_devopts))
            null -> PhoneCheck(R.string.check_devopts, CheckStatus.UNKNOWN, onOff(null))
        }
        val adb = setting(Settings.Global.ADB_ENABLED)
        checks += when (adb) {
            true -> PhoneCheck(R.string.check_usbdebug, CheckStatus.OK, onOff(true))
            false -> PhoneCheck(R.string.check_usbdebug, CheckStatus.WARN, onOff(false), UiText.res(R.string.hint_usbdebug))
            null -> PhoneCheck(R.string.check_usbdebug, CheckStatus.UNKNOWN, onOff(null))
        }
        tech["Developer options"] = devOptions?.toString() ?: "n/a"
        tech["USB debugging"] = adb?.toString() ?: "n/a"

        // ---- OEM unlocking ----
        val oemSupported = PhoneLogic.flag(p("ro.oem_unlock_supported"))
        val oemAllowed = PhoneLogic.flag(p("sys.oem_unlock_allowed"))
        checks += when {
            oemSupported == false -> PhoneCheck(
                R.string.check_oemunlock, CheckStatus.WARN,
                UiText.res(R.string.value_not_supported), UiText.res(R.string.hint_oem_unsupported)
            )
            oemAllowed == true -> PhoneCheck(R.string.check_oemunlock, CheckStatus.OK, onOff(true))
            oemAllowed == false -> PhoneCheck(
                R.string.check_oemunlock, CheckStatus.WARN, onOff(false), UiText.res(R.string.hint_oem_off)
            )
            else -> PhoneCheck(R.string.check_oemunlock, CheckStatus.UNKNOWN, UiText.res(R.string.value_unknown))
        }

        // ---- Bootloader state (what the phone reports right now) ----
        val locked = PhoneLogic.bootloaderLocked(
            p("ro.boot.flash.locked"), p("ro.boot.vbmeta.device_state"), p("ro.boot.verifiedbootstate")
        )
        checks += when (locked) {
            true -> PhoneCheck(
                R.string.check_bootloader, CheckStatus.INFO,
                UiText.res(R.string.value_locked), UiText.res(R.string.hint_bootloader_locked)
            )
            false -> PhoneCheck(R.string.check_bootloader, CheckStatus.OK, UiText.res(R.string.value_unlocked))
            null -> PhoneCheck(R.string.check_bootloader, CheckStatus.UNKNOWN, UiText.res(R.string.value_unknown))
        }

        // ---- Partition layout ----
        fun infoFlag(title: Int, b: Boolean?) =
            PhoneCheck(title, if (b == null) CheckStatus.UNKNOWN else CheckStatus.INFO, yesNo(b))
        checks += infoFlag(R.string.check_ab, PhoneLogic.flag(p("ro.build.ab_update")))
        checks += infoFlag(R.string.check_treble, PhoneLogic.flag(p("ro.treble.enabled")))
        checks += infoFlag(R.string.check_dynamic, PhoneLogic.flag(p("ro.boot.dynamic_partitions")))
        p("ro.boot.slot_suffix")?.let { slot ->
            checks += PhoneCheck(R.string.check_slot, CheckStatus.INFO, UiText.raw(slot))
        }

        // ---- Current ROM / OS identification (rootless, used to warn on cross-ROM switches) ----
        val lineageVer = p("ro.lineage.version")
        val crdroidVer = p("ro.crdroid.version")
        val evoVer = p("ro.evolution.version") ?: p("ro.evolution.build.version")
        val pixelOsVer = p("ro.pixelos.version")
        val modVersion = p("ro.modversion")
        val oneUiVer = p("ro.build.version.oneui")
        val miuiVer = p("ro.miui.ui.version.name") ?: p("ro.mi.os.version.name")
        val displayId = p("ro.build.display.id")
        val (romFamily, romLabel) = detectCurrentRom(
            lineageVer = lineageVer,
            crdroidVer = crdroidVer,
            evoVer = evoVer,
            pixelOsVer = pixelOsVer,
            modVersion = modVersion,
            oneUiVer = oneUiVer,
            miuiVer = miuiVer,
            displayId = displayId
        )
        tech["Detected OS"] = romLabel ?: "unknown"
        if (romLabel != null) {
            checks += PhoneCheck(R.string.check_current_rom, CheckStatus.INFO, UiText.raw(romLabel))
        }

        // ---- Optional OpenRecoveryScript check (only when root mode is already granted) ----
        if (checkRootRecovery) {
            val probe = RootManager.probeOpenRecoveryScript()
            tech["Recovery script dir"] = probe.writableDir ?: "unavailable"
            checks += if (probe.ready) {
                PhoneCheck(R.string.check_ors, CheckStatus.OK, UiText.raw(probe.writableDir!!))
            } else {
                PhoneCheck(
                    R.string.check_ors, CheckStatus.WARN,
                    UiText.res(R.string.value_not_available),
                    UiText.res(R.string.hint_ors_unavailable)
                )
            }
        }

        // ---- CPU, security patch ----
        val abis = Build.SUPPORTED_ABIS.toList()
        checks += PhoneCheck(R.string.check_abi, CheckStatus.INFO, UiText.raw(abis.firstOrNull() ?: "?"))
        tech["ABI"] = abis.joinToString()
        val patch = Build.VERSION.SECURITY_PATCH
        checks += PhoneCheck(R.string.check_patch, CheckStatus.INFO, UiText.raw(patch ?: "?"))
        tech["Security patch"] = patch ?: "n/a"

        // ---- Connection ----
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val network = cm?.activeNetwork
        val caps = if (cm != null && network != null) cm.getNetworkCapabilities(network) else null
        val onWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        checks += when {
            onWifi -> PhoneCheck(R.string.check_connection, CheckStatus.OK, UiText.res(R.string.value_wifi))
            caps != null -> PhoneCheck(
                R.string.check_connection, CheckStatus.WARN, UiText.res(R.string.value_mobile), UiText.res(R.string.hint_connection)
            )
            else -> PhoneCheck(
                R.string.check_connection, CheckStatus.WARN, UiText.res(R.string.value_offline), UiText.res(R.string.hint_connection)
            )
        }
        tech["Connection"] = if (onWifi) "wifi" else if (caps != null) "mobile" else "offline"

        return PhoneInfo(
            checks = checks,
            technical = tech,
            isEncrypted = isEncrypted,
            cryptoState = cryptoState,
            cryptoType = cryptoType,
            currentRomFamily = romFamily,
            currentRomLabel = romLabel,
            externalSd = externalSd
        )
    }

    /** Finds a mounted removable microSD card's app-specific Download directory without needing root. */
    fun findExternalSd(context: Context): ExternalSdInfo? {
        return try {
        val dirs = context.getExternalFilesDirs(Environment.DIRECTORY_DOWNLOADS)
        for (dir in dirs) {
            if (dir == null) continue
            val removable = try { Environment.isExternalStorageRemovable(dir) } catch (_: Exception) { false }
            val mounted = try { Environment.getExternalStorageState(dir) == Environment.MEDIA_MOUNTED } catch (_: Exception) { false }
            if (!removable || !mounted) continue
            val abs = dir.absolutePath
            val idx = abs.indexOf("/Android/data/")
            if (idx <= 0) continue
            val rootPath = abs.substring(0, idx)
            if (!dir.exists()) dir.mkdirs()
            val free = try {
                StatFs(if (dir.exists()) dir.path else rootPath).availableBytes
            } catch (_: Exception) {
                0L
            }
            if (free > 0L) {
                return ExternalSdInfo(rootPath = rootPath, downloadDir = dir, freeBytes = free)
            }
        }
            null
        } catch (_: Exception) {
            null
        }
    }

    /** Identifies the running ROM family (custom ROM or OEM stock skin) from system properties. */
    fun detectCurrentRom(
        lineageVer: String?,
        crdroidVer: String?,
        evoVer: String?,
        pixelOsVer: String?,
        modVersion: String?,
        oneUiVer: String?,
        miuiVer: String?,
        displayId: String?
    ): Pair<String?, String?> {
        val combined = listOfNotNull(modVersion, displayId).joinToString(" ").lowercase()
        return when {
            !crdroidVer.isNullOrBlank() || combined.contains("crdroid") -> "crdroid" to "crDroid"
            !evoVer.isNullOrBlank() || combined.contains("evolution") -> "evolutionx" to "Evolution X"
            !pixelOsVer.isNullOrBlank() || combined.contains("pixelos") -> "pixelos" to "PixelOS"
            !lineageVer.isNullOrBlank() || combined.contains("lineage") -> "lineageos" to "LineageOS"
            !oneUiVer.isNullOrBlank() -> "stock_oneui" to "Samsung One UI"
            !miuiVer.isNullOrBlank() -> "stock_miui" to "MIUI / HyperOS"
            else -> null to null
        }
    }

    /** Extracts a known ROM family from a zip filename or download URL (returns null for recovery/addon zips). */
    fun detectRomFamilyFromTarget(text: String): Pair<String?, String?> {
        val s = text.lowercase()
        return when {
            s.contains("crdroid") -> "crdroid" to "crDroid"
            s.contains("evolution") || s.contains("evox") -> "evolutionx" to "Evolution X"
            s.contains("pixelos") || s.contains("pixel_os") || s.contains("pixel-os") -> "pixelos" to "PixelOS"
            s.contains("lineage") -> "lineageos" to "LineageOS"
            else -> null to null
        }
    }

    /** Compares the currently installed OS with a target ROM zip/URL to warn against unsafe dirty flashes. */
    fun matchRom(phone: PhoneInfo?, targetText: String): Triple<RomMatchType, String?, String?> {
        val currentFamily = phone?.currentRomFamily
        val currentLabel = phone?.currentRomLabel
        val (targetFamily, targetLabel) = detectRomFamilyFromTarget(targetText)
        val match = when {
            targetFamily == null || currentFamily == null -> RomMatchType.UNKNOWN
            targetFamily == currentFamily -> RomMatchType.SAME_ROM
            else -> RomMatchType.DIFFERENT_ROM
        }
        return Triple(match, currentLabel, targetLabel)
    }

    /** Reads a system property with a real bounded timeout so a stuck command can never hang the UI. */
    private fun prop(key: String): String? {
        return try {
            val process = ProcessBuilder("/system/bin/getprop", key).redirectErrorStream(true).start()
            val buf = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().use { r ->
                        val text = r.readText()
                        if (text.length <= 4096) buf.append(text)
                    }
                } catch (_: IOException) {
                }
            }
            reader.isDaemon = true
            reader.start()
            val finished = process.waitFor(2, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                process.waitFor(1, TimeUnit.SECONDS)
                return null
            }
            reader.join(500)
            buf.toString().trim().ifBlank { null }
        } catch (e: Exception) {
            null
        }
    }
}
