package app.absentmotion.director

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiVideoTemplateTest {
    private val catalog = DirectorCatalog(
        shapes = listOf(".circle", ".star", ".roundrect", ".arrow"),
        motions = listOf("fade", "blur", "pop"),
        effects = emptyList(),
    )

    @Test
    fun blueGlassPresetLocksPresentationButKeepsNarration() {
        val source = Storyboard(
            title = "اختبار",
            language = "ar",
            scenes = listOf(
                StoryScene(
                    text = "عنوان جديد",
                    narration = "هذا نص التعليق الصوتي",
                    shape = ".circle",
                    motionIn = "pop",
                    motionOut = "fade",
                    effect = null,
                    durationMs = 6000,
                    background = 0xFFFFFFFF.toInt(),
                    accent = 0xFFFF0000.toInt(),
                    textColor = 0xFF000000.toInt(),
                    layout = "cinematic",
                ),
            ),
        )

        val result = AiVideoTemplateStore.apply(source, AiVideoTemplateStore.blueGlass(), catalog)

        assertEquals("عنوان جديد", result.scenes.single().text)
        assertEquals("هذا نص التعليق الصوتي", result.scenes.single().narration)
        assertEquals(4000, result.scenes.single().durationMs)
        assertEquals("impact", result.scenes.single().layout)
        assertEquals(0xFF07142F.toInt(), result.scenes.single().background)
        assertTrue(result.scenes.single().visuals.isNotEmpty())
    }

    @Test
    fun unlockedTemplateKeepsAiLayoutAndDuration() {
        val source = Storyboard(
            title = "Test",
            language = null,
            scenes = listOf(
                StoryScene("Title", "Narration", null, "pop", "fade", null, 7200, 0xFFFFFFFF.toInt(), 0xFFFF0000.toInt(), 0xFF000000.toInt(), "split"),
            ),
        )

        val result = AiVideoTemplateStore.apply(source, AiVideoTemplateStore.blueGlass(), catalog, lockDesign = false)

        assertEquals(7200, result.scenes.single().durationMs)
        assertEquals("split", result.scenes.single().layout)
        assertEquals(0xFF07142F.toInt(), result.scenes.single().background)
    }

    @Test
    fun parsesVersionedTemplateFiles() {
        val raw = """{
            "format":"mymotion-ai-template",
            "version":1,
            "id":"imported",
            "name":"قالب تجريبي",
            "lockDesign":true,
            "scenes":[{"durationMs":3500,"layout":"quote","background":"#07142F","accent":"#39D8FF","textColor":"#FFFFFF","motionIn":"blur","motionOut":"fade"}]
        }"""

        val parsed = AiVideoTemplateStore.parse(raw)

        assertEquals("قالب تجريبي", parsed.name)
        assertEquals(3500, parsed.scenes.single().durationMs)
        assertEquals("quote", parsed.scenes.single().layout)
    }
}
