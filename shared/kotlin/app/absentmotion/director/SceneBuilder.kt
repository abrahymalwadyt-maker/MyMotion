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

/** Turns a storyboard into a real project: one background, one shape and one text per scene, plus the voice-over. */
object SceneBuilder {
    class Options(val width: Int = 1920, val height: Int = 1080, val fps: Int = 30)

    private const val IN_MS = 450
    private const val OUT_MS = 350
    private const val NARRATION_TAIL_MS = 600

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
                val px = unit * 0.28f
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
                        "id" to "$id", "label" to "Shape ${i + 1}", "startTime" to "$begin", "endTime" to "$end",
                        "fillType" to spec.fillType, "mediaFillMode" to "fill", "s" to spec.id,
                    ),
                    listOf(
                        XmlNode("transform", children = listOf(XmlNode("location", mapOf("value" to formatFloats(floatArrayOf(w / 2f, h * 0.30f, 0f)))))),
                        XmlNode("fillColor", mapOf("value" to formatColor(s.accent))),
                    ) + children,
                )))
                animated += id
            }

            val chars = s.text.length
            val size = 0.035f * unit * when { chars > 80 -> 0.65f; chars > 40 -> 0.8f; else -> 1f }
            val textId = Layer.newId()
            scene = scene.add(
                Layer(XmlNode(
                    "text",
                    linkedMapOf(
                        "id" to "$textId", "label" to "Text ${i + 1}", "startTime" to "$begin", "endTime" to "$end",
                        "fillType" to "color", "mediaFillMode" to "fill", "size" to formatFloats(floatArrayOf(size)),
                        "font" to font, "wrapWidth" to "${(w * 0.85f).toInt()}", "align" to "center", "textMetrics" to "pixel",
                    ),
                )).withTransform("location", w / 2f, h * 0.68f, 0f).withFill("color", s.textColor).withContent(s.text),
            )
            animated += textId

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
