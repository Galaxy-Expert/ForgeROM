package com.forgerom.app.sources

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/** Pure parsing helpers (no Android classes), so they can be unit tested on a normal JVM. */
object SourceParsers {

    /**
     * Reads top-level `key: value` lines AND multi-line YAML lists:
     *   channels:
     *     - weekly
     *     - discontinued
     * Multi-line list items are flattened into `[weekly, discontinued]` so [parseList] works on them.
     */
    fun parseYaml(text: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        val lines = text.lines()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.isBlank() || line[0] == ' ' || line[0] == '\t' || line[0] == '-' || line[0] == '#') {
                i++
                continue
            }
            val colon = line.indexOf(':')
            if (colon <= 0) {
                i++
                continue
            }
            val key = line.substring(0, colon).trim()
            val rawValue = stripInlineComment(line.substring(colon + 1)).trim()
            if (rawValue.isEmpty()) {
                val items = ArrayList<String>()
                var j = i + 1
                while (j < lines.size) {
                    val next = lines[j]
                    if (next.isBlank() || next.trimStart().startsWith("#")) {
                        j++
                        continue
                    }
                    val trimmed = next.trimStart()
                    if (trimmed.startsWith("- ")) {
                        val item = stripInlineComment(trimmed.removePrefix("- ")).trim().trim('\'', '"')
                        if (item.isNotEmpty() && item != "None") items += item
                        j++
                    } else if (next[0] == ' ' || next[0] == '\t') {
                        j++
                    } else {
                        break
                    }
                }
                if (items.isNotEmpty()) {
                    map[key] = "[" + items.joinToString(", ") + "]"
                    i = j
                    continue
                }
            }
            map[key] = rawValue.trim('\'', '"')
            i++
        }
        return map
    }

    private fun stripInlineComment(s: String): String {
        var inSingle = false
        var inDouble = false
        for (idx in s.indices) {
            val ch = s[idx]
            when (ch) {
                '\'' -> if (!inDouble) inSingle = !inSingle
                '"' -> if (!inSingle) inDouble = !inDouble
                '#' -> if (!inSingle && !inDouble && (idx == 0 || s[idx - 1].isWhitespace())) {
                    return s.substring(0, idx)
                }
            }
        }
        return s
    }

    /** "[a, 'b']" -> ["a", "b"] */
    fun parseList(value: String?): List<String> {
        if (value == null) return emptyList()
        return value.trim().removePrefix("[").removeSuffix("]")
            .split(',')
            .map { it.trim().trim('\'', '"') }
            .filter { it.isNotEmpty() && it != "None" }
    }

    fun normalizeModel(m: String): String = m.uppercase().replace("/DS", "").replace(" ", "").trim()

    /** LineageOS version -> Android version (null when unknown). */
    fun lineageToAndroid(branch: String): String? =
        when (branch.substringBefore('.').toIntOrNull()) {
            14 -> "7.1"; 15 -> "8.1"; 16 -> "9"; 17 -> "10"; 18 -> "11"
            19 -> "12"; 20 -> "13"; 21 -> "14"; 22 -> "15"; 23 -> "16"
            24 -> "17"
            else -> null
        }

    // ---- crDroid ----

    class CrDroidInfo(val code: String, val latest: Int, val lastBuild: String?)

    /**
     * crDroid lists every official device on one page with links like .../<codename>/<version>
     * and a "Last build: YYYY-MM-DD" line after them.
     * Anchors the date search to the highest-version card [best] and stops at the next device card.
     */
    fun parseCrDroid(html: String, code: String): CrDroidInfo? {
        val link = Regex(
            """(?<![A-Za-z0-9_.-])${Regex.escape(code)}/(\d{1,2})(?=["'<\s/])""",
            RegexOption.IGNORE_CASE
        )
        val matches = link.findAll(html).toList()
        if (matches.isEmpty()) return null

        val latest = matches.mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: return null
        val best = matches.first { it.groupValues[1].toIntOrNull() == latest }

        val start = best.range.last + 1
        val maxEnd = minOf(html.length, start + 900)
        val window = html.substring(start, maxEnd)
        // Stop before another device's download link or card heading so we never steal a neighbor's date.
        val nextCard = Regex("""href=["'][^"']*crdroid\.net/[A-Za-z0-9_.-]+/\d{1,2}|<(?:article|h[2-5])\b""", RegexOption.IGNORE_CASE)
            .find(window)
        val scoped = if (nextCard != null && nextCard.range.first > 0) {
            // Only cut off after a link if it's not a link to the exact same codename/version.
            val hit = nextCard.value
            if (hit.contains("/${code}/${latest}", ignoreCase = true)) window
            else window.substring(0, nextCard.range.first)
        } else window

        val date = Regex("""Last build:\s*(?:<[^>]*>\s*)*(\d{4}-\d{2}-\d{2})""", RegexOption.IGNORE_CASE)
            .find(scoped)
            ?.groupValues?.get(1)
        return CrDroidInfo(best.value.substringBefore('/'), latest, date)
    }

    /** True when the last build is older than [days] days (unknown date = not stale). */
    fun isStale(lastBuild: String?, today: LocalDate, days: Long = 365): Boolean {
        if (lastBuild == null) return false
        return try {
            ChronoUnit.DAYS.between(LocalDate.parse(lastBuild), today) > days
        } catch (e: Exception) {
            false
        }
    }

    // ---- LineageOS download API (v1) ----

    class LineageBuild(
        val url: String,
        val fileName: String,
        val sizeBytes: Long?,
        val sha256: String?,
        val version: String?,
        val datetime: Long
    )

    /** Picks the newest build from `{"response":[{url, filename, id (sha256), size, version, datetime}, ...]}`. */
    fun parseLineageBuilds(json: String): LineageBuild? {
        val arr = JSONObject(json).optJSONArray("response") ?: return null
        var best: LineageBuild? = null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url").trim()
            val name = o.optString("filename").trim()
            if (!url.startsWith("https://") || !name.endsWith(".zip", ignoreCase = true)) continue
            val size = o.optLong("size", -1L)
            val id = o.optString("id").trim()
            val version = o.optString("version").trim()
            val build = LineageBuild(
                url = url,
                fileName = name,
                sizeBytes = if (size > 0) size else null,
                sha256 = if (id.length == 64) id else null,
                version = if (version.isBlank()) null else version,
                datetime = o.optLong("datetime", 0L)
            )
            if (best == null || build.datetime > best.datetime) best = build
        }
        return best
    }

    // ---- Evolution X / PixelOS OTA JSON ----

    class OtaRomInfo(
        val version: String?,
        val androidVersion: String?,
        val lastBuild: String?,
        val downloadUrl: String?,
        val fileName: String?,
        val sizeBytes: Long?,
        val sha256: String?,
        val timestamp: Long = 0L
    )

    /** Parses Evolution X OTA JSON (`{"response":[{filename, download, timestamp, size, sha256, version, android_version}]}`). */
    fun parseEvolutionX(json: String): OtaRomInfo? {
        val arr = JSONObject(json).optJSONArray("response") ?: return null
        if (arr.length() == 0) return null
        var bestObj: JSONObject? = null
        var bestTs = -1L
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val ts = o.optLong("timestamp", 0L)
            if (bestObj == null || ts > bestTs) {
                bestObj = o
                bestTs = ts
            }
        }
        val o = bestObj ?: return null
        val url = o.optString("download").trim().takeIf { it.startsWith("https://") }
        val fileName = o.optString("filename").trim().ifBlank { null }
        val size = o.optLong("size", -1L).takeIf { it > 0 }
        val sha = o.optString("sha256").trim().takeIf { it.length == 64 }
        val ver = o.optString("version").trim().ifBlank { null }
        val androidVer = o.optString("android_version").trim().ifBlank { null }
        val date = if (bestTs > 0) epochToIsoDate(bestTs) else null
        return OtaRomInfo(ver, androidVer, date, url, fileName, size, sha, if (bestTs > 0) bestTs else 0L)
    }

    /** Parses PixelOS official_devices JSON (object or response array), picking the newest build and avoiding hardcoded Android versions. */
    fun parsePixelOs(json: String): OtaRomInfo? {
        val root = JSONObject(json)
        val arr = root.optJSONArray("response")
        val candidates = ArrayList<JSONObject>()
        if (arr != null && arr.length() > 0) {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let(candidates::add)
            }
        } else {
            candidates.add(root)
        }
        var best: OtaRomInfo? = null
        for (o in candidates) {
            val url = o.optString("url").trim().ifBlank { o.optString("download").trim() }
                .takeIf { it.startsWith("https://") }
            val fileName = o.optString("filename").trim().ifBlank { null }
            if (url == null && fileName == null) continue
            val size = o.optLong("size", -1L).takeIf { it > 0 }
            val rawHash = o.optString("sha256").trim().ifBlank { o.optString("id").trim() }
            val sha = rawHash.takeIf { it.length == 64 }
            val ts = o.optLong("datetime", o.optLong("timestamp", 0L))
            val date = if (ts > 0) epochToIsoDate(ts) else null
            val ver = o.optString("version").trim().ifBlank { null }
            val info = OtaRomInfo(ver, ver, date, url, fileName, size, sha, if (ts > 0) ts else 0L)
            if (best == null || info.timestamp > best.timestamp) {
                best = info
            }
        }
        return best
    }

    // ---- TWRP ----

    class TwrpInfo(val latestVersion: String?, val lastBuild: String?)

    /**
     * Checks that a TWRP device download page contains actual recovery file links
     * (e.g. twrp-3.7.0_12-0-r8q.img or .zip/.tar) rather than matching navigation text.
     */
    fun parseTwRp(html: String): TwrpInfo? {
        val fileRegex = Regex("""twrp-([0-9][0-9A-Za-z._-]*?)\.(?:img|zip|tar)(?:\.asc|\.sha256)?""", RegexOption.IGNORE_CASE)
        val fileMatch = fileRegex.find(html) ?: return null
        val version = fileMatch.groupValues[1].substringBefore('-')
        val dateRegex = Regex("""(\d{4}-\d{2}-\d{2})""")
        val windowEnd = minOf(html.length, fileMatch.range.last + 250)
        val date = dateRegex.find(html.substring(fileMatch.range.first, windowEnd))?.groupValues?.get(1)
        return TwrpInfo(version.ifBlank { null }, date)
    }

    private fun epochToIsoDate(epochSeconds: Long): String =
        Instant.ofEpochSecond(epochSeconds).atZone(ZoneOffset.UTC).toLocalDate().toString()

    // ---- App versions ----

    private fun numbers(v: String): List<Int> =
        Regex("""\d+""").findAll(v.substringBefore('-')).mapNotNull { it.value.toIntOrNull() }.take(3).toList()

    private fun prereleaseWeight(v: String): Pair<Int, Int> {
        if (!v.contains('-')) return 4 to 0 // stable > rc > beta > alpha
        val pre = v.substringAfter('-').lowercase()
        val num = Regex("""\d+""").find(pre)?.value?.toIntOrNull() ?: 0
        return when {
            pre.startsWith("rc") -> 3 to num
            pre.startsWith("beta") -> 2 to num
            pre.startsWith("alpha") -> 1 to num
            else -> 0 to num
        }
    }

    /**
     * Compares semantic versions including prerelease tags:
     *   0.9.0 > 0.9.0-rc1 > 0.9.0-beta2 > 0.9.0-beta > 0.9.0-alpha > 0.8.0
     */
    fun compareVersions(a: String, b: String): Int {
        val ca = a.trim().removePrefix("v").removePrefix("V")
        val cb = b.trim().removePrefix("v").removePrefix("V")
        val x = numbers(ca)
        val y = numbers(cb)
        for (i in 0 until 3) {
            val c = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        val (wa, na) = prereleaseWeight(ca)
        val (wb, nb) = prereleaseWeight(cb)
        val wCmp = wa.compareTo(wb)
        if (wCmp != 0) return wCmp
        return na.compareTo(nb)
    }

    fun isNewer(remote: String, current: String): Boolean = compareVersions(remote, current) > 0
}
