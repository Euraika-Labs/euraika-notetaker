package net.euraika.notetaker.android.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import net.euraika.notetaker.android.R
import net.euraika.notetaker.android.ui.Format
import net.euraika.notetaker.android.ui.Theme
import net.euraika.notetaker.android.ui.Tile
import net.euraika.notetaker.android.ui.Type
import net.euraika.notetaker.android.ui.EuraikaNotetakerTheme
import net.euraika.notetaker.kit.store.Attendee
import net.euraika.notetaker.kit.store.Folder
import net.euraika.notetaker.kit.store.Meeting

/** One meeting in the list, laid out like desktop's meeting card: a tile, the title over who was there, and the time. */
@Composable
fun MeetingRow(
    meeting: Meeting,
    folders: List<Folder> = emptyList(),
    /** in place of who was there: "Recorded on this phone · waiting for your computer" */
    detail: String? = null,
    onClick: () -> Unit = {},
) {
    val y = Theme.colors
    val context = LocalContext.current
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MeetingTile(meeting.attendees)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(meeting.title.ifEmpty { stringResource(R.string.personal_notes) }, style = Type.bodyMedium, color = y.ink,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(detail ?: Format.people(context, meeting.attendees), style = Type.subheadline, color = y.muted,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (folders.isNotEmpty()) {
                Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    folders.forEach { FolderLabel(it.name) }
                }
            }
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(Format.time(context, meeting.startedAt), style = Type.footnote, color = y.muted)
            Format.duration(context, meeting)?.let { Text(it, style = Type.caption, color = y.muted) }
        }
    }
}

/** desktop's `.meeting-identity`: initials for one person, people for a group, a page for personal notes */
@Composable
fun MeetingTile(attendees: List<Attendee>) {
    val y = Theme.colors
    Tile {
        val initials = Format.initials(attendees)
        if (initials != null) {
            Text(initials, style = Type.caption.copy(fontWeight = FontWeight.SemiBold), color = y.written)
        } else {
            Icon(if (attendees.size > 1) Icons.Outlined.Group else Icons.Outlined.Description, null, tint = y.written, modifier = Modifier.size(18.dp))
        }
    }
}

/** A folder name under a meeting title. */
@Composable
fun FolderLabel(name: String) {
    val y = Theme.colors
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(6.dp).background(y.accent, CircleShape))
        Text(name, style = Type.caption, color = y.written, maxLines = 1)
    }
}

@Preview
@Composable
private fun MeetingRowPreview() {
    val start = System.currentTimeMillis() - 3_600_000
    EuraikaNotetakerTheme {
        Column(Modifier.background(Theme.colors.bg, RoundedCornerShape(0.dp)).padding(16.dp)) {
            MeetingRow(Meeting("1", "Weekly product sync", start, start + 2_520_000,
                listOf(Attendee("Maya Chen"), Attendee("Leo Park")), "Zoom", null, null), listOf(Folder("f", "Product", start)))
            MeetingRow(Meeting("2", "Coffee with Priya", start, null, listOf(Attendee("Priya Nair")), null, null, null))
        }
    }
}
