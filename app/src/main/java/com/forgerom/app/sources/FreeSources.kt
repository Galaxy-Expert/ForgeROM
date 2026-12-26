package com.forgerom.app.sources

import com.forgerom.app.R
import com.forgerom.app.ai.BootloaderInfo
import com.forgerom.app.ai.BootloaderStatus
import com.forgerom.app.ai.DownloadInfo
import com.forgerom.app.ai.RecoveryItem
import com.forgerom.app.ai.RomItem
import com.forgerom.app.ai.UiText
import com.forgerom.app.device.DeviceInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

data class FreeResult(
    val marketingName: String?,
    val bootloader: BootloaderInfo?,
    val roms: List<RomItem>,
    val recoveries: List<RecoveryItem>,
    val warnings: List<UiText>,
    val reachable: Boolean,                    // false when no server answered at all (offline)
    val failedSources: List<String> = emptyList()
)

/**
 * Official, key-less sources queried by device codename:
 *  - LineageOS wiki device data + download API (direct link + SHA-256)
 *  - crDroid download list (cached briefly in memory)
 *  - Evolution X official OTA repository (tries HEAD + fallback branches)
 *  - PixelOS official devices repository (tries HEAD + fallback branches)
 *  - OrangeFox public API (official recovery)
 *  - TWRP download page (verified file links)
 */
class FreeSources(private val client: OkHttpClient) {

    @Volatile private var crDroidCacheHtml: String? = null
    @Volatile private var crDroidCacheAt: Long = 0L

    private class FetchSession {
        val reachedAny = AtomicBoolean(false)
        val failed = CopyOnWriteArrayList<String>()

        fun markError(source: String) {
            if (!failed.contains(source)) failed.add(source)
        }
    }

    suspend fun search(device: DeviceInfo): FreeResult = coroutineScope {
        val code = device.codename.trim()
        if (!CODENAME.matches(code)) {
            return@coroutineScope FreeResult(null, null, emptyList(), emptyList(), emptyList(), reachable = true)
        }
        val session = FetchSession()
        val lineage = async(Dispatchers.IO) { runSource(session, "LineageOS") { lineage(session, code, device.model) } }
        val crdroid = async(Dispatchers.IO) { runSource(session, "crDroid") { crDroid(session, code) } }
        val evox = async(Dispatchers.IO) { runSource(session, "Evolution X") { evolutionX(session, code) } }
        val pixelos = async(Dispatchers.IO) { runSource(session, "PixelOS") { pixelOs(session, code) } }
        val fox = async(Dispatchers.IO) { runSource(session, "OrangeFox") { orangeFox(session, code) } }
        val twrp = async(Dispatchers.IO) { runSource(session, "TWRP") { twrp(session, code) } }

        val l = lineage.await()
        val c = crdroid.await()
        val e = evox.await()
        val p = pixelos.await()
        val f = fox.await()
        val t = twrp.await()

        val roms = listOfNotNull(l?.rom, c, e, p)
        val recoveries = listOfNotNull(f, t)

        // Never assume unconditionally unlockable when LineageOS wiki data is missing;
        // regional or carrier variants and later updates can still block unlocking.
        val bootloader = l?.bootloader
            ?: if (roms.isNotEmpty() || recoveries.isNotEmpty()) {
                BootloaderInfo(BootloaderStatus.CONDITIONAL, UiText.res(R.string.bl_projects_ok))
            } else null

        FreeResult(
            marketingName = l?.marketingName,
            bootloader = bootloader,
            roms = roms,
            recoveries = recoveries,
            warnings = l?.warnings.orEmpty(),
            reachable = session.reachedAny.get(),
            failedSources = session.failed.toList()
        )
    }

    private fun <T> runSource(session: FetchSession, name: String, block: () -> T?): T? = try {
        block()
    } catch (e: Exception) {
        session.markError(name)
        null
    }

    // ───────── LineageOS ─────────

    private class LineageInfo(
        val marketingName: String?,
        val rom: RomItem,
        val bootloader: BootloaderInfo,
        val warnings: List<UiText>
    )

    private class LineageDoc(val variant: String?, val data: Map<String, String>)

    private fun lineage(session: FetchSession, code: String, model: String): LineageInfo? {
        val lc = code.lowercase()
        val docs = ArrayList<LineageDoc>()
        getText(session, "LineageOS", "$LINEAGE_DATA/$lc.yml")?.let { docs += LineageDoc(null, SourceParsers.parseYaml(it)) }
        if (docs.isEmpty()) {
            for (i in 1..4) {
                getText(session, "LineageOS", "$LINEAGE_DATA/${lc}_variant$i.yml")?.let {
                    docs += LineageDoc("variant$i", SourceParsers.parseYaml(it))
                }
            }
        }
        if (docs.isEmpty()) return null

        val wanted = SourceParsers.normalizeModel(model)
        val chosen = docs.firstOrNull { doc ->
            SourceParsers.parseList(doc.data["models"]).any { SourceParsers.normalizeModel(it) == wanted }
        } ?: docs.first()
        val d = chosen.data
        val wikiUrl = "https://wiki.lineageos.org/devices/$lc/" + (chosen.variant?.let { "$it/" } ?: "")

        val build = try {
            getText(session, "LineageOS", "https://download.lineageos.org/api/v1/$lc/nightly/forgerom")
                ?.let { SourceParsers.parseLineageBuilds(it) }
        } catch (e: Exception) {
            null
        }

        val title = listOfNotNull(d["vendor"], d["name"]).joinToString(" ").trim()
        val branch = d["current_branch"] ?: build?.version ?: SourceParsers.parseList(d["versions"]).lastOrNull()
        val discontinued = SourceParsers.parseList(d["channels"]).any { it.equals("discontinued", ignoreCase = true) }

        val rom = RomItem(
            name = if (branch != null) "LineageOS $branch" else "LineageOS",
            androidVersion = branch?.let { SourceParsers.lineageToAndroid(it) },
            status = if (discontinued) "abandoned" else "official",
            url = wikiUrl,
            notes = UiText.res(R.string.note_lineage, title.ifBlank { code }),
            download = build?.let { DownloadInfo(it.url, it.fileName, it.sizeBytes, it.sha256) }
        )

        val unlockable = !(d["is_unlockable"]?.equals("false", ignoreCase = true) ?: false)
        val bootloader = if (unlockable) {
            BootloaderInfo(BootloaderStatus.UNLOCKABLE, UiText.res(R.string.bl_lineage_ok))
        } else {
            BootloaderInfo(BootloaderStatus.LOCKED, UiText.res(R.string.bl_lineage_locked))
        }

        val warnings = ArrayList<UiText>()
        val models = SourceParsers.parseList(d["models"])
        if (models.isNotEmpty() && model.isNotBlank() && models.none { SourceParsers.normalizeModel(it) == wanted }) {
            warnings += UiText.res(R.string.warn_model_not_listed, model)
        }
        return LineageInfo(title.ifBlank { null }, rom, bootloader, warnings)
    }

    // ───────── crDroid ─────────

    private fun crDroid(session: FetchSession, code: String): RomItem? {
        val now = System.currentTimeMillis()
        val cached = crDroidCacheHtml
        val html = if (cached != null && now - crDroidCacheAt < CRDROID_CACHE_MS) {
            session.reachedAny.set(true)
            cached
        } else {
            val fetched = getText(session, "crDroid", "https://crdroid.net/dl.php") ?: return null
            crDroidCacheHtml = fetched
            crDroidCacheAt = now
            fetched
        }
        val info = SourceParsers.parseCrDroid(html, code) ?: return null
        val stale = SourceParsers.isStale(info.lastBuild, LocalDate.now())
        return RomItem(
            name = "crDroid ${info.latest}",
            androidVersion = (info.latest + 4).toString(),
            status = if (stale) "abandoned" else "official",
            url = "https://crdroid.net/${info.code}/${info.latest}",
            notes = UiText.res(R.string.note_crdroid, info.lastBuild ?: "?")
        )
    }

    // ───────── Evolution X ─────────

    private fun evolutionX(session: FetchSession, code: String): RomItem? {
        val lc = code.lowercase()
        var best: SourceParsers.OtaRomInfo? = null
        for (branch in EVOX_BRANCHES) {
            val url = "https://raw.githubusercontent.com/Evolution-X/OTA/$branch/builds/$lc.json"
            val json = getText(session, "Evolution X", url, treat5xxAsError = false) ?: continue
            val parsed = runCatching { SourceParsers.parseEvolutionX(json) }.getOrNull() ?: continue
            if (best == null || parsed.timestamp > best.timestamp) best = parsed
            // If HEAD already gave a recent build (less than 6 months old), skip extra branch requests.
            if (branch == "HEAD" && !SourceParsers.isStale(parsed.lastBuild, LocalDate.now(), days = 180)) break
        }
        val info = best ?: return null
        val stale = SourceParsers.isStale(info.lastBuild, LocalDate.now())
        return RomItem(
            name = if (info.version != null) "Evolution X ${info.version}" else "Evolution X",
            androidVersion = info.androidVersion,
            status = if (stale) "abandoned" else "official",
            url = "https://evolution-x.org/devices/$lc",
            notes = UiText.res(R.string.note_evolutionx, info.lastBuild ?: "?"),
            download = info.downloadUrl?.let { DownloadInfo(it, info.fileName ?: "evolutionx-$lc.zip", info.sizeBytes, info.sha256) }
        )
    }

    // ───────── PixelOS ─────────

    private fun pixelOs(session: FetchSession, code: String): RomItem? {
        val lc = code.lowercase()
        var best: SourceParsers.OtaRomInfo? = null
        for (branch in PIXELOS_BRANCHES) {
            val url = "https://raw.githubusercontent.com/PixelOS-AOSP/official_devices/$branch/API/devices/$lc.json"
            val json = getText(session, "PixelOS", url, treat5xxAsError = false) ?: continue
            val parsed = runCatching { SourceParsers.parsePixelOs(json) }.getOrNull() ?: continue
            if (best == null || parsed.timestamp > best.timestamp) best = parsed
            if (branch == "HEAD" && !SourceParsers.isStale(parsed.lastBuild, LocalDate.now(), days = 180)) break
        }
        val info = best ?: return null
        val stale = SourceParsers.isStale(info.lastBuild, LocalDate.now())
        return RomItem(
            name = "PixelOS",
            androidVersion = info.androidVersion,
            status = if (stale) "abandoned" else "official",
            url = "https://pixelos.net/download/$lc",
            notes = UiText.res(R.string.note_pixelos, info.lastBuild ?: "?"),
            download = info.downloadUrl?.let { DownloadInfo(it, info.fileName ?: "pixelos-$lc.zip", info.sizeBytes, info.sha256) }
        )
    }

    // ───────── OrangeFox ─────────

    private fun orangeFox(session: FetchSession, code: String): RecoveryItem? {
        val body = getText(session, "OrangeFox", "https://api.orangefox.download/devices/get?codename=$code") ?: return null
        val o = JSONObject(body)
        val known = o.optString("codename").equals(code, ignoreCase = true) || o.has("_id") || o.has("id")
        if (!known) return null
        val fullName = if (o.isNull("full_name")) code else o.optString("full_name").ifBlank { code }
        val unsupported = o.has("supported") && !o.optBoolean("supported", true)
        return RecoveryItem(
            name = "OrangeFox Recovery",
            url = "https://orangefox.download/device/${code.lowercase()}",
            notes = UiText.res(R.string.note_orangefox, fullName),
            status = if (unsupported) "abandoned" else "official"
        )
    }

    // ───────── TWRP ─────────

    private fun twrp(session: FetchSession, code: String): RecoveryItem? {
        val url = "https://dl.twrp.me/${code.lowercase()}/"
        val html = getText(session, "TWRP", url) ?: return null
        val info = SourceParsers.parseTwRp(html) ?: return null
        val stale = SourceParsers.isStale(info.lastBuild, LocalDate.now(), days = 730)
        return RecoveryItem(
            name = if (info.latestVersion != null) "TWRP ${info.latestVersion}" else "TWRP",
            url = url,
            notes = if (info.lastBuild != null) {
                UiText.res(R.string.note_twrp_dated, info.lastBuild)
            } else {
                UiText.res(R.string.note_twrp)
            },
            status = if (stale) "abandoned" else "official"
        )
    }

    // ───────── helper ─────────

    private fun getText(
        session: FetchSession,
        sourceName: String,
        url: String,
        treat5xxAsError: Boolean = true
    ): String? {
        val request = Request.Builder().url(url).build()
        client.newCall(request).execute().use { resp ->
            session.reachedAny.set(true)
            if (resp.isSuccessful) return resp.body?.string()
            if (resp.code >= 500 || resp.code == 429) {
                if (treat5xxAsError) session.markError(sourceName)
            }
            return null
        }
    }

    private companion object {
        val CODENAME = Regex("^[A-Za-z0-9_+.-]{1,40}$")
        const val CRDROID_CACHE_MS = 10L * 60 * 1000
        const val LINEAGE_DATA = "https://raw.githubusercontent.com/LineageOS/lineage_wiki/HEAD/_data/devices"
        val EVOX_BRANCHES = listOf("HEAD", "bka", "vic")
        val PIXELOS_BRANCHES = listOf("HEAD", "sixteen", "fifteen")
    }
}
