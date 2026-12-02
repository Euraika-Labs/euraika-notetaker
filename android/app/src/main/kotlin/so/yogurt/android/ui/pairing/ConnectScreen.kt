package so.yogurt.android.ui.pairing

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Laptop
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import so.yogurt.android.R
import so.yogurt.android.app.AppModel
import so.yogurt.android.app.Permission
import so.yogurt.android.app.rememberPermissionAsker
import so.yogurt.android.ui.PrimaryButton
import so.yogurt.android.ui.SectionTitle
import so.yogurt.android.ui.Theme
import so.yogurt.android.ui.TopBar
import so.yogurt.android.ui.Type
import so.yogurt.kit.sync.ConnectionStatus
import so.yogurt.kit.sync.DiscoveredDesktop
import so.yogurt.kit.sync.PairingError
import so.yogurt.kit.sync.SyncError

/**
 * Connecting is optional: it opens from onboarding, the status pill and Settings, and closes by itself once paired.
 * It looks for computers only while open (and asks Android for nearby Wi-Fi devices first, on 13 and up).
 */
@Composable
fun ConnectScreen(model: AppModel, onDone: () -> Unit) {
    val y = Theme.colors
    val context = LocalContext.current
    val engine = model.engine
    val found by engine.discovered.collectAsState()
    val status by engine.status.collectAsState()
    val denied by engine.localNetworkDenied.collectAsState()
    var chosenId by rememberSaveable { mutableStateOf<String?>(null) }
    var looking by remember { mutableStateOf(false) }
    val chosen = found.firstOrNull { it.id == chosenId } ?: chosenId?.let { id -> DiscoveredDesktop(id, "", true) }

    val asker = rememberPermissionAsker { looking = true }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 && Permission.Nearby.access(context) == Permission.Access.NotAsked) asker.request(Permission.Nearby)
        else looking = true
    }
    // looking happens only while this screen is open
    DisposableEffect(looking) {
        if (looking) model.sync.lookForComputers(true)
        onDispose { if (looking) model.sync.lookForComputers(false) }
    }
    LaunchedEffect(status) { if (status != ConnectionStatus.NotPaired) onDone() }
    // with just one computer showing a code, go straight to typing it
    LaunchedEffect(found) {
        val ready = found.filter { it.pairing }
        if (chosenId == null && ready.size == 1) chosenId = ready[0].id
    }

    Column(Modifier.fillMaxSize().background(y.bg).imePadding()) {
        TopBar(chosen?.let { if (it.name.isEmpty()) stringResource(R.string.code_title_any) else stringResource(R.string.code_title, it.name) }
            ?: stringResource(R.string.pair_title), onDone)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 32.dp)) {
            if (chosen != null) {
                CodeEntry(model, chosen) { chosenId = null }
            } else {
                Finder(found, denied && found.isEmpty()) { chosenId = it.id }
            }
            Row(Modifier.padding(top = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.Lock, null, tint = y.muted, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.privacy_note), style = Type.footnote, color = y.muted)
            }
            model.preview?.let { preview ->
                TextButton(onClick = { preview.loadSamples() }, modifier = Modifier.padding(top = 4.dp)) {
                    Text(stringResource(R.string.try_sample), style = Type.footnote, color = y.muted)
                }
            }
        }
    }
}

@Composable
private fun Finder(found: List<DiscoveredDesktop>, denied: Boolean, pick: (DiscoveredDesktop) -> Unit) {
    val y = Theme.colors
    val context = LocalContext.current
    Text(stringResource(R.string.pair_intro), style = Type.body, color = y.written)
    Column(
        Modifier.padding(top = 24.dp).fillMaxWidth().background(y.card, RoundedCornerShape(18.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        listOf(R.string.pair_step1, R.string.pair_step2, R.string.pair_step3).forEachIndexed { i, s ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${i + 1}", style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = y.muted, modifier = Modifier.width(18.dp))
                Text(stringResource(s), style = Type.body, color = y.ink)
            }
        }
    }
    when {
        denied -> Column(Modifier.padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.local_network_denied), style = Type.subheadline, color = y.ink)
            PrimaryButton(stringResource(R.string.open_settings), { Permission.openSettings(context) })
        }
        found.isEmpty() -> Row(Modifier.padding(top = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(Modifier.size(16.dp), color = y.accent, strokeWidth = 2.dp)
            Text(stringResource(R.string.pair_looking), style = Type.subheadline.copy(fontWeight = FontWeight.Medium), color = y.ink)
        }
        else -> {
            SectionTitle(stringResource(R.string.pair_found), Modifier.padding(top = 24.dp, bottom = 8.dp))
            for (d in found) {
                Row(
                    Modifier.fillMaxWidth().alpha(if (d.pairing) 1f else 0.6f).clickable(enabled = d.pairing) { pick(d) }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(Modifier.size(38.dp).background(y.control, RoundedCornerShape(9.dp)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.Laptop, null, tint = y.written)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(d.name.ifEmpty { stringResource(R.string.unnamed_computer) }, style = Type.bodyMedium, color = y.ink)
                        Text(stringResource(if (d.pairing) R.string.pair_ready else R.string.pair_not_ready), style = Type.footnote,
                            color = if (d.pairing) y.live else y.muted)
                    }
                    if (d.pairing) Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, tint = y.muted, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
    Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Outlined.Wifi, null, tint = y.muted, modifier = Modifier.size(16.dp))
        Text(stringResource(R.string.local_network_note), style = Type.footnote, color = y.muted)
    }
}

/**
 * Six boxes over one hidden number field: typing moves along by itself, delete goes back, and a pasted code fills
 * them all. A wrong code shakes them.
 */
@Composable
private fun CodeEntry(model: AppModel, desktop: DiscoveredDesktop, back: () -> Unit) {
    val y = Theme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf<String?>(null) }
    var focused by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val shake = remember { Animatable(0f) }

    fun submit() {
        if (busy) return
        busy = true
        scope.launch {
            try {
                model.engine.pair(desktop, code)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                failed = context.getString(when (e) {
                    SyncError.LocalNetworkDenied -> R.string.local_network_denied
                    PairingError.Expired -> R.string.pair_expired
                    PairingError.TooMany -> R.string.pair_too_many
                    PairingError.Unreachable -> R.string.pair_unreachable
                    else -> R.string.pair_failed
                })
                code = ""
                if (e != SyncError.LocalNetworkDenied) {
                    for (x in listOf(10f, -10f, 7f, -7f, 0f)) shake.animateTo(x, tween(50))
                }
                runCatching { focus.requestFocus() }
            }
            busy = false
        }
    }

    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    TextButton(onClick = back, modifier = Modifier.heightIn(min = 44.dp)) {
        Icon(Icons.AutoMirrored.Outlined.ArrowBack, null, tint = y.accent, modifier = Modifier.size(16.dp))
        Text(stringResource(R.string.other_computer), color = y.accent, style = Type.subheadline.copy(fontWeight = FontWeight.Medium),
            modifier = Modifier.padding(start = 6.dp))
    }
    Text(stringResource(R.string.code_help), style = Type.body, color = y.written, modifier = Modifier.padding(top = 12.dp))
    Box(Modifier.padding(top = 24.dp).offset { IntOffset(shake.value.dp.roundToPx(), 0) }.clickable(enabled = !busy) { runCatching { focus.requestFocus() } }) {
        BasicTextField(
            code,
            { new ->
                val digits = new.filter { it in '0'..'9' }.take(6)
                code = digits
                if (digits.isNotEmpty()) failed = null
                if (digits.length == 6) submit()
            },
            enabled = !busy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.fillMaxWidth().height(60.dp).alpha(0.02f).focusRequester(focus).onFocusChanged { focused = it.isFocused }
                .semantics {
                    contentDescription = context.getString(R.string.code_field)
                    stateDescription = context.getString(R.string.code_digits, code.length)
                },
        )
        // a wider gap in the middle, so the code reads as 123 456
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            for (group in listOf(0..2, 3..5)) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (i in group) {
                        val digit = code.getOrNull(i)?.toString() ?: ""
                        val current = focused && !busy && i == minOf(code.length, 5)
                        val border = when { failed != null -> y.danger; current -> y.accent; else -> y.line }
                        Box(
                            Modifier.weight(1f).height(60.dp).background(y.card, RoundedCornerShape(12.dp))
                                .border(if (current || failed != null) 2.dp else 1.dp, border, RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(digit, style = Type.title2.copy(fontSize = 26.sp), color = y.ink, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
    }
    Box(Modifier.padding(top = 16.dp).heightIn(min = 44.dp)) {
        if (busy) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(16.dp), color = y.muted, strokeWidth = 2.dp)
                Text(stringResource(R.string.pairing), style = Type.subheadline, color = y.muted)
            }
        } else {
            failed?.let { Text(it, style = Type.subheadline, color = y.danger) }
        }
    }
}
