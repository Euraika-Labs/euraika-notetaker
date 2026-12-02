package so.yogurt.android.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import so.yogurt.android.R
import so.yogurt.android.app.AppModel
import so.yogurt.android.ui.Format
import so.yogurt.android.ui.Theme
import so.yogurt.android.ui.TopBar
import so.yogurt.android.ui.Type
import so.yogurt.kit.store.SearchHit
import so.yogurt.kit.store.search

private class Found(val hit: SearchHit, val startedAt: Long?)

/** Search across every meeting on the phone, offline. Each result shows where the words were found. */
@Composable
fun SearchScreen(model: AppModel, onBack: () -> Unit, open: (String) -> Unit) {
    val y = Theme.colors
    val context = LocalContext.current
    val revision by model.revision.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<Found>>(emptyList()) }
    /** the query the hits are for, so "Nothing matches" never shows for words still being searched */
    var searched by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val q = query.trim()

    // a short pause after typing, then the search runs on the reader's own connection, off the main thread
    LaunchedEffect(revision, q) {
        if (q.isEmpty()) { hits = emptyList(); searched = ""; return@LaunchedEffect }
        delay(150)
        hits = model.library.read { s -> s.search(q, 50).map { Found(it, s.meeting(it.meetingId)?.startedAt) } }
        searched = q
    }
    LaunchedEffect(Unit) { if (query.isEmpty()) runCatching { focus.requestFocus() } }

    Column(Modifier.fillMaxSize().background(y.bg)) {
        TopBar(stringResource(R.string.search), onBack)
        Row(
            Modifier.padding(horizontal = 20.dp).fillMaxWidth().background(y.card, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Outlined.Search, null, tint = y.muted)
            BasicTextField(
                query, { query = it }, singleLine = true,
                textStyle = Type.body.copy(color = y.ink),
                cursorBrush = SolidColor(y.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.weight(1f).focusRequester(focus),
                decorationBox = { inner ->
                    Box {
                        if (query.isEmpty()) Text(stringResource(R.string.search_prompt), style = Type.body, color = y.muted)
                        inner()
                    }
                },
            )
        }
        LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 24.dp)) {
            when {
                q.isEmpty() -> item { Hint(stringResource(R.string.search_hint)) }
                hits.isEmpty() -> if (searched == q) item { Hint(stringResource(R.string.no_results, q)) }
                else -> items(hits, key = { it.hit.meetingId }) { found ->
                    val hit = found.hit
                    Column(
                        Modifier.fillMaxWidth().clickable { open(hit.meetingId) }.padding(vertical = 12.dp, horizontal = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(hit.title.ifEmpty { stringResource(R.string.personal_notes) }, style = Type.bodyMedium, color = y.ink,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            found.startedAt?.let { Text(Format.day(context, it), style = Type.footnote, color = y.muted) }
                        }
                        if (hit.field != SearchHit.Field.Title) {
                            Text(stringResource(foundIn(hit.field)), style = Type.caption.copy(fontWeight = FontWeight.Medium), color = y.muted)
                            Text(highlighted(hit, y.ink), style = Type.subheadline, color = y.written, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = Type.subheadline, color = Theme.colors.muted, textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 24.dp))
}

private fun highlighted(hit: SearchHit, ink: androidx.compose.ui.graphics.Color): AnnotatedString = buildAnnotatedString {
    append(hit.snippet)
    for (r in hit.highlights) {
        val end = r.last + 1
        if (r.first < 0 || end > hit.snippet.length || r.first >= end) continue
        addStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = ink), r.first, end)
    }
}

private fun foundIn(f: SearchHit.Field) = when (f) {
    SearchHit.Field.Title -> R.string.found_in_title
    SearchHit.Field.Mine -> R.string.found_in_mine
    SearchHit.Field.Summary -> R.string.found_in_summary
    SearchHit.Field.Transcript -> R.string.found_in_transcript
}
