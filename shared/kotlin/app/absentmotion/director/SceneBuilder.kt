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
            val role = when {
                i == 0 -> Role.Title
                i == count - 1 && count > 2 -> Role.Closing
                i % 2 == 1 -> Role.Statement
                else -> Role.Split
            }
            val narrationMs = audio.getOrNull(i)?.duration?.takeIf { it > 0 }?.let { (it / 1000).toInt() } ?: 0
            val length = maxOf(s.durationMs, if (narrationMs > 0) narrationMs + NARRATION_TAIL_MS else 0)
            val frame = scene.frameAt(start)
            val begin = scene.frameStart(frame)
            val end = scene.endTimeFor(frame, length)
            val sideBySide = role == Role.Split && landscape
            val animated = ArrayList<Pair<Long, String?>>()
            fun at(offsetMs: Int) = scene.frameStart(scene.frameAt(begin + offsetMs))

            // 1. Gradient background (and the scene's colour effect, if it has one)
            val darker = mix(s.background, 0xFF000000.toInt(), 0.35f)
            val lighter = mix(s.background, s.accent, 0.28f)
            val angle = listOf(floatArrayOf(0f, 0f, 1f, 1f), floatArrayOf(0f, 1f, 1f, 0f), floatArrayOf(0.5f, 0f, 0.5f, 1f))[i % 3]
            var background = Layer(XmlNode(
                "shape",
                linkedMapOf(
                    "id" to "${Layer.newId()}", "label" to "Background ${i + 1}", "startTime" to "$begin", "endTime" to "$end",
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

            // 2. Drifting decoration behind everything
            shape(".circle")?.takeIf { it.fillType == "color" }?.let { circle ->
                val layer = specLayer(circle, "Decoration ${i + 1}a", begin, end, if (i % 2 == 0) wf * 0.9f else wf * 0.1f, hf * 0.12f, unit * 0.95f, s.accent).withTransform("opacity", 0.10f)
                scene = scene.add(layer)
                animated += layer.id to "float"
            }
            (shape(".star") ?: shape(".circle"))?.takeIf { it.fillType == "color" }?.let { star ->
                val layer = specLayer(star, "Decoration ${i + 1}b", begin, end, if (i % 2 == 0) wf * 0.08f else wf * 0.92f, hf * 0.92f, unit * 0.6f, s.accent).withTransform("opacity", 0.08f)
                scene = scene.add(layer)
                animated += layer.id to "rotate"
            }

            // 3. Hero shape
            val heroSpec = s.shape?.let(shape)?.takeIf { it.fillType == "color" } ?: shape(".circle")?.takeIf { it.fillType == "color" }
            val heroLoop = when (role) { Role.Closing -> "heartbeat"; Role.Split -> "pulse"; else -> "float" }
            if (heroSpec != null && role != Role.Statement) {
                val (x, y, size) = when {
                    sideBySide -> Triple(wf * 0.27f, hf * 0.5f, unit * 0.46f)
                    role == Role.Title -> Triple(wf / 2f, hf * 0.30f, unit * 0.34f)
                    else -> Triple(wf / 2f, hf * 0.30f, unit * 0.30f)
                }
                shape(".circle")?.takeIf { it.fillType == "color" }?.let { halo ->
                    val layer = specLayer(halo, "Halo ${i + 1}", begin, end, x, y, size * 1.5f, s.accent).withTransform("opacity", 0.18f)
                    scene = scene.add(layer)
                    animated += layer.id to "pulse"
                }
                val layer = specLayer(heroSpec, "Shape ${i + 1}", begin, end, x, y, size, s.accent)
                scene = scene.add(layer)
                animated += layer.id to heroLoop
                animated += layer.id to null
            }

            // 4. Section marker: small bar and the scene number
            val markerY = if (sideBySide) hf * 0.14f else hf * 0.115f
            val markerX = if (sideBySide) wf * 0.64f else wf / 2f
            val bar = rect("Marker ${i + 1}", at(0), end, markerX, markerY + unit * 0.045f, unit * 0.11f, unit * 0.010f, markerColor)
            scene = scene.add(bar)
            animated += bar.id to null
            val markerColor = ensureContrast(s.accent, s.background, 3.0)
            val number = text(
                "Number ${i + 1}", at(100), end, markerX, markerY, String.format(java.util.Locale.US, "%02d / %02d", i + 1, count), unit * 0.020f, unit * 0.3f, markerColor, font,
            )
            scene = scene.add(number)
            animated += number.id to null

            // 5. Headline
            val chars = s.text.length
            val factor = when { chars > 80 -> 0.62f; chars > 50 -> 0.78f; chars > 28 -> 0.9f; else -> 1f }
            val base = when (role) { Role.Title -> 0.050f; Role.Closing -> 0.046f; Role.Statement -> 0.052f; Role.Split -> 0.042f }
            val headlineX = if (sideBySide) wf * 0.64f else wf / 2f
            val headlineY = when {
                sideBySide -> hf * 0.50f
                role == Role.Statement -> hf * 0.50f
                else -> hf * 0.66f
            }
            val wrap = if (sideBySide) wf * 0.40f else wf * 0.84f
            val headlineColor = ensureContrast(s.textColor, s.background, 4.5)
            val headline = text("Text ${i + 1}", at(180), end, headlineX, headlineY, s.text, unit * base * factor, wrap, headlineColor, font)
            scene = scene.add(headline)
            animated += headline.id to null

            // 6. Progress bar along the bottom edge
            val progressWidth = wf * (i + 1) / count
            val progress = rect("Progress ${i + 1}", begin, end, progressWidth / 2f, hf - unit * 0.005f, progressWidth, unit * 0.010f, s.accent)
            scene = scene.add(progress)

            // Motions: the entrance and exit of everything, then the endless loops
            for ((id, loop) in animated) {
                if (loop != null) {
                    scene = scene.withAnimation(id, MotionSlot.Loop, loop, if (loop == "rotate") 20000 else 4500)
                } else {
                    scene = scene.withAnimation(id, MotionSlot.In, s.motionIn, IN_MS)
                    scene = scene.withAnimation(id, MotionSlot.Out, s.motionOut, OUT_MS)
                }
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

    private fun text(label: String, begin: Int, end: Int, x: Float, y: Float, content: String, size: Float, wrap: Float, color: Int, font: String): Layer =
        Layer(XmlNode(
            "text",
            linkedMapOf(
                "id" to "${Layer.newId()}", "label" to label, "startTime" to "$begin", "endTime" to "$end",
                "fillType" to "color", "mediaFillMode" to "fill", "size" to formatFloats(floatArrayOf(size)),
                "font" to font, "wrapWidth" to "${wrap.toInt()}", "align" to "center", "textMetrics" to "pixel",
            ),
        )).withTransform("location", x, y, 0f).withFill("color", color).withContent(content)
}
