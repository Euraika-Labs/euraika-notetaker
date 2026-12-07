package net.euraika.notetaker.android.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Laptop
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.euraika.notetaker.android.R
import net.euraika.notetaker.android.app.AppContainer
import net.euraika.notetaker.android.app.AppModel
import net.euraika.notetaker.android.app.LockController
import net.euraika.notetaker.android.app.Permission
import net.euraika.notetaker.android.app.rememberPermissionAsker
import net.euraika.notetaker.android.ui.Format
import net.euraika.notetaker.android.ui.SectionTitle
import net.euraika.notetaker.android.ui.Theme
import net.euraika.notetaker.android.ui.TopBar
import net.euraika.notetaker.android.ui.Type
import net.euraika.notetaker.android.ui.statusLabel
import net.euraika.notetaker.kit.language.SpokenLanguage
import net.euraika.notetaker.kit.sync.ConnectionStatus

class SettingsActions(val back: () -> Unit, val connect: () -> Unit, val language: () -> Unit, val lockChanged: () -> Unit)

/** The computer (or connecting one), the spoken language, permissions, the screen lock, and how much the phone keeps. */
@Composable
fun SettingsScreen(model: AppModel, actions: SettingsActions) {
    val y = Theme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val revision by model.revision.collectAsState()
    val status by model.engine.status.collectAsState()
    var syncing by remember { mutableStateOf(false) }
    var confirmUnpair by remember { mutableStateOf(false) }
    var space by remember { mutableStateOf<Long?>(null) }
    // permissions and the screen lock can change in Android's Settings while Euraika-Notetaker is open
    var recheck by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) recheck += 1 }
        lifecycle.addObserver(o)
        onDispose { lifecycle.removeObserver(o) }
    }
    val asker = rememberPermissionAsker { recheck += 1 }
    var lockOn by remember { mutableStateOf(model.prefs.getBoolean(AppModel.LOCK, false)) }
    val lockAvailable = remember(recheck) { LockController.available(context) }
    LaunchedEffect(lockAvailable) {
        // the screen lock was removed: the lock can't work, so the switch says so instead of showing On
        if (!lockAvailable && lockOn) { lockOn = false; model.setPreference(AppModel.LOCK, false); actions.lockChanged() }
    }
    // the folder walk reads every file's size, so it runs off the main thread
    LaunchedEffect(revision) {
        val lib = model.library
        val db = context.getDatabasePath(if (model.previewing) "samples.db" else AppContainer.DB_NAME)
        space = withContext(Dispatchers.IO) { lib.spaceUsed(db) }
    }
    val spoken = remember(recheck) { model.prefs.getString(SpokenLanguage.PREFERENCES_KEY, "") ?: "" }
    val name = status.computerName

    Column(Modifier.fillMaxSize().background(y.bg)) {
        TopBar(stringResource(R.string.settings), actions.back)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)) {
            // Computer
            Section(stringResource(R.string.computer), if (status == ConnectionStatus.NotPaired) stringResource(R.string.connect_footer) else null, card = true) {
                Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(if (status == ConnectionStatus.NotPaired) Icons.Outlined.PhoneAndroid else Icons.Outlined.Laptop, null, tint = y.written,
                        modifier = Modifier.width(24.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (status == ConnectionStatus.NotPaired) {
                            Text(stringResource(R.string.on_phone_only), style = Type.bodyMedium, color = y.ink)
                        } else {
                            Text(name ?: stringResource(R.string.computer), style = Type.headline, color = y.ink)
                            Text(statusLabel(status), style = Type.footnote, color = if (status is ConnectionStatus.Error) y.danger else y.muted)
                        }
                    }
                }
                if (status == ConnectionStatus.NotPaired) {
                    RowItem(stringResource(R.string.connect_computer), Icons.Outlined.Link, y.accent, onClick = actions.connect)
                } else {
                    RowItem(stringResource(R.string.sync_now), Icons.Outlined.Sync, y.accent, enabled = !syncing, trailing = {
                        if (syncing) CircularProgressIndicator(Modifier.size(16.dp), color = y.muted, strokeWidth = 2.dp)
                    }) {
                        syncing = true
                        scope.launch { runCatching { model.engine.syncNow() }; syncing = false }
                    }
                    RowItem(stringResource(R.string.unpair), Icons.Outlined.LinkOff, y.danger, iconColor = y.danger) { confirmUnpair = true }
                }
            }
            // Spoken language
            Section(null, stringResource(R.string.spoken_footer), card = true) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 50.dp).clickable(onClick = actions.language).padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Icons.Outlined.RecordVoiceOver, null, tint = y.muted, modifier = Modifier.width(24.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(stringResource(R.string.spoken_language), style = Type.body, color = y.ink)
                        Text(Spoken.selectionName(context, spoken), style = Type.subheadline, color = y.muted)
                    }
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = y.muted)
                }
            }
            // Permissions
            Section(stringResource(R.string.permissions), stringResource(R.string.permissions_footer)) {
                for (p in Permission.shown) {
                    val access = remember(recheck) { p.access(context) }
                    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(when (p) { Permission.Microphone -> Icons.Outlined.Mic; Permission.Notifications -> Icons.Outlined.Notifications
                            Permission.Nearby -> Icons.Outlined.Wifi }, null, tint = y.muted, modifier = Modifier.width(24.dp))
                        Text(stringResource(p.title), style = Type.body, color = y.ink, modifier = Modifier.weight(1f))
                        when (access) {
                            Permission.Access.On -> Text(stringResource(R.string.access_on), color = y.muted)
                            Permission.Access.Off -> TextButton(onClick = { Permission.openSettings(context) }) { Text(stringResource(R.string.open_settings), color = y.accent) }
                            Permission.Access.NotAsked -> TextButton(onClick = { asker.request(p) }) { Text(stringResource(R.string.allow), color = y.accent) }
                        }
                    }
                }
            }
            // Privacy
            Section(stringResource(R.string.privacy),
                stringResource(if (lockAvailable) R.string.lock_footer else R.string.lock_needs_passcode) + " " + stringResource(R.string.privacy_note)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 50.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Outlined.Fingerprint, null, tint = y.muted, modifier = Modifier.width(24.dp))
                    Text(stringResource(R.string.lock_title), style = Type.body, color = y.ink, modifier = Modifier.weight(1f))
                    Switch(
                        checked = lockOn && lockAvailable, enabled = lockAvailable,
                        onCheckedChange = { lockOn = it; model.setPreference(AppModel.LOCK, it); actions.lockChanged() },
                        colors = SwitchDefaults.colors(checkedTrackColor = y.accent, checkedThumbColor = y.onAccent),
                    )
                }
            }
            // Storage
            Section(stringResource(R.string.storage), null) {
                val count = remember(revision) { model.store.meetings().size }
                Value(stringResource(R.string.meetings_on_phone), "$count")
                Value(stringResource(R.string.space_used), space?.let { Format.bytes(context, it) } ?: "–")
            }
            if (model.previewing && model.preview?.showingSamples == true) {
                Text(stringResource(R.string.sample_on), style = Type.footnote, color = y.muted,
                    modifier = Modifier.fillMaxWidth().background(y.card, RoundedCornerShape(12.dp)).padding(16.dp))
            }
        }
    }

    if (confirmUnpair) {
        val unsent = remember { model.store.unsentEdits() }
        val body = stringResource(R.string.unpair_body)
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            title = { Text(if (name != null) stringResource(R.string.unpair_title, name) else stringResource(R.string.unpair_title_no_name)) },
            text = { Text(if (unsent > 0) body + "\n\n" + context.resources.getQuantityString(R.plurals.unpair_unsent, unsent, unsent) else body) },
            confirmButton = {
                TextButton(onClick = {
                    confirmUnpair = false
                    model.engine.unpair()
                    model.ask.clear()
                    model.edited()
                    actions.back()
                }) { Text(stringResource(R.string.unpair), color = y.danger) }
            },
            dismissButton = { TextButton(onClick = { confirmUnpair = false }) { Text(stringResource(R.string.cancel)) } },
            containerColor = y.float,
        )
    }
}

@Composable
private fun Section(title: String?, footer: String?, card: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val y = Theme.colors
    Column {
        if (title != null) SectionTitle(title, Modifier.padding(start = 4.dp, bottom = 8.dp))
        Column(
            Modifier.fillMaxWidth().background(if (card) y.card else Color.Transparent, RoundedCornerShape(12.dp))
                .padding(horizontal = if (card) 16.dp else 4.dp, vertical = 4.dp),
            content = content,
        )
        if (footer != null) Text(footer, style = Type.footnote, color = y.muted, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp))
    }
}

@Composable
private fun RowItem(
    title: String,
    icon: ImageVector,
    color: Color,
    iconColor: Color = Theme.colors.muted,
    enabled: Boolean = true,
    trailing: @Composable () -> Unit = {},
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 50.dp).clickable(enabled = enabled, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, null, tint = iconColor, modifier = Modifier.width(24.dp))
        Text(title, style = Type.body, color = color, modifier = Modifier.weight(1f))
        Box { trailing() }
    }
}

@Composable
private fun Value(label: String, value: String) {
    val y = Theme.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = Type.body, color = y.ink, modifier = Modifier.weight(1f))
        Text(value, style = Type.body.copy(fontWeight = FontWeight.Normal), color = y.muted)
    }
}
