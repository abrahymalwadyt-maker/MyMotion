package app.absentmotion.ui.home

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
import androidx.compose.runtime.Composable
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
import app.absentmotion.model.ShapeCatalog
import app.absentmotion.platform.LocalContext
import app.absentmotion.platform.Speech
import app.absentmotion.platform.sheetDialogProperties
import app.absentmotion.ui.editor.SpeechVoice
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.withUiFont
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private const val MODE_BUILTIN = "builtin"
private const val MODE_DEVICE = "device"
private const val MODE_EXTERNAL = "external"

/** Everything the app can do, as the director needs to know it. */
private fun directorCatalog(effects: EffectCatalog) = DirectorCatalog(
    shapes = ShapeCatalog.all.map { it.id }.filter { it.isNotEmpty() },
    motions = Animations.InOut.map { it.id },
    effects = effects.definitions.map { it.id to (it.category ?: "") },
)

private fun pickVoice(all: List<SpeechVoice>, arabic: Boolean): SpeechVoice? {
    if (all.isEmpty()) return null
    if (arabic) {
        // SpeechVoice.language is a display name, so accept common Android locale labels.
        return all.firstOrNull {
            val language = it.language.lowercase(Locale.ROOT)
            language.startsWith("arabic") || language.startsWith("العربية")
        }
    }
    val wanted = Locale.getDefault().displayLanguage.lowercase(Locale.ROOT)
    return all.firstOrNull { it.language.lowercase(Locale.ROOT).startsWith(wanted) } ?: all.firstOrNull()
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
    var mode by remember { mutableStateOf(prefs.getString("mode", MODE_BUILTIN)?.takeIf { it != MODE_DEVICE } ?: MODE_BUILTIN) }
    var endpoint by remember { mutableStateOf(prefs.getString("endpoint", "") ?: "") }
    var model by remember { mutableStateOf(prefs.getString("model", "") ?: "") }
    var key by remember { mutableStateOf(prefs.getString("key", "") ?: "") }
    var voiceOn by remember { mutableStateOf(prefs.getBoolean("voice", true)) }
    var portrait by remember { mutableStateOf(prefs.getBoolean("portrait", false)) }
    var message by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }

    fun close() { job?.cancel(); onClose() }

    fun start() {
        if (job != null) return
        val text = idea.trim()
        if (text.isEmpty()) { message = context.getString(R.string.ai_video_idea_hint); return }
        prefs.edit().putString("mode", mode).putString("endpoint", endpoint).putString("model", model).putString("key", key)
            .putBoolean("voice", voiceOn).putBoolean("portrait", portrait).apply()
        job = scope.launch {
            try {
                message = context.getString(R.string.ai_video_working)
                withContext(Dispatchers.IO) { ShapeCatalog.load(context) }
                val effects = withContext(Dispatchers.IO) { EffectCatalog.read(context) }
                val catalog = directorCatalog(effects)
                val board = withContext(Dispatchers.IO) {
                    if (mode == MODE_EXTERNAL) ExternalDirector.plan(text, ExternalConfig(endpoint, key, model), catalog)
                    else RuleDirector.plan(text, catalog)
                }
                // Load voices again here: the user may press Create before the initial
                // asynchronous voice scan has finished. Never silently export a muted video.
                val availableVoices = if (voiceOn) speech.voices() else emptyList()
                val chosen = if (voiceOn) pickVoice(availableVoices, board.language?.startsWith("ar", ignoreCase = true) == true) else null
                if (voiceOn && chosen == null) {
                    throw IllegalStateException(
                        if (board.language?.startsWith("ar", ignoreCase = true) == true)
                            "No offline Arabic voice is installed. Install an Arabic text-to-speech voice in Android Settings, or turn off voice-over."
                        else
                            "No offline text-to-speech voice is available. Install a voice in Android Settings, or turn off voice-over."
                    )
                }
                val audio = ArrayList<MediaDeclaration?>()
                if (chosen != null) board.scenes.forEachIndexed { i, scene ->
                    message = context.getString(R.string.ai_video_voicing, i + 1, board.scenes.size)
                    val spoken = scene.narration.ifBlank { scene.text }.take(1500)
                    val media = audioDeclaration(context, speech.toFile(spoken, chosen, 0.96f, 1f))
                    audio += media
                }
                message = context.getString(R.string.ai_video_building)
                val options = if (portrait) SceneBuilder.Options(1080, 1920, 30) else SceneBuilder.Options(1920, 1080, 30)
                val project = SceneBuilder.build(
                    board, options, audio,
                    shape = { id -> ShapeCatalog.byId(id)?.let { ShapeSpec(it.id, it.fillType, it.children) } },
                    effect = { id, length -> effects.find(id)?.instance(null, length) },
                )
                val id = withContext(Dispatchers.IO) { store.create(project) }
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
                if (voiceOn && voices != null && voices.orEmpty().isEmpty()) Note(stringResource(R.string.ai_video_voice_none))
                Spacer(Modifier.height(14.dp))
                if (message.isNotEmpty()) {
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
