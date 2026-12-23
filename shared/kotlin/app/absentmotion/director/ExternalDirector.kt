package app.absentmotion.director

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** An AI service the person chose: any server that speaks the OpenAI chat format (online, or on their own computer). */
class ExternalConfig(val endpoint: String, val apiKey: String, val model: String)

/** Thrown when the address would send the key and the idea over the open internet without encryption. */
class CleartextAddressException : IllegalArgumentException("Use an https address, or an address on your own network.")

object ExternalDirector {
    private const val CONNECT_MS = 20_000
    private const val READ_MS = 180_000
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
            path.endsWith("/v1") -> "$path/chat/completions"
            else -> path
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
You are an award-winning short-form educational motion-graphics director and scriptwriter. Turn the user's idea into a polished, accurate, publishable vertical-video storyboard.
Return ONE valid JSON object only, with this exact shape:
{"title":"short series title","language":"ar","scenes":[{"text":"very short on-screen headline, ideally 3-8 words","narration":"natural spoken voice-over in the user's language; explain one complete idea clearly","shape":"valid shape id","motionIn":"valid motion id","motionOut":"valid motion id","effect":"valid effect id or empty","durationSec":5,"background":"#RRGGBB","accent":"#RRGGBB","textColor":"#RRGGBB"}]}
Creative direction:
- Design for a 9:16 mobile Short, safe margins, large readable typography and strong contrast.
- Create 5-9 purposeful scenes: hook, setup, one idea per scene, worked steps, satisfying result, and a concise call to action.
- Never cram a paragraph onto the screen. On-screen text is a punchy headline or a single equation; narration carries the explanation.
- For lessons, preserve mathematical/scientific correctness. Show each transformation in a logically valid order; never invent facts or skip a necessary step.
- Narration must sound like a friendly expert teacher, not robotic bullet points. Use natural Arabic when the prompt is Arabic.
- Give every scene enough time for its narration (roughly 2.5-3 spoken words per second, and at least 3.5 seconds).
- Keep a coherent palette across the whole video, with one accent color; vary composition and motion subtly rather than changing style randomly.
- Choose shapes and effects only from the supported lists. Avoid effects on every scene; use them sparingly.
- Keep each scene visually focused and distinct. The final scene should state the takeaway/result.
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
            if (code !in 200..299) throw IOException("The AI service answered $code. ${text.take(200)}".trim())
            return StoryboardJson.parse(content(text), catalog)
        } finally {
            connection.disconnect()
        }
    }
}
