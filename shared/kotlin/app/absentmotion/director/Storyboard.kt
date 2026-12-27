package app.absentmotion.director

import org.json.JSONArray
import org.json.JSONObject

/** A model-authored visual object in normalized frame coordinates. */
data class VisualCue(
    val shape: String,
    val x: Float,
    val y: Float,
    val size: Float,
    val rotation: Float = 0f,
    val opacity: Float = 1f,
    val color: Int? = null,
    val motion: String? = null,
)

/** One shot: its editorial intent, composition, visuals, words and sound. */
data class StoryScene(
    val text: String,
    val narration: String,
    val shape: String?,
    val motionIn: String?,
    val motionOut: String?,
    val effect: String?,
    val durationMs: Int,
    val background: Int,
    val accent: Int,
    val textColor: Int,
    val layout: String = "cinematic",
    val visuals: List<VisualCue> = emptyList(),
)

data class Storyboard(val title: String, val language: String?, val scenes: List<StoryScene>)

/** The actual capabilities available in this installation. */
class DirectorCatalog(val shapes: List<String>, val motions: List<String>, val effects: List<Pair<String, String>>) {
    val effectIds: Set<String> = effects.mapTo(HashSet()) { it.first }

    fun abilities(): String = buildString {
        append("Shapes: ").append(shapes.joinToString(", ")).append('\n')
        append("Motions: ").append(motions.joinToString(", ")).append('\n')
        append("Effects by category:\n")
        effects.groupBy { it.second.ifEmpty { "other" } }.toSortedMap().forEach { (category, list) ->
            append("- ").append(category).append(": ").append(list.joinToString(", ") { it.first }).append('\n')
        }
    }
}

object Palettes {
    /** background, accent, text */
    val all: List<Triple<Int, Int, Int>> = listOf(
        Triple(0xFF0F172A.toInt(), 0xFFFBBF24.toInt(), 0xFFFFFFFF.toInt()),
        Triple(0xFF2E1065.toInt(), 0xFFF472B6.toInt(), 0xFFFFFFFF.toInt()),
        Triple(0xFF083344.toInt(), 0xFF22D3EE.toInt(), 0xFFF0FDFA.toInt()),
        Triple(0xFFFEF3C7.toInt(), 0xFFEA580C.toInt(), 0xFF1F2937.toInt()),
        Triple(0xFF052E16.toInt(), 0xFF4ADE80.toInt(), 0xFFF0FDF4.toInt()),
        Triple(0xFF450A0A.toInt(), 0xFFF87171.toInt(), 0xFFFFFFFF.toInt()),
        Triple(0xFF111111.toInt(), 0xFFA3E635.toInt(), 0xFFFFFFFF.toInt()),
        Triple(0xFFEEF2FF.toInt(), 0xFF6366F1.toInt(), 0xFF1E1B4B.toInt()),
    )
}

object StoryboardJson {
    const val MIN_MS = 1500
    const val MAX_MS = 15000
    const val MAX_SCENES = 24
    private const val MAX_TEXT = 160
    private val layouts = setOf("cinematic", "split", "radial", "timeline", "quote", "impact", "diagram", "collage", "minimal")

    /** Parses the director's shot plan and validates every requested capability before rendering. */
    fun parse(raw: String, catalog: DirectorCatalog): Storyboard {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        require(start >= 0 && end > start) { "The answer has no storyboard in it." }
        val root = try { JSONObject(raw.substring(start, end + 1)) } catch (e: Exception) { throw IllegalArgumentException("The answer is not valid JSON.", e) }
        val list = root.optJSONArray("scenes") ?: JSONArray()
        require(list.length() > 0) { "The storyboard has no scenes." }
        val scenes = ArrayList<StoryScene>()
        for (i in 0 until minOf(list.length(), MAX_SCENES)) {
            val item = list.optJSONObject(i) ?: continue
            val text = item.optString("text").trim().take(MAX_TEXT)
            val narration = item.optString("narration").trim().ifEmpty { text }.take(MAX_TEXT * 4)
            if (text.isEmpty() && narration.isEmpty()) continue
            val palette = Palettes.all[i % Palettes.all.size]
            val visuals = ArrayList<VisualCue>()
            val rawVisuals = item.optJSONArray("visuals") ?: JSONArray()
            for (j in 0 until minOf(rawVisuals.length(), 10)) {
                val cue = rawVisuals.optJSONObject(j) ?: continue
                val shape = cue.optString("shape").takeIf { it in catalog.shapes } ?: continue
                fun number(name: String, fallback: Double) = cue.optDouble(name, fallback).takeIf { it.isFinite() }?.toFloat() ?: fallback.toFloat()
                visuals += VisualCue(
                    shape = shape,
                    x = number("x", 0.5).coerceIn(0.04f, 0.96f),
                    y = number("y", 0.5).coerceIn(0.04f, 0.96f),
                    size = number("size", 0.16).coerceIn(0.025f, 0.72f),
                    rotation = number("rotation", 0.0).coerceIn(-180f, 180f),
                    opacity = number("opacity", 0.95).coerceIn(0.08f, 1f),
                    color = color(cue.optString("color")),
                    motion = cue.optString("motion").takeIf { it in catalog.motions },
                )
            }
            scenes += StoryScene(
                text = text.ifEmpty { narration.take(MAX_TEXT) },
                narration = narration,
                shape = item.optString("shape").takeIf { it in catalog.shapes },
                motionIn = item.optString("motionIn").takeIf { it in catalog.motions },
                motionOut = item.optString("motionOut").takeIf { it in catalog.motions },
                effect = item.optString("effect").takeIf { it in catalog.effectIds },
                durationMs = (item.optDouble("durationSec", 4.0).takeIf { it.isFinite() } ?: 4.0).let { (it * 1000).toInt() }.coerceIn(MIN_MS, MAX_MS),
                background = color(item.optString("background")) ?: palette.first,
                accent = color(item.optString("accent")) ?: palette.second,
                textColor = color(item.optString("textColor")) ?: palette.third,
                layout = item.optString("layout").lowercase().takeIf { it in layouts } ?: "cinematic",
                visuals = visuals,
            )
        }
        require(scenes.isNotEmpty()) { "The storyboard has no usable scenes." }
        return Storyboard(root.optString("title").trim().ifEmpty { "Video" }.take(60), root.optString("language").trim().takeIf { it.isNotEmpty() }, scenes)
    }

    fun color(text: String?): Int? {
        val hex = text?.trim()?.removePrefix("#") ?: return null
        if (hex.length != 6 && hex.length != 8) return null
        val value = hex.toLongOrNull(16) ?: return null
        return if (hex.length == 6) (0xFF000000L or value).toInt() else value.toInt()
    }
}
