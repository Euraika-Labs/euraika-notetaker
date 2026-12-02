package so.yogurt.android.ui.ask

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Laptop
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import so.yogurt.android.R
import so.yogurt.android.app.AppModel
import so.yogurt.android.ui.Format
import so.yogurt.android.ui.Theme
import so.yogurt.android.ui.TopBar
import so.yogurt.android.ui.Type
import so.yogurt.android.ui.inlineMarkdown
import so.yogurt.kit.ask.AskAnswer
import so.yogurt.kit.ask.AskSource
import so.yogurt.kit.ask.CitedMoment
import so.yogurt.kit.sync.AskScope

/** Where an Ask source opens: the transcript at a moment, or (for the notes) where the transcript says the claim. */
class SourceTarget(val meetingId: String, val atMs: Int?, val claim: String?)

/**
 * Ask across meetings, like desktop's Ask: a question box with scope chips, and answers whose numbered sources open
 * the meeting at the moment they come from. The computer answers when it's connected, else this phone's search.
 */
@Composable
fun AskScreen(model: AppModel, meetingId: String?, onBack: () -> Unit, openSource: (SourceTarget) -> Unit) {
    val y = Theme.colors
    val session = model.ask
    val key = meetingId ?: "home"
    val revision by model.revision.collectAsState()
    val turns = session.turns(key)
    var text by rememberSaveable { mutableStateOf("") }
    /** "meeting", "all" or "folder:<id>"; empty: this meeting from a note, else all */
    var scope by rememberSaveable { mutableStateOf("") }
    val folders = remember(revision) { model.store.folders() }
    val chosen = when {
        scope.startsWith("folder:") && folders.none { "folder:${it.id}" == scope } -> "all"
        scope.isNotEmpty() -> scope
        meetingId != null -> "meeting"
        else -> "all"
    }
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val list = rememberLazyListState()
    val allMeetings = stringResource(R.string.all_meetings)
    val thisMeeting = stringResource(R.string.ask_this_meeting)

    fun send(question: String) {
        val q = question.trim()
        if (q.isEmpty() || session.busy) return
        val (s, name) = when {
            chosen == "meeting" && meetingId != null -> AskScope(meetingIds = listOf(meetingId)) to thisMeeting
            chosen.startsWith("folder:") -> {
                val id = chosen.removePrefix("folder:")
                AskScope(folderId = id) to (folders.firstOrNull { it.id == id }?.name ?: allMeetings)
            }
            else -> null to allMeetings
        }
        session.ask(q, s, name, key)
        text = ""
        focusManager.clearFocus()
    }

    LaunchedEffect(turns.size) { if (turns.isNotEmpty()) list.animateScrollToItem(turns.size) }
    LaunchedEffect(Unit) { if (turns.isEmpty()) runCatching { focus.requestFocus() } }

    Column(Modifier.fillMaxSize().background(y.bg).imePadding()) {
        TopBar(if (turns.isEmpty()) null else stringResource(R.string.ask), onBack) {
            if (turns.isNotEmpty()) {
                IconButton(onClick = { session.newChat(key); text = "" }) {
                    Icon(Icons.Outlined.EditNote, stringResource(R.string.new_chat), tint = y.ink)
                }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
            item("intro") {
                if (turns.isEmpty()) {
                    Column {
                        Text(stringResource(R.string.ask_title), style = Type.largeTitle, color = y.heading,
                            modifier = Modifier.padding(top = 12.dp).semantics { heading() })
                        val starters = if (meetingId != null && chosen == "meeting")
                            listOf(R.string.ask_meeting_starter1, R.string.ask_meeting_starter2, R.string.ask_meeting_starter3)
                        else listOf(R.string.ask_starter1, R.string.ask_starter2, R.string.ask_starter3)
                        Column(Modifier.padding(top = 24.dp).fillMaxWidth().background(y.card, RoundedCornerShape(18.dp))) {
                            for (s in starters) {
                                val q = stringResource(s)
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 54.dp).clickable { send(q) }.padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(q, style = Type.body, color = y.ink, modifier = Modifier.weight(1f))
                                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, tint = y.muted, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
            items(turns, key = { it.id }) { turn ->
                TurnView(turn, retry = { session.retry(turn.id, key) }, openSource = openSource)
            }
        }
        AskBar(
            text = text, onText = { text = it },
            placeholder = stringResource(if (chosen == "meeting") R.string.ask_anything else R.string.ask_prompt),
            busy = session.busy, send = { send(text) }, focus = focus,
            chips = {
                if (meetingId != null) item { ScopeChip(thisMeeting, chosen == "meeting") { scope = "meeting" } }
                item { ScopeChip(allMeetings, chosen == "all") { scope = "all" } }
                items(folders, key = { it.id }) { f -> ScopeChip(f.name, chosen == "folder:${f.id}") { scope = "folder:${f.id}" } }
            },
        )
    }
}

@Composable
private fun ScopeChip(name: String, on: Boolean, pick: () -> Unit) {
    so.yogurt.android.ui.Chip(name, on, pick, quiet = true)
}

@Composable
private fun AskBar(
    text: String,
    onText: (String) -> Unit,
    placeholder: String,
    busy: Boolean,
    send: () -> Unit,
    focus: FocusRequester,
    chips: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    val y = Theme.colors
    val empty = text.isBlank()
    Column(Modifier.fillMaxWidth().background(y.bg).navigationBarsPadding().padding(top = 6.dp, bottom = 8.dp)) {
        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = chips)
        Row(
            Modifier.padding(horizontal = 20.dp).fillMaxWidth().background(y.card, RoundedCornerShape(24.dp)).padding(4.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            BasicTextField(
                text, onText,
                textStyle = Type.body.copy(color = y.ink),
                cursorBrush = SolidColor(y.accent),
                maxLines = 5,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                modifier = Modifier.weight(1f).padding(start = 10.dp, top = 12.dp, bottom = 12.dp).focusRequester(focus),
                decorationBox = { inner ->
                    Box {
                        if (text.isEmpty()) Text(placeholder, style = Type.body, color = y.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        inner()
                    }
                },
            )
            IconButton(onClick = send, enabled = !empty && !busy, modifier = Modifier.size(44.dp)) {
                Box(Modifier.size(38.dp).background(if (empty || busy) y.accentSoft else y.accent, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.ArrowUpward, stringResource(R.string.ask), tint = if (empty || busy) y.accent else y.onAccent)
                }
            }
        }
    }
}

/** One question and its answer. */
@Composable
private fun TurnView(turn: AskSession.Turn, retry: () -> Unit, openSource: (SourceTarget) -> Unit) {
    val y = Theme.colors
    Column(Modifier.padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.fillMaxWidth().padding(start = 40.dp), contentAlignment = Alignment.CenterEnd) {
            Text(turn.question, style = Type.bodyMedium, color = y.ink,
                modifier = Modifier.background(y.accentSoft, RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 10.dp))
        }
        when (turn.state) {
            AskSession.Turn.State.Answering -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(16.dp), color = y.muted, strokeWidth = 2.dp)
                Text(stringResource(R.string.ask_reading), style = Type.subheadline, color = y.muted)
            }
            AskSession.Turn.State.Failed -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.ask_failed), style = Type.subheadline, color = y.danger)
                TextButton(onClick = retry) { Text(stringResource(R.string.try_again), color = y.accent, fontWeight = FontWeight.SemiBold) }
            }
            AskSession.Turn.State.Answered -> {
                val a = turn.answer ?: return@Column
                AnswerBody(a.text)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(if (a.by == AskAnswer.By.Computer) Icons.Outlined.Laptop else Icons.Outlined.PhoneAndroid, null, tint = y.muted,
                        modifier = Modifier.size(14.dp))
                    Text(listOf(stringResource(if (a.by == AskAnswer.By.Computer) R.string.ask_by_computer else R.string.ask_by_phone),
                        stringResource(R.string.ask_in, turn.scopeName)).joinToString(" · "), style = Type.caption, color = y.muted)
                }
                if (a.sources.isNotEmpty()) Sources(a.sources, a.text, openSource)
            }
        }
    }
}

/** The answer's Markdown (bold, "- " bullets) with each [n] in purple, matching the numbered sources below it. */
@Composable
private fun AnswerBody(text: String) {
    val y = Theme.colors
    SelectionContainer {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (line in text.split("\n")) {
                val t = line.trim()
                if (t.startsWith("- ") || t.startsWith("* ")) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("•", style = Type.body, color = y.muted)
                        Text(styled(t.drop(2), y.ink, y.accent), style = Type.body, color = y.ink)
                    }
                } else if (t.isNotEmpty()) {
                    Text(styled(t, y.ink, y.accent), style = Type.body, color = y.ink)
                }
            }
        }
    }
}

private val CITE = Regex("\\[\\d+(?:,\\s*\\d+)*]")

private fun styled(line: String, ink: androidx.compose.ui.graphics.Color, accent: androidx.compose.ui.graphics.Color): AnnotatedString =
    buildAnnotatedString {
        var at = 0
        for (m in CITE.findAll(line)) {
            append(inlineMarkdown(line.substring(at, m.range.first), ink, accent))
            pushStyle(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold, fontSize = 13.sp))
            append(m.value)
            pop()
            at = m.range.last + 1
        }
        append(inlineMarkdown(line.substring(at), ink, accent))
    }

/**
 * The numbered sources; each opens its meeting's transcript at the moment. The notes have no moment of their own:
 * they open the transcript where it says what the answer took from them, else the notes.
 */
@Composable
private fun Sources(sources: List<AskSource>, answer: String, openSource: (SourceTarget) -> Unit) {
    val y = Theme.colors
    Column(Modifier.padding(top = 4.dp)) {
        Text(stringResource(R.string.ask_sources), style = Type.footnote.copy(fontWeight = FontWeight.Medium), color = y.muted,
            modifier = Modifier.padding(bottom = 4.dp))
        for (s in sources) {
            val title = s.title.ifEmpty { stringResource(R.string.untitled) }
            Row(
                Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.open_in_transcript)) {
                    openSource(SourceTarget(s.meetingId, s.atMs, if (s.atMs == null) CitedMoment.claim(s.n, answer) else null))
                }.padding(vertical = 10.dp, horizontal = 0.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.size(22.dp).background(y.accentSoft, CircleShape), contentAlignment = Alignment.Center) {
                    Text("${s.n}", style = Type.caption.copy(fontWeight = FontWeight.SemiBold), color = y.accent)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(stringResource(R.string.source_at, title, s.atMs?.let { Format.offset(it) } ?: stringResource(R.string.notes_source)),
                        style = Type.subheadline.copy(fontWeight = FontWeight.Medium), color = y.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (s.excerpt.isNotEmpty()) {
                        Text(plain(s.excerpt), style = Type.footnote, color = y.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, tint = y.muted, modifier = Modifier.size(16.dp).widthIn(max = 16.dp))
            }
        }
    }
}

/** the excerpt as one line of plain words: no headings, bullets or bold marks */
private fun plain(text: String): String = text.split("\n")
    .map { it.trim().replace(Regex("^(#+|[-*]|\\d+\\.)\\s+"), "") }
    .filter { it.isNotEmpty() }
    .joinToString(" ")
    .replace("**", "")
