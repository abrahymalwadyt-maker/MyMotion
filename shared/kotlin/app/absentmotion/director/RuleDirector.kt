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
    private const val SHOWN_WORDS = 8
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
                text = headline(narration),
                narration = narration,
                shape = semanticShape(narration, shapes, i, seed),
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

    /** Picks a simple visual motif from the meaning of the narration before falling back to the rotating shape pool. */
    private fun semanticShape(narration: String, shapes: List<String>, index: Int, seed: Int): String? {
        if (shapes.isEmpty()) return null
        val text = narration.lowercase(java.util.Locale.ROOT)
        val preferred = when {
            listOf("تقدم", "زيادة", "نمو", "اتجاه", "خطوة", "progress", "growth", "increase", "direction").any(text::contains) -> ".arrow"
            listOf("تحذير", "تنبيه", "خطر", "warning", "alert", "caution").any(text::contains) -> ".triangle"
            listOf("نجاح", "إنجاز", "هدف", "مهم", "success", "achievement", "goal", "important").any(text::contains) -> ".star"
            listOf("فكرة", "ابتكار", "إبداع", "idea", "innovation", "creative").any(text::contains) -> ".multifoil"
            else -> null
        }
        return preferred?.takeIf { it in shapes } ?: shapes[(index + Math.floorMod(seed, shapes.size)) % shapes.size]
    }

    /** A short line for the screen: the first clause that is neither too short nor too long, else the first words. */
    private fun headline(narration: String): String {
        val clause = narration.split(Regex("[,;:\u060C\u061B\u2013\u2014]")).map { it.trim() }
            .firstOrNull { it.split(Regex("\\s+")).size in 3..SHOWN_WORDS }
        val words = (clause ?: narration).split(Regex("\\s+")).take(SHOWN_WORDS)
        return words.joinToString(" ").trimEnd('.', ',', ';', ':', '\u060C', '\u061B', '!', '?', '\u061F').ifEmpty { narration.take(40) }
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
