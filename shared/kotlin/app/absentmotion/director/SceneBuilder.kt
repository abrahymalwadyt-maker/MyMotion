package app.absentmotion.director

import app.absentmotion.editor.audioLayer
import app.absentmotion.fonts.FontName
import app.absentmotion.model.Layer
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.MotionSlot
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.addEffect
import app.absentmotion.model.formatColor
import app.absentmotion.model.formatFloats
import app.absentmotion.model.withAnimation
import app.absentmotion.model.withContent

/** What the builder needs to know about a shape of the app: its fill type and the properties it starts with. */
class ShapeSpec(val id: String, val fillType: String, val children: List<XmlNode>)

/** Builds a portrait-first motion-graphics storyboard with clear type hierarchy and timed voice-over. */
object SceneBuilder {
    class Options(val width: Int = 1080, val height: Int = 1920, val fps: Int = 30)

    private const val IN_MS = 520
    private const val OUT_MS = 380
    private const val NARRATION_TAIL_MS = 850

    private fun textLayer(
        label: String, text: String, font: String, color: Int, size: Float,
        x: Float, y: Float, width: Int, begin: Long, end: Long,
    ): Pair<Layer, Long> {
        val id = Layer.newId()
        val layer = Layer(XmlNode(
            "text",
            linkedMapOf(
                "id" to "$id", "label" to label, "startTime" to "$begin", "endTime" to "$end",
                "fillType" to "color", "mediaFillMode" to "fill", "size" to formatFloats(floatArrayOf(size)),
                "font" to font, "wrapWidth" to "$width", "align" to "center", "textMetrics" to "pixel",
            ),
        )).withTransform("location", x, y, 0f).withFill("color", color).withContent(text)
        return layer to id
    }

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
        val unit = minOf(w, h).toFloat()
        val portrait = h > w
        val arabic = board.language?.startsWith("ar", ignoreCase = true) == true || board.scenes.any { RuleDirector.isArabic(it.text) }
        val font = if (arabic) FontName("googlefonts", "Cairo", 700).xml else FontName("googlefonts", "Inter", 700).xml
        var scene = Scene.create(board.title, w, h, options.fps, board.scenes.first().background)
        var start = 0
        board.scenes.forEachIndexed { i, s ->
            val narrationMs = audio.getOrNull(i)?.duration?.takeIf { it > 0 }?.let { (it / 1000).toInt() } ?: 0
            val length = maxOf(s.durationMs, if (narrationMs > 0) narrationMs + NARRATION_TAIL_MS else 0)
            val frame = scene.frameAt(start)
            val begin = scene.frameStart(frame)
            val end = scene.endTimeFor(frame, length)

            var background = Layer(XmlNode(
                "shape",
                linkedMapOf(
                    "id" to "${Layer.newId()}", "label" to "Background ${i + 1}", "startTime" to "$begin", "endTime" to "$end",
                    "fillType" to "color", "mediaFillMode" to "fill", "s" to ".rect",
                ),
                listOf(
                    XmlNode("transform", children = listOf(XmlNode("location", mapOf("value" to formatFloats(floatArrayOf(w / 2f, h / 2f, 0f)))))),
                    XmlNode("fillColor", mapOf("value" to formatColor(s.background))),
                    XmlNode("property", mapOf("name" to "size", "type" to "vec2", "value" to formatFloats(floatArrayOf(w * 1.5f, h * 1.5f)))),
                ),
            ))
            s.effect?.let { id -> effect(id, length)?.let { background = background.addEffect(it) } }
            scene = scene.add(background)

            val animated = ArrayList<Long>()
            val spec = s.shape?.let(shape)?.takeIf { it.fillType == "color" } ?: shape(".circle")?.takeIf { it.fillType == "color" }
            if (spec != null) {
                val px = unit * if (portrait) 0.34f else 0.28f
                val children = spec.children.map { child ->
                    if (child.name != "property") child else when (child["name"]) {
                        "size" -> child.with("value", formatFloats(floatArrayOf(px, px)))
                        "outerRadius", "radius" -> child.with("value", formatFloats(floatArrayOf(px / 2f)))
                        "innerRadius" -> child.with("value", formatFloats(floatArrayOf(px / 4f)))
                        else -> child
                    }
                }
                val id = Layer.newId()
                scene = scene.add(Layer(XmlNode(
                    "shape",
                    linkedMapOf(
                        "id" to "$id", "label" to "Graphic ${i + 1}", "startTime" to "$begin", "endTime" to "$end",
                        "fillType" to spec.fillType, "mediaFillMode" to "fill", "s" to spec.id,
                    ),
                    listOf(
                        XmlNode("transform", children = listOf(XmlNode("location", mapOf("value" to formatFloats(floatArrayOf(w / 2f, h * if (portrait) 0.31f else 0.30f, 0f)))))),
                        XmlNode("fillColor", mapOf("value" to formatColor(s.accent))),
                    ) + children,
                )))
                animated += id
            }

            // A consistent editorial hierarchy: section label, concise headline, and progress marker.
            val header = textLayer(
                "Series label", board.title.take(36), font, s.accent,
                unit * 0.034f, w / 2f, h * if (portrait) 0.105f else 0.12f,
                (w * 0.86f).toInt(), begin, end,
            )
            scene = scene.add(header.first); animated += header.second

            val chars = s.text.length
            val bodySize = unit * when {
                chars > 105 -> 0.052f
                chars > 70 -> 0.061f
                chars > 42 -> 0.070f
                else -> 0.082f
            } * if (portrait) 1f else 0.82f
            val body = textLayer(
                "Scene ${i + 1} headline", s.text, font, s.textColor,
                bodySize, w / 2f, h * if (portrait) 0.64f else 0.68f,
                (w * 0.84f).toInt(), begin, end,
            )
            scene = scene.add(body.first); animated += body.second

            val markerText = "${(i + 1).toString().padStart(2, '0')}  /  ${board.scenes.size.toString().padStart(2, '0')}"
            val marker = textLayer(
                "Scene progress", markerText, font, s.accent,
                unit * 0.028f, w / 2f, h * if (portrait) 0.91f else 0.88f,
                (w * 0.72f).toInt(), begin, end,
            )
            scene = scene.add(marker.first); animated += marker.second

            for (id in animated) {
                scene = scene.withAnimation(id, MotionSlot.In, s.motionIn, IN_MS)
                scene = scene.withAnimation(id, MotionSlot.Out, s.motionOut, OUT_MS)
            }
            audio.getOrNull(i)?.let { media -> scene.audioLayer(media, frame)?.let { scene = scene.add(it, listOf(media)) } }
            start = end + 1
        }
        return scene
    }
}
