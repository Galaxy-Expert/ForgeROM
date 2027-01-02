package com.forgerom.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.forgerom.app.ActiveDownload
import com.forgerom.app.AppMode
import com.forgerom.app.DownloadPhase
import com.forgerom.app.HashStatus
import com.forgerom.app.InstallRequest
import com.forgerom.app.MainViewModel
import com.forgerom.app.R
import com.forgerom.app.ReportBuilder
import com.forgerom.app.Screen
import com.forgerom.app.UiState
import com.forgerom.app.UpdateInfo
import com.forgerom.app.ai.BootloaderInfo
import com.forgerom.app.ai.BootloaderStatus
import com.forgerom.app.ai.DownloadInfo
import com.forgerom.app.ai.RecoveryItem
import com.forgerom.app.ai.RomItem
import com.forgerom.app.ai.UiText
import com.forgerom.app.device.CatalogEntry
import com.forgerom.app.device.PhoneInfo
import com.forgerom.app.device.RomMatchType
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/** All user actions in one place, so the screens stay easy to read. Kept binary/source compatible with MainActivity. */
class Actions(
    val onSearch: () -> Unit,
    val onOpenPicker: () -> Unit,
    val onClosePicker: () -> Unit,
    val onPickerQuery: (String) -> Unit,
    val onSelectManual: (CatalogEntry) -> Unit,
    val onUseDetected: () -> Unit,
    val onOpenSettings: () -> Unit,
    val onCloseSettings: () -> Unit,
    val onSetMode: (AppMode) -> Unit,
    val onCompleteOnboarding: (AppMode) -> Unit,
    val onRecheckRoot: () -> Unit,
    val onDismissNotice: () -> Unit,
    val onSetLanguage: (String) -> Unit,
    val onDownload: (DownloadInfo) -> Unit,
    val onOpenGuide: () -> Unit,
    val onCloseGuide: () -> Unit,
    val onDismissUpdate: () -> Unit,
    val onDismissCrash: () -> Unit,
    val onSetUpdateCheck: (Boolean) -> Unit,
    val onOpenDetails: () -> Unit,
    val onCloseDetails: () -> Unit,
    val onRefreshDetails: () -> Unit
)

@Composable
fun ForgeRomApp(state: UiState, a: Actions) {
    val vm: MainViewModel = viewModel()
    BackHandler(enabled = state.screen == Screen.PICKER || state.screen == Screen.SETTINGS || state.screen == Screen.GUIDE || state.screen == Screen.DETAILS) {
        when (state.screen) {
            Screen.PICKER -> a.onClosePicker()
            Screen.GUIDE -> a.onCloseGuide()
            Screen.DETAILS -> a.onCloseDetails()
            else -> a.onCloseSettings()
        }
    }

    AnimatedContent(
        targetState = state.screen,
        transitionSpec = {
            (fadeIn(tween(260)) + slideInVertically(tween<IntOffset>(260)) { it / 14 }) togetherWith
                fadeOut(tween(140))
        },
        label = "screen"
    ) { screen ->
        when (screen) {
            Screen.ONBOARDING -> OnboardingScreen(
                checking = state.rootChecking,
                onSetLanguage = a.onSetLanguage,
                onContinue = a.onCompleteOnboarding,
                notice = state.notice,
                rootStatus = state.rootStatus,
                onOpenRootManager = vm::openRootManager,
                onDismissNotice = a.onDismissNotice
            )
            Screen.MAIN -> MainScreen(state, a, vm)
            Screen.PICKER -> PickerScreen(state, a)
            Screen.SETTINGS -> SettingsScreen(state, a, onOpenRootManager = vm::openRootManager)
            Screen.GUIDE -> GuideScreen(a.onCloseGuide, a.onOpenDetails)
            Screen.DETAILS -> DetailsScreen(state, a)
        }
    }
}

private fun copyToClipboard(context: Context, label: String, text: String, toastText: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, toastText, Toast.LENGTH_SHORT).show()
}

private fun formatEta(seconds: Long): String {
    val s = seconds.coerceAtLeast(1L)
    return when {
        s < 60L -> "${s}s"
        s < 3600L -> "${s / 60}m ${s % 60}s"
        else -> "${s / 3600}h ${(s % 3600) / 60}m"
    }
}

// ───────────────────────── Main screen ─────────────────────────

@Composable
private fun MainScreen(state: UiState, a: Actions, vm: MainViewModel) {
    var confirmReboot by remember { mutableStateOf(false) }
    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.onLocalZipPicked(uri)
    }

    LaunchedEffect(Unit) {
        vm.onMainVisible()
    }

    Scaffold(contentWindowInsets = WindowInsets(0, 0, 0, 0)) { inner ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(inner),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { Hero(state.mode, a.onOpenSettings) }
            state.update?.let { u ->
                item { Box(Modifier.h()) { UpdateCard(u, a.onDismissUpdate) } }
            }
            state.crash?.let { _ ->
                item { Box(Modifier.h()) { CrashCard(state, a.onDismissCrash) } }
            }
            state.notice?.let { n ->
                item {
                    val base = stringResource(n.res)
                    val msg = if (n.detail.isNotBlank()) "$base\n${n.detail}" else base
                    Column(Modifier.h(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        InfoCard(msg, if (n.positive) InfoStyle.POSITIVE else InfoStyle.ERROR, a.onDismissNotice)
                        if (n.showRootManagerAction) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = vm::openRootManager, shape = RoundedCornerShape(16.dp)) {
                                    Text(stringResource(R.string.root_open_manager))
                                }
                                TextButton(onClick = a.onRecheckRoot) {
                                    Text(stringResource(R.string.root_recheck))
                                }
                            }
                        }
                    }
                }
            }
            item { Box(Modifier.h()) { ModeBanner(state.mode) } }

            state.activeDownload?.let { dl ->
                item {
                    Box(Modifier.h()) {
                        DownloadProgressCard(
                            dl = dl,
                            isRootMode = state.mode == AppMode.ROOT,
                            isEncrypted = state.phone?.isEncrypted,
                            onVerify = vm::verifyActiveDownload,
                            onInstall = vm::openInstallForDownload,
                            onCancel = { vm.cancelDownload() },
                            onRetry = vm::retryDownload,
                            onDismiss = vm::dismissDownload
                        )
                    }
                }
            }

            if (state.mode == AppMode.ROOT) {
                item {
                    Box(Modifier.h()) {
                        RootToolsCard(
                            state = state,
                            onPickZip = { zipPicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                            onRebootRecovery = { confirmReboot = true },
                            onRefreshProbe = vm::refreshOrsProbe,
                            onClearScript = vm::cancelQueuedScript
                        )
                    }
                }
            }

            item { Box(Modifier.h()) { DeviceCard(state, a.onOpenPicker, a.onUseDetected, a.onSearch, a.onOpenDetails) } }
            item {
                Box(Modifier.h()) {
                    Button(
                        onClick = a.onSearch,
                        enabled = !state.searching && state.activeDevice != null,
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.fillMaxWidth().height(56.dp)
                    ) {
                        Text(
                            stringResource(if (state.searching) R.string.search_button_busy else R.string.search_button),
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                }
            }
            if (state.searching) {
                item {
                    Box(Modifier.h()) {
                        SearchingCard(listOf(R.string.free_step_1, R.string.free_step_2, R.string.free_step_3, R.string.free_step_4))
                    }
                }
            }
            state.error?.let { e ->
                item {
                    Column(Modifier.h(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        InfoCard(stringResource(e.res, e.detail), InfoStyle.ERROR)
                        ReportButton(state)
                    }
                }
            }

            if (state.failedSources.isNotEmpty() && !state.searching) {
                item {
                    Box(Modifier.h()) {
                        InfoCard(
                            stringResource(R.string.partial_source_warning, state.failedSources.joinToString(", ")),
                            InfoStyle.INFO
                        )
                    }
                }
            }

            state.result?.let { r ->
                state.cachedAt?.let { ts ->
                    item { Box(Modifier.h()) { CacheNote(ts, state.searching, a.onSearch) } }
                }
                val bl = r.bootloader
                if (bl.status == BootloaderStatus.LOCKED) {
                    item { Box(Modifier.h()) { Appear { LockedCard(bl, a.onOpenPicker) } } }
                } else {
                    item { Box(Modifier.h()) { Appear { BootloaderBadge(bl) } } }
                    r.warnings.forEach { w ->
                        item { Box(Modifier.h()) { InfoCard("⚠ " + w.asString(), InfoStyle.ERROR) } }
                    }
                    if (r.roms.isEmpty() && r.recoveries.isEmpty()) {
                        item { Box(Modifier.h()) { InfoCard(stringResource(R.string.nothing_found), InfoStyle.INFO) } }
                    } else {
                        item { Box(Modifier.h()) { SectionTitle(stringResource(R.string.section_roms)) } }
                        if (r.roms.isEmpty()) item { Box(Modifier.h()) { Text(stringResource(R.string.no_roms)) } }
                        itemsIndexed(r.roms) { i, rom ->
                            Box(Modifier.h()) {
                                Appear(i) {
                                    RomCard(
                                        rom = rom,
                                        phone = state.phone,
                                        onDownload = { dl, useSd -> vm.downloadTo(dl, useExternalSd = useSd) }
                                    )
                                }
                            }
                        }

                        item { Box(Modifier.h()) { SectionTitle(stringResource(R.string.section_recoveries)) } }
                        if (r.recoveries.isEmpty()) item { Box(Modifier.h()) { Text(stringResource(R.string.no_recoveries)) } }
                        itemsIndexed(r.recoveries) { i, rec -> Box(Modifier.h()) { Appear(i) { RecoveryCard(rec) } } }
                    }
                }
                item {
                    Column(Modifier.h(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedButton(onClick = a.onOpenGuide, shape = RoundedCornerShape(16.dp)) {
                            Text(stringResource(R.string.guide_button))
                        }
                        ReportButton(state)
                    }
                }
            }

            item { Spacer(Modifier.navigationBarsPadding().height(24.dp)) }
        }
    }

    state.installRequest?.let { req ->
        InstallConfirmDialog(
            req = req,
            busy = state.installBusy,
            onDismiss = vm::dismissInstallRequest,
            onConfirm = vm::confirmOrsInstall,
            onManualCopyReboot = vm::rebootForManualInstall
        )
    }

    if (confirmReboot) {
        AlertDialog(
            onDismissRequest = { confirmReboot = false },
            title = { Text(stringResource(R.string.reboot_confirm_title)) },
            text = { Text(stringResource(R.string.reboot_confirm_text)) },
            confirmButton = {
                TextButton(onClick = { confirmReboot = false; vm.rebootToRecovery() }) {
                    Text(stringResource(R.string.reboot_recovery_button))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmReboot = false }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DownloadProgressCard(
    dl: ActiveDownload,
    isRootMode: Boolean,
    isEncrypted: Boolean?,
    onVerify: () -> Unit,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val copiedMsg = stringResource(R.string.path_copied)
    val (titleRes, container, content) = when {
        dl.phase == DownloadPhase.FAILED -> Triple(R.string.dl_status_failed, MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
        dl.hashStatus == HashStatus.MISMATCH -> Triple(R.string.dl_hash_mismatch, MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
        dl.hashStatus == HashStatus.VERIFIED -> Triple(R.string.dl_hash_verified, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
        dl.phase == DownloadPhase.SUCCESSFUL -> Triple(R.string.dl_status_done, MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.colorScheme.onSurface)
        dl.phase == DownloadPhase.PAUSED -> Triple(R.string.dl_status_paused, MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
        else -> Triple(R.string.dl_status_running, MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.colorScheme.onSurface)
    }

    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = container),
        modifier = Modifier.fillMaxWidth().animateContentSize()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(titleRes), fontWeight = FontWeight.SemiBold, color = content)
                Surface(shape = CircleShape, color = content.copy(alpha = 0.12f), contentColor = content) {
                    Text(
                        stringResource(if (dl.usedExternalSd) R.string.dl_dest_sd_short else R.string.dl_dest_internal_short),
                        Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
            Text(dl.fileName, style = MaterialTheme.typography.bodySmall, color = content)

            if (dl.phase == DownloadPhase.PENDING || dl.phase == DownloadPhase.RUNNING || dl.phase == DownloadPhase.PAUSED) {
                val frac = if (dl.totalBytes > 0) (dl.downloadedBytes.toFloat() / dl.totalBytes.toFloat()).coerceIn(0f, 1f) else null
                if (frac != null) {
                    LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth().clip(CircleShape))
                    val doneText = Formatter.formatShortFileSize(context, dl.downloadedBytes)
                    val totalText = Formatter.formatShortFileSize(context, dl.totalBytes)
                    val pct = (frac * 100).toInt()
                    val speedEta = buildString {
                        if (dl.speedBytesPerSec > 0) {
                            append(" · ")
                            append(Formatter.formatShortFileSize(context, dl.speedBytesPerSec))
                            append("/s")
                        }
                        dl.etaSeconds?.let { eta ->
                            append(" · ")
                            append(context.getString(R.string.dl_eta_fmt, formatEta(eta)))
                        }
                    }
                    Text("$doneText / $totalText ($pct%)$speedEta", style = MaterialTheme.typography.bodySmall, color = content)
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().clip(CircleShape))
                    if (dl.downloadedBytes > 0) {
                        val doneText = Formatter.formatShortFileSize(context, dl.downloadedBytes)
                        Text(doneText, style = MaterialTheme.typography.bodySmall, color = content)
                    }
                }
            }

            if (dl.phase == DownloadPhase.SUCCESSFUL && isEncrypted == true && !dl.usedExternalSd) {
                Text(
                    stringResource(R.string.dl_encrypted_internal_tip),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }

            when (dl.hashStatus) {
                HashStatus.VERIFYING -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text(stringResource(R.string.dl_hash_verifying), style = MaterialTheme.typography.bodySmall, color = content)
                    }
                }
                HashStatus.VERIFIED -> {
                    dl.computedSha256?.let {
                        Text(stringResource(R.string.download_checksum, it.take(24) + "…"), style = MaterialTheme.typography.bodySmall, color = content)
                    }
                }
                HashStatus.MISMATCH -> {
                    Text(stringResource(R.string.dl_hash_mismatch_desc), style = MaterialTheme.typography.bodySmall, color = content)
                }
                HashStatus.UNAVAILABLE -> {
                    Text(stringResource(R.string.dl_hash_unavailable), style = MaterialTheme.typography.bodySmall, color = content)
                }
                HashStatus.ERROR -> {
                    Text(stringResource(R.string.dl_hash_error), style = MaterialTheme.typography.bodySmall, color = content)
                }
                HashStatus.NONE -> Unit
            }

            if (dl.validZipHeader == false) {
                Text(stringResource(R.string.install_bad_zip_header), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                when (dl.phase) {
                    DownloadPhase.PENDING, DownloadPhase.RUNNING, DownloadPhase.PAUSED -> {
                        OutlinedButton(onClick = onCancel) { Text(stringResource(R.string.dl_cancel_button)) }
                    }
                    DownloadPhase.FAILED -> {
                        if (dl.url.isNotBlank()) {
                            Button(onClick = onRetry) { Text(stringResource(R.string.dl_retry_button)) }
                        }
                        TextButton(onClick = onDismiss) { Text(stringResource(R.string.crash_dismiss)) }
                    }
                    DownloadPhase.SUCCESSFUL -> {
                        if (isRootMode && dl.hashStatus != HashStatus.MISMATCH && dl.hashStatus != HashStatus.VERIFYING) {
                            Button(onClick = onInstall) { Text(stringResource(R.string.install_in_recovery)) }
                        }
                        if (dl.hashStatus != HashStatus.VERIFYING) {
                            FilledTonalButton(onClick = onVerify) { Text(stringResource(R.string.dl_verify_again)) }
                        }
                        dl.localPath?.let { path ->
                            TextButton(onClick = { copyToClipboard(context, "zip_path", path, copiedMsg) }) {
                                Text(stringResource(R.string.copy_path_button))
                            }
                        }
                        TextButton(onClick = onDismiss) { Text(stringResource(R.string.crash_dismiss)) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RootToolsCard(
    state: UiState,
    onPickZip: () -> Unit,
    onRebootRecovery: () -> Unit,
    onRefreshProbe: () -> Unit,
    onClearScript: () -> Unit
) {
    val probe = state.orsProbe
    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth().animateContentSize()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.root_tools_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                when {
                    probe == null -> stringResource(R.string.ors_status_checking)
                    probe.ready -> stringResource(R.string.ors_status_ready, probe.writableDir!!)
                    else -> stringResource(R.string.ors_status_unavailable)
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (probe?.ready == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            )
            if (!probe?.queuedScript.isNullOrBlank()) {
                Text(
                    stringResource(R.string.ors_queued_summary, probe!!.queuedScript!!),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = onPickZip) { Text(stringResource(R.string.pick_local_zip)) }
                FilledTonalButton(onClick = onRebootRecovery) { Text(stringResource(R.string.reboot_recovery_button)) }
                if (!probe?.queuedScript.isNullOrBlank()) {
                    OutlinedButton(onClick = onClearScript) { Text(stringResource(R.string.ors_clear_button)) }
                }
                TextButton(onClick = onRefreshProbe) { Text(stringResource(R.string.details_refresh)) }
            }
        }
    }
}

@Composable
private fun InstallConfirmDialog(
    req: InstallRequest,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (path: String, rebootNow: Boolean, wipeData: Boolean) -> Unit,
    onManualCopyReboot: () -> Unit
) {
    val context = LocalContext.current
    val copiedMsg = stringResource(R.string.path_copied)

    var path by remember(req.initialPath) { mutableStateOf(req.initialPath) }
    var confirmedRecovery by remember { mutableStateOf(false) }
    val needsUnverifiedAck = req.hashStatus != HashStatus.VERIFIED
    var ackUnverified by remember { mutableStateOf(false) }
    var wipeData by remember { mutableStateOf(false) }
    var overrideCrossRom by remember { mutableStateOf(false) }

    val isCrossRom = req.romMatch == RomMatchType.DIFFERENT_ROM
    val pathLooksInternal = path.trim().startsWith("/sdcard/") || path.trim().startsWith("/storage/emulated/")
    val pathLooksExternalSd = path.trim().startsWith("/storage/") && !path.trim().startsWith("/storage/emulated/")

    val validPath = path.trim().startsWith("/") && path.trim().lowercase().endsWith(".zip")
    val canQueueOrs = !busy &&
        (!isCrossRom || overrideCrossRom) &&
        confirmedRecovery &&
        (!needsUnverifiedAck || ackUnverified) &&
        req.hashStatus != HashStatus.MISMATCH &&
        validPath

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = {
            Text(
                stringResource(
                    if (isCrossRom) R.string.install_dialog_title_clean else R.string.install_dialog_title
                )
            )
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(req.fileName, fontWeight = FontWeight.SemiBold)

                // ---- Scenario banner: Same ROM / Different ROM / Unknown ----
                when (req.romMatch) {
                    RomMatchType.SAME_ROM -> {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                stringResource(
                                    R.string.install_match_same,
                                    req.currentRomLabel ?: "ROM"
                                ),
                                Modifier.padding(10.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                    RomMatchType.DIFFERENT_ROM -> {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.errorContainer
                        ) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    stringResource(
                                        R.string.install_match_different_title,
                                        req.currentRomLabel ?: "?",
                                        req.targetRomLabel ?: "?"
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    stringResource(R.string.install_match_different_steps),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                    RomMatchType.UNKNOWN -> {
                        Text(
                            stringResource(R.string.install_dialog_warning),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                // ---- Encryption guidance ----
                if (req.isEncrypted == true && pathLooksInternal) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
                    ) {
                        Text(
                            stringResource(R.string.install_encrypted_internal_warn),
                            Modifier.padding(10.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                } else if (req.isEncrypted == true && pathLooksExternalSd) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                    ) {
                        Text(
                            stringResource(R.string.install_encrypted_sd_ok),
                            Modifier.padding(10.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                } else {
                    Text(stringResource(R.string.install_dialog_encrypted_note), style = MaterialTheme.typography.bodySmall)
                }

                if (req.validZipHeader == false) {
                    Text(stringResource(R.string.install_bad_zip_header), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }

                OutlinedTextField(
                    value = path,
                    onValueChange = { path = it },
                    label = { Text(stringResource(R.string.install_path_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(
                    onClick = { copyToClipboard(context, "zip_path", path.trim(), copiedMsg) },
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text(stringResource(R.string.copy_path_button))
                }

                if (path.contains(' ')) {
                    Text(stringResource(R.string.install_space_warning), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                }

                Text(stringResource(R.string.install_autoreboot_note), style = MaterialTheme.typography.bodySmall)

                if (isCrossRom) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = overrideCrossRom, onCheckedChange = { overrideCrossRom = it })
                        Text(stringResource(R.string.install_override_cross_rom), style = MaterialTheme.typography.bodySmall)
                    }
                }

                if (!isCrossRom || overrideCrossRom) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = confirmedRecovery, onCheckedChange = { confirmedRecovery = it })
                        Text(stringResource(R.string.install_check_twrp), style = MaterialTheme.typography.bodySmall)
                    }
                    if (needsUnverifiedAck) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = ackUnverified, onCheckedChange = { ackUnverified = it })
                            Text(stringResource(R.string.install_check_no_hash), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    // Optional wipe data (default OFF, written AFTER install line, never Format Data)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = wipeData, onCheckedChange = { wipeData = it })
                        Text(
                            stringResource(R.string.install_check_wipe_data),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (wipeData) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                        )
                    }
                    if (wipeData) {
                        Text(
                            stringResource(R.string.install_wipe_data_warning),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                if (busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().clip(CircleShape))
                }
            }
        },
        confirmButton = {
            if (isCrossRom && !overrideCrossRom) {
                Button(
                    enabled = !busy,
                    onClick = {
                        copyToClipboard(context, "zip_path", path.trim(), copiedMsg)
                        onManualCopyReboot()
                    }
                ) {
                    Text(stringResource(R.string.install_manual_copy_reboot))
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(enabled = canQueueOrs, onClick = { onConfirm(path, false, wipeData) }) {
                        Text(stringResource(R.string.install_queue_only))
                    }
                    Button(enabled = canQueueOrs, onClick = { onConfirm(path, true, wipeData) }) {
                        Text(stringResource(R.string.install_queue_reboot))
                    }
                }
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}

@Composable
private fun Hero(mode: AppMode, onSettings: () -> Unit) {
    val settingsLabel = stringResource(R.string.settings_title)
    val modeLabel = stringResource(if (mode == AppMode.ROOT) R.string.badge_mode_root else R.string.badge_mode_suggest)
    GradientHeader {
        Row(
            Modifier.statusBarsPadding().padding(horizontal = 20.dp, vertical = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Logo()
            Column(Modifier.weight(1f).padding(end = 36.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium, color = Color.White, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.hero_tagline), style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.85f))
                Surface(shape = CircleShape, color = Color.White.copy(alpha = 0.2f)) {
                    Text(
                        "${stringResource(R.string.version_label)} · $modeLabel",
                        Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White
                    )
                }
            }
        }
        TextButton(
            onClick = onSettings,
            modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().semantics { contentDescription = settingsLabel },
            colors = ButtonDefaults.textButtonColors(contentColor = Color.White)
        ) { Text("⚙", style = MaterialTheme.typography.headlineSmall) }
    }
}

@Composable
private fun ModeBanner(mode: AppMode) {
    val root = mode == AppMode.ROOT
    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(if (root) R.string.banner_root_title else R.string.banner_suggest_title),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Text(
                stringResource(if (root) R.string.banner_root_text else R.string.banner_suggest_text),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceCard(
    state: UiState,
    onOpenPicker: () -> Unit,
    onUseDetected: () -> Unit,
    onSearchAgain: () -> Unit,
    onPhoneCheck: () -> Unit
) {
    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth().animateContentSize()
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                stringResource(if (state.manual != null) R.string.device_label_manual else R.string.device_label_auto),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    state.displayName ?: stringResource(R.string.device_detecting),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (state.resolvingName && state.manual == null) {
                    CircularProgressIndicator(Modifier.padding(start = 10.dp).size(16.dp), strokeWidth = 2.dp)
                }
            }
            if (state.manual == null) {
                state.detected?.let { d ->
                    Text(stringResource(R.string.device_android, d.androidVersion, d.sdk), style = MaterialTheme.typography.bodySmall)
                    d.soc?.let { Text(stringResource(R.string.device_soc, it), style = MaterialTheme.typography.bodySmall) }
                }
            }
            if (state.phone?.isEncrypted == true && state.manual == null) {
                Text(
                    stringResource(R.string.device_encrypted_badge),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onOpenPicker) { Text(stringResource(R.string.device_change)) }
                TextButton(onClick = onPhoneCheck) { Text(stringResource(R.string.details_button)) }
                if (state.manual != null) TextButton(onClick = onUseDetected) { Text(stringResource(R.string.device_use_detected)) }
                if (state.cachedAt != null) {
                    TextButton(onClick = onSearchAgain, enabled = !state.searching) { Text(stringResource(R.string.search_again)) }
                }
            }
        }
    }
}

@Composable
private fun SearchingCard(steps: List<Int>) {
    var step by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) { delay(3000); step = (step + 1) % steps.size }
    }
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        initialValue = 0.55f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "alpha"
    )
    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AnimatedContent(targetState = step, transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(200)) }, label = "step") { i ->
                Text(
                    stringResource(steps[i]),
                    Modifier.alpha(pulse),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            LinearProgressIndicator(Modifier.fillMaxWidth().clip(CircleShape))
        }
    }
}

@Composable
private fun UpdateCard(update: UpdateInfo, onDismiss: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(R.string.update_available, update.tag),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { uriHandler.openUri(update.url) }) { Text(stringResource(R.string.update_open)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.update_later)) }
            }
        }
    }
}

@Composable
private fun CrashCard(state: UiState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.crash_title), fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onErrorContainer)
            Text(stringResource(R.string.crash_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = {
                    uriHandler.openUri(ReportBuilder.issueUrl(context, state))
                    onDismiss()
                }) { Text(stringResource(R.string.crash_report)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.crash_dismiss)) }
            }
        }
    }
}

@Composable
private fun CacheNote(savedAt: Long, busy: Boolean, onSearchAgain: () -> Unit) {
    val date = remember(savedAt) { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(savedAt)) }
    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(stringResource(R.string.cache_note, date), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onSearchAgain, enabled = !busy) { Text(stringResource(R.string.search_again)) }
        }
    }
}

// ───────────────────────── Result cards ─────────────────────────

@Composable
private fun LockedCard(bl: BootloaderInfo, onPick: () -> Unit) {
    val on = MaterialTheme.colorScheme.onErrorContainer
    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.locked_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = on)
            Text(bl.notes?.asString() ?: stringResource(R.string.locked_default_notes), color = on)
            Text(stringResource(R.string.locked_hint), style = MaterialTheme.typography.bodySmall, color = on)
            Button(onClick = onPick, shape = RoundedCornerShape(16.dp)) { Text(stringResource(R.string.locked_button)) }
        }
    }
}

@Composable
private fun BootloaderBadge(bl: BootloaderInfo) {
    val (titleRes, container, content) = when (bl.status) {
        BootloaderStatus.UNLOCKABLE -> Triple(R.string.bootloader_unlockable, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
        BootloaderStatus.CONDITIONAL -> Triple(R.string.bootloader_conditional, MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
        else -> Triple(R.string.bootloader_unknown, MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Card(shape = CardShape, colors = CardDefaults.cardColors(containerColor = container), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(titleRes), fontWeight = FontWeight.SemiBold, color = content)
            bl.notes?.let { Text(it.asString(), style = MaterialTheme.typography.bodySmall, color = content) }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun StatusChip(status: String) {
    val (color, label) = when (status.lowercase()) {
        "official" -> Color(0xFF1E9E5A) to stringResource(R.string.status_official)
        "unofficial" -> Color(0xFFE08A00) to stringResource(R.string.status_unofficial)
        "abandoned" -> Color(0xFF8A8F98) to stringResource(R.string.status_abandoned)
        else -> Color(0xFF8A8F98) to status
    }
    Surface(shape = CircleShape, color = color.copy(alpha = 0.15f), contentColor = color) {
        Text(label, Modifier.padding(horizontal = 10.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun RomCard(
    rom: RomItem,
    phone: PhoneInfo?,
    onDownload: (DownloadInfo, useExternalSd: Boolean) -> Unit
) {
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    val isEncrypted = phone?.isEncrypted == true
    val sdInfo = phone?.externalSd
    var saveToSd by remember(isEncrypted, sdInfo) { mutableStateOf(isEncrypted && sdInfo != null) }

    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(rom.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                rom.androidVersion?.let {
                    Text(stringResource(R.string.android_version_fmt, it), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
                rom.status?.let { StatusChip(it) }
            }
            rom.notes?.let { Text(it.asString(), style = MaterialTheme.typography.bodyMedium) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { uriHandler.openUri(rom.url) }) { Text(stringResource(R.string.open_source)) }
                rom.download?.let { dl ->
                    val label = dl.sizeBytes
                        ?.let { stringResource(R.string.download_size, Formatter.formatShortFileSize(context, it)) }
                        ?: stringResource(R.string.download_button)
                    Button(onClick = { confirm = true }) { Text(label) }
                }
            }
        }
    }

    val dl = rom.download
    if (confirm && dl != null) {
        val size = dl.sizeBytes?.let { Formatter.formatShortFileSize(context, it) } ?: "?"
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.download_confirm_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.download_confirm_text, dl.fileName, size))
                    if (isEncrypted) {
                        if (sdInfo != null) {
                            val sdFree = Formatter.formatShortFileSize(context, sdInfo.freeBytes)
                            Text(
                                stringResource(R.string.download_encrypted_sd_choice, sdFree),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = saveToSd, onClick = { saveToSd = true })
                                Text(stringResource(R.string.download_dest_sd), style = MaterialTheme.typography.bodySmall)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = !saveToSd, onClick = { saveToSd = false })
                                Text(stringResource(R.string.download_dest_internal), style = MaterialTheme.typography.bodySmall)
                            }
                            if (saveToSd) {
                                Text(
                                    stringResource(R.string.download_sd_app_dir_note),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        } else {
                            Text(
                                stringResource(R.string.download_encrypted_no_sd_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }
                    dl.sha256?.let { Text(stringResource(R.string.download_checksum, it), style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                TextButton(onClick = { confirm = false; onDownload(dl, saveToSd && sdInfo != null) }) {
                    Text(stringResource(R.string.download_confirm_ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
}

@Composable
private fun RecoveryCard(rec: RecoveryItem) {
    val uriHandler = LocalUriHandler.current
    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(rec.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            rec.status?.let { StatusChip(it) }
            rec.notes?.let { Text(it.asString(), style = MaterialTheme.typography.bodyMedium) }
            FilledTonalButton(onClick = { uriHandler.openUri(rec.url) }) { Text(stringResource(R.string.open_source)) }
        }
    }
}

// ───────────────────────── Manual device picker ─────────────────────────

@Composable
private fun PickerScreen(state: UiState, a: Actions) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().imePadding()) {
            GradientHeader {
                Column(Modifier.statusBarsPadding().padding(start = 8.dp, end = 20.dp, bottom = 20.dp)) {
                    TextButton(onClick = a.onClosePicker, colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) {
                        Text(stringResource(R.string.action_back))
                    }
                    Text(
                        stringResource(R.string.picker_title),
                        Modifier.padding(start = 12.dp),
                        style = MaterialTheme.typography.headlineSmall,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            OutlinedTextField(
                value = state.pickerQuery,
                onValueChange = a.onPickerQuery,
                placeholder = { Text(stringResource(R.string.picker_hint)) },
                singleLine = true,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth().padding(16.dp).focusRequester(focus)
            )
            if (state.pickerLoading) LinearProgressIndicator(Modifier.h().fillMaxWidth().clip(CircleShape))

            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                if (state.pickerQuery.isBlank()) {
                    item { Text(stringResource(R.string.picker_start), style = MaterialTheme.typography.bodyMedium) }
                } else if (!state.pickerLoading && state.pickerResults.isEmpty()) {
                    item { Text(stringResource(R.string.picker_empty), style = MaterialTheme.typography.bodyMedium) }
                }
                items(state.pickerResults) { e ->
                    Card(
                        onClick = { a.onSelectManual(e) },
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text(e.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text("${e.model} · ${e.codename}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

/** Resolves a [UiText] to a string (translated resource or raw text). */
@Composable
internal fun UiText.asString(): String {
    val context = LocalContext.current
    LocalConfiguration.current   // read it so the text is refreshed when the language changes
    val id = res ?: return raw.orEmpty()
    return try {
        if (args.isEmpty()) context.getString(id) else context.getString(id, *args.toTypedArray())
    } catch (e: Exception) {
        runCatching { context.resources.getResourceEntryName(id) }.getOrDefault("")
    }
}
