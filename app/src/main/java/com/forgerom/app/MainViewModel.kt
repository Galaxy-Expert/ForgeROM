package com.forgerom.app

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.forgerom.app.ai.BootloaderInfo
import com.forgerom.app.ai.BootloaderStatus
import com.forgerom.app.ai.DownloadInfo
import com.forgerom.app.ai.RomSearchResult
import com.forgerom.app.ai.UiText
import com.forgerom.app.device.BootloaderPolicy
import com.forgerom.app.device.CatalogEntry
import com.forgerom.app.device.DeviceCatalog
import com.forgerom.app.device.DeviceInfo
import com.forgerom.app.device.PhoneChecker
import com.forgerom.app.device.PhoneInfo
import com.forgerom.app.sources.FreeSources
import com.forgerom.app.sources.SourceParsers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

enum class Screen { ONBOARDING, MAIN, PICKER, SETTINGS, GUIDE, DETAILS }

/** SUGGEST = no root, never changes the device. ROOT = asks for su permission and unlocks recovery queue tools. */
enum class AppMode { SUGGEST, ROOT }

data class UiError(@StringRes val res: Int, val detail: String = "")
data class Notice(@StringRes val res: Int, val positive: Boolean, val detail: String = "")
data class UpdateInfo(val tag: String, val url: String)

data class ActiveDownload(
    val id: Long,
    val fileName: String,
    val url: String,
    val expectedSha256: String?,
    val expectedSize: Long?,
    val phase: DownloadPhase = DownloadPhase.PENDING,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val failReason: Int = 0,
    val localUri: String? = null,
    val localPath: String? = null,
    val hashStatus: HashStatus = HashStatus.NONE,
    val computedSha256: String? = null,
    val validZipHeader: Boolean? = null
)

data class InstallRequest(
    val fileName: String,
    val initialPath: String,
    val hashStatus: HashStatus,
    val computedSha256: String? = null,
    val expectedSha256: String? = null,
    val validZipHeader: Boolean? = null,
    val isFromDownload: Boolean = false
)

data class UiState(
    val screen: Screen = Screen.MAIN,
    val mode: AppMode = AppMode.SUGGEST,
    val rootGranted: Boolean = false,
    val rootChecking: Boolean = false,
    val notice: Notice? = null,
    val detected: DeviceInfo? = null,
    val detectedName: String? = null,
    val resolvingName: Boolean = true,
    val manual: CatalogEntry? = null,          // manually selected device (replaces the detected one)
    val searching: Boolean = false,
    val result: RomSearchResult? = null,
    val cachedAt: Long? = null,                // set while the shown result comes from the cache
    val update: UpdateInfo? = null,            // a newer ForgeROM release exists
    val updateCheckEnabled: Boolean = true,
    val crash: String? = null,                 // summary of a crash from the previous run
    val phone: PhoneInfo? = null,              // result of the phone check
    val phoneChecking: Boolean = false,
    val returnTo: Screen = Screen.MAIN,        // where the back button of the phone check goes
    val error: UiError? = null,
    val pickerQuery: String = "",
    val pickerResults: List<CatalogEntry> = emptyList(),
    val pickerLoading: Boolean = false,
    // ---- Added in 0.9.0-beta (all defaulted for full compatibility) ----
    val rootStatus: RootStatus = RootStatus.UNKNOWN,
    val rootDetail: String = "",
    val orsProbe: OrsProbe? = null,
    val activeDownload: ActiveDownload? = null,
    val installRequest: InstallRequest? = null,
    val installBusy: Boolean = false,
    val failedSources: List<String> = emptyList()
) {
    /** The device used for searching: the manual selection if any, otherwise the detected one. */
    val activeDevice: DeviceInfo?
        get() = manual?.let { m ->
            DeviceInfo(
                manufacturer = m.brand, brand = m.brand, model = m.model, codename = m.codename,
                androidVersion = "", sdk = 0, soc = null
            )
        } ?: detected

    val activeName: String? get() = manual?.name ?: detectedName

    /** "Samsung Galaxy S20 FE SM-G780G (r8q)" or null while the device is still being detected. */
    val displayName: String?
        get() {
            val d = activeDevice ?: return null
            val base = activeName ?: d.manufacturer.replaceFirstChar { it.uppercase() }
            return "$base ${d.model} (${d.codename})".trim()
        }
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("forgerom", Context.MODE_PRIVATE)
    private val appVersion: String = try {
        app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "0.9.0"
    } catch (e: Exception) {
        "0.9.0"
    }
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            // OrangeFox asks API clients to send a custom user agent.
            chain.proceed(chain.request().newBuilder().header("User-Agent", "ForgeROM/$appVersion (Android)").build())
        }
        .build()
    private val fastClient = client.newBuilder().callTimeout(20, TimeUnit.SECONDS).build()
    private val catalog = DeviceCatalog(app, fastClient)
    private val freeSources = FreeSources(fastClient)
    private val cache = ResultCache(app)
    private val updateChecker = UpdateChecker(fastClient)
    private var pickerJob: Job? = null
    private var downloadPollJob: Job? = null
    private var verifyJob: Job? = null

    private val _state = MutableStateFlow(
        UiState(
            screen = if (prefs.getBoolean("onboarded", false)) Screen.MAIN else Screen.ONBOARDING,
            updateCheckEnabled = prefs.getBoolean("update_check", true),
            crash = CrashLogger.read(app)
        )
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    init {
        val device = DeviceInfo.fromBuild()
        _state.update { it.copy(detected = device) }
        loadCached()
        showKnownUpdate()
        checkForUpdate()
        restoreDownload()
        viewModelScope.launch {
            val entry = catalog.resolve(device)
            _state.update { it.copy(detectedName = entry?.name, resolvingName = false) }
        }
        // Returning user who chose root mode: check su again (no prompt if already allowed).
        if (prefs.getString("mode", "suggest") == "root" && prefs.getBoolean("onboarded", false)) {
            applyMode(AppMode.ROOT)
        }
    }

    override fun onCleared() {
        super.onCleared()
        downloadPollJob?.cancel()
        verifyJob?.cancel()
        pickerJob?.cancel()
    }

    // ---- Onboarding, mode and settings ----

    fun completeOnboarding(mode: AppMode) {
        applyMode(mode) {
            prefs.edit().putBoolean("onboarded", true).apply()
            _state.update { it.copy(screen = Screen.MAIN) }
        }
    }

    fun setMode(mode: AppMode) = applyMode(mode)
    fun recheckRoot() = applyMode(AppMode.ROOT)

    private fun applyMode(mode: AppMode, onDone: () -> Unit = {}) {
        if (mode == AppMode.SUGGEST) {
            prefs.edit().putString("mode", "suggest").apply()
            _state.update {
                it.copy(
                    mode = AppMode.SUGGEST,
                    rootGranted = false,
                    rootStatus = RootStatus.UNKNOWN,
                    rootDetail = "",
                    orsProbe = null
                )
            }
            onDone()
            return
        }
        _state.update { it.copy(rootChecking = true) }
        viewModelScope.launch {
            val res = RootManager.checkRoot()
            val granted = res.granted
            prefs.edit().putString("mode", if (granted) "root" else "suggest").apply()
            val probe = if (granted) RootManager.probeOpenRecoveryScript() else null
            val noticeRes = when (res.status) {
                RootStatus.GRANTED -> R.string.root_granted
                RootStatus.NOT_FOUND -> R.string.root_not_found
                RootStatus.TIMEOUT -> R.string.root_timeout
                RootStatus.ERROR -> R.string.root_error
                else -> R.string.root_denied
            }
            _state.update {
                it.copy(
                    mode = if (granted) AppMode.ROOT else AppMode.SUGGEST,
                    rootGranted = granted,
                    rootChecking = false,
                    rootStatus = res.status,
                    rootDetail = res.detail,
                    orsProbe = probe,
                    notice = Notice(noticeRes, granted, if (granted) "" else res.detail)
                )
            }
            onDone()
        }
    }

    fun refreshOrsProbe() {
        if (!_state.value.rootGranted) return
        viewModelScope.launch {
            val probe = RootManager.probeOpenRecoveryScript()
            _state.update { it.copy(orsProbe = probe) }
        }
    }

    fun openSettings() = _state.update { it.copy(screen = Screen.SETTINGS) }
    fun closeSettings() = _state.update { it.copy(screen = Screen.MAIN) }
    fun dismissNotice() = _state.update { it.copy(notice = null) }

    fun openGuide() = _state.update { it.copy(screen = Screen.GUIDE) }
    fun closeGuide() = _state.update { it.copy(screen = Screen.MAIN) }

    // ---- Phone check ----

    fun openDetails() {
        _state.update {
            it.copy(
                screen = Screen.DETAILS,
                returnTo = when (it.screen) {
                    Screen.GUIDE -> Screen.GUIDE
                    Screen.SETTINGS -> Screen.SETTINGS
                    else -> Screen.MAIN
                }
            )
        }
        refreshPhone()
    }

    fun closeDetails() = _state.update { it.copy(screen = it.returnTo) }

    fun refreshPhone() {
        _state.update { it.copy(phoneChecking = true) }
        val checkOrs = _state.value.rootGranted
        viewModelScope.launch {
            val info = try {
                withContext(Dispatchers.IO) {
                    PhoneChecker.collect(getApplication<Application>(), checkRootRecovery = checkOrs)
                }
            } catch (e: Exception) {
                null
            }
            _state.update { it.copy(phone = info ?: it.phone, phoneChecking = false) }
        }
    }

    // ---- Crash report ----

    fun dismissCrash() {
        CrashLogger.clear(getApplication())
        _state.update { it.copy(crash = null) }
    }

    // ---- Update check (GitHub releases, at most once a day) ----

    fun setUpdateCheck(enabled: Boolean) {
        prefs.edit().putBoolean("update_check", enabled).apply()
        _state.update { it.copy(updateCheckEnabled = enabled, update = if (enabled) it.update else null) }
        if (enabled) { showKnownUpdate(); checkForUpdate() }
    }

    fun dismissUpdate() {
        _state.value.update?.let { prefs.edit().putString("dismissed_update", it.tag).apply() }
        _state.update { it.copy(update = null) }
    }

    /** Shows an update found earlier (so the card also appears on launches that skip the daily check). */
    private fun showKnownUpdate() {
        if (!_state.value.updateCheckEnabled) return
        val tag = prefs.getString("update_tag", null) ?: return
        val url = prefs.getString("update_url", null) ?: return
        if (SourceParsers.isNewer(tag, appVersion) && prefs.getString("dismissed_update", null) != tag) {
            _state.update { it.copy(update = UpdateInfo(tag, url)) }
        }
    }

    private fun checkForUpdate() {
        if (!_state.value.updateCheckEnabled) return
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("last_update_check", 0L) < 24L * 60 * 60 * 1000) return
        viewModelScope.launch {
            val latest = try {
                withContext(Dispatchers.IO) { updateChecker.latest() }
            } catch (e: Exception) {
                null
            } ?: return@launch
            prefs.edit()
                .putLong("last_update_check", now)
                .putString("update_tag", latest.tag)
                .putString("update_url", latest.url)
                .apply()
            showKnownUpdate()
        }
    }

    // ---- Downloads + SHA-256 verification ----

    fun download(file: DownloadInfo) {
        val ctx = getApplication<Application>()
        val safeName = Downloader.safeFileName(file.fileName)
        val id = Downloader.enqueue(ctx, file.url, safeName)
        if (id == null) {
            _state.update { it.copy(notice = Notice(R.string.download_failed, false)) }
            return
        }
        val expectedPath = Downloader.publicDownloadPath(safeName)
        prefs.edit()
            .putLong("dl_id", id)
            .putString("dl_file", safeName)
            .putString("dl_url", file.url)
            .putString("dl_sha256", file.sha256 ?: "")
            .putLong("dl_size", file.sizeBytes ?: -1L)
            .apply()
        val initial = ActiveDownload(
            id = id,
            fileName = safeName,
            url = file.url,
            expectedSha256 = file.sha256,
            expectedSize = file.sizeBytes,
            localPath = expectedPath
        )
        _state.update { it.copy(activeDownload = initial, notice = Notice(R.string.download_started, true)) }
        startDownloadPolling(id)
    }

    private fun restoreDownload() {
        val id = prefs.getLong("dl_id", -1L)
        if (id <= 0L) return
        val fileName = prefs.getString("dl_file", null) ?: return
        val url = prefs.getString("dl_url", "").orEmpty()
        val sha = prefs.getString("dl_sha256", "").orEmpty().ifBlank { null }
        val size = prefs.getLong("dl_size", -1L).takeIf { it > 0 }
        val path = Downloader.publicDownloadPath(fileName)
        _state.update {
            it.copy(
                activeDownload = ActiveDownload(
                    id = id, fileName = fileName, url = url,
                    expectedSha256 = sha, expectedSize = size, localPath = path
                )
            )
        }
        startDownloadPolling(id)
    }

    private fun startDownloadPolling(id: Long) {
        downloadPollJob?.cancel()
        downloadPollJob = viewModelScope.launch {
            val ctx = getApplication<Application>()
            while (isActive) {
                val snap = withContext(Dispatchers.IO) { Downloader.query(ctx, id) }
                if (snap == null) {
                    // User deleted it from system Downloads app
                    clearSavedDownload()
                    break
                }
                val current = _state.value.activeDownload ?: break
                if (current.id != id) break
                val updated = current.copy(
                    phase = snap.phase,
                    downloadedBytes = snap.downloadedBytes,
                    totalBytes = if (snap.totalBytes > 0) snap.totalBytes else (current.expectedSize ?: -1L),
                    failReason = snap.reason,
                    localUri = snap.localUri ?: current.localUri
                )
                _state.update { it.copy(activeDownload = updated) }
                when (snap.phase) {
                    DownloadPhase.SUCCESSFUL -> {
                        verifyActiveDownload()
                        break
                    }
                    DownloadPhase.FAILED -> break
                    else -> delay(1000L)
                }
            }
        }
    }

    fun verifyActiveDownload() {
        val dl = _state.value.activeDownload ?: return
        if (dl.phase != DownloadPhase.SUCCESSFUL || dl.hashStatus == HashStatus.VERIFYING) return
        verifyJob?.cancel()
        _state.update { it.copy(activeDownload = it.activeDownload?.copy(hashStatus = HashStatus.VERIFYING)) }
        verifyJob = viewModelScope.launch {
            val ctx = getApplication<Application>()
            val computed = withContext(Dispatchers.IO) {
                Downloader.sha256ForDownload(ctx, dl.id, dl.localUri, dl.localPath)
                    ?: if (_state.value.rootGranted && dl.localPath != null) RootManager.sha256AsRoot(dl.localPath) else null
            }
            val zipOk = withContext(Dispatchers.IO) { Downloader.looksLikeZip(ctx, dl.id) }
            val expected = dl.expectedSha256?.trim()?.lowercase()?.takeIf { it.length == 64 }
            val newStatus = when {
                computed == null -> HashStatus.ERROR
                expected == null -> HashStatus.UNAVAILABLE
                computed.equals(expected, ignoreCase = true) -> HashStatus.VERIFIED
                else -> HashStatus.MISMATCH
            }
            _state.update { s ->
                val cur = s.activeDownload ?: return@update s
                if (cur.id != dl.id) return@update s
                s.copy(
                    activeDownload = cur.copy(
                        hashStatus = newStatus,
                        computedSha256 = computed,
                        validZipHeader = zipOk
                    )
                )
            }
        }
    }

    fun dismissDownload() {
        downloadPollJob?.cancel()
        verifyJob?.cancel()
        clearSavedDownload()
    }

    private fun clearSavedDownload() {
        prefs.edit()
            .remove("dl_id")
            .remove("dl_file")
            .remove("dl_url")
            .remove("dl_sha256")
            .remove("dl_size")
            .apply()
        _state.update { it.copy(activeDownload = null) }
    }

    // ---- Recovery install (OpenRecoveryScript for TWRP / OrangeFox) ----

    fun openInstallForDownload() {
        val dl = _state.value.activeDownload ?: return
        if (dl.phase != DownloadPhase.SUCCESSFUL) return
        if (dl.hashStatus == HashStatus.MISMATCH) {
            _state.update { it.copy(notice = Notice(R.string.install_blocked_hash, false)) }
            return
        }
        val path = dl.localPath ?: Downloader.publicDownloadPath(dl.fileName)
        _state.update {
            it.copy(
                installRequest = InstallRequest(
                    fileName = dl.fileName,
                    initialPath = path,
                    hashStatus = dl.hashStatus,
                    computedSha256 = dl.computedSha256,
                    expectedSha256 = dl.expectedSha256,
                    validZipHeader = dl.validZipHeader,
                    isFromDownload = true
                )
            )
        }
    }

    fun onLocalZipPicked(uri: Uri) {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val info = withContext(Dispatchers.IO) { ZipPathResolver.inspect(ctx, uri) }
            val fallbackPath = info.resolvedPath ?: "/sdcard/Download/${info.displayName}"
            _state.update {
                it.copy(
                    installRequest = InstallRequest(
                        fileName = info.displayName,
                        initialPath = fallbackPath,
                        hashStatus = HashStatus.UNAVAILABLE,
                        validZipHeader = info.isZipHeaderValid,
                        isFromDownload = false
                    )
                )
            }
        }
    }

    fun dismissInstallRequest() = _state.update { it.copy(installRequest = null) }

    fun confirmOrsInstall(path: String, rebootNow: Boolean) {
        val req = _state.value.installRequest ?: return
        if (req.hashStatus == HashStatus.MISMATCH) {
            _state.update { it.copy(installRequest = null, notice = Notice(R.string.install_blocked_hash, false)) }
            return
        }
        _state.update { it.copy(installBusy = true) }
        viewModelScope.launch {
            val res = RootManager.queueZipInstall(path.trim(), rebootNow)
            val probe = if (res.ok && !rebootNow) RootManager.probeOpenRecoveryScript() else _state.value.orsProbe
            val notice = when {
                res.ok && rebootNow -> Notice(R.string.install_queued_rebooting, true)
                res.ok -> Notice(R.string.install_queued_only, true, res.message)
                res.errorCode == "invalid_path" -> Notice(R.string.install_err_invalid_path, false, path)
                res.errorCode == "missing" -> Notice(R.string.install_err_missing, false, path)
                res.errorCode == "no_ors_dir" -> Notice(R.string.install_err_no_dir, false)
                else -> Notice(R.string.install_err_generic, false, res.message)
            }
            _state.update {
                it.copy(
                    installBusy = false,
                    installRequest = if (res.ok) null else it.installRequest,
                    orsProbe = probe,
                    notice = notice
                )
            }
        }
    }

    fun cancelQueuedScript() {
        viewModelScope.launch {
            val res = RootManager.clearOpenRecoveryScript()
            val probe = RootManager.probeOpenRecoveryScript()
            _state.update {
                it.copy(
                    orsProbe = probe,
                    notice = Notice(if (res.ok) R.string.ors_cleared else R.string.install_err_generic, res.ok, res.message)
                )
            }
        }
    }

    fun rebootToRecovery() {
        viewModelScope.launch {
            val res = RootManager.rebootRecovery()
            if (!res.ok) {
                _state.update { it.copy(notice = Notice(R.string.reboot_failed, false, res.message)) }
            }
        }
    }

    // ---- Manual device selection ----

    fun openPicker() = _state.update { it.copy(screen = Screen.PICKER, pickerQuery = "", pickerResults = emptyList()) }
    fun closePicker() = _state.update { it.copy(screen = Screen.MAIN) }

    fun onPickerQuery(q: String) {
        _state.update { it.copy(pickerQuery = q, pickerLoading = q.isNotBlank()) }
        pickerJob?.cancel()
        pickerJob = viewModelScope.launch {
            delay(150)
            val r = catalog.search(q)
            _state.update { it.copy(pickerResults = r, pickerLoading = false) }
        }
    }

    fun selectManual(entry: CatalogEntry) {
        _state.update { it.copy(manual = entry, screen = Screen.MAIN, result = null, cachedAt = null, error = null, failedSources = emptyList()) }
        loadCached()
    }

    fun useDetected() {
        _state.update { it.copy(manual = null, result = null, cachedAt = null, error = null, failedSources = emptyList()) }
        loadCached()
    }

    // ---- Result cache ----

    private fun cacheKey(d: DeviceInfo) = "${d.codename}|${d.model}".lowercase()

    /** Shows saved results (newer than 30 days) for the active device, if there are any. */
    private fun loadCached() {
        val device = _state.value.activeDevice ?: return
        val key = cacheKey(device)
        viewModelScope.launch {
            val hit = withContext(Dispatchers.IO) { cache.get(key) }
            val stillSame = _state.value.activeDevice?.let { cacheKey(it) } == key
            if (stillSame) _state.update { it.copy(result = hit?.result, cachedAt = hit?.savedAt) }
        }
    }

    // ---- Search ----

    /** Searches official ROM and recovery sources by codename. Always goes online. */
    fun search() {
        val s = _state.value
        val device = s.activeDevice ?: return

        BootloaderPolicy.check(device)?.let { bl ->
            if (bl.status == BootloaderStatus.LOCKED) {
                _state.update {
                    it.copy(
                        error = null,
                        cachedAt = null,
                        failedSources = emptyList(),
                        result = RomSearchResult(null, bl, emptyList(), emptyList(), emptyList())
                    )
                }
                return
            }
        }

        _state.update { it.copy(searching = true, error = null, failedSources = emptyList()) }
        viewModelScope.launch {
            try {
                val free = freeSources.search(device)
                if (!free.reachable) {
                    _state.update { it.copy(searching = false, error = UiError(R.string.err_network)) }
                    return@launch
                }
                val bl = free.bootloader ?: BootloaderInfo(BootloaderStatus.UNKNOWN, UiText.res(R.string.bl_unknown_free))
                val locked = bl.status == BootloaderStatus.LOCKED
                val result = RomSearchResult(
                    marketingName = free.marketingName,
                    bootloader = bl,
                    roms = if (locked) emptyList() else free.roms,
                    recoveries = if (locked) emptyList() else free.recoveries,
                    warnings = free.warnings
                )
                if (result.roms.isNotEmpty() || result.recoveries.isNotEmpty() || bl.status != BootloaderStatus.UNKNOWN) {
                    withContext(Dispatchers.IO) { cache.put(cacheKey(device), result, System.currentTimeMillis()) }
                }
                _state.update {
                    it.copy(
                        searching = false,
                        result = result,
                        cachedAt = null,
                        failedSources = free.failedSources,
                        detectedName = if (it.manual == null) it.detectedName ?: free.marketingName else it.detectedName
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(searching = false, error = UiError(R.string.err_generic, e.message ?: e.javaClass.simpleName))
                }
            }
        }
    }
}
