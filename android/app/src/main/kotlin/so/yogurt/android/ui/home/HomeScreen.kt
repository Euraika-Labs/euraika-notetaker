package so.yogurt.android.ui.home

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import so.yogurt.android.R
import so.yogurt.android.app.AppModel
import so.yogurt.android.ui.Chip
import so.yogurt.android.ui.Format
import so.yogurt.android.ui.PrimaryButton
import so.yogurt.android.ui.SectionTitle
import so.yogurt.android.ui.StatusPill
import so.yogurt.android.ui.Theme
import so.yogurt.android.ui.Type
import so.yogurt.kit.store.Meeting
import so.yogurt.kit.store.Op

/** What Home's list shows: every meeting, one folder, or the Trash. Saved as text so it survives rotation. */
private sealed class Filter {
    data object All : Filter()
    data class InFolder(val id: String) : Filter()
    data object Trash : Filter()

    fun key(): String = when (this) { All -> "all"; Trash -> "trash"; is InFolder -> "folder:$id" }

    companion object {
        fun of(key: String): Filter = when {
            key == "trash" -> Trash
            key.startsWith("folder:") -> InFolder(key.removePrefix("folder:"))
            else -> All
        }
    }
}

class HomeActions(
    val open: (String) -> Unit,
    val search: () -> Unit,
    val ask: () -> Unit,
    val settings: () -> Unit,
    val record: () -> Unit,
)

/** Meetings by day, newest first, with the connection always showing at the top. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(model: AppModel, actions: HomeActions, trashed: String?, trashedShown: () -> Unit) {
    val y = Theme.colors
    val context = LocalContext.current
    val revision by model.revision.collectAsState()
    val status by model.engine.status.collectAsState()
    var filterKey by rememberSaveable { mutableStateOf("all") }
    var refreshing by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // read again whenever sync lands something or the phone changes the Store
    val data = remember(revision, filterKey, status.isPaired) {
        val store = model.store
        val folders = store.folders()
        val hasTrash = store.hasTrashedMeetings
        val asked = Filter.of(filterKey)
        val shown = when {
            asked is Filter.Trash && !hasTrash -> Filter.All
            asked is Filter.InFolder && folders.none { it.id == asked.id } -> Filter.All
            else -> asked
        }
        val meetings = store.meetings(folder = (shown as? Filter.InFolder)?.id, trashed = shown is Filter.Trash)
        val byId = folders.associateBy { it.id }
        val filed = if (shown is Filter.All) store.memberships().mapValues { (_, ids) -> ids.mapNotNull { byId[it] } } else emptyMap()
        val recordings = store.localRecordings().associateBy { it.id }
        val details = meetings.associate { it.id to model.recordings.homeDetail(context, it, recordings) }
        HomeData(folders, hasTrash, shown, meetings, filed, details)
    }

    // a meeting moved to the Trash from its note: say so, with Undo
    LaunchedEffect(trashed) {
        val id = trashed ?: return@LaunchedEffect
        val message = if (model.waitsToSync(id)) context.getString(R.string.change_queued) else context.getString(R.string.moved_to_trash)
        val result = snackbar.showSnackbar(message, actionLabel = context.getString(R.string.undo), withDismissAction = false)
        if (result == SnackbarResult.ActionPerformed && model.store.meeting(id)?.trashedAt != null) {
            runCatching { model.send(Op(Op.Kind.Restore, id)) }
        }
        // cleared once shown, so coming back to Home doesn't say it again
        trashedShown()
    }

    Box(Modifier.fillMaxSize().background(y.bg)) {
        Column(Modifier.fillMaxSize()) {
            Header(model, status, actions)
            PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = {
                    scope.launch {
                        refreshing = true
                        runCatching { model.engine.syncNow() }
                        refreshing = false
                    }
                },
                modifier = Modifier.weight(1f),
            ) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 120.dp)) {
                    if (data.folders.isNotEmpty() || data.hasTrash) {
                        item("filter") {
                            LazyRow(
                                Modifier.fillMaxWidth().padding(top = 8.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                item { Chip(stringResource(R.string.all_meetings), data.shown is Filter.All, { filterKey = "all" }) }
                                items(data.folders, key = { it.id }) { f ->
                                    Chip(f.name, data.shown == Filter.InFolder(f.id), { filterKey = Filter.InFolder(f.id).key() })
                                }
                                if (data.hasTrash) item { Chip(stringResource(R.string.trash), data.shown is Filter.Trash, { filterKey = "trash" }) }
                            }
                        }
                    }
                    if (data.meetings.isEmpty()) {
                        item("empty") { EmptyMeetings(inFolder = data.shown is Filter.InFolder, alone = !status.isPaired) }
                    } else {
                        for ((label, meetings) in days(context, data.meetings)) {
                            item("day:$label") {
                                SectionTitle(label, Modifier.padding(start = 8.dp, top = 22.dp, bottom = 2.dp))
                            }
                            items(meetings, key = { it.id }) { m ->
                                MeetingRow(m, data.filed[m.id] ?: emptyList(), data.details[m.id]) { actions.open(m.id) }
                            }
                        }
                    }
                }
            }
        }
        // the Record button over a fade, so the list scrolls under it
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(0f to y.bg.copy(alpha = 0f), 0.4f to y.bg))
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 12.dp),
        ) {
            PrimaryButton(stringResource(R.string.record), actions.record, icon = Icons.Filled.Mic)
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 84.dp)) {
            Snackbar(it, containerColor = y.float, contentColor = y.ink, actionColor = y.accent, shape = RoundedCornerShape(14.dp))
        }
    }
}

private class HomeData(
    val folders: List<so.yogurt.kit.store.Folder>,
    val hasTrash: Boolean,
    val shown: Filter,
    val meetings: List<Meeting>,
    val filed: Map<String, List<so.yogurt.kit.store.Folder>>,
    val details: Map<String, String?>,
)

@Composable
private fun Header(model: AppModel, status: so.yogurt.kit.sync.ConnectionStatus, actions: HomeActions) {
    val y = Theme.colors
    Column(Modifier.fillMaxWidth().background(y.bg).statusBarsPadding().padding(start = 20.dp, end = 8.dp, top = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.meetings), style = Type.largeTitle, color = y.heading,
                modifier = Modifier.weight(1f).semantics { heading() })
            Box(Modifier.heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.ask), style = Type.subheadline.copy(fontWeight = FontWeight.Medium), color = y.ink,
                    modifier = Modifier
                        .background(y.card, RoundedCornerShape(50))
                        .clickable(onClick = actions.ask)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
            IconButton(onClick = actions.search) { Icon(Icons.Outlined.Search, stringResource(R.string.search), tint = y.ink) }
            IconButton(onClick = actions.settings) { Icon(Icons.Outlined.Settings, stringResource(R.string.settings), tint = y.ink) }
        }
        if (status.showsPill) StatusPill(status, actions.settings)
    }
}

private fun days(context: android.content.Context, meetings: List<Meeting>): List<Pair<String, List<Meeting>>> {
    val out = ArrayList<Pair<String, MutableList<Meeting>>>()
    for (m in meetings) {
        val label = Format.day(context, m.startedAt)
        if (out.lastOrNull()?.first == label) out.last().second.add(m) else out.add(label to mutableListOf(m))
    }
    return out
}

/** desktop's empty library: a soft tile, a title and one line */
@Composable
fun EmptyMeetings(inFolder: Boolean, alone: Boolean) {
    val y = Theme.colors
    Column(Modifier.fillMaxWidth().padding(top = 72.dp, start = 24.dp, end = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(64.dp).background(y.card, RoundedCornerShape(50)), contentAlignment = Alignment.Center) {
            Icon(if (inFolder) Icons.Outlined.Folder else Icons.Outlined.Description, null, tint = y.written, modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.size(16.dp))
        Text(stringResource(if (inFolder) R.string.empty_folder else R.string.empty_title), style = Type.headline, color = y.heading,
            textAlign = TextAlign.Center)
        if (!inFolder) {
            Text(stringResource(if (alone) R.string.empty_body_alone else R.string.empty_body), style = Type.subheadline, color = y.muted,
                textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
        }
    }
}
