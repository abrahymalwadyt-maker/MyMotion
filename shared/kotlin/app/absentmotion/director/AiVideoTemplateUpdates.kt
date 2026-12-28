package app.absentmotion.director

import android.content.Context
import app.absentmotion.ui.home.HttpCache
import app.absentmotion.ui.home.TrustedHttp
import app.absentmotion.ui.home.UpdateSource
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.Locale

/**
 * Downloads data-only AI video templates from the project's HTTPS update feed.
 * No downloaded code is executed. The parser applies the same strict limits as manual imports.
 */
internal object AiVideoTemplateUpdates {
    private const val ROOT = "https://raw.githubusercontent.com/abrahymalwadyt-maker/MyMotion/feature/creative-ai-video-director/remote-updates/"
    private const val MANIFEST = "manifest.json"
    private const val MANIFEST_LIMIT = 64 * 1024
    private const val TEMPLATE_LIMIT = 512 * 1024
    private const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L
    private const val PREFS = "remote_content_updates"

    private val source = object : UpdateSource {
        override val releases: String = ROOT + MANIFEST
        override fun asset(tag: String, name: String): String = ROOT + name
        override fun allows(url: URI, first: Boolean): Boolean {
            if (!url.isAbsolute || url.isOpaque || !url.scheme.equals("https", true)) return false
            if (url.host?.lowercase(Locale.ROOT) != "raw.githubusercontent.com") return false
            if (url.rawUserInfo != null || url.rawFragment != null || url.query != null || (url.port != -1 && url.port != 443)) return false
            val path = url.rawPath.orEmpty()
            return path.startsWith("/abrahymalwadyt-maker/MyMotion/feature/creative-ai-video-director/remote-updates/") &&
                path.split('/').none { it == "." || it == ".." } && '\\\\' !in path
        }
    }

    /** Returns the number of templates installed or replaced. Call from Dispatchers.IO. */
    fun sync(context: Context, force: Boolean = false): Int {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!force && now - prefs.getLong("last_success", 0L) < CHECK_INTERVAL_MS) return 0
        val cache = HttpCache(File(app.cacheDir, "http"))
        val http = TrustedHttp(source, connectMs = 10_000, readMs = 20_000, quiet = true)
        val bytes = cache.get(http, source.releases, MANIFEST_LIMIT) ?: return 0
        val manifest = JSONObject(bytes.toString(Charsets.UTF_8))
        require(manifest.optString("format") == "mymotion-remote-content") { "صيغة فهرس التحديثات غير مدعومة." }
        require(manifest.optInt("version", 0) == 1) { "إصدار فهرس التحديثات غير مدعوم." }
        val entries = manifest.optJSONArray("templates") ?: return 0
        require(entries.length() <= 20) { "عدد القوالب في التحديث أكبر من الحد المسموح." }

        val store = AiVideoTemplateStore(app)
        var installed = 0
        for (index in 0 until entries.length()) {
            val entry = entries.optJSONObject(index) ?: continue
            val id = entry.optString("id").trim()
            val file = entry.optString("file").trim()
            if (!id.matches(Regex("[A-Za-z0-9_-]{1,48}")) ||
                !file.matches(Regex("[A-Za-z0-9_-]{1,80}\\.mmt"))) continue
            val url = source.asset("", "templates/$file")
            val content = cache.get(http, url, TEMPLATE_LIMIT) ?: continue
            val raw = content.toString(Charsets.UTF_8)
            val parsed = runCatching { AiVideoTemplateStore.parse(raw) }.getOrNull() ?: continue
            if (parsed.id != id) continue
            val current = store.list().firstOrNull { it.id == id }
            if (current?.let { it == parsed } == true) continue
            runCatching { store.installRemote(raw, id) }.onSuccess { installed++ }
        }
        prefs.edit().putLong("last_success", now).putString("feed_version", manifest.optString("feedVersion", "1")).apply()
        return installed
    }
}
