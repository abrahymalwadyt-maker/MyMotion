package app.absentmotion.director

/**
 * The director that needs no AI model and no internet.
 * It cuts the script into scenes, picks one colour palette for the whole video and
 * rotates shapes, motions and effects between the scenes, using only ids that exist in the catalog.
 */
object RuleDirector {
    private const val MAX_SCENES = 20
    private const val MIN_WORDS = 8
    private const val MAX_WORDS = 16
    private const val SHOWN_WORDS = 12
    private val shapePool = listOf(".circle", ".star", ".roundrect", ".triangle", ".multifoil", ".poly", ".arrow")
    private val motionPool = listOf("pop", "bounce", "blur", "swing", "focus", "wave", "twirl")
    private val effectPool = listOf("vignette", "lightleak", "tealorange", "bleachbypass")
    private val sentenceEnd = Regex("(?<=[.!?\u061F\u3002\uFF01\uFF1F])\\s+|\\n+")

    fun plan(script: String, catalog: DirectorCatalog): Storyboard {
        val clean = script.replace("\r", "").trim()
        require(clean.isNotEmpty()) { "Write the idea or the script first." }
        val groups = group(clean.split(sentenceEnd).map { it.trim() }.filter { it.isNotEmpty() })
        val seed = clean.fold(7) { h, c -> h * 31 + c.code }
        val palette = Palettes.all[Math.floorMod(seed, Palettes.all.size)]
        val shapes = shapePool.filter { it in catalog.shapes }
        val motions = motionPool.filter { it in catalog.motions }
        val fade = "fade".takeIf { it in catalog.motions }
        val effects = effectPool.filter { it in catalog.effectIds }
        val scenes = groups.mapIndexed { i, narration ->
            val words = narration.split(Regex("\\s+"))
            StoryScene(
                text = words.take(SHOWN_WORDS).joinToString(" "),
                narration = narration,
                shape = shapes.takeIf { it.isNotEmpty() }?.let { it[(i + Math.floorMod(seed, it.size)) % it.size] },
                motionIn = motions.takeIf { it.isNotEmpty() }?.let { it[(i + Math.floorMod(seed, it.size)) % it.size] } ?: fade,
                motionOut = fade,
                effect = if (i % 3 == 1) effects.takeIf { it.isNotEmpty() }?.let { it[(i / 3) % it.size] } else null,
                durationMs = (words.size * 420 + 900).coerceIn(2500, 12000),
                background = palette.first,
                accent = palette.second,
                textColor = palette.third,
            )
        }
        val title = clean.lineSequence().first().trim().take(40).ifEmpty { "Video" }
        return Storyboard(title, if (isArabic(clean)) "ar" else null, scenes)
    }

    private fun group(pieces: List<String>): List<String> {
        val result = ArrayList<String>()
        var current = StringBuilder()
        var count = 0
        fun flush() { if (current.isNotEmpty()) { result += current.toString().trim(); current = StringBuilder(); count = 0 } }
        for (piece in pieces) {
            val words = piece.split(Regex("\\s+")).size
            if (count > 0 && count + words > MAX_WORDS) flush()
            current.append(piece).append(' ')
            count += words
            if (count >= MIN_WORDS) flush()
        }
        flush()
        if (result.size <= MAX_SCENES) return result
        return result.take(MAX_SCENES - 1) + result.drop(MAX_SCENES - 1).joinToString(" ")
    }

    fun isArabic(text: String): Boolean {
        val letters = text.count { it.isLetter() }
        return letters > 0 && text.count { it in '\u0600'..'\u06FF' } * 2 > letters
    }
}
