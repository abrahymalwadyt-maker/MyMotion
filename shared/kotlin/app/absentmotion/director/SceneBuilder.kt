package app.absentmotion.director

import app.absentmotion.editor.audioLayer
import app.absentmotion.fonts.FontName
import app.absentmotion.model.GradientStyle
import app.absentmotion.model.Layer
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.MotionSlot
import app.absentmotion.model.Scene
import app.absentmotion.model.TransitionKind
import app.absentmotion.model.XmlNode
import app.absentmotion.model.addEffect
import app.absentmotion.model.formatColor
import app.absentmotion.model.formatFloats
import app.absentmotion.model.withAnimation
import app.absentmotion.model.withContent
import app.absentmotion.model.withGradient
import app.absentmotion.model.withTransition

/** What the builder needs to know about a shape of the app: its fill type and the properties it starts with. */
class ShapeSpec(val id: String, val fillType: String, val children: List<XmlNode>)

/**
 * Turns a storyboard into a real project.
 * Every scene gets a gradient background, drifting decoration, a hero shape, a section marker,
 * a headline, a progress bar and (when there is one) the voice-over. The layout changes from scene to scene.
 */
object SceneBuilder {
    class Options(val width: Int = 1920, val height: Int = 1080, val fps: Int = 30)

    private enum class Role { Title, Statement, Split, Closing }

    private const val IN_MS = 500
    private const val OUT_MS = 350
    private const val NARRATION_TAIL_MS = 700
    private const val TRANSITION_MS = 500

    fun build(
        board: Storyboard,
        options: Options,
        audio: List<MediaDeclaration?>,
        shape: (String) -> ShapeSpec?,
        effect: (id: String, lengthMs: Int) -> XmlNode?,
    ): Scene {
        require(board.scenes.isNotEmpty()) { "The storyboard has no scenes." }
        val w = options.width
        val h = options.height
        val wf = w.toFloat()
        val hf = h.toFloat()
        val unit = minOf(w, h).toFloat()
        val landscape = w >= h
        val count = board.scenes.size
        val arabic = board.language?.startsWith("ar", ignoreCase = true) == true || board.scenes.any { RuleDirector.isArabic(it.text) }
        val font = if (arabic) FontName("googlefonts", "Cairo", 700).xml else FontName("googlefonts", "Inter", 700).xml
        var scene = Scene.create(board.title, w, h, options.fps, board.scenes.first().background)
        val backgrounds = ArrayList<Long>()
        var start = 0
        board.scenes.forEachIndexed { i, s ->
            val narrationMs = audio.getOrNull(i)?.duration?.takeIf { it > 0 }?.let { (it / 1000).toInt() } ?: 0
            val length = maxOf(s.durationMs, if (narrationMs > 0) narrationMs + NARRATION_TAIL_MS else 0)
            val frame = scene.frameAt(start)
            val begin = scene.frameStart(frame)
            val end = scene.endTimeFor(frame, length)
            fun at(offsetMs: Int) = scene.frameStart(scene.frameAt(begin + offsetMs))

            // Each shot gets its own authored background treatment, not a repeated title-card template.
            val darker = mix(s.background, 0xFF000000.toInt(), 0.32f)
            val lighter = mix(s.background, s.accent, 0.22f)
            val angle = listOf(
                floatArrayOf(0f, 0f, 1f, 1f),
                floatArrayOf(0f, 1f, 1f, 0f),
                floatArrayOf(0.5f, 0f, 0.5f, 1f),
                floatArrayOf(1f, 0f, 0f, 1f),
            )[i % 4]
            var background = Layer(XmlNode(
                "shape",
                linkedMapOf(
                    "id" to "${Layer.newId()}", "label" to "Shot background ${i + 1}", "startTime" to "$begin", "endTime" to "$end",
                    "fillType" to "gradient", "mediaFillMode" to "fill", "s" to ".rect",
                ),
                listOf(
                    place(wf / 2f, hf / 2f),
                    XmlNode("property", mapOf("name" to "size", "type" to "vec2", "value" to formatFloats(floatArrayOf(wf * 1.5f, hf * 1.5f)))),
                ),
            )).withGradient(GradientStyle("linear", if (i % 2 == 0) lighter else darker, if (i % 2 == 0) darker else lighter, angle[0], angle[1], angle[2], angle[3]))
            s.effect?.let { id -> effect(id, length)?.let { background = background.addEffect(it) } }
            backgrounds += background.id
            scene = scene.add(background)

            // The AI supplies a shot-specific composition and normalized object coordinates.
            // The fallback keeps the built-in offline director useful without pretending it is generative.
            val fallback = when (s.layout) {
                "split" -> listOf(Triple(0.27f, 0.47f, 0.36f))
                "radial" -> listOf(Triple(0.50f, 0.42f, 0.34f), Triple(0.22f, 0.24f, 0.13f), Triple(0.78f, 0.24f, 0.13f))
                "timeline" -> listOf(Triple(0.20f, 0.48f, 0.15f), Triple(0.50f, 0.48f, 0.15f), Triple(0.80f, 0.48f, 0.15f))
                "impact" -> listOf(Triple(0.50f, 0.34f, 0.48f))
                "diagram" -> listOf(Triple(0.50f, 0.34f, 0.22f), Triple(0.25f, 0.58f, 0.13f), Triple(0.75f, 0.58f, 0.13f))
                "collage" -> listOf(Triple(0.28f, 0.36f, 0.24f), Triple(0.70f, 0.30f, 0.18f), Triple(0.55f, 0.58f, 0.22f))
                "quote", "minimal" -> listOf(Triple(0.84f, 0.18f, 0.12f))
                else -> listOf(Triple(0.50f, 0.34f, 0.32f))
            }
            val authoredCues = if (s.visuals.isNotEmpty()) s.visuals else fallback.mapIndexedNotNull { index, point ->
                val id = if (index == 0) s.shape ?: ".circle" else listOf(".star", ".triangle", ".roundrect")[index % 3]
                if (shape(id)?.fillType != "color") null else VisualCue(
                    shape = id, x = point.first, y = point.second, size = point.third,
                    rotation = if (index == 1) -12f else if (index == 2) 12f else 0f,
                    opacity = if (index == 0) 0.96f else 0.72f,
                    color = if (index % 2 == 0) s.accent else mix(s.accent, 0xFFFFFFFF.toInt(), 0.22f),
                    motion = if (index == 0) s.motionIn else null,
                )
            }
            // Reserve a clean editorial zone for the headline. AI coordinates are suggestions,
            // not permission to place a large graphic on top of the words.
            val cues = protectHeadlineArea(authoredCues, s.layout)

            // Draw connectors first so the AI-authored nodes sit above them.
            if (s.layout == "diagram" || s.layout == "timeline") {
                val ordered = if (s.layout == "timeline") cues.sortedBy { it.x } else cues
                ordered.zipWithNext().forEachIndexed { edgeIndex, pair ->
                    val dx = (pair.second.x - pair.first.x) * wf
                    val dy = (pair.second.y - pair.first.y) * hf
                    val distance = kotlin.math.sqrt(dx * dx + dy * dy)
                    if (distance > unit * 0.04f) {
                        val connector = rect(
                            "Connection ${i + 1}-${edgeIndex + 1}", begin, end,
                            (pair.first.x + pair.second.x) * wf / 2f,
                            (pair.first.y + pair.second.y) * hf / 2f,
                            distance, unit * 0.006f, mix(s.accent, s.background, 0.18f),
                        ).withRotation(Math.toDegrees(kotlin.math.atan2(dy.toDouble(), dx.toDouble())).toFloat())
                        scene = scene.add(connector)
                    }
                }
            }

            cues.forEachIndexed { cueIndex, cue ->
                val spec = shape(cue.shape)?.takeIf { it.fillType == "color" } ?: return@forEachIndexed
                var layer = specLayer(
                    spec, "AI visual ${i + 1}-${cueIndex + 1}", begin, end,
                    cue.x * wf, cue.y * hf, cue.size * unit, cue.color ?: s.accent,
                ).withTransform("opacity", cue.opacity).withRotation(cue.rotation)
                scene = scene.add(layer)
                val entrance = cue.motion ?: if (cueIndex == 0) s.motionIn else null
                entrance?.let { scene = scene.withAnimation(layer.id, MotionSlot.In, it, IN_MS) }
                s.motionOut?.let { scene = scene.withAnimation(layer.id, MotionSlot.Out, it, OUT_MS) }
            }

            // The headline is placed according to the shot's editorial composition.
            val (headlineX, headlineY, wrap, align, baseSize) = when (s.layout) {
                "split" -> if (arabic) floatArrayOf(wf * 0.73f, hf * 0.50f, wf * 0.42f, 2f, 0.047f)
                    else floatArrayOf(wf * 0.73f, hf * 0.50f, wf * 0.42f, 0f, 0.047f)
                "radial" -> floatArrayOf(wf * 0.50f, hf * 0.84f, wf * 0.84f, 1f, 0.040f)
                "timeline" -> floatArrayOf(wf * 0.50f, hf * 0.18f, wf * 0.82f, 1f, 0.043f)
                "quote" -> floatArrayOf(wf * 0.50f, hf * 0.53f, wf * 0.78f, 1f, 0.060f)
                "impact" -> floatArrayOf(wf * 0.50f, hf * 0.78f, wf * 0.88f, 1f, 0.060f)
                "diagram" -> floatArrayOf(wf * 0.50f, hf * 0.84f, wf * 0.86f, 1f, 0.038f)
                "collage" -> floatArrayOf(wf * 0.50f, hf * 0.12f, wf * 0.86f, 1f, 0.042f)
                "minimal" -> floatArrayOf(wf * 0.50f, hf * 0.72f, wf * 0.76f, 1f, 0.052f)
                else -> if (arabic) floatArrayOf(wf * 0.84f, hf * 0.78f, wf * 0.72f, 2f, 0.052f)
                    else floatArrayOf(wf * 0.16f, hf * 0.78f, wf * 0.72f, 0f, 0.052f)
            }
            val chars = s.text.length
            val factor = when { chars > 80 -> 0.58f; chars > 50 -> 0.72f; chars > 28 -> 0.86f; else -> 1f }
            // Add a subtle high-contrast backing plate. This keeps text readable even when
            // a model chooses a palette that looks good globally but fails behind the headline.
            val plateColor = readablePlate(s.background)
            val plateHeight = unit * baseSize * factor * 2.35f
            val plate = rect(
                "Headline contrast plate ${i + 1}", at(90), end,
                headlineX, headlineY, wrap * 1.04f, plateHeight, plateColor,
            ).withTransform("opacity", 0.82f)
            scene = scene.add(plate)
            val headlineColor = ensureContrast(s.textColor, plateColor, 7.0)
            val alignName = when (align.toInt()) { 0 -> "left"; 2 -> "right"; else -> "center" }
            val headline = text(
                "Shot title ${i + 1}", at(120), end, headlineX, headlineY, s.text,
                unit * baseSize * factor, wrap, headlineColor, font, alignName,
            )
            scene = scene.add(headline)
            scene = scene.withAnimation(headline.id, MotionSlot.In, s.motionIn ?: "fade", IN_MS)
            s.motionOut?.let { scene = scene.withAnimation(headline.id, MotionSlot.Out, it, OUT_MS) }

            // A restrained editorial accent is used only where it supports the chosen layout.
            if (s.layout == "quote" || s.layout == "minimal") {
                val accentLine = rect(
                    "Editorial accent ${i + 1}", begin, end,
                    if (arabic) wf * 0.82f else wf * 0.18f, headlineY + unit * 0.075f,
                    unit * 0.12f, unit * 0.008f, s.accent,
                )
                scene = scene.add(accentLine)
                scene = scene.withAnimation(accentLine.id, MotionSlot.In, "fade", IN_MS)
            }

            audio.getOrNull(i)?.let { media -> scene.audioLayer(media, frame)?.let { scene = scene.add(it, listOf(media)) } }
            start = end + 1
        }
        // Soft cross-dissolve from each scene's background into the next one
        for (i in 0 until backgrounds.size - 1) {
            runCatching { scene.withTransition(backgrounds[i], backgrounds[i + 1], TransitionKind.CrossDissolve, TRANSITION_MS).scene }.getOrNull()?.let { scene = it }
        }
        return scene
    }

    private data class NormalizedBox(val left: Float, val top: Float, val right: Float, val bottom: Float)

    /** Moves any AI graphic that collides with the headline into a composition-specific safe zone. */
    internal fun protectHeadlineArea(cues: List<VisualCue>, layout: String): List<VisualCue> {
        val box = when (layout) {
            "split" -> NormalizedBox(0.50f, 0.36f, 0.97f, 0.66f)
            "radial" -> NormalizedBox(0.07f, 0.73f, 0.93f, 0.96f)
            "timeline" -> NormalizedBox(0.08f, 0.06f, 0.92f, 0.30f)
            "quote" -> NormalizedBox(0.10f, 0.37f, 0.90f, 0.69f)
            "impact" -> NormalizedBox(0.05f, 0.67f, 0.95f, 0.93f)
            "diagram" -> NormalizedBox(0.06f, 0.74f, 0.94f, 0.96f)
            "collage" -> NormalizedBox(0.06f, 0.04f, 0.94f, 0.24f)
            "minimal" -> NormalizedBox(0.10f, 0.61f, 0.90f, 0.86f)
            else -> NormalizedBox(0.04f, 0.66f, 0.96f, 0.94f)
        }
        val anchors = when (layout) {
            "split" -> listOf(0.24f to 0.43f, 0.27f to 0.68f, 0.22f to 0.22f)
            "radial" -> listOf(0.50f to 0.36f, 0.22f to 0.28f, 0.78f to 0.28f)
            "timeline" -> listOf(0.20f to 0.54f, 0.50f to 0.54f, 0.80f to 0.54f)
            "quote" -> listOf(0.50f to 0.18f, 0.20f to 0.20f, 0.80f to 0.20f)
            "impact" -> listOf(0.50f to 0.34f, 0.22f to 0.35f, 0.78f to 0.35f)
            "diagram" -> listOf(0.50f to 0.40f, 0.24f to 0.50f, 0.76f to 0.50f)
            "collage" -> listOf(0.28f to 0.48f, 0.70f to 0.48f, 0.52f to 0.66f)
            "minimal" -> listOf(0.50f to 0.32f, 0.22f to 0.28f, 0.78f to 0.28f)
            else -> listOf(0.50f to 0.34f, 0.22f to 0.34f, 0.78f to 0.34f)
        }
        return cues.mapIndexed { index, cue ->
            val radius = cue.size.coerceAtMost(0.48f) / 2f
            val overlaps = cue.x + radius > box.left && cue.x - radius < box.right &&
                cue.y + radius > box.top && cue.y - radius < box.bottom
            if (!overlaps) cue.copy(size = cue.size.coerceAtMost(0.48f))
            else {
                val anchor = anchors[index % anchors.size]
                cue.copy(
                    x = anchor.first,
                    y = anchor.second,
                    size = cue.size.coerceAtMost(0.30f),
                    opacity = cue.opacity.coerceAtMost(0.88f),
                )
            }
        }
    }

    /** A near-black or near-white plate is selected from background luminance. */
    private fun readablePlate(background: Int): Int {
        fun channel(shift: Int): Double {
            val value = ((background ushr shift) and 0xFF) / 255.0
            return if (value <= 0.04045) value / 12.92 else Math.pow((value + 0.055) / 1.055, 2.4)
        }
        val luminance = 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
        return if (luminance > 0.42) 0xFF101318.toInt() else 0xFFF8FAFC.toInt()
    }

    /** Keeps generated text readable even when a model chooses a low-contrast palette. */
    private fun ensureContrast(foreground: Int, background: Int, minimum: Double): Int {
        fun luminance(color: Int): Double {
            fun linear(shift: Int): Double {
                val value = ((color ushr shift) and 0xFF) / 255.0
                return if (value <= 0.04045) value / 12.92 else Math.pow((value + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
        }
        val bg = luminance(background)
        val fg = luminance(foreground)
        val ratio = (maxOf(bg, fg) + 0.05) / (minOf(bg, fg) + 0.05)
        if (ratio >= minimum) return foreground
        val blackRatio = (bg + 0.05) / 0.05
        val whiteRatio = 1.05 / (bg + 0.05)
        return if (blackRatio >= whiteRatio) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    }

    private fun mix(a: Int, b: Int, t: Float): Int {
        fun channel(shift: Int): Int {
            val x = (a ushr shift) and 0xFF
            val y = (b ushr shift) and 0xFF
            return (x + (y - x) * t).toInt().coerceIn(0, 255) shl shift
        }
        return 0xFF000000.toInt() or channel(16) or channel(8) or channel(0)
    }

    private fun place(x: Float, y: Float) = XmlNode("transform", children = listOf(XmlNode("location", mapOf("value" to formatFloats(floatArrayOf(x, y, 0f))))))

    /** A flat rectangle whose centre is at (x, y). */
    private fun rect(label: String, begin: Int, end: Int, x: Float, y: Float, width: Float, height: Float, color: Int) = Layer(XmlNode(
        "shape",
        linkedMapOf(
            "id" to "${Layer.newId()}", "label" to label, "startTime" to "$begin", "endTime" to "$end",
            "fillType" to "color", "mediaFillMode" to "fill", "s" to ".rect",
        ),
        listOf(
            place(x, y),
            XmlNode("fillColor", mapOf("value" to formatColor(color))),
            XmlNode("property", mapOf("name" to "size", "type" to "vec2", "value" to formatFloats(floatArrayOf(width, height)))),
        ),
    ))

    /** A shape of the app's catalog, resized so it is about [px] wide. */
    private fun specLayer(spec: ShapeSpec, label: String, begin: Int, end: Int, x: Float, y: Float, px: Float, color: Int): Layer {
        val children = spec.children.map { child ->
            if (child.name != "property") child else when (child["name"]) {
                "size" -> child.with("value", formatFloats(floatArrayOf(px, px)))
                "outerRadius", "radius" -> child.with("value", formatFloats(floatArrayOf(px / 2f)))
                "innerRadius" -> child.with("value", formatFloats(floatArrayOf(px / 4f)))
                else -> child
            }
        }
        return Layer(XmlNode(
            "shape",
            linkedMapOf(
                "id" to "${Layer.newId()}", "label" to label, "startTime" to "$begin", "endTime" to "$end",
                "fillType" to spec.fillType, "mediaFillMode" to "fill", "s" to spec.id,
            ),
            listOf(place(x, y), XmlNode("fillColor", mapOf("value" to formatColor(color)))) + children,
        ))
    }

    private fun text(label: String, begin: Int, end: Int, x: Float, y: Float, content: String, size: Float, wrap: Float, color: Int, font: String, align: String = "center"): Layer =
        Layer(XmlNode(
            "text",
            linkedMapOf(
                "id" to "${Layer.newId()}", "label" to label, "startTime" to "$begin", "endTime" to "$end",
                "fillType" to "color", "mediaFillMode" to "fill", "size" to formatFloats(floatArrayOf(size)),
                "font" to font, "wrapWidth" to "${wrap.toInt()}", "align" to align, "textMetrics" to "pixel",
            ),
        )).withTransform("location", x, y, 0f).withFill("color", color).withContent(content)
}
