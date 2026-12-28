package app.absentmotion.director

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.SocketTimeoutException
import java.net.ConnectException

/** An AI service the person chose: any server that speaks the OpenAI chat format (online, or on their own computer). */
class ExternalConfig(val endpoint: String, val apiKey: String, val model: String)

/** Thrown when the address would send the key and the idea over the open internet without encryption. */
class CleartextAddressException : IllegalArgumentException("Use an https address, or an address on your own network.")

/** HTTP failure with a status code, so transient server failures can be retried safely. */
class AiServiceHttpException(val statusCode: Int, message: String) : IOException(message)

object ExternalDirector {
    private const val CONNECT_MS = 20_000
    private const val READ_MS = 36_000_000
    private const val MAX_BYTES = 2_000_000

    /** Turns what the person typed into the chat address, and refuses plain http on the open internet. */
    fun resolve(endpoint: String): URL {
        val typed = endpoint.trim()
        require(typed.isNotEmpty()) { "Write the address of the AI service." }
        val uri = URI(if ("://" in typed) typed else "https://$typed")
        val host = uri.host ?: throw IllegalArgumentException("The address is not valid.")
        val scheme = uri.scheme.lowercase()
        require(scheme == "http" || scheme == "https") { "The address must start with https://" }
        if (scheme == "http" && !isLocalHost(host)) throw CleartextAddressException()
        val path = uri.path.orEmpty().trimEnd('/')
        val full = when {
            path.isEmpty() -> "/v1/chat/completions"
            path.endsWith("/completions") -> path
            else -> "$path/chat/completions"
        }
        return URI(scheme, null, host, uri.port, full, uri.query, null).toURL()
    }

    fun isLocalHost(host: String): Boolean {
        val h = host.lowercase()
        if (h == "localhost" || h.endsWith(".local") || h == "::1" || h == "[::1]") return true
        val parts = h.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4 || parts.any { it !in 0..255 }) return false
        return parts[0] == 127 || parts[0] == 10 || (parts[0] == 192 && parts[1] == 168) || (parts[0] == 172 && parts[1] in 16..31)
    }

    fun system(catalog: DirectorCatalog): String = """
You are the lead film director, editor, cinematographer and motion-graphics designer for a professional short-form video studio.
Your task is NOT to apply a template. Invent a distinct visual idea for EVERY shot from the meaning, emotion and rhythm of its narration.
Return exactly one valid JSON object, no markdown and no commentary:
{
  "title":"...",
  "language":"language code",
  "scenes":[{
    "text":"short on-screen phrase, preferably 2-7 words",
    "narration":"spoken narration for this shot",
    "layout":"cinematic|split|radial|timeline|quote|impact|diagram|collage|minimal",
    "visuals":[
      {"shape":"valid shape id","x":0.5,"y":0.5,"size":0.2,"rotation":0,"opacity":0.9,"color":"#RRGGBB","motion":"valid motion id"}
    ],
    "motionIn":"valid motion id",
    "motionOut":"valid motion id",
    "effect":"valid effect id or empty",
    "durationSec":5,
    "background":"#RRGGBB",
    "accent":"#RRGGBB",
    "textColor":"#RRGGBB"
  }]
}
DIRECTING RULES:
- Create 3 to 12 shots. Write all text and narration in the language of the user's idea.
- Think like a human editor: establish a hook, develop the idea, create visual escalation, then deliver a satisfying ending.
- First interpret the exact meaning of each narration segment. Choose a visual metaphor that communicates THAT idea, not a random decorative icon.
- Every shot must have its own art direction. Vary composition, scale, negative space, visual rhythm and focal point. Do not repeat the same layout in consecutive shots. Do not use a fixed title-card / icon / progress-bar formula.
- Use 2 to 7 visual objects per shot when useful. Position them deliberately using normalized x/y coordinates from 0.04 to 0.96. Size is a fraction of the shorter frame edge (0.03 to 0.72). Rotation is degrees. Opacity is 0.08 to 1.
- Prefer a bold single focal metaphor for emotional statements; connected nodes for processes; a clear sequence for timelines; asymmetry and strong negative space for dramatic moments; layered clusters for energetic moments; typography-led composition for quotes or important claims.
- Make the visuals explain, compare, reveal, connect or emphasize the spoken idea. Avoid filler decoration and repeated generic circles/stars.
- Treat the capability catalog below as the complete inventory of real tools in this app. Read ALL listed shapes, motions and effects before planning. Select the best matching items for each shot; never invent an id, and do not limit yourself to the first few catalog entries.
- Use the shape library as a drawing vocabulary, not as a sticker pack. Combine and position shapes to create original symbols, diagrams, frames, paths and visual metaphors. Every shape id must come from the catalog below. Prefer meaningful app elements over generic decoration.
- Choose effects deliberately by their category and visual purpose: colour grading for mood, blur/focus for depth, light effects for emphasis, texture/distortion only when the scene meaning supports it. Use at most one primary effect per shot; leave a shot clean when an effect would weaken clarity. Do not repeat the same effect in consecutive shots unless continuity requires it.
- Use only valid motion ids and effect ids from the catalog. Motions should support the action (reveal, build, drift, impact, focus), not distract. Choose different entrance/exit motions when useful, and animate only focal elements; keep supporting graphics calm.
- Design one coherent film-grade palette for the entire video: choose a base background family, one primary accent and at most one secondary accent, then vary brightness and saturation slightly between shots. Do not randomly change hue from scene to scene. Ensure every visual object has clear separation from its immediate surroundings.
- Text must NEVER sit directly over a busy shape or a similarly coloured region. Keep a clean negative-space zone for the headline, use the layout's safe area, and position visual objects away from it. Keep headline text concise, large and readable; do not rely on tiny text.
- Text on screen is an editorial headline, NOT a transcript. Keep it short and meaningful. Narration carries the detail.
- Vary shot duration according to spoken length and visual complexity. Leave breathing room after key statements.
- Never add a fake camera move as text. The renderer supports object motion only; express camera energy through scale, placement and motion choices.
- Do not add generic scene numbers, progress bars, random decoration or repeated logo-like symbols.
- Before returning JSON, inspect every shot for collisions: no shape may cover the headline, no two focal objects should merge into one unreadable mass, and all important objects must remain inside the frame with generous edge padding.
- Keep object coordinates out of the headline safe zone: split (right side), timeline (top band), radial/diagram/impact (bottom band), quote (centre), collage (top band), minimal/cinematic (lower band). The renderer also applies collision correction, but your composition should already be clean.
- The renderer can draw vector shapes and text from the available catalog. Do not claim to create photographs, real-world footage or generated video clips. Make the strongest original motion-graphics composition possible within these capabilities.
CAPABILITY CATALOG:
${catalog.abilities()}""".trim()

    fun body(idea: String, config: ExternalConfig, catalog: DirectorCatalog): String = JSONObject()
        .put("model", config.model.trim())
        .put("temperature", 0.7)
        .put("messages", JSONArray()
            .put(JSONObject().put("role", "system").put("content", system(catalog)))
            .put(JSONObject().put("role", "user").put("content", idea.trim())))
        .toString()

    /** The text of the first answer in a chat reply. */
    fun content(response: String): String {
        val choices = JSONObject(response).optJSONArray("choices")
        val first = choices?.optJSONObject(0)
        val text = first?.optJSONObject("message")?.optString("content") ?: first?.optString("text")
        require(!text.isNullOrBlank()) { "The AI service sent an empty answer." }
        return text
    }

    /** Reads at most [limit] bytes. (InputStream.readNBytes does not exist on Android 10 and older.) */
    private fun java.io.InputStream.readLimited(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (out.size() < limit) {
            val count = read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (count < 0) break
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    /**
     * Retries only transient transport/server failures. Each attempt is the same read-only
     * storyboard-planning request; project creation and audio generation happen only after
     * this method returns, so a retry cannot create duplicate projects or charge for rendering.
     * Call from a coroutine. Network I/O stays on Dispatchers.IO and delays remain cancellable.
     */
    suspend fun planWithRetry(
        idea: String,
        config: ExternalConfig,
        catalog: DirectorCatalog,
        onRetry: (attempt: Int, waitMs: Long) -> Unit = { _, _ -> },
    ): Storyboard {
        val waits = longArrayOf(1_000L, 2_000L, 4_000L)
        var retry = 0
        while (true) {
            try {
                return withContext(Dispatchers.IO) { plan(idea, config, catalog) }
            } catch (error: IOException) {
                val retryable = when (error) {
                    is AiServiceHttpException -> error.statusCode in setOf(408, 500, 502, 503, 504)
                    is SocketTimeoutException, is ConnectException -> true
                    else -> false
                }
                if (!retryable || retry >= waits.size) throw error
                val waitMs = waits[retry]
                retry++
                onRetry(retry, waitMs)
                delay(waitMs)
            }
        }
    }

    /** Blocking: call it off the main thread. */
    fun plan(idea: String, config: ExternalConfig, catalog: DirectorCatalog): Storyboard {
        require(idea.isNotBlank()) { "Write the idea or the script first." }
        val url = resolve(config.endpoint)
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = CONNECT_MS
            connection.readTimeout = READ_MS
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (config.apiKey.isNotBlank()) connection.setRequestProperty("Authorization", "Bearer ${config.apiKey.trim()}")
            connection.outputStream.use { it.write(body(idea, config, catalog).toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.use { it.readLimited(MAX_BYTES).toString(Charsets.UTF_8) }.orEmpty()
            if (code !in 200..299) {
                val hint = when (code) {
                    401, 403 -> " Check the API key."
                    404 -> " Check the address and the model name."
                    429 -> " Too many requests, or the quota is used up."
                    else -> ""
                }
                throw AiServiceHttpException(code, "The AI service answered $code.$hint ${text.take(200)}".trim())
            }
            return StoryboardJson.parse(content(text), catalog)
        } finally {
            connection.disconnect()
        }
    }
}
