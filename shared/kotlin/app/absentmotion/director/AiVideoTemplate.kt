package app.absentmotion.director

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream

/** A reusable visual recipe. It changes presentation while keeping the AI-authored words and narration. */
data class AiVideoTemplate(
    val id: String,
    val name: String,
    val description: String,
    val lockDesign: Boolean,
    val scenes: List<AiVideoSceneStyle>,
)

data class AiVideoSceneStyle(
    val durationMs: Int,
    val layout: String,
    val background: Int,
    val accent: Int,
    val textColor: Int,
    val motionIn: String,
    val motionOut: String,
    val visuals: List<VisualCue>,
)

class AiVideoTemplateStore(context: Context) {
    private val root = File(context.filesDir, "ai-video-templates")

    fun list(): List<AiVideoTemplate> {
        root.mkdirs()
        return root.listFiles { file -> file.isFile && file.extension.equals("mmt", true) }
            .orEmpty().mapNotNull { file -> runCatching { parse(file.readText()).copy(id = file.nameWithoutExtension) }.getOrNull() }
            .sortedBy { it.name.lowercase() }
    }

    /** Installs a trusted remote template by stable id, replacing its previous version safely. */
    fun installRemote(raw: String, expectedId: String): AiVideoTemplate {
        require(raw.length <= 512_000) { "حجم ملف القالب أكبر من الحد المسموح." }
        val template = parse(raw)
        require(template.id == expectedId) { "معرّف القالب لا يطابق الفهرس." }
        root.mkdirs()
        val safeId = expectedId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(48)
        require(safeId == expectedId && safeId.isNotBlank()) { "معرّف قالب غير صالح." }
        val target = File(root, "$safeId.mmt")
        val temporary = File(root, "$safeId.mmt.download")
        temporary.writeText(raw, Charsets.UTF_8)
        if (target.exists() && !target.delete()) {
            temporary.delete()
            throw IllegalStateException("تعذر استبدال نسخة القالب السابقة.")
        }
        if (!temporary.renameTo(target)) {
            temporary.delete()
            throw IllegalStateException("تعذر حفظ القالب المحدّث.")
        }
        return template
    }

    fun importTemplate(input: InputStream): AiVideoTemplate {
        val raw = input.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val template = parse(raw)
        root.mkdirs()
        val safeId = template.id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(48).ifBlank { "template" }
        var file = File(root, "$safeId.mmt")
        var suffix = 2
        while (file.exists()) file = File(root, "$safeId-${suffix++}.mmt")
        file.writeText(raw, Charsets.UTF_8)
        return template.copy(id = file.nameWithoutExtension)
    }

    companion object {
        private val layouts = setOf("cinematic", "split", "radial", "timeline", "quote", "impact", "diagram", "collage", "minimal")

        fun parse(raw: String): AiVideoTemplate {
            require(raw.length <= 512_000) { "حجم ملف القالب أكبر من الحد المسموح." }
            val root = JSONObject(raw)
            require(root.optString("format") == "mymotion-ai-template") { "هذا الملف ليس قالب MyMotion AI." }
            require(root.optInt("version", 0) == 1) { "إصدار القالب غير مدعوم." }
            val scenesJson = root.optJSONArray("scenes") ?: JSONArray()
            require(scenesJson.length() in 1..24) { "يجب أن يحتوي القالب على مشهد واحد على الأقل وبحد أقصى 24 مشهداً." }
            val styles = (0 until scenesJson.length()).map { index ->
                val item = scenesJson.getJSONObject(index)
                val layout = item.optString("layout", "cinematic").lowercase()
                require(layout in layouts) { "تخطيط غير مدعوم في المشهد ${index + 1}." }
                val cuesJson = item.optJSONArray("visuals") ?: JSONArray()
                val cues = (0 until minOf(cuesJson.length(), 7)).mapNotNull { n ->
                    val cue = cuesJson.optJSONObject(n) ?: return@mapNotNull null
                    val shape = cue.optString("shape")
                    if (shape !in setOf(".circle", ".star", ".roundrect", ".triangle", ".arrow", ".multifoil", ".poly")) return@mapNotNull null
                    VisualCue(
                        shape = shape,
                        x = cue.optDouble("x", 0.5).toFloat().coerceIn(0.04f, 0.96f),
                        y = cue.optDouble("y", 0.38).toFloat().coerceIn(0.04f, 0.96f),
                        size = cue.optDouble("size", 0.18).toFloat().coerceIn(0.025f, 0.48f),
                        rotation = cue.optDouble("rotation", 0.0).toFloat().coerceIn(-180f, 180f),
                        opacity = cue.optDouble("opacity", 0.8).toFloat().coerceIn(0.08f, 1f),
                        color = StoryboardJson.color(cue.optString("color")),
                        motion = cue.optString("motion").takeIf { it.isNotBlank() },
                    )
                }
                AiVideoSceneStyle(
                    durationMs = item.optInt("durationMs", 4000).coerceIn(1500, 15000),
                    layout = layout,
                    background = StoryboardJson.color(item.optString("background")) ?: 0xFF07142F.toInt(),
                    accent = StoryboardJson.color(item.optString("accent")) ?: 0xFF39D8FF.toInt(),
                    textColor = StoryboardJson.color(item.optString("textColor")) ?: 0xFFF7FBFF.toInt(),
                    motionIn = item.optString("motionIn", "blur").ifBlank { "blur" },
                    motionOut = item.optString("motionOut", "fade").ifBlank { "fade" },
                    visuals = cues,
                )
            }
            val name = root.optString("name").trim().take(60)
            require(name.isNotBlank()) { "اسم القالب فارغ." }
            val id = root.optString("id", name).trim().replace(Regex("[^A-Za-z0-9_-]"), "_").take(48).ifBlank { "imported-template" }
            return AiVideoTemplate(id, name, root.optString("description").take(240), root.optBoolean("lockDesign", true), styles)
        }

        fun apply(board: Storyboard, template: AiVideoTemplate, catalog: DirectorCatalog, lockDesign: Boolean = true): Storyboard {
            val styles = template.scenes
            val scenes = board.scenes.mapIndexed { index, original ->
                val style = styles[index % styles.size]
                val incoming = style.motionIn.takeIf { it in catalog.motions } ?: "fade".takeIf { it in catalog.motions }
                val outgoing = style.motionOut.takeIf { it in catalog.motions } ?: "fade".takeIf { it in catalog.motions }
                val visuals = style.visuals.mapNotNull { cue ->
                    if (cue.shape !in catalog.shapes) null
                    else cue.copy(motion = cue.motion?.takeIf { it in catalog.motions })
                }
                original.copy(
                    durationMs = if (lockDesign && template.lockDesign) style.durationMs else original.durationMs,
                    background = style.background,
                    accent = style.accent,
                    textColor = style.textColor,
                    layout = if (lockDesign && template.lockDesign) style.layout else original.layout,
                    motionIn = incoming,
                    motionOut = outgoing,
                    effect = null,
                    visuals = visuals,
                )
            }
            return board.copy(scenes = scenes)
        }

        fun blueGlass(): AiVideoTemplate {
            val bg = 0xFF07142F.toInt()
            val cyan = 0xFF39D8FF.toInt()
            val white = 0xFFF7FBFF.toInt()
            val purple = 0xFF8B5CF6.toInt()
            val red = 0xFFFF5364.toInt()
            val layouts = listOf("impact", "quote", "timeline", "radial", "diagram", "split", "collage", "timeline", "split", "collage", "radial", "impact", "quote")
            val durations = listOf(4000, 3000, 5000, 4000, 2000, 4000, 3000, 4000, 3000, 5000, 8000, 7000, 9000)
            return AiVideoTemplate(
                id = "blue-glass-ai",
                name = "Blue Glass AI",
                description = "قالب عمودي داكن بتوهج سماوي وبنفسجي وبطاقات موشن جرافيك.",
                lockDesign = true,
                scenes = layouts.mapIndexed { index, layout ->
                    val accent = if (index == 1 || index == 11) red else if (index == 4 || index == 9) purple else cyan
                    val cues = when (layout) {
                        "split" -> listOf(VisualCue(".roundrect", 0.27f, 0.42f, 0.31f, opacity = 0.55f, color = purple), VisualCue(".roundrect", 0.73f, 0.42f, 0.31f, opacity = 0.55f, color = cyan), VisualCue(".arrow", 0.50f, 0.42f, 0.15f, color = cyan, motion = "pop"))
                        "timeline" -> listOf(VisualCue(".roundrect", 0.22f, 0.48f, 0.18f, opacity = 0.55f, color = purple), VisualCue(".roundrect", 0.50f, 0.48f, 0.18f, opacity = 0.55f, color = cyan), VisualCue(".roundrect", 0.78f, 0.48f, 0.18f, opacity = 0.55f, color = purple))
                        "diagram" -> listOf(VisualCue(".circle", 0.50f, 0.36f, 0.22f, color = cyan), VisualCue(".circle", 0.25f, 0.59f, 0.13f, color = purple), VisualCue(".circle", 0.75f, 0.59f, 0.13f, color = cyan))
                        "radial" -> listOf(VisualCue(".star", 0.50f, 0.40f, 0.26f, color = cyan, motion = "pop"), VisualCue(".circle", 0.22f, 0.24f, 0.09f, color = purple), VisualCue(".circle", 0.78f, 0.24f, 0.09f, color = purple))
                        "collage" -> listOf(VisualCue(".roundrect", 0.30f, 0.36f, 0.22f, opacity = 0.62f, color = purple), VisualCue(".roundrect", 0.70f, 0.30f, 0.18f, opacity = 0.62f, color = cyan), VisualCue(".roundrect", 0.55f, 0.58f, 0.20f, opacity = 0.62f, color = purple))
                        else -> listOf(VisualCue(".roundrect", 0.50f, 0.36f, 0.36f, opacity = 0.38f, color = purple), VisualCue(".star", 0.50f, 0.32f, 0.15f, color = cyan, motion = "pop"))
                    }
                    AiVideoSceneStyle(durations[index], layout, bg, accent, white, "blur", "fade", cues)
                },
            )
        }
    }
}
