package so.yogurt.android.ui.record

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import so.yogurt.android.R
import so.yogurt.android.app.AppModel
import so.yogurt.android.app.Permission
import so.yogurt.android.app.rememberPermissionAsker
import so.yogurt.android.recording.RecordingController
import so.yogurt.android.ui.Format
import so.yogurt.android.ui.PrimaryButton
import so.yogurt.android.ui.SegmentTabs
import so.yogurt.android.ui.SoftButton
import so.yogurt.android.ui.Theme
import so.yogurt.android.ui.Type
import so.yogurt.android.ui.note.RoomTranscriptBubble
import so.yogurt.android.ui.settings.SpokenLanguageScreen
import so.yogurt.kit.language.SpokenLanguage
import so.yogurt.kit.recording.RecordingState.Phase
import so.yogurt.kit.recording.RoomBubble
import so.yogurt.kit.recording.Wave
import so.yogurt.kit.recording.micLevel
import java.util.Locale

/**
 * Recording a meeting in the room: a timer and a gentle level meter, the transcript fading in as people talk, My notes
 * to type meanwhile, and Stop, which saves it as a meeting. Keeps going with the screen off (a foreground service).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordScreen(model: AppModel, saved: (String) -> Unit, trashed: (String) -> Unit, close: () -> Unit) {
    val y = Theme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // the controller lives in the model, so turning the phone or leaving the screen never ends the recording
    val recording = remember {
        model.recording?.takeIf { it.isLive || it.phase == Phase.Stopping } ?: RecordingController(model).also { model.recording = it }
    }
    var tab by rememberSaveable { mutableStateOf(0) }
    var pickingLanguage by remember { mutableStateOf(false) }
    val phase = recording.phase

    val asker = rememberPermissionAsker { recording.start() }
    LaunchedEffect(recording) {
        if (recording.phase != Phase.Idle) return@LaunchedEffect
        if (Permission.Microphone.access(context) == Permission.Access.On) recording.start() else asker.request(Permission.Microphone)
    }
    // a meeting being recorded only ends with Stop
    BackHandler(enabled = recording.isLive || phase == Phase.Stopping) {}

    fun stop(moveToTrash: Boolean) {
        scope.launch {
            val id = recording.stop(moveToTrash) ?: return@launch
            model.recording = null
            if (moveToTrash) { trashed(id); close() } else saved(id)
        }
    }

    fun leave() {
        recording.discard()
        model.recording = null
        close()
    }

    Column(Modifier.fillMaxSize().background(y.bg).statusBarsPadding().imePadding()) {
        Column(Modifier.weight(1f).padding(horizontal = 20.dp)) {
            // phase · language, and the menu
            Row(verticalAlignment = Alignment.CenterVertically) {
                val languageName = SpokenLanguage.name(recording.language, Locale.getDefault())
                val label = phaseLabel(phase)
                Row(
                    Modifier
                        .heightIn(min = 44.dp)
                        .clickable(enabled = recording.isLive) { pickingLanguage = true }
                        .semantics { contentDescription = "$label, ${context.getString(R.string.spoken_language)}, $languageName" },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier.background(y.card, RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        val dot = when (phase) { Phase.Recording -> y.danger; is Phase.Paused -> y.muted; else -> y.line }
                        Box(Modifier.size(8.dp).background(dot, CircleShape))
                        Text(label, style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = y.ink)
                        Text("·", style = Type.footnote, color = y.muted)
                        Text(languageName, style = Type.footnote, color = y.muted)
                        Icon(Icons.Outlined.KeyboardArrowDown, null, tint = y.muted, modifier = Modifier.size(14.dp))
                    }
                }
                Spacer(Modifier.weight(1f))
                if (recording.isLive) {
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.more), tint = y.ink) }
                        DropdownMenu(menu, { menu = false }, containerColor = y.float) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.move_to_trash), color = y.danger) },
                                leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = y.danger) },
                                onClick = { menu = false; stop(moveToTrash = true) },
                            )
                        }
                    }
                }
            }
            // the time and the meter
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(250) } }
                val elapsed = Format.offset(recording.elapsedMs(now).toInt())
                Text(elapsed, style = Type.largeTitle.copy(fontWeight = FontWeight.SemiBold), color = y.heading,
                    modifier = Modifier.semantics { contentDescription = context.getString(R.string.recorded_time) + " " + elapsed })
                LevelMeter({ recording.levelDb }, still = phase != Phase.Recording)
            }
            recording.notice?.let {
                Text(it, style = Type.footnote, color = y.muted, modifier = Modifier.padding(top = 4.dp))
            }
            Spacer(Modifier.height(18.dp))
            if (phase is Phase.Failed) {
                Text(phase.message, style = Type.body, color = y.ink, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 40.dp))
            } else {
                SegmentTabs(listOf(stringResource(R.string.transcript), stringResource(R.string.my_notes)), tab, { tab = it })
                Box(Modifier.weight(1f)) {
                    if (tab == 0) LiveTranscriptView(recording) else MyNotesWhileRecording(recording)
                }
            }
        }
        // Pause and Stop
        Row(
            Modifier.fillMaxWidth().background(y.bg).navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when (phase) {
                Phase.Recording, is Phase.Paused -> {
                    val paused = recording.isPaused
                    SoftButton(stringResource(if (paused) R.string.resume else R.string.pause), if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                        { if (paused) recording.resume() else recording.pause() })
                    PrimaryButton(stringResource(R.string.stop), { stop(false) }, Modifier.weight(1f), icon = Icons.Filled.Stop)
                }
                Phase.Stopping, Phase.Finished -> Box(Modifier.fillMaxWidth().height(54.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp), color = y.accent, strokeWidth = 2.dp)
                }
                Phase.Idle, Phase.Starting -> Spacer(Modifier.height(54.dp))
                is Phase.Failed -> if (phase.message == stringResource(R.string.mic_off)) {
                    TextButton(onClick = ::leave, modifier = Modifier.heightIn(min = 44.dp)) { Text(stringResource(R.string.close), color = y.accent) }
                    PrimaryButton(stringResource(R.string.open_settings), { Permission.openSettings(context) }, Modifier.weight(1f))
                } else {
                    PrimaryButton(stringResource(R.string.close), ::leave)
                }
            }
        }
    }

    if (pickingLanguage) {
        ModalBottomSheet(onDismissRequest = { pickingLanguage = false }, containerColor = y.bg) {
            SpokenLanguageScreen(recording.spokenSelection, hint = stringResource(R.string.for_this_recording), onBack = null) {
                recording.changeLanguage(it)
                pickingLanguage = false
            }
        }
    }
}

@Composable
private fun phaseLabel(phase: Phase): String = stringResource(when (phase) {
    Phase.Idle, Phase.Starting -> R.string.starting
    Phase.Recording -> R.string.recording
    is Phase.Paused -> R.string.paused
    Phase.Stopping, Phase.Finished -> R.string.saving_recording
    is Phase.Failed -> R.string.stopped
})

/** The transcript as it is heard: settled lines in bubbles, the words still changing at the end. */
@Composable
private fun LiveTranscriptView(recording: RecordingController) {
    val y = Theme.colors
    val version = recording.transcriptVersion
    val live = recording.phase == Phase.Recording
    val bubbles = remember(version, live) {
        val settled = RoomBubble.group(recording.transcript.lines).toMutableList()
        recording.transcript.pendingLine?.let { RoomBubble.append(it, live = live, bubbles = settled) }
        settled
    }
    val list = rememberLazyListState()
    LaunchedEffect(bubbles.size, version) { if (bubbles.isNotEmpty()) list.scrollToItem(bubbles.size - 1, Int.MAX_VALUE / 2) }
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(top = 16.dp, bottom = 24.dp)) {
        if (bubbles.isEmpty()) {
            item { Text(stringResource(if (live) R.string.listening else R.string.transcript_waiting), style = Type.subheadline, color = y.muted) }
        }
        items(bubbles, key = { it.id }) { Box(Modifier.padding(bottom = 5.dp)) { RoomTranscriptBubble(it) } }
    }
}

@Composable
private fun MyNotesWhileRecording(recording: RecordingController) {
    val y = Theme.colors
    BasicTextField(
        recording.myNotes, { recording.myNotes = it },
        textStyle = Type.body.copy(color = y.ink),
        cursorBrush = SolidColor(y.accent),
        modifier = Modifier.fillMaxSize().padding(top = 14.dp),
        decorationBox = { inner ->
            Box {
                if (recording.myNotes.isEmpty()) Text(stringResource(R.string.my_notes_while_recording), style = Type.body, color = y.muted)
                inner()
            }
        },
    )
}

/** desktop's five-bar meter: quick to rise, gentle to fall, three still dots while paused. */
@Composable
private fun LevelMeter(levelDb: () -> Float, still: Boolean) {
    val y = Theme.colors
    val wave = remember { Wave() }
    var level by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(still) {
        var last = withFrameMillis { it }
        while (true) {
            withFrameMillis { t ->
                wave.target = if (still) 0.0 else micLevel(levelDb().toDouble())
                wave.step(minOf(100L, t - last).toDouble())
                last = t
                level = wave.level.toFloat()
            }
            if (still && level == 0f) break
        }
    }
    val weights = listOf(0.5f, 0.75f, 1f, 0.75f, 0.5f)
    val label = stringResource(R.string.mic_level)
    Canvas(Modifier.width(48.dp).height(24.dp).semantics { contentDescription = label }) {
        val bar = 4.dp.toPx()
        val gap = 4.dp.toPx()
        val heights = if (still) listOf(0f, 0f, 0f) else weights.map { it * level }
        val alpha = if (still) 0.5f else 0.45f + 0.55f * level
        val width = heights.size * bar + (heights.size - 1) * gap
        heights.forEachIndexed { i, v ->
            val h = bar + v * (size.height - bar)
            drawRoundRect(
                y.accent.copy(alpha = alpha),
                topLeft = Offset((size.width - width) / 2 + i * (bar + gap), (size.height - h) / 2),
                size = Size(bar, h),
                cornerRadius = CornerRadius(bar / 2),
            )
        }
    }
}
