package com.forgerom.app.ai

import com.forgerom.app.R
import com.forgerom.app.device.DeviceInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Uses the Gemini generateContent API with Google Search grounding to find ROMs/recoveries.
 * XDA has no public API, so instead of scraping pages we let Gemini research the web.
 */
class RomFinder(private val client: OkHttpClient) {

    suspend fun find(
        apiKey: String,
        device: DeviceInfo,
        marketingName: String?,
        language: String
    ): RomSearchResult = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put(
                "system_instruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", SYSTEM_PROMPT))
                )
            )
            .put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put(
                            "parts",
                            JSONArray().put(
                                JSONObject().put("text", buildUserPrompt(device, marketingName, language))
                            )
                        )
                )
            )
            .put(
                "tools",
                JSONArray().put(
                    JSONObject().put("google_search", JSONObject())
                )
            )
            .put(
                "generationConfig",
                JSONObject().put("temperature", 0.2)
            )

        val url = "$API_BASE/$MODEL:generateContent"
        val request = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey.trim())
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        client.newCall(request).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw UserFacingException(R.string.err_api, "${resp.code}: ${extractError(raw)}")
            }
            parse(raw)
        }
    }

    private fun buildUserPrompt(d: DeviceInfo, marketingName: String?, language: String): String = buildString {
        appendLine("Device information:")
        appendLine("- Manufacturer: ${d.manufacturer}")
        appendLine("- Marketing name: ${marketingName ?: "unknown, find it on the web"}")
        appendLine("- Model number: ${d.model}")
        appendLine("- Codename: ${d.codename}")
        if (d.sdk > 0) appendLine("- Current Android version: ${d.androidVersion} (API ${d.sdk})")
        d.soc?.let { appendLine("- SoC: $it") }
        appendLine()
        appendLine("Find suitable custom ROMs and custom recoveries for this device.")
        append("Write all text fields in this language: $language.")
    }

    private fun parse(raw: String): RomSearchResult {
        val root = JSONObject(raw)
        val candidates = root.optJSONArray("candidates")
            ?: throw UserFacingException(R.string.err_no_result)
        if (candidates.length() == 0) {
            throw UserFacingException(R.string.err_no_result)
        }

        val parts = candidates
            .optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?: throw UserFacingException(R.string.err_no_result)

        val text = buildString {
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                if (part.has("text") && !part.isNull("text")) {
                    append(part.optString("text"))
                }
            }
        }

        val cleanedText = text
            .replace("```json", "", ignoreCase = true)
            .replace("```", "")
            .trim()

        val start = cleanedText.indexOf('{')
        val end = cleanedText.lastIndexOf('}')
        if (start < 0 || end <= start) {
            throw UserFacingException(R.string.err_no_result)
        }

        val json = JSONObject(cleanedText.substring(start, end + 1))

        val roms = json.optJSONArray("roms").mapObjects { o ->
            val url = o.str("url") ?: ""
            if (!url.isHttpUrl()) null
            else RomItem(
                name = o.str("name") ?: "",
                androidVersion = o.str("android_version"),
                status = o.str("status"),
                url = url,
                notes = o.str("notes")?.let { UiText.raw(it) }
            )
        }
        val recoveries = json.optJSONArray("recoveries").mapObjects { o ->
            val url = o.str("url") ?: ""
            if (!url.isHttpUrl()) null
            else RecoveryItem(
                name = o.str("name") ?: "",
                url = url,
                notes = o.str("notes")?.let { UiText.raw(it) }
            )
        }
        val warnings = buildList {
            val arr = json.optJSONArray("warnings")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i).trim()
                    if (item.isNotEmpty()) add(UiText.raw(item))
                }
            }
        }
        val bl = json.optJSONObject("bootloader")
        val blStatus = when (bl?.str("status")?.lowercase()) {
            "unlockable" -> BootloaderStatus.UNLOCKABLE
            "conditional" -> BootloaderStatus.CONDITIONAL
            "locked" -> BootloaderStatus.LOCKED
            else -> BootloaderStatus.UNKNOWN
        }
        val bootloader = BootloaderInfo(blStatus, bl?.str("notes")?.let { UiText.raw(it) })
        val locked = blStatus == BootloaderStatus.LOCKED

        return RomSearchResult(
            marketingName = json.str("marketing_name"),
            bootloader = bootloader,
            roms = if (locked) emptyList() else roms,
            recoveries = if (locked) emptyList() else recoveries,
            warnings = warnings
        )
    }

    private fun extractError(raw: String): String = try {
        JSONObject(raw).getJSONObject("error").optString("message", raw)
    } catch (e: Exception) {
        raw.take(200)
    }

    /** Reads a string field; JSON null or a missing field gives null (plain optString would return "null"). */
    private fun JSONObject.str(key: String): String? =
        if (isNull(key)) null else optString(key).trim().ifBlank { null }

    private fun String.isHttpUrl() = startsWith("https://") || startsWith("http://")

    private fun <T> JSONArray?.mapObjects(transform: (JSONObject) -> T?): List<T> {
        if (this == null) return emptyList()
        val out = ArrayList<T>()
        for (i in 0 until length()) optJSONObject(i)?.let { o -> transform(o)?.let(out::add) }
        return out
    }

    companion object {
        const val MODEL = "gemini-3.8-flash"
        private const val API_BASE = "https://generativelanguage.googleapis.com/v1beta/models"

        private val SYSTEM_PROMPT = """
You are the research assistant of the ForgeROM app. For the given Android device, search the web
(XDA Developers, the LineageOS wiki, TWRP, OrangeFox, PitchBlack, official ROM sites, etc.)
and find custom ROMs and custom recoveries that suit it.

FIRST, research whether the bootloader can be unlocked for this EXACT model/variant/region
(carrier or regional variants, the manufacturer's OEM unlock policy, discontinued unlock programs, etc.).
- "unlockable": it can be unlocked.
- "conditional": it can only be unlocked under certain conditions (carrier, region, waiting period, manufacturer account, etc.).
- "locked": it cannot be unlocked officially or in practice.
- "unknown": you could not find reliable information.
Put a short reason and its source in "notes". If the status is "locked", leave roms and recoveries empty.

Rules:
- Only include results whose page explicitly mentions this device's codename or model number.
- Never invent URLs. Only give URLs you actually saw during your research.
- State whether each item is official, unofficial or abandoned. Avoid old, unmaintained projects.
- If the same marketing name has different hardware variants (e.g. Exynos vs Snapdragon, 4G vs 5G), mention it in "warnings".
- Give at most 5 ROMs and 3 recoveries.
- Put important risks (bootloader unlock, warranty, data loss) briefly into "warnings".
- Write all text fields in the language requested by the user.
- If you are unsure about an item, leave it out. An empty list is better than a wrong recommendation.

Respond with ONLY this JSON object, with no markdown and no extra text:
{
  "marketing_name": "The device's real marketing name, or null",
  "bootloader": {"status": "unlockable|conditional|locked|unknown", "notes": ""},
  "roms": [
    {"name": "", "android_version": "", "status": "official|unofficial|abandoned", "url": "", "notes": ""}
  ],
  "recoveries": [
    {"name": "", "url": "", "notes": ""}
  ],
  "warnings": [""]
}
        """.trimIndent()
    }
}
