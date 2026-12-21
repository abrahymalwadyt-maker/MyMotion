package app.absentmotion.director

import org.json.JSONArray
import org.json.JSONObject

/** One scene of an automatic video: what is shown, what is said and how it moves. */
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
)

data class Storyboard(val title: String, val language: String?, val scenes: List<StoryScene>)

/**
 * What the app can really do: the shape, motion and effect ids that exist in this build.
 * Every storyboard, whoever wrote it, is checked against this list, so a model cannot ask for something that is not there.
 */
class DirectorCatalog(val shapes: List<String>, val motions: List<String>, val effects: List<Pair<String, String>>) {
    val effectIds: Set<String> = effects.mapTo(HashSet()) { it.first }

    /** The list of abilities written for an AI model to read. */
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

    /** Reads the answer of a model (it may wrap the JSON in text or code fences) and keeps only what the app can do. */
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
