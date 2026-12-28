package app.absentmotion.ui.home

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.absentmotion.R
import app.absentmotion.audio.audioDeclaration
import app.absentmotion.director.DirectorCatalog
import app.absentmotion.director.AiVideoTemplate
import app.absentmotion.director.AiVideoTemplateStore
import app.absentmotion.director.AiVideoTemplateUpdates
import app.absentmotion.director.ExternalConfig
import app.absentmotion.director.ExternalDirector
import app.absentmotion.director.RuleDirector
import app.absentmotion.director.SceneBuilder
import app.absentmotion.director.ShapeSpec
import app.absentmotion.effects.EffectCatalog
import app.absentmotion.i18n.failureText
import app.absentmotion.library.ProjectStore
import app.absentmotion.model.Animations
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.XmlNode
import app.absentmotion.model.ShapeCatalog
import app.absentmotion.platform.LocalContext
import app.absentmotion.platform.rememberLauncherForActivityResult
import app.absentmotion.platform.ActivityResultContracts
import app.absentmotion.platform.Speech
import app.absentmotion.platform.sheetDialogProperties
import app.absentmotion.ui.editor.SpeechVoice
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.withUiFont
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

private const val MODE_BUILTIN = "builtin"
private const val MODE_DEVICE = "device"
private const val MODE_EXTERNAL = "external"

private const val TTS_DEVICE = "device"
private const val TTS_EXTERNAL = "external"

/** OpenAI-compatible speech endpoint. The API key is never sent anywhere except the configured HTTPS host. */
private object ExternalSpeech {
    private const val MAX_AUDIO_BYTES = 25 * 1024 * 1024

    private fun resolve(endpoint: String): java.net.URL {
        val typed = endpoint.trim()
        require(typed.isNotEmpty()) { "أدخل عنوان خدمة الصوت." }
        val uri = java.net.URI(if ("://" in typed) typed else "https://$typed")
        val host = uri.host ?: throw IllegalArgumentException("عنوان خدمة الصوت غير صالح.")
        val scheme = uri.scheme.lowercase()
        require(scheme == "https" || (scheme == "http" && ExternalDirector.isLocalHost(host))) {
            "استخدم HTTPS لحماية مفتاح API."
        }
        val path = uri.path.orEmpty().trimEnd('/')
        val full = when {
            path.endsWith("/audio/speech") -> path
            path.endsWith("/v1") -> "$path/audio/speech"
            path.isEmpty() -> "/v1/audio/speech"
            else -> "$path/v1/audio/speech"
        }
        return java.net.URI(scheme, null, host, uri.port, full, uri.query, null).toURL()
    }

    fun synthesize(context: Context, endpoint: String, apiKey: String, model: String, voice: String, instructions: String, text: String): Uri {
        require(apiKey.isNotBlank()) { "أدخل مفتاح API لخدمة الصوت." }
        require(model.isNotBlank() && voice.isNotBlank()) { "أدخل اسم نموذج الصوت والصوت المطلوب." }
        val connection = resolve(endpoint).openConnection() as java.net.HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 20_000
            connection.readTimeout = 36_000_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            val body = org.json.JSONObject()
                .put("model", model.trim())
                .put("voice", voice.trim())
                .put("input", text)
                .put("response_format", "mp3")
                .apply { if (instructions.isNotBlank()) put("instructions", instructions.trim()) }
                .toString()
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val bytes = stream?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(out.size() + count <= MAX_AUDIO_BYTES) { "ملف الصوت أكبر من الحد المسموح." }
                    out.write(buffer, 0, count)
                }
                out.toByteArray()
            } ?: ByteArray(0)
            if (code !in 200..299) {
                val detail = bytes.toString(Charsets.UTF_8).take(240)
                throw java.io.IOException("خدمة الصوت أعادت $code. ${detail}")
            }
            require(bytes.size > 128) { "خدمة الصوت أعادت ملفاً فارغاً." }
            val file = app.absentmotion.ai.aiFile(context, "mp3")
            file.writeBytes(bytes)
            return androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        } finally {
            connection.disconnect()
        }
    }
}

private suspend fun recordExternalScene(context: Context, endpoint: String, key: String, model: String, voice: String, instructions: String, text: String): MediaDeclaration {
    val uri = withContext(Dispatchers.IO) { ExternalSpeech.synthesize(context, endpoint, key, model, voice, instructions, text) }
    return audioDeclaration(context, uri)?.takeIf { it.duration > 0 }
        ?: throw IllegalStateException("تعذر قراءة مدة ملف الصوت الناتج.")
}


/** Encrypts a user's provider key with a non-exportable key held by Android Keystore. */
private object AiVideoSecret {
    private const val ALIAS = "mymotion.ai.video.provider"
    private const val STORE = "AndroidKeyStore"

    fun read(prefs: android.content.SharedPreferences, encryptedName: String = "keyEncrypted", aliasSuffix: String = "director", legacyName: String = "key"): String {
        val encrypted = prefs.getString(encryptedName, null)
        if (!encrypted.isNullOrBlank()) return runCatching { decrypt(encrypted, aliasSuffix) }.getOrDefault("")
        val legacy = prefs.getString(legacyName, "").orEmpty()
        if (legacy.isNotBlank()) {
            if (write(prefs, legacy, encryptedName, aliasSuffix, legacyName)) return legacy
            prefs.edit().remove(legacyName).apply()
        }
        return ""
    }

    fun write(prefs: android.content.SharedPreferences, value: String, encryptedName: String = "keyEncrypted", aliasSuffix: String = "director", legacyName: String = "key"): Boolean = runCatching {
        if (value.isBlank()) prefs.edit().remove(encryptedName).remove(legacyName).apply()
        else prefs.edit().putString(encryptedName, encrypt(value, aliasSuffix)).remove(legacyName).apply()
    }.isSuccess

    private fun secretKey(aliasSuffix: String): java.security.Key {
        val alias = "$ALIAS.$aliasSuffix"
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        store.getKey(alias, null)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE)
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }

    private fun encrypt(value: String, aliasSuffix: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey(aliasSuffix))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun decrypt(value: String, aliasSuffix: String): String {
        val parts = value.split(":", limit = 2)
        require(parts.size == 2) { "Invalid encrypted key." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(aliasSuffix), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
        return cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)).toString(Charsets.UTF_8)
    }
}

/** Everything the app can do, as the director needs to know it. */
private fun directorCatalog(effects: EffectCatalog) = DirectorCatalog(
    shapes = ShapeCatalog.all.map { it.id }.filter { it.isNotEmpty() },
    motions = Animations.InOut.map { it.id },
    effects = effects.definitions.map { it.id to (it.category ?: "") },
)

/** A voice that really speaks the script's language. Arabic text is never read by a voice of another language. */
private fun pickVoice(all: List<SpeechVoice>, arabic: Boolean): SpeechVoice? {
    if (arabic) {
        val ar = Locale.forLanguageTag("ar").displayLanguage
        return all.firstOrNull { it.language.startsWith(ar) }
    }
    val mine = Locale.getDefault().displayLanguage
    return all.firstOrNull { it.language.startsWith(mine) } ?: all.firstOrNull()
}

/** Records one scene. If the file's length cannot be read by the decoder, it is worked out from the WAV header. */
private suspend fun recordScene(context: Context, speech: Speech, text: String, voice: SpeechVoice): MediaDeclaration {
    val uri = speech.toFile(text, voice, 1f, 1f)
    audioDeclaration(context, uri)?.takeIf { it.duration > 0 }?.let { return it }
    val micros = withContext(Dispatchers.IO) { wavMicros(context, uri) }
    check(micros > 0) { "The recorded voice file is empty." }
    val name = uri.lastPathSegment ?: "voice.wav"
    return MediaDeclaration(XmlNode("media", linkedMapOf(
        "uri" to uri.toString(), "filename" to name, "title" to name, "type" to "audio/wav",
        "duration" to "$micros", "size" to "-1", "infoUpdated" to "${System.currentTimeMillis()}",
    )))
}

private fun wavMicros(context: Context, uri: Uri): Long {
    val total = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: return 0L
    val header = ByteArray(44)
    var read = 0
    context.contentResolver.openInputStream(uri)?.use { stream ->
        while (read < header.size) {
            val n = stream.read(header, read, header.size - read)
            if (n < 0) break
            read += n
        }
    }
    if (read < header.size || total <= header.size) return 0L
    val byteRate = (header[28].toInt() and 0xFF) or ((header[29].toInt() and 0xFF) shl 8) or ((header[30].toInt() and 0xFF) shl 16) or ((header[31].toInt() and 0xFF) shl 24)
    if (byteRate <= 0) return 0L
    return (total - header.size) * 1_000_000L / byteRate
}

@Composable
internal fun AiVideoSheet(store: ProjectStore, onClose: () -> Unit, onCreated: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("aiVideo", 0) }
    val speech = remember { Speech(context) }
    DisposableEffect(Unit) { onDispose { speech.close() } }
    val voices by produceState<List<SpeechVoice>?>(null) { value = runCatching { speech.voices() }.getOrDefault(emptyList()) }

    var idea by remember { mutableStateOf("") }
    val templateStore = remember { AiVideoTemplateStore(context) }
    fun loadTemplates(): List<AiVideoTemplate> {
        val downloaded = templateStore.list()
        return downloaded + listOf(AiVideoTemplateStore.blueGlass()).filterNot { builtin -> downloaded.any { it.id == builtin.id } }
    }
    var templates by remember { mutableStateOf(loadTemplates()) }
    var selectedTemplateId by remember { mutableStateOf(prefs.getString("templateId", "blue-glass-ai") ?: "blue-glass-ai") }
    var lockTemplate by remember { mutableStateOf(prefs.getBoolean("lockTemplate", true)) }
    var templateMessage by remember { mutableStateOf("") }
    var syncingTemplates by remember { mutableStateOf(false) }
    fun syncTemplates(force: Boolean) {
        if (syncingTemplates) return
        syncingTemplates = true
        scope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { AiVideoTemplateUpdates.sync(context, force) } }
            templates = loadTemplates()
            templateMessage = result.fold(
                onSuccess = { count -> if (count > 0) "تم تنزيل أو تحديث $count من القوالب." else "القوالب محدثة؛ لا توجد تغييرات جديدة." },
                onFailure = { error -> "تعذر فحص تحديثات القوالب: ${error.message.orEmpty().take(140)}" },
            )
            syncingTemplates = false
        }
    }
    LaunchedEffect(Unit) { syncTemplates(force = false) }
    val selectedTemplate = templates.firstOrNull { it.id == selectedTemplateId } ?: AiVideoTemplateStore.blueGlass()
    val importTemplate = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { templateStore.importTemplate(it) }
                    ?: throw IllegalStateException("تعذر قراءة ملف القالب.")
            }.onSuccess { imported ->
                templates = loadTemplates()
                selectedTemplateId = imported.id
                templateMessage = "تم استيراد القالب: ${imported.name}"
            }.onFailure { error -> templateMessage = "تعذر استيراد القالب: ${error.message.orEmpty()}" }
        }
    }
    var mode by remember { mutableStateOf(prefs.getString("mode", MODE_BUILTIN)?.takeIf { it != MODE_DEVICE } ?: MODE_BUILTIN) }
    var endpoint by remember { mutableStateOf(prefs.getString("endpoint", "") ?: "") }
    var model by remember { mutableStateOf(prefs.getString("model", "") ?: "") }
    var key by remember { mutableStateOf(AiVideoSecret.read(prefs)) }
    var ttsMode by remember { mutableStateOf(prefs.getString("ttsMode", TTS_DEVICE) ?: TTS_DEVICE) }
    var ttsEndpoint by remember { mutableStateOf(prefs.getString("ttsEndpoint", "https://api.openai.com/v1") ?: "https://api.openai.com/v1") }
    var ttsModel by remember { mutableStateOf(prefs.getString("ttsModel", "") ?: "") }
    var ttsVoice by remember { mutableStateOf(prefs.getString("ttsVoice", "") ?: "") }
    var ttsInstructions by remember { mutableStateOf(prefs.getString("ttsInstructions", "ألقِ النص بصوت بشري طبيعي وواضح، مع تنغيم مناسب للمعنى ووقفات مريحة، وانطق العربية بطلاقة.") ?: "") }
    var ttsKey by remember { mutableStateOf(AiVideoSecret.read(prefs, "ttsKeyEncrypted", "speech", "ttsKey")) }
    var voiceOn by remember { mutableStateOf(prefs.getBoolean("voice", true)) }
    var portrait by remember { mutableStateOf(prefs.getBoolean("portrait", false)) }
    var message by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf(-1f) }
    var progressLabel by remember { mutableStateOf("") }
    var startedAtMs by remember { mutableStateOf(0L) }
    var elapsedSeconds by remember { mutableStateOf(0L) }
    var job by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(job) {
        while (job?.isActive == true) {
            elapsedSeconds = ((android.os.SystemClock.elapsedRealtime() - startedAtMs).coerceAtLeast(0L) / 1000L)
            delay(1000)
        }
    }

    fun close() { job?.cancel(); onClose() }

    fun start() {
        if (job != null) return
        val text = idea.trim()
        if (text.isEmpty()) { message = context.getString(R.string.ai_video_idea_hint); return }
        if (!AiVideoSecret.write(prefs, key)) { message = "تعذر حفظ مفتاح AI بشكل آمن على هذا الجهاز."; return }
        if (!AiVideoSecret.write(prefs, ttsKey, "ttsKeyEncrypted", "speech", "ttsKey")) { message = "تعذر حفظ مفتاح الصوت بشكل آمن على هذا الجهاز."; return }
        prefs.edit().putString("mode", mode).putString("endpoint", endpoint).putString("model", model)
            .putString("ttsMode", ttsMode).putString("ttsEndpoint", ttsEndpoint).putString("ttsModel", ttsModel).putString("ttsVoice", ttsVoice).putString("ttsInstructions", ttsInstructions)
            .putBoolean("voice", voiceOn).putBoolean("portrait", portrait)
            .putString("templateId", selectedTemplate.id).putBoolean("lockTemplate", lockTemplate).apply()
        progress = -1f
        progressLabel = "جارٍ تجهيز الطلب..."
        startedAtMs = android.os.SystemClock.elapsedRealtime()
        elapsedSeconds = 0L
        job = scope.launch {
            try {
                message = context.getString(R.string.ai_video_working)
                progressLabel = "جارٍ تحليل الفكرة وتخطيط المشاهد..."
                withContext(Dispatchers.IO) { ShapeCatalog.load(context) }
                val effects = withContext(Dispatchers.IO) { EffectCatalog.read(context) }
                val catalog = directorCatalog(effects)
                val plannedBoard = if (mode == MODE_EXTERNAL) {
                    ExternalDirector.planWithRetry(text, ExternalConfig(endpoint, key, model), catalog) { attempt, waitMs ->
                        val seconds = (waitMs / 1000L).coerceAtLeast(1L)
                        progressLabel = "تعذّر الاتصال مؤقتاً؛ إعادة المحاولة $attempt بعد $seconds ثوانٍ..."
                        message = "لن نعيد بناء الفيديو من البداية؛ يجري إعادة طلب تخطيط المشاهد فقط."
                    }
                } else {
                    withContext(Dispatchers.IO) { RuleDirector.plan(text, catalog) }
                }
                // The template is applied after the director returns: locked styles cannot be rewritten by the AI.
                val board = AiVideoTemplateStore.apply(plannedBoard, selectedTemplate, catalog, lockTemplate)
                progress = 0.20f
                progressLabel = "اكتمل تخطيط المشاهد"
                val audio = ArrayList<MediaDeclaration?>()
                if (voiceOn) {
                    var reason: String? = null
                    if (ttsMode == TTS_EXTERNAL) {
                        if (ttsKey.isBlank()) { message = "أدخل مفتاح API لخدمة الصوت أولاً."; return@launch }
                        board.scenes.forEachIndexed { i, scene ->
                            message = context.getString(R.string.ai_video_voicing, i + 1, board.scenes.size)
                            audio += try {
                                recordExternalScene(context, ttsEndpoint, ttsKey, ttsModel, ttsVoice, ttsInstructions, scene.narration.take(1500))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                if (reason == null) reason = e.message ?: e.javaClass.simpleName
                                null
                            }
                            progress = 0.20f + 0.65f * (i + 1) / board.scenes.size.coerceAtLeast(1)
                            progressLabel = "تجهيز التعليق الصوتي: ${i + 1} من ${board.scenes.size}"
                        }
                    } else {
                        val available = voices ?: runCatching { speech.voices() }.getOrDefault(emptyList())
                        val chosen = pickVoice(available, board.language == "ar")
                        if (chosen == null) {
                            message = context.getString(if (available.isEmpty()) R.string.ai_video_voice_none else R.string.ai_video_voice_no_arabic)
                            return@launch
                        }
                        board.scenes.forEachIndexed { i, scene ->
                            message = context.getString(R.string.ai_video_voicing, i + 1, board.scenes.size)
                            audio += try {
                                recordScene(context, speech, scene.narration.take(1500), chosen)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                if (reason == null) reason = e.message ?: e.javaClass.simpleName
                                null
                            }
                            progress = 0.20f + 0.65f * (i + 1) / board.scenes.size.coerceAtLeast(1)
                            progressLabel = "تسجيل التعليق الصوتي: ${i + 1} من ${board.scenes.size}"
                        }
                    }
                    if (audio.none { it != null }) {
                        message = context.getString(R.string.ai_video_voice_failed, reason.orEmpty())
                        return@launch
                    }
                }
                progress = 0.90f
                progressLabel = "جارٍ تركيب الفيديو والعناصر..."
                message = context.getString(R.string.ai_video_building)
                val options = if (portrait) SceneBuilder.Options(1080, 1920, 30) else SceneBuilder.Options(1920, 1080, 30)
                val project = SceneBuilder.build(
                    board, options, audio,
                    shape = { id -> ShapeCatalog.byId(id)?.let { ShapeSpec(it.id, it.fillType, it.children) } },
                    effect = { id, length -> effects.find(id)?.instance(null, length) },
                )
                progress = 0.98f
                progressLabel = "جارٍ حفظ المشروع..."
                val id = withContext(Dispatchers.IO) { store.create(project) }
                progress = 1f
                progressLabel = "اكتمل إنشاء الفيديو"
                onCreated(id)
            } catch (e: CancellationException) {
                message = ""
                throw e
            } catch (e: Exception) {
                message = failureText(context.getString(R.string.ai_video_failed), e)
            } catch (e: LinkageError) {
                message = context.getString(R.string.ai_video_failed) + " " + e.message.orEmpty().take(160)
            } finally {
                job = null
            }
        }
    }

    Dialog(::close, sheetDialogProperties()) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f)).clickable(interactionSource = null, indication = null, onClick = ::close)) {
            Column(
                Modifier.align(Alignment.BottomCenter).widthIn(max = 480.dp).fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)).background(Am.SheetBg)
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                    .clickable(interactionSource = null, indication = null) {}
                    .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 18.dp),
            ) {
                Text(stringResource(R.string.ai_video_title), color = Am.Navy, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(14.dp))
                Box(Modifier.fillMaxWidth().heightIn(min = 120.dp).clip(RoundedCornerShape(10.dp)).background(Am.Card).padding(12.dp)) {
                    if (idea.isEmpty()) Text(stringResource(R.string.ai_video_idea_hint), color = Am.Navy.copy(alpha = 0.5f), fontSize = 16.sp)
                    BasicTextField(
                        idea, { idea = it }, Modifier.fillMaxWidth(),
                        textStyle = TextStyle(color = Am.Navy, fontSize = 16.sp).withUiFont(), cursorBrush = SolidColor(Am.Navy),
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text("القوالب الجاهزة", color = Am.Navy, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Choice(if (syncingTemplates) "جارٍ فحص تحديثات القوالب..." else "مزامنة القوالب من الإنترنت", false, !syncingTemplates) {
                    syncTemplates(force = true)
                }
                templates.forEach { template ->
                    Choice(template.name, selectedTemplateId == template.id, true) {
                        selectedTemplateId = template.id
                        templateMessage = template.description
                    }
                }
                Choice("استيراد قالب (.mmt / JSON)", false, true) {
                    importTemplate.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                }
                Choice("مطابقة تصميم القالب كما هو", lockTemplate, true) { lockTemplate = !lockTemplate }
                Note("عند تفعيل المطابقة، يثبت القالب الألوان والتخطيطات والحركات والمدد، بينما يغيّر الذكاء الاصطناعي النص والتعليق الصوتي فقط.")
                if (templateMessage.isNotBlank()) Note(templateMessage)
                Spacer(Modifier.height(14.dp))
                Choice(stringResource(R.string.ai_video_mode_builtin), mode == MODE_BUILTIN, true) { mode = MODE_BUILTIN }
                Choice(stringResource(R.string.ai_video_mode_device), false, false) {}
                Choice(stringResource(R.string.ai_video_mode_external), mode == MODE_EXTERNAL, true) { mode = MODE_EXTERNAL }
                Spacer(Modifier.height(6.dp))
                Note(
                    stringResource(
                        when (mode) {
                            MODE_EXTERNAL -> R.string.ai_video_mode_external_note
                            else -> R.string.ai_video_mode_builtin_note
                        },
                    ),
                )
                Note(stringResource(R.string.ai_video_mode_device_note))
                if (mode == MODE_EXTERNAL) {
                    Spacer(Modifier.height(10.dp))
                    Field(stringResource(R.string.ai_video_endpoint), endpoint, { endpoint = it })
                    Field(stringResource(R.string.ai_video_model), model, { model = it })
                    Field(stringResource(R.string.ai_video_key), key, { key = it }, secret = true)
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) { Choice(stringResource(R.string.ai_video_landscape), !portrait, true) { portrait = false } }
                    Box(Modifier.weight(1f)) { Choice(stringResource(R.string.ai_video_portrait), portrait, true) { portrait = true } }
                }
                Choice(stringResource(R.string.ai_video_voice), voiceOn, true) { voiceOn = !voiceOn }
                if (voiceOn) {
                    Choice("صوت الجهاز (محلي)", ttsMode == TTS_DEVICE, true) { ttsMode = TTS_DEVICE }
                    Choice("صوت AI واقعي (API)", ttsMode == TTS_EXTERNAL, true) { ttsMode = TTS_EXTERNAL }
                    if (ttsMode == TTS_EXTERNAL) {
                        Note("يدعم خدمات تحويل النص إلى كلام المتوافقة مع OpenAI Audio Speech API. استخدم عنوان HTTPS ومفتاحك الخاص.")
                        Field("عنوان خدمة الصوت", ttsEndpoint, { ttsEndpoint = it })
                        Field("نموذج الصوت", ttsModel, { ttsModel = it })
                        Field("اسم الصوت", ttsVoice, { ttsVoice = it })
                        Field("أسلوب الإلقاء", ttsInstructions, { ttsInstructions = it })
                        Field("مفتاح API للصوت", ttsKey, { ttsKey = it }, secret = true)
                    }
                }
                if (voiceOn && voices != null && voices.orEmpty().isEmpty()) Note(stringResource(R.string.ai_video_voice_none))
                Spacer(Modifier.height(14.dp))
                if (job != null) {
                    Spacer(Modifier.height(8.dp))
                    if (progress >= 0f) {
                        LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = Am.Navy)
                        Text("${(progress * 100).toInt()}%  •  $progressLabel", color = Am.Navy, fontSize = 13.sp)
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Am.Navy)
                        Text(progressLabel, color = Am.Navy, fontSize = 13.sp)
                    }
                    val mins = elapsedSeconds / 60
                    val secs = elapsedSeconds % 60
                    Text("الوقت المنقضي: ${mins}:${secs.toString().padStart(2, '0')}", color = Am.Navy.copy(alpha = 0.75f), fontSize = 12.sp)
                    if (progress > 0.20f && progress < 1f) {
                        val remaining = (elapsedSeconds * (1f - progress) / progress).toLong().coerceAtLeast(0L)
                        val rm = remaining / 60
                        val rs = remaining % 60
                        Text("الوقت المتبقي التقريبي: ${rm}:${rs.toString().padStart(2, '0')}", color = Am.Navy.copy(alpha = 0.75f), fontSize = 12.sp)
                    } else if (progress < 0f) {
                        Text("يتم انتظار استجابة خدمة الذكاء الاصطناعي؛ لا يمكن تحديد نسبة دقيقة لهذه المرحلة.", color = Am.Navy.copy(alpha = 0.65f), fontSize = 12.sp)
                    }
                    Spacer(Modifier.height(10.dp))
                } else if (message.isNotEmpty()) {
                    Text(message, color = Am.Navy, fontSize = 14.sp)
                    Spacer(Modifier.height(10.dp))
                }
                AccentPill(stringResource(R.string.ai_video_make), Modifier.fillMaxWidth(), enabled = job == null, onClick = ::start)
                Spacer(Modifier.height(8.dp))
                AccentPill(stringResource(R.string.cancel), Modifier.fillMaxWidth(), primary = false, onClick = ::close)
            }
        }
    }
}

@Composable
private fun Choice(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.padding(vertical = 3.dp).fillMaxWidth().heightIn(min = 44.dp).clip(CircleShape)
            .background(if (selected) Am.Navy else Am.Card.copy(alpha = if (enabled) 1f else 0.5f))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (selected) Am.OnNavyAccent else Am.Navy.copy(alpha = if (enabled) 1f else 0.5f), fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun Note(text: String) {
    Text(text, Modifier.padding(horizontal = 6.dp, vertical = 2.dp), color = Am.Navy.copy(alpha = 0.7f), fontSize = 13.sp)
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, secret: Boolean = false) {
    Column(Modifier.padding(vertical = 4.dp)) {
        Text(label, color = Am.Navy.copy(alpha = 0.7f), fontSize = 13.sp)
        Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp)).background(Am.Card).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
            BasicTextField(
                value, onChange, Modifier.fillMaxWidth(),
                textStyle = TextStyle(color = Am.Navy, fontSize = 15.sp).withUiFont(), singleLine = true, cursorBrush = SolidColor(Am.Navy),
                visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            )
        }
    }
}
