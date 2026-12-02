package so.yogurt.android.ui.note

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FormatQuote
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Laptop
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import so.yogurt.android.R
import so.yogurt.android.app.AppModel
import so.yogurt.android.ui.Format
import so.yogurt.android.ui.MarkdownView
import so.yogurt.android.ui.SegmentTabs
import so.yogurt.android.ui.Theme
import so.yogurt.android.ui.Toast
import so.yogurt.android.ui.TopBar
import so.yogurt.android.ui.Type
import so.yogurt.android.ui.home.FolderLabel
import so.yogurt.kit.ask.CitedMoment
import so.yogurt.kit.player.PlayerLogic
import so.yogurt.kit.recording.DraftNotice
import so.yogurt.kit.recording.RoomBubble
import so.yogurt.kit.store.Folder
import so.yogurt.kit.store.LocalRecording
import so.yogurt.kit.store.Meeting
import so.yogurt.kit.store.Notes
import so.yogurt.kit.store.Op
import so.yogurt.kit.store.Segment
import so.yogurt.kit.sync.ConnectionStatus
import so.yogurt.kit.text.ShareExport

private enum class Tab { Transcript, Mine, Summary }

/** What the note shows, read off the main thread, again each time sync lands something. */
private class Loaded(
    val meeting: Meeting?,
    val notes: Notes?,
    val folders: List<Folder>,
    val inFolders: List<String>,
    val segments: List<Segment>,
)

/**
 * One meeting: Transcript, My notes and Summary, as on desktop. My notes can be edited here; it saves as you type and
 * goes to the computer with the next sync. Opened from an Ask source, it opens the transcript at that moment.
 */
@Composable
fun NoteScreen(
    model: AppModel,
    meetingId: String,
    atMs: Int? = null,
    claim: String? = null,
    onBack: () -> Unit,
    onAsk: () -> Unit,
    onTrashed: (String) -> Unit,
) {
    val y = Theme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val revision by model.revision.collectAsState()
    val status by model.engine.status.collectAsState()
    val uploading by model.sync.uploadingId.collectAsState()
    val connected = status is ConnectionStatus.Connected
    var loaded by remember { mutableStateOf<Loaded?>(null) }
    /** where the transcript says the claim; looked up before the note shows, so it opens there without a flash */
    var found by remember { mutableStateOf<Int?>(null) }
    var tab by rememberSaveable { mutableStateOf<Tab?>(null) }
    val player = remember { NotePlayer(scope) }
    var toast by remember { mutableStateOf<String?>(null) }
    var toastJob by remember { mutableStateOf<Job?>(null) }
    var renaming by remember { mutableStateOf(false) }
    var confirmDeleteAudio by remember { mutableStateOf(false) }
    var pickingFolder by remember { mutableStateOf(false) }
    /** Share audio was tapped while the audio was still coming from the computer */
    var audioShareWaiting by remember { mutableStateOf(false) }
    val list = rememberLazyListState()

    fun say(text: String) {
        toast = text
        toastJob?.cancel()
        toastJob = scope.launch { delay(3000); toast = null }
    }

    fun change(op: Op) {
        try {
            if (model.send(op)) say(context.getString(R.string.change_queued))
        } catch (_: Exception) {
            say(context.getString(R.string.not_saved))
        }
    }

    LaunchedEffect(revision) {
        val note = model.library.read { s ->
            Loaded(s.meeting(meetingId), s.notes(meetingId), s.folders(), s.folderIds(meetingId), s.segments(meetingId))
        }
        if (loaded == null && claim != null) found = CitedMoment.atMs(claim, note.segments)
        loaded = note
    }
    val moment = atMs ?: found
    // once the note is read, so a moment found for an Ask source is where the audio starts
    val isLoaded = loaded != null
    LaunchedEffect(connected, isLoaded) {
        if (isLoaded) player.load(meetingId, model, moment)
    }
    // leaving the note ends its audio
    DisposableEffect(Unit) { onDispose { player.stop() } }
    // Share audio tapped while the audio was still coming: share it once it's here, or say why not
    LaunchedEffect(player.state, audioShareWaiting) {
        if (!audioShareWaiting) return@LaunchedEffect
        val m = loaded?.meeting ?: return@LaunchedEffect
        when (player.state) {
            NotePlayer.State.Ready -> { audioShareWaiting = false; shareAudio(context, m, player) { say(it) } }
            is NotePlayer.State.Downloading, NotePlayer.State.Loading -> {}
            else -> { audioShareWaiting = false; say(audioReason(context, player.state) ?: context.getString(R.string.share_failed)) }
        }
    }

    val l = loaded
    val meeting = l?.meeting
    Box(Modifier.fillMaxSize().background(y.bg)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(null, onBack) {
                if (meeting != null) {
                    TextButton(onClick = onAsk) { Text(stringResource(R.string.ask), color = y.accent, style = Type.subheadline.copy(fontWeight = FontWeight.Medium)) }
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.more), tint = y.ink) }
                        DropdownMenu(menu, onDismissRequest = { menu = false }, containerColor = y.float) {
                            val notes = l.notes
                            val hasNotes = notes?.summary?.isNotEmpty() == true || notes?.mine?.isNotBlank() == true
                            MenuItem(stringResource(R.string.share_summary), Icons.Outlined.Description,
                                if (hasNotes) null else stringResource(R.string.nothing_to_share), hasNotes) {
                                menu = false; shareSummary(context, model, meeting, notes) { say(it) }
                            }
                            val hasTranscript = l.segments.isNotEmpty()
                            MenuItem(stringResource(R.string.share_transcript), Icons.Outlined.FormatQuote,
                                if (hasTranscript) null else stringResource(R.string.no_transcript), hasTranscript) {
                                menu = false
                                try {
                                    val text = ShareExport(meeting, ShareFiles.labels(context)).transcript(l.segments)
                                    ShareFiles.present(context, listOf(ShareFiles.write(context, text,
                                        fileName(context, meeting, context.getString(R.string.transcript), "md"))))
                                } catch (_: Exception) { say(context.getString(R.string.share_failed)) }
                            }
                            val reason = audioReason(context, player.state)
                            val downloading = player.state is NotePlayer.State.Downloading
                            MenuItem(stringResource(R.string.share_audio), Icons.Outlined.GraphicEq, reason,
                                (reason == null || downloading) && !audioShareWaiting) {
                                menu = false
                                if (player.isReady) shareAudio(context, meeting, player) { say(it) } else if (downloading) audioShareWaiting = true
                            }
                            HorizontalDivider(color = y.line)
                            MenuItem(stringResource(R.string.rename), Icons.Outlined.Edit) { menu = false; renaming = true }
                            // folders are made on the computer: a phone on its own has none, so no menu that points there
                            if (status.isPaired || l.folders.isNotEmpty()) {
                                MenuItem(stringResource(R.string.add_to_folder), Icons.Outlined.Folder) { menu = false; pickingFolder = true }
                            }
                            if (player.canDeleteAudio || meeting.trashedAt == null) HorizontalDivider(color = y.line)
                            if (player.canDeleteAudio) {
                                MenuItem(stringResource(R.string.delete_audio), Icons.AutoMirrored.Outlined.VolumeOff, enabled = !audioShareWaiting && uploading != meetingId,
                                    color = y.danger) { menu = false; confirmDeleteAudio = true }
                            }
                            if (meeting.trashedAt == null) {
                                MenuItem(stringResource(R.string.move_to_trash), Icons.Outlined.Delete, color = y.danger) {
                                    menu = false
                                    try {
                                        model.send(Op(Op.Kind.Trash, meetingId))
                                        onTrashed(meetingId)
                                        onBack()
                                    } catch (_: Exception) { say(context.getString(R.string.not_saved)) }
                                }
                            }
                        }
                    }
                }
            }
            when {
                l == null -> Spacer(Modifier.weight(1f))
                meeting == null -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.not_found), color = y.muted)
                }
                else -> {
                    val shown = tab ?: defaultTab(l.notes, moment)
                    NoteBody(model, meetingId, meeting, l, shown, { tab = it }, if (tab == null) moment else null, player, list,
                        onRename = { renaming = true }, restore = { change(Op(Op.Kind.Restore, meetingId)) },
                        modifier = Modifier.weight(1f))
                    PlayerBar(player) { player.load(meetingId, model) }
                }
            }
        }
        Box(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 72.dp)) {
            val waiting = audioShareWaiting
            val dl = player.state as? NotePlayer.State.Downloading
            if (waiting && dl != null) {
                Toast(stringResource(R.string.audio_downloading)) {
                    LinearProgressIndicator(progress = { dl.progress.toFloat() }, color = y.accent, modifier = Modifier.width(80.dp))
                }
            } else {
                toast?.let { Toast(it) }
            }
        }
    }

    if (renaming && meeting != null) {
        var newTitle by remember { mutableStateOf(meeting.title) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(R.string.rename_title)) },
            text = { OutlinedTextField(newTitle, { newTitle = it }, singleLine = true, label = { Text(stringResource(R.string.title)) }) },
            confirmButton = {
                TextButton(onClick = {
                    renaming = false
                    val title = Op.title(newTitle)
                    if (title.isNotEmpty() && title != meeting.title) change(Op(Op.Kind.Rename, meetingId, title = title))
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text(stringResource(R.string.cancel)) } },
            containerColor = y.float,
        )
    }
    if (confirmDeleteAudio) {
        val unsent = remember { model.store.awaitsFirstUpload(meetingId) }
        val body = stringResource(R.string.delete_audio_body)
        AlertDialog(
            onDismissRequest = { confirmDeleteAudio = false },
            title = { Text(stringResource(R.string.delete_audio_question)) },
            text = { Text(if (unsent) body + "\n\n" + stringResource(R.string.unsynced_audio_body) else body) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteAudio = false
                    try { player.deleteAudio(meetingId, model) } catch (_: Exception) { say(context.getString(R.string.delete_audio_failed)) }
                }) { Text(stringResource(R.string.delete_audio), color = y.danger) }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteAudio = false }) { Text(stringResource(R.string.cancel)) } },
            containerColor = y.float,
        )
    }
    if (pickingFolder && l != null) {
        AlertDialog(
            onDismissRequest = { pickingFolder = false },
            title = { Text(stringResource(R.string.add_to_folder)) },
            text = {
                Column {
                    if (l.folders.isEmpty()) Text(stringResource(R.string.no_folders), color = y.muted)
                    for (f in l.folders) {
                        val member = f.id in l.inFolders
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
                                pickingFolder = false
                                change(Op(if (member) Op.Kind.RemoveFromFolder else Op.Kind.AddToFolder, meetingId, folderId = f.id))
                            },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(32.dp)) { if (member) Icon(Icons.Outlined.Check, null, tint = y.accent) }
                            Text(f.name, color = y.ink, style = Type.body)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickingFolder = false }) { Text(stringResource(R.string.done)) } },
            containerColor = y.float,
        )
    }
}

@Composable
private fun MenuItem(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    detail: String? = null,
    enabled: Boolean = true,
    color: Color = Theme.colors.ink,
    onClick: () -> Unit,
) {
    val y = Theme.colors
    DropdownMenuItem(
        text = {
            Column {
                Text(text, color = if (enabled) color else y.muted)
                if (detail != null) Text(detail, style = Type.caption, color = y.muted)
            }
        },
        leadingIcon = { Icon(icon, null, tint = if (enabled) color else y.muted) },
        enabled = enabled,
        onClick = onClick,
    )
}

private fun defaultTab(notes: Notes?, moment: Int?): Tab {
    if (moment != null) return Tab.Transcript
    // a phone recording opens on what will become its notes
    if (notes?.summary?.isNotEmpty() == true || notes?.summarySource == Notes.SummarySource.PhoneDraft) return Tab.Summary
    return Tab.Mine
}

private fun fileName(context: android.content.Context, m: Meeting, suffix: String? = null, ext: String) =
    ShareExport.fileName(m.title, m.startedAt, suffix, ext, context.getString(R.string.meeting))

private fun shareSummary(context: android.content.Context, model: AppModel, m: Meeting, loaded: Notes?, say: (String) -> Unit) {
    // the Store's notes, so My notes typed a moment ago go too
    val notes = model.store.notes(m.id) ?: loaded
    try {
        val text = ShareExport(m, ShareFiles.labels(context)).summary(notes?.summary, notes?.mine ?: "")
        ShareFiles.present(context, listOf(ShareFiles.write(context, text, fileName(context, m, ext = "md"))))
    } catch (_: Exception) {
        say(context.getString(R.string.share_failed))
    }
}

private fun shareAudio(context: android.content.Context, m: Meeting, player: NotePlayer, say: (String) -> Unit) {
    if (!player.isReady || player.files.isEmpty()) return
    try {
        val name = fileName(context, m, ext = "m4a").removeSuffix(".m4a")
        ShareFiles.present(context, ShareFiles.audio(context, player.files, name))
    } catch (_: Exception) {
        say(context.getString(R.string.share_failed))
    }
}

/** Why Share audio can't go now, in the player's words; null when it can */
private fun audioReason(context: android.content.Context, state: NotePlayer.State): String? = when (state) {
    NotePlayer.State.Ready -> null
    is NotePlayer.State.Downloading -> context.getString(R.string.audio_downloading)
    NotePlayer.State.Loading -> context.getString(R.string.audio_preparing)
    NotePlayer.State.Nearby -> context.getString(R.string.audio_share_nearby)
    NotePlayer.State.NoAudio -> context.getString(R.string.audio_none)
    is NotePlayer.State.Failed -> state.message
}

@Composable
private fun NoteBody(
    model: AppModel,
    meetingId: String,
    meeting: Meeting,
    loaded: Loaded,
    shown: Tab,
    pick: (Tab) -> Unit,
    /** scrolls to the turn this moment falls in, once, and marks it */
    atMs: Int?,
    player: NotePlayer,
    list: LazyListState,
    onRename: () -> Unit,
    restore: () -> Unit,
    modifier: Modifier,
) {
    val y = Theme.colors
    val context = LocalContext.current
    val inFolders = loaded.folders.filter { it.id in loaded.inFolders }
    val segments = loaded.segments
    val bubbles = remember(segments, meeting.oneMic) {
        if (meeting.oneMic) RoomBubble.group(segments.map { LocalRecording.Line(it.startMs, it.endMs, it.text) }) else emptyList()
    }
    val turns = remember(segments) { turns(segments) }
    LazyColumn(modifier.fillMaxWidth().imePadding(), state = list, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 40.dp)) {
        item("header") {
            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(meeting.title.ifEmpty { stringResource(R.string.personal_notes) }, style = Type.largeTitle, color = y.heading,
                    modifier = Modifier.semantics { heading() }.clickable(onClickLabel = stringResource(R.string.rename), onClick = onRename))
                Text(listOfNotNull(Format.day(context, meeting.startedAt), Format.time(context, meeting.startedAt), Format.duration(context, meeting))
                    .joinToString(" · "), style = Type.subheadline, color = y.muted)
                if (meeting.attendees.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Outlined.Group, null, tint = y.muted, modifier = Modifier.size(16.dp))
                        Text(Format.people(context, meeting.attendees), style = Type.footnote, color = y.muted)
                    }
                }
                if (inFolders.isNotEmpty()) {
                    Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) { inFolders.forEach { FolderLabel(it.name) } }
                }
            }
        }
        if (meeting.trashedAt != null) {
            item("trash") {
                Row(
                    Modifier.padding(top = 16.dp).fillMaxWidth().background(y.card, RoundedCornerShape(10.dp)).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Delete, null, tint = y.muted, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.in_trash), style = Type.subheadline, color = y.ink, modifier = Modifier.weight(1f).padding(start = 8.dp))
                    TextButton(onClick = restore) { Text(stringResource(R.string.restore), fontWeight = FontWeight.SemiBold, color = y.accent) }
                }
            }
        }
        item("tabs") {
            SegmentTabs(
                listOf(stringResource(R.string.transcript), stringResource(R.string.my_notes), stringResource(R.string.summary)),
                shown.ordinal, { pick(Tab.entries[it]) }, Modifier.padding(top = 20.dp, bottom = 24.dp),
            )
        }
        when (shown) {
            Tab.Summary -> item("summary") { SummaryPane(model, loaded.notes) }
            Tab.Mine -> item("mine:$meetingId") { MyNotesPane(model, meetingId, loaded.notes?.mine ?: "") }
            Tab.Transcript -> transcript(meeting.oneMic, segments, bubbles, turns, atMs, player)
        }
    }
    // an Ask source: scroll to its moment once the lines are there
    val headerItems = 2 + (if (meeting.trashedAt != null) 1 else 0)
    var scrolled by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(atMs, shown, segments.size) {
        if (atMs == null || scrolled || shown != Tab.Transcript || segments.isEmpty()) return@LaunchedEffect
        val target = if (meeting.oneMic) bubbles.indexOfLast { it.startMs <= atMs }.coerceAtLeast(0)
        else turns.indexOfLast { it.first.startMs <= atMs }.coerceAtLeast(0)
        scrolled = true
        delay(80)
        list.animateScrollToItem(headerItems + target, scrollOffset = -200)
    }
}

/** back-to-back lines from the same speaker read as one turn */
private class Turn(val first: Segment, val text: String)

private fun turns(segments: List<Segment>): List<Turn> {
    val out = ArrayList<Turn>()
    for (s in segments) {
        val last = out.lastOrNull()
        if (last != null && last.first.speaker == s.speaker) out[out.size - 1] = Turn(last.first, last.text + " " + s.text)
        else out.add(Turn(s, s.text))
    }
    return out
}

private fun LazyListScope.transcript(
    oneMic: Boolean,
    segments: List<Segment>,
    bubbles: List<RoomBubble>,
    turns: List<Turn>,
    atMs: Int?,
    player: NotePlayer,
) {
    if (if (oneMic) bubbles.isEmpty() else segments.isEmpty()) {
        item("none") { Text(stringResource(R.string.no_transcript), style = Type.subheadline, color = Theme.colors.muted) }
        return
    }
    if (oneMic) {
        itemsIndexed(bubbles, key = { _, b -> "b${b.id}" }) { _, bubble ->
            val position = if (player.touched && player.isReady) player.positionMs else atMs
            val marked = position?.let { p -> (bubbles.lastOrNull { it.startMs <= p } ?: bubbles.first()).id == bubble.id } ?: false
            val play: (() -> Unit)? = if (player.isReady && !player.blocked) ({ player.playFrom(bubble.startMs) }) else null
            Box(Modifier.padding(bottom = 5.dp)) { RoomTranscriptBubble(bubble, marked, play) }
        }
    } else {
        val starts = turns.map { it.first.startMs }
        itemsIndexed(turns, key = { _, t -> "t${t.first.index}" }) { i, turn ->
            val y = Theme.colors
            val context = LocalContext.current
            // the line playing, else the one an Ask source pointed at
            val markedIndex = if (player.touched && player.isReady) PlayerLogic.line(player.positionMs, starts)
            else atMs?.let { PlayerLogic.line(it, starts) }
            val marked = markedIndex == i
            Column(
                Modifier
                    .padding(bottom = 18.dp)
                    .fillMaxWidth()
                    .background(if (marked) y.accentSoft else Color.Transparent, RoundedCornerShape(10.dp))
                    .clickable(enabled = player.isReady) { player.playFrom(turn.first.startMs) }
                    .padding(if (marked) 10.dp else 0.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(speaker(context, turn.first.speaker), style = Type.subheadline.copy(fontWeight = FontWeight.SemiBold), color = y.ink,
                        modifier = Modifier.weight(1f))
                    Text(Format.offset(turn.first.startMs), style = Type.caption, color = y.muted)
                }
                SelectionContainer { Text(turn.text, style = Type.body, color = y.written) }
            }
        }
    }
}

private fun speaker(context: android.content.Context, s: String?) = when (s) {
    "me" -> context.getString(R.string.me)
    null -> context.getString(R.string.them)
    else -> s
}

// MARK: - Panes

@Composable
private fun SummaryPane(model: AppModel, notes: Notes?) {
    val y = Theme.colors
    val status by model.engine.status.collectAsState()
    val summary = notes?.summary
    if (!summary.isNullOrEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (notes.summarySource == Notes.SummarySource.PhoneDraft) {
                val localOnly = model.store.staysOnPhone(notes.meetingId)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Outlined.PhoneAndroid, null, tint = y.muted, modifier = Modifier.size(16.dp))
                    Text(stringResource(if (status.isPaired && !localOnly) R.string.draft_summary else R.string.written_here),
                        style = Type.footnote, color = y.muted)
                }
            }
            MarkdownView(summary, y.written)
        }
    } else if (notes != null && notes.summarySource == Notes.SummarySource.PhoneDraft) {
        DraftNoticeView(model, notes.meetingId)
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.no_summary), style = Type.bodyMedium, color = y.ink)
            if (status.isPaired) Text(stringResource(R.string.no_summary_body), style = Type.subheadline, color = y.muted)
        }
    }
}

/**
 * The Summary pane of a meeting recorded on this phone while it has no notes yet. Android has no on-device model:
 * the computer writes them, once it has the recording.
 */
@Composable
private fun DraftNoticeView(model: AppModel, meetingId: String) {
    val y = Theme.colors
    val status by model.engine.status.collectAsState()
    val notice = DraftNotice.of(hasSummary = false, writing = false, modelAvailable = false,
        paired = status.isPaired && !model.store.staysOnPhone(meetingId))
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        when (notice) {
            DraftNotice.ComputerWillWrite -> {
                Icon(Icons.Outlined.Laptop, null, tint = y.muted, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.notes_from_computer), style = Type.subheadline, color = y.muted)
            }
            else -> {
                Icon(Icons.Outlined.PhoneAndroid, null, tint = y.muted, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.notes_need_computer), style = Type.subheadline, color = y.muted)
            }
        }
    }
}

/** My notes, saved a second after typing stops (and on leaving or switching apps), as one queued edit for the computer. */
@Composable
private fun MyNotesPane(model: AppModel, meetingId: String, latest: String) {
    val y = Theme.colors
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf(latest) }
    /** the text last read from or saved to the Store, so loading it again isn't taken for typing */
    var base by remember { mutableStateOf(latest) }
    var saveState by remember { mutableIntStateOf(SAVED) }
    var saveJob by remember { mutableStateOf<Job?>(null) }
    var focused by remember { mutableStateOf(false) }

    fun save() {
        saveJob?.cancel()
        // skip when nothing changed, so opening a note never queues an edit
        if (model.store.notes(meetingId)?.mine == text) { base = text; saveState = SAVED; return }
        try {
            model.store.editMine(meetingId, text)
            model.edited()
            base = text
            saveState = SAVED
            model.syncSoon()
        } catch (_: Exception) {
            saveState = FAILED
        }
    }

    // the computer's newer My notes arrived: show them, unless the person is typing (their save merges on the computer)
    LaunchedEffect(latest) {
        if (!focused && saveState == SAVED && latest != text) { base = latest; text = latest }
    }
    // leaving Yogurt (home, a call, the lock) saves what's typed now, not a second later
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_PAUSE && saveState == SAVING) save() }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (saveState == SAVING) save()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        androidx.compose.foundation.text.BasicTextField(
            value = text,
            onValueChange = { new ->
                text = new
                if (new != base) {
                    saveState = SAVING
                    saveJob?.cancel()
                    saveJob = scope.launch { delay(1000); save() }
                }
            },
            textStyle = Type.body.copy(color = y.ink),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(y.accent),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .background(y.card, RoundedCornerShape(14.dp))
                .onFocusChanged { focused = it.isFocused }
                .padding(14.dp),
            decorationBox = { inner ->
                Box {
                    if (text.isEmpty()) Text(stringResource(R.string.my_notes_placeholder), style = Type.body, color = y.muted)
                    inner()
                }
            },
        )
        Text(
            stringResource(when (saveState) { SAVING -> R.string.saving; FAILED -> R.string.not_saved; else -> R.string.saved_here }),
            style = Type.caption, color = if (saveState == FAILED) y.danger else y.muted,
        )
    }
}

private const val SAVED = 0
private const val SAVING = 1
private const val FAILED = 2

// MARK: - Player

/** A compact player at the foot of the Note: play or pause, the time, a scrubber and the speed (1×, 1.5×, 2×). */
@Composable
private fun PlayerBar(player: NotePlayer, retry: () -> Unit) {
    val y = Theme.colors
    val card = Modifier.fillMaxWidth().background(y.chrome, RoundedCornerShape(18.dp))
    val positionLabel = stringResource(R.string.position)
    val speedLabel = stringResource(R.string.playback_speed)
    Box(Modifier.navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
        when (val s = player.state) {
            NotePlayer.State.Loading, NotePlayer.State.NoAudio -> {}
            NotePlayer.State.Nearby -> Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Outlined.VolumeOff, null, tint = y.muted, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.audio_nearby), style = Type.footnote, color = y.muted, modifier = Modifier.padding(start = 6.dp))
            }
            is NotePlayer.State.Downloading -> Row(card.padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LinearProgressIndicator(progress = { s.progress.toFloat() }, color = y.accent, trackColor = y.line, modifier = Modifier.weight(1f))
                Text(stringResource(R.string.audio_downloading), style = Type.footnote, color = y.muted)
            }
            is NotePlayer.State.Failed -> Row(card.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(s.message, style = Type.footnote, color = y.muted, modifier = Modifier.weight(1f))
                if (s.message == stringResource(R.string.audio_not_loaded)) {
                    TextButton(onClick = retry) { Text(stringResource(R.string.try_again), color = y.accent, fontWeight = FontWeight.SemiBold) }
                }
            }
            NotePlayer.State.Ready -> Row(card.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IconButton(
                    onClick = { player.toggle() }, enabled = !player.blocked,
                    modifier = Modifier.size(44.dp).background(y.accent.copy(alpha = if (player.blocked) 0.4f else 1f), RoundedCornerShape(50)),
                ) {
                    Icon(if (player.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        stringResource(if (player.playing) R.string.pause else R.string.play), tint = y.onAccent)
                }
                Column(Modifier.weight(1f)) {
                    Slider(
                        value = PlayerLogic.fraction(player.positionMs, player.durationMs).toFloat(),
                        onValueChange = { player.scrubbing = true; player.seek(PlayerLogic.ms(it.toDouble(), player.durationMs)) },
                        onValueChangeFinished = { player.scrubbing = false },
                        colors = SliderDefaults.colors(thumbColor = y.accent, activeTrackColor = y.accent, inactiveTrackColor = y.line),
                        modifier = Modifier.heightIn(max = 28.dp).semantics {
                            contentDescription = positionLabel
                            stateDescription = PlayerLogic.clock(player.positionMs)
                        },
                    )
                    Row {
                        Text(PlayerLogic.clock(player.positionMs), style = Type.caption, color = y.muted, modifier = Modifier.weight(1f))
                        Text(PlayerLogic.clock(player.durationMs), style = Type.caption, color = y.muted)
                    }
                }
                TextButton(onClick = { player.cycleRate() }, modifier = Modifier.semantics { contentDescription = speedLabel + ", " + PlayerLogic.rateLabel(player.rate) }) {
                    Text(PlayerLogic.rateLabel(player.rate), style = Type.caption.copy(fontWeight = FontWeight.SemiBold), color = y.ink)
                }
            }
        }
    }
}
