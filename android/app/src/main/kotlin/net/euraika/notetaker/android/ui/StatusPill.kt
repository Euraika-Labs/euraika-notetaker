package net.euraika.notetaker.android.ui

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import net.euraika.notetaker.android.R
import net.euraika.notetaker.kit.sync.CalmStatus
import net.euraika.notetaker.kit.sync.ConnectionStatus
import net.euraika.notetaker.kit.sync.StatusStrings

/** The kit's status words, from this app's string resources (so they're translated). */
class AndroidStatusStrings(private val c: Context) : StatusStrings {
    override val onThisPhoneOnly: String get() = c.getString(R.string.status_on_phone_only)
    override val lookingForComputer: String get() = c.getString(R.string.status_looking_for_computer)
    override fun connectingTo(name: String) = c.getString(R.string.status_connecting_to, name)
    override fun connectedTo(name: String) = c.getString(R.string.status_connected_to, name)
    override fun syncing(n: Int) = if (n == 0) c.getString(R.string.status_syncing) else c.resources.getQuantityString(R.plurals.status_syncing_n, n, n)
    override fun offlineLastSynced(ago: String) = c.getString(R.string.status_offline_last_synced, ago)
    override val offlineNeverSynced: String get() = c.getString(R.string.status_offline_never_synced)
    override val looking: String get() = c.getString(R.string.status_looking)
    override val connecting: String get() = c.getString(R.string.status_connecting)
    override val syncedJustNow: String get() = c.getString(R.string.status_synced_just_now)
    override fun offlineSynced(ago: String) = c.getString(R.string.status_offline_synced, ago)
    override val offlineNotSyncedYet: String get() = c.getString(R.string.status_offline_not_synced_yet)
    override val justNow: String get() = c.getString(R.string.status_just_now)
    override fun minutesAgo(n: Int) = c.resources.getQuantityString(R.plurals.status_minutes_ago, n, n)
    override fun hoursAgo(n: Int) = c.resources.getQuantityString(R.plurals.status_hours_ago, n, n)
    override val yesterday: String get() = c.getString(R.string.status_yesterday)
    override fun daysAgo(n: Int) = c.resources.getQuantityString(R.plurals.status_days_ago, n, n)
}

/** The status label in the app's language, refreshed every minute so "last synced 2 h ago" stays true. */
@Composable
fun statusLabel(status: ConnectionStatus): String {
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) { delay(60_000); now = System.currentTimeMillis() }
    }
    return status.label(now, AndroidStatusStrings(context))
}

/**
 * The connection, always in view at the top of Home: green when synced, a spinner while working, red on a problem.
 * Quick changes are held back (CalmStatus), so it never flickers between labels; each change crossfades.
 */
@Composable
fun StatusPill(status: ConnectionStatus, onClick: () -> Unit) {
    val calm = remember { CalmStatus(status, System.currentTimeMillis()) }
    var shown by remember { mutableStateOf(calm.shown) }
    LaunchedEffect(status) {
        calm.update(status, System.currentTimeMillis())
        shown = calm.shown
        while (true) {
            val at = calm.nextCheck ?: break
            delay(maxOf(0, at - System.currentTimeMillis()))
            calm.settle(maxOf(at, System.currentTimeMillis()))
            shown = calm.shown
        }
    }
    val y = Theme.colors
    val label = statusLabel(shown)
    Row(
        Modifier.heightIn(min = 44.dp).clickable(onClick = onClick).semantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Box(Modifier.size(10.dp), contentAlignment = Alignment.Center) {
            if (shown.isBusy) {
                CircularProgressIndicator(Modifier.size(10.dp), color = y.accent, strokeWidth = 1.5.dp)
            } else {
                val tone = when (shown) {
                    is ConnectionStatus.Connected -> y.live
                    is ConnectionStatus.Error -> y.danger
                    else -> y.muted.copy(alpha = 0.7f)
                }
                Box(Modifier.size(7.dp).background(tone, CircleShape))
            }
        }
        AnimatedContent(label, transitionSpec = { fadeIn(tween(350)) togetherWith fadeOut(tween(350)) }, label = "status") { text ->
            Text(text, style = MaterialTheme.typography.bodyMedium, color = if (shown is ConnectionStatus.Error) y.danger else y.muted)
        }
    }
}
