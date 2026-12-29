package com.terrabot.bridge

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/*
 * Mission 3: the AI architect.
 *
 * A real language model (configured by the user, see ArchitectActivity) receives the
 * natural-language request, the scanned world, and the materials; it returns a design
 * as JSON. Terrabot validates it (DesignValidator, which reuses HousePlanner) and sends
 * the errors back for a revision, up to [ArchitectAgent.maxAttempts] times.
 *
 * There is no offline fallback, no random generator and no canned answer: without a
 * working model the agent reports the error.
 */

// ---------------------------------------------------------------------------
// Model access
// ---------------------------------------------------------------------------

/** One chat turn sent to the model. */
data class ChatMessage(val role: String, val content: String)

interface LlmClient {
    /** Returns the model's text reply. Throws IOException on network/API errors. */
    fun complete(messages: List<ChatMessage>): String
}

enum class ProviderKind(val label: String) {
    OPENAI_COMPATIBLE("OpenAI-compatible (OpenAI, OpenRouter, Groq, LM Studio, Ollama…)"),
    GEMINI("Google Gemini")
}

/** Everything except the key is stored in plain prefs; the key is stored encrypted (SecureKeyStore). */
data class ProviderConfig(
    val kind: ProviderKind,
    val baseUrl: String,
    val model: String,
    val timeoutMs: Int = 90_000
) {
    fun isComplete() = model.isNotBlank() && (kind == ProviderKind.GEMINI || baseUrl.startsWith("http"))

    companion object {
        const val DEFAULT_OPENAI_BASE = "https://api.openai.com/v1"
        const val DEFAULT_GEMINI_BASE = "https://generativelanguage.googleapis.com/v1beta"
        /** Free, keyless OpenAI-compatible endpoint (rate limited: about 1 reply per 45 s per network). */
        const val FREE_POLLINATIONS_BASE = "https://text.pollinations.ai/v1"
        const val FREE_POLLINATIONS_MODEL = "openai"
    }
}

/** Minimal HTTP abstraction so the clients can be tested without a network. */
fun interface HttpTransport {
    /** Returns (status code, body). */
    fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Int): Pair<Int, String>
}

object UrlConnectionTransport : HttpTransport {
    override fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Int): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"; conn.doOutput = true
            conn.connectTimeout = 20_000; conn.readTimeout = timeoutMs
            conn.setRequestProperty("Content-Type", "application/json")
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return code to text
        } finally { conn.disconnect() }
    }
}

/** POST {baseUrl}/chat/completions with a Bearer key (key may be blank for local servers). */
class OpenAiCompatibleClient(
    private val config: ProviderConfig,
    private val apiKey: String,
    private val http: HttpTransport = UrlConnectionTransport,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
    private val maxRateLimitRetries: Int = 3
) : LlmClient {
    override fun complete(messages: List<ChatMessage>): String {
        val body = JSONObject()
            .put("model", config.model)
            .put("temperature", 0.4)
            .put("messages", JSONArray(messages.map { JSONObject().put("role", it.role).put("content", it.content) }))
        val headers = if (apiKey.isBlank()) emptyMap() else mapOf("Authorization" to "Bearer $apiKey")
        val url = config.baseUrl.trimEnd('/') + "/chat/completions"
        var (code, text) = http.post(url, headers, body.toString(), config.timeoutMs)
        // Free tiers (e.g. Pollinations without a key) answer 402/429 with "Retry after Ns": wait and retry.
        var retries = 0
        while ((code == 429 || code == 402) && retries < maxRateLimitRetries) {
            val wait = retryAfterSeconds(text) ?: break
            sleeper((wait.coerceIn(1, 90) + 2) * 1000L)
            retries++
            val again = http.post(url, headers, body.toString(), config.timeoutMs)
            code = again.first; text = again.second
        }
        if (code !in 200..299) throw IOException("HTTP $code: ${apiError(text)}")
        return try {
            JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        } catch (e: Exception) { throw IOException("Unexpected response format: ${text.take(200)}") }
    }
}

/** POST {base}/models/{model}:generateContent with the key in the x-goog-api-key header. */
class GeminiClient(
    private val config: ProviderConfig,
    private val apiKey: String,
    private val http: HttpTransport = UrlConnectionTransport
) : LlmClient {
    override fun complete(messages: List<ChatMessage>): String {
        if (apiKey.isBlank()) throw IOException("Gemini needs an API key")
        val system = messages.filter { it.role == "system" }.joinToString("\n\n") { it.content }
        val contents = JSONArray(messages.filter { it.role != "system" }.map {
            JSONObject().put("role", if (it.role == "assistant") "model" else "user")
                .put("parts", JSONArray().put(JSONObject().put("text", it.content)))
        })
        val body = JSONObject().put("contents", contents)
            .put("generationConfig", JSONObject().put("temperature", 0.4).put("responseMimeType", "application/json"))
        if (system.isNotBlank()) body.put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
        val base = config.baseUrl.ifBlank { ProviderConfig.DEFAULT_GEMINI_BASE }.trimEnd('/')
        val (code, text) = http.post("$base/models/${config.model}:generateContent",
            mapOf("x-goog-api-key" to apiKey), body.toString(), config.timeoutMs)
        if (code !in 200..299) throw IOException("HTTP $code: ${apiError(text)}")
        return try {
            val parts = JSONObject(text).getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts")
            (0 until parts.length()).joinToString("") { parts.getJSONObject(it).optString("text") }
        } catch (e: Exception) { throw IOException("Unexpected response format: ${text.take(200)}") }
    }
}

internal fun retryAfterSeconds(text: String): Long? =
    Regex("(?i)retry after (\\d+)\\s*s").find(text)?.groupValues?.get(1)?.toLongOrNull()

private fun apiError(text: String): String = try {
    JSONObject(text).optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() } ?: text.take(200)
} catch (e: Exception) { text.take(200) }

fun clientFor(config: ProviderConfig, apiKey: String): LlmClient = when (config.kind) {
    ProviderKind.OPENAI_COMPATIBLE -> OpenAiCompatibleClient(config, apiKey)
    ProviderKind.GEMINI -> GeminiClient(config, apiKey)
}

// ---------------------------------------------------------------------------
// Agent
// ---------------------------------------------------------------------------

data class AgentAttempt(
    val number: Int,
    val rawResponse: String?,
    val design: ArchitectDesign?,
    val parseError: String?,
    val validation: DesignValidation?,
    val requestError: String? = null
)

data class AgentResult(
    val success: Boolean,
    val design: ArchitectDesign?,
    val validation: DesignValidation?,
    val attempts: List<AgentAttempt>,
    val message: String
)

class ArchitectAgent(
    private val llm: LlmClient,
    private val validator: DesignValidator = DesignValidator(),
    private val limits: DesignLimits = DesignLimits(),
    val maxAttempts: Int = 3
) {
    /**
     * @param snapshot world data from WorldScanner, or null if none (then the design is only
     *        checked for structure and housing rules, never declared buildable).
     * @param materials item counts per role the user has (user-declared), or null if unknown.
     */
    fun design(request: String, snapshot: WorldSnapshot?, materials: Map<MaterialRole, Int>?,
               onProgress: (String) -> Unit = {}): AgentResult {
        if (request.isBlank()) return AgentResult(false, null, null, emptyList(), "Empty request.")
        val messages = arrayListOf(
            ChatMessage("system", systemPrompt()),
            ChatMessage("user", userPrompt(request, snapshot, materials))
        )
        val attempts = ArrayList<AgentAttempt>()
        for (n in 1..maxAttempts) {
            onProgress("Asking the model (attempt $n of $maxAttempts)…")
            val raw = try { llm.complete(messages) } catch (e: Exception) {
                attempts += AgentAttempt(n, null, null, null, null, e.message ?: e.toString())
                return AgentResult(false, null, null, attempts, "Model request failed: ${e.message ?: e}")
            }
            messages += ChatMessage("assistant", raw)
            val design = try { DesignParser.parse(raw) } catch (e: DesignParseException) {
                attempts += AgentAttempt(n, raw, null, e.message, null)
                messages += ChatMessage("user", revisionPrompt(listOf("Your reply could not be parsed: ${e.message}")))
                continue
            }
            onProgress("Validating \"${design.name}\"…")
            val v = validator.validate(design, snapshot)
            attempts += AgentAttempt(n, raw, design, null, v)
            if (v.ok) {
                val msg = if (v.worldChecked) "Valid design, checked against the scan and your materials."
                else "Design passes the structure and housing rules. Not checked against a world scan."
                return AgentResult(true, design, v, attempts, msg)
            }
            messages += ChatMessage("user", revisionPrompt(v.errors))
        }
        val last = attempts.lastOrNull()
        return AgentResult(false, last?.design, last?.validation, attempts,
            "No valid design after $maxAttempts attempts. See the errors of each attempt.")
    }

    fun systemPrompt(): String = """
You are an architect for Terraria (Android 1.4.4.9.6). You design ORIGINAL small houses as a character grid.
Reply with ONE JSON object only, no prose, in this exact shape:
{"name": string, "description": string, "width": int, "height": int,
 "rows": [string, ...]   // top row first, each exactly `width` characters, `height` rows
 , "rooms": [{"name": string, "x": int, "y": int, "width": int, "height": int}]   // x,y = top-left in the grid
 , "notes": string}
Legend (use only these characters):
 '#' main block (outer walls, floors, ceilings)  'R' roof block   'W' background wall   'G' glass wall (window)
 'D' door: the MIDDLE of a 3-tall opening; the cells directly above and below are '.', and there is '#' or 'R' 2 rows above and 2 rows below
 'P' wooden platform (stairs, inner floors, entrances)   'T' torch (on background wall)
 'c' chair: marks its BOTTOM tile; the tile above it must be background wall; it stands on '#','R' or 'P'
 't' table: marks its BOTTOM-MIDDLE tile; it covers 3x2 tiles that must all be background wall; it stands on 3 tiles of '#','R' or 'P'
 '.' nothing (outside air)
Rules:
 - Maximum ${limits.maxWidth} wide and ${limits.maxHeight} tall; the bottom row is the floor and rests on the ground.
 - At least one valid NPC room: fully enclosed by '#','R','P' or doors, every inside tile has background wall ('W','G','T','c','t'),
   contains a torch, a chair and a table, has a door or platform entrance, and counts ${limits.minRoomTiles}-${limits.maxRoomTiles} tiles including its frame.
 - Only use items the player has (listed in the request). Never build on '?' (unknown) tiles of the scan.
 - Be creative: vary shape, roof, windows, stairs and decoration, but keep it valid.
 - Every row has exactly `width` characters and no spaces; use '.' for air.
Example of a VALID reply (do NOT copy it; design something different that follows the same rules):
$EXAMPLE
""".trimIndent()

    fun userPrompt(request: String, snapshot: WorldSnapshot?, materials: Map<MaterialRole, Int>?): String = buildString {
        append("Building request: ").append(request.trim()).append("\n\n")
        append("Available materials (count per legend item):\n")
        if (materials == null) append("UNKNOWN: the player did not declare materials.\n")
        else MaterialRole.values().forEach { role ->
            append(" ${legendFor(role)} ${role.name}: ${materials[role] ?: 0}\n")
        }
        append('\n')
        if (snapshot == null) append("World scan: none available. Design for flat ground.\n")
        else {
            append("World scan (from a screenshot, may be unreliable). '.' empty air, '#' solid, 'w' background wall, ")
            append("'~' liquid, '?' unknown (treat as blocked). Top-left tile is (${snapshot.originX}, ${snapshot.originY}), y grows down.\n")
            append(scanAscii(snapshot)).append('\n')
            append("The house must fit entirely on '.' tiles with solid '#' directly under its whole floor.\n")
        }
    }

    fun revisionPrompt(errors: List<String>): String =
        "The design is invalid. Fix ALL of these problems and reply with the complete corrected JSON object only:\n" +
            errors.take(25).joinToString("\n") { "- $it" }

    companion object {
        /** One valid reference design (the built-in Gabled Cabin) shown to the model as a format example. */
        val EXAMPLE: String = DesignParser.toJson(ArchitectDesign(
            "Example Cabin", "format example", Blueprints.all[0].width, Blueprints.all[0].height,
            Blueprints.all[0].rows, listOf(DesignRoom("Main", 1, 3, 10, 4))))

        fun legendFor(role: MaterialRole) = when (role) {
            MaterialRole.MAIN_BLOCK -> "'#'"; MaterialRole.ROOF_BLOCK -> "'R'"; MaterialRole.BACKGROUND_WALL -> "'W'"
            MaterialRole.GLASS_WALL -> "'G'"; MaterialRole.DOOR -> "'D'"; MaterialRole.TORCH -> "'T'"
            MaterialRole.CHAIR -> "'c'"; MaterialRole.TABLE -> "'t'"; MaterialRole.PLATFORM -> "'P'"
        }

        fun scanAscii(s: WorldSnapshot): String = (0 until s.height).joinToString("\n") { dy ->
            (0 until s.width).joinToString("") { dx ->
                when (s.tile(s.originX + dx, s.originY + dy)) {
                    TileKind.EMPTY -> "."; TileKind.SOLID -> "#"; TileKind.WALL -> "w"
                    TileKind.LIQUID -> "~"; TileKind.UNKNOWN -> "?"
                }
            }
        }

        /** Builds a hotbar from user-declared counts, placing each role in its default slot. */
        fun declaredHotbar(materials: Map<MaterialRole, Int>): List<HotbarSlot> =
            (1..HousePlanner.HOTBAR_SIZE).map { n ->
                val role = MaterialRole.forSlot(n)
                val count = role?.let { materials[it] } ?: 0
                if (role != null && count > 0) HotbarSlot.Material(role, count, "declared by user") else HotbarSlot.Empty
            }
    }
}
