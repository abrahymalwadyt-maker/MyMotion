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
            val layout = semanticLayout(narration, i, seed)
            val hero = semanticShape(narration, shapes, i, seed)
            StoryScene(
                text = headline(narration),
                narration = narration,
                shape = hero,
                motionIn = motions.takeIf { it.isNotEmpty() }?.let { it[(i + Math.floorMod(seed, it.size)) % it.size] } ?: fade,
                motionOut = fade,
                effect = if (i % 3 == 1) effects.takeIf { it.isNotEmpty() }?.let { it[(i / 3) % it.size] } else null,
                durationMs = (words.size * 420 + 900).coerceIn(2500, 12000),
                background = palette.first,
                accent = palette.second,
                textColor = palette.third,
                layout = layout,
                visuals = offlineVisuals(layout, hero, shapes, motions, i, seed, palette.second),
            )
        }
        val title = clean.lineSequence().first().trim().take(40).ifEmpty { "Video" }
        return Storyboard(title, if (isArabic(clean)) "ar" else null, scenes)
    }

    /** A lightweight offline art director: chooses a composition from the sentence's rhetorical job. */
    private fun semanticLayout(text: String, index: Int, seed: Int): String {
        val t = text.lowercase(java.util.Locale.ROOT)
        return when {
            listOf("مقارنة", "بين", "لكن", "بينما", "versus", "compare", "difference").any(t::contains) -> "split"
            listOf("خطوة", "مرحلة", "أولاً", "ثانياً", "أخيراً", "عملية", "step", "stage", "process").any(t::contains) -> "timeline"
            listOf("تحذير", "خطر", "انتبه", "مهم", "warning", "danger", "urgent").any(t::contains) -> "impact"
            listOf("اقتباس", "قال", "تذكر", "حقيقة", "quote", "remember", "truth").any(t::contains) -> "quote"
            listOf("فكرة", "ابتكار", "شبكة", "علاقة", "idea", "system", "network").any(t::contains) -> "radial"
            else -> listOf("cinematic", "collage", "diagram", "minimal", "radial")[Math.floorMod(index + seed, 5)]
        }
    }

    /** Builds a small, meaning-led vector composition for offline mode. */
    private fun offlineVisuals(
        layout: String, hero: String?, shapes: List<String>, motions: List<String>,
        index: Int, seed: Int, accent: Int,
    ): List<VisualCue> {
        if (shapes.isEmpty()) return emptyList()
        val points = when (layout) {
            "split" -> listOf(Triple(0.25f, 0.46f, 0.34f), Triple(0.37f, 0.61f, 0.12f))
            "timeline" -> listOf(Triple(0.18f, 0.49f, 0.13f), Triple(0.50f, 0.49f, 0.13f), Triple(0.82f, 0.49f, 0.13f))
            "impact" -> listOf(Triple(0.50f, 0.34f, 0.46f), Triple(0.78f, 0.22f, 0.12f))
            "quote", "minimal" -> listOf(Triple(0.84f, 0.18f, 0.11f))
            "diagram" -> listOf(Triple(0.50f, 0.32f, 0.20f), Triple(0.25f, 0.58f, 0.12f), Triple(0.75f, 0.58f, 0.12f))
            "collage" -> listOf(Triple(0.27f, 0.36f, 0.22f), Triple(0.70f, 0.28f, 0.17f), Triple(0.56f, 0.58f, 0.20f))
            else -> listOf(Triple(0.50f, 0.38f, 0.30f), Triple(0.22f, 0.24f, 0.10f), Triple(0.78f, 0.26f, 0.12f))
        }
        return points.mapIndexed { n, point ->
            val id = if (n == 0 && hero != null && hero in shapes) hero!! else shapes[(index + n + Math.floorMod(seed, shapes.size)) % shapes.size]
            VisualCue(
                shape = id, x = point.first, y = point.second, size = point.third,
                rotation = ((index * 19 + n * 31) % 55 - 27).toFloat(),
                opacity = if (n == 0) 0.96f else 0.64f,
                color = if (n % 2 == 0) accent else null,
                motion = motions.takeIf { it.isNotEmpty() }?.getOrNull((index + n) % it.size),
            )
        }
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
