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
You are a motion graphics director for a video editor. Turn the user's idea into a storyboard.
Reply with ONE JSON object and nothing else, in this shape:
{"title": "...", "language": "language code of the narration", "scenes": [{"text": "short on-screen text, at most 12 words", "narration": "what the voice-over says in this scene, one or two sentences", "shape": "a shape id", "motionIn": "a motion id", "motionOut": "a motion id", "effect": "an effect id or empty", "durationSec": 4, "background": "#RRGGBB", "accent": "#RRGGBB", "textColor": "#RRGGBB"}]}
Rules: 3 to 12 scenes. Write text and narration in the language of the user's idea. Use only ids from the lists below. Keep strong contrast between background and textColor. Vary shapes and motions between scenes. Make durationSec long enough to say the narration. Design each scene with a clear visual hierarchy: one short headline, one relevant icon-like shape chosen to match the meaning, and restrained decoration. Prefer readable short headlines, safe margins, and uncluttered compositions. Choose effects only when they strengthen the message; do not repeat the same effect in consecutive scenes. Use a coherent palette across the video, but ensure every text color remains readable on its own background.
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
            if (code !in 200..299) {
                val hint = when (code) {
                    401, 403 -> " Check the API key."
                    404 -> " Check the address and the model name."
                    429 -> " Too many requests, or the quota is used up."
                    else -> ""
                }
                throw IOException("The AI service answered $code.$hint ${text.take(200)}".trim())
            }
            return StoryboardJson.parse(content(text), catalog)
        } finally {
            connection.disconnect()
        }
    }
}
