package app.absentmotion.director

import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking

class DirectorTest {
    private val catalog = DirectorCatalog(
        shapes = listOf(".circle", ".star", ".roundrect", ".rect"),
        motions = listOf("fade", "pop", "bounce", "blur"),
        effects = listOf("vignette" to "color", "lightleak" to "color", "blur" to "blur"),
    )

    private val answer = """Sure! Here it is:
```json
{"title":"T","language":"en","scenes":[
{"text":"Hello","narration":"Hello there","shape":".star","motionIn":"pop","motionOut":"fade","effect":"vignette","durationSec":3,"background":"#112233","accent":"#FF0000","textColor":"#FFFFFF"},
{"text":"Bad ids","shape":".nope","motionIn":"explode","effect":"deleteall","durationSec":999,"background":"red"},
{"text":"","narration":""}]}
```"""

    @Test fun rulesMakeScenesFromEnglish() {
        val board = RuleDirector.plan("Meet AbsentMotion. It is a free video editor that works without internet. Add effects, shapes and animation in minutes. Export in high quality and share it anywhere you like!", catalog)
        assertTrue(board.scenes.size in 2..6)
        assertNull(board.language)
        assertTrue(board.scenes.all { it.durationMs in 2500..12000 && it.text.split(" ").size <= 8 })
        assertTrue(board.scenes.all { (it.shape == null || it.shape in catalog.shapes) && (it.motionIn == null || it.motionIn in catalog.motions) && (it.effect == null || it.effect in catalog.effectIds) })
    }

    @Test fun rulesDetectArabic() {
        val board = RuleDirector.plan("مرحباً بكم في تطبيقنا الجديد. يمكنك إنشاء فيديو جذاب بسهولة. أضف المؤثرات والأشكال والرسوم المتحركة.", catalog)
        assertEquals("ar", board.language)
        assertTrue(board.scenes.isNotEmpty())
    }

    @Test fun rulesAreDeterministicAndBounded() {
        val text = "Hello world. This is a test of the director."
        assertEquals(RuleDirector.plan(text, catalog), RuleDirector.plan(text, catalog))
        assertTrue(RuleDirector.plan((1..80).joinToString(" ") { "This is sentence number $it of a very long script." }, catalog).scenes.size <= 20)
        assertTrue(runCatching { RuleDirector.plan("   ", catalog) }.isFailure)
    }

    @Test fun rulesWorkWithAnEmptyCatalog() {
        val bare = DirectorCatalog(emptyList(), emptyList(), emptyList())
        assertTrue(RuleDirector.plan("One idea. Another idea here for you.", bare).scenes.all { it.shape == null && it.effect == null })
    }

    @Test fun jsonKeepsOnlyWhatTheAppCanDo() {
        val board = StoryboardJson.parse(answer, catalog)
        assertEquals("T", board.title)
        assertEquals(2, board.scenes.size)
        assertEquals(".star", board.scenes[0].shape)
        assertEquals("pop", board.scenes[0].motionIn)
        assertEquals("vignette", board.scenes[0].effect)
        assertEquals(3000, board.scenes[0].durationMs)
        assertEquals(0xFF112233.toInt(), board.scenes[0].background)
        assertNull(board.scenes[1].shape)
        assertNull(board.scenes[1].motionIn)
        assertNull(board.scenes[1].effect)
        assertEquals(StoryboardJson.MAX_MS, board.scenes[1].durationMs)
    }

    @Test fun jsonParsesCreativeShotLayoutsAndSanitizesVisualCues() {
        val raw = """{"title":"Creative","scenes":[{
            "text":"A new idea","narration":"A visual explanation",
            "layout":"diagram","durationSec":4,
            "visuals":[
                {"shape":".star","x":0.22,"y":0.34,"size":0.3,"rotation":22,"opacity":0.8,"color":"#FF8800","motion":"pop"},
                {"shape":".unknown","x":0.5,"y":0.5,"size":0.2},
                {"shape":".circle","x":8,"y":-4,"size":4,"opacity":4}
            ]
        }]}"""
        val shot = StoryboardJson.parse(raw, catalog).scenes.single()
        assertEquals("diagram", shot.layout)
        assertEquals(2, shot.visuals.size)
        assertEquals(".star", shot.visuals[0].shape)
        assertEquals(0.22f, shot.visuals[0].x)
        assertEquals(0.8f, shot.visuals[0].opacity)
        assertEquals("pop", shot.visuals[0].motion)
        assertEquals(0.96f, shot.visuals[1].x)
        assertEquals(0.04f, shot.visuals[1].y)
        assertEquals(0.48f, shot.visuals[1].size)
        assertEquals(1f, shot.visuals[1].opacity)
    }

    @Test fun headlineSafeAreaMovesConflictingGraphicsOutOfTheTextZone() {
        val cues = listOf(
            VisualCue(".star", x = 0.5f, y = 0.53f, size = 0.42f, opacity = 1f),
            VisualCue(".circle", x = 0.2f, y = 0.82f, size = 0.2f, opacity = 1f),
        )
        val safe = SceneBuilder.protectHeadlineArea(cues, "quote")
        assertEquals(0.18f, safe[0].y)
        assertEquals(0.30f, safe[0].size)
        assertEquals(0.82f, safe[1].y)
    }

    @Test fun directorPromptRequiresFullCatalogAndReadableCompositions() {
        val prompt = ExternalDirector.system(catalog)
        assertTrue("complete inventory" in prompt)
        assertTrue("ALL listed shapes, motions and effects" in prompt)
        assertTrue("Choose effects deliberately by their category" in prompt)
        assertTrue("no shape may cover the headline" in prompt)
        assertTrue("one coherent film-grade palette" in prompt)
    }

    @Test fun jsonRefusesGarbage() {
        assertTrue(runCatching { StoryboardJson.parse("no json here", catalog) }.isFailure)
        assertTrue(runCatching { StoryboardJson.parse("{\"scenes\":[]}", catalog) }.isFailure)
    }

    @Test fun addressRules() {
        assertEquals("https://api.example.com/v1/chat/completions", ExternalDirector.resolve("api.example.com").toString())
        assertEquals("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", ExternalDirector.resolve("https://generativelanguage.googleapis.com/v1beta/openai/").toString())
        assertEquals("https://api.example.com/v1/chat/completions", ExternalDirector.resolve("https://api.example.com/v1/").toString())
        assertEquals("http://192.168.1.20:11434/v1/chat/completions", ExternalDirector.resolve("http://192.168.1.20:11434").toString())
        assertEquals("localhost", ExternalDirector.resolve("http://localhost:11434/v1").host)
        assertTrue(runCatching { ExternalDirector.resolve("http://api.example.com/v1") }.exceptionOrNull() is CleartextAddressException)
        assertTrue(runCatching { ExternalDirector.resolve("ftp://x.com") }.isFailure)
        assertTrue(runCatching { ExternalDirector.resolve(" ") }.isFailure)
        assertTrue(ExternalDirector.isLocalHost("172.16.0.1"))
        assertFalse(ExternalDirector.isLocalHost("172.32.0.1"))
        assertFalse(ExternalDirector.isLocalHost("8.8.8.8"))
    }

    @Test fun requestNeverContainsTheKeyAndListsRealIds() {
        val body = ExternalDirector.body("make a video", ExternalConfig("http://127.0.0.1:0", "sk-SECRET", "m1"), catalog)
        assertFalse("sk-SECRET" in body)
        assertTrue(".star" in body && "lightleak" in body && "bounce" in body)
    }

    @Test fun roundTripWithALocalServer() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var auth: String? = null
        var sent = ""
        server.createContext("/v1/chat/completions") { ex ->
            auth = ex.requestHeaders.getFirst("Authorization")
            sent = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            val reply = JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", answer)))).toString().toByteArray()
            ex.sendResponseHeaders(200, reply.size.toLong()); ex.responseBody.use { it.write(reply) }
        }
        server.createContext("/v1/fail") { ex -> val m = "quota".toByteArray(); ex.sendResponseHeaders(429, m.size.toLong()); ex.responseBody.use { it.write(m) } }
        server.start()
        try {
            val port = server.address.port
            val board = ExternalDirector.plan("an idea", ExternalConfig("http://127.0.0.1:$port", "sk-SECRET", "m1"), catalog)
            assertEquals(2, board.scenes.size)
            assertEquals("Bearer sk-SECRET", auth)
            assertTrue("an idea" in sent && "\"m1\"" in sent)
            val error = runCatching { ExternalDirector.plan("x", ExternalConfig("http://127.0.0.1:$port/v1/fail", "sk-SECRET", "m"), catalog) }.exceptionOrNull()
            assertNotNull(error)
            assertTrue("429" in error!!.message.orEmpty())
            assertFalse("sk-SECRET" in error.message.orEmpty())
        } finally { server.stop(0) }
    }
    @Test fun transient503IsRetriedAndEventuallyReturnsTheStoryboard() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var attempts = 0
        server.createContext("/v1/flaky/chat/completions") { ex ->
            attempts++
            if (attempts == 1) {
                val body = """{"error":{"code":503,"message":"Deadline expired before operation could complete.","status":"UNAVAILABLE"}}""".toByteArray()
                ex.sendResponseHeaders(503, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            } else {
                val reply = JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", answer)))).toString().toByteArray()
                ex.sendResponseHeaders(200, reply.size.toLong())
                ex.responseBody.use { it.write(reply) }
            }
        }
        server.start()
        try {
            val port = server.address.port
            var retryNotified = false
            val board = ExternalDirector.planWithRetry(
                "an idea",
                ExternalConfig("http://127.0.0.1:$port/v1/flaky", "", "m1"),
                catalog,
            ) { attempt, waitMs ->
                retryNotified = attempt == 1 && waitMs == 1_000L
            }
            assertEquals(2, attempts)
            assertTrue(retryNotified)
            assertEquals(2, board.scenes.size)
        } finally {
            server.stop(0)
        }
    }

}
