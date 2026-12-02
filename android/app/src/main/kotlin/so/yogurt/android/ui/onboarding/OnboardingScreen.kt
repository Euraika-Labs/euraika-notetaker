package so.yogurt.android.ui.onboarding

import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Laptop
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.SyncAlt
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import so.yogurt.android.R
import so.yogurt.android.app.AppModel
import so.yogurt.android.app.Permission
import so.yogurt.android.app.rememberPermissionAsker
import so.yogurt.android.ui.PrimaryButton
import so.yogurt.android.ui.Theme
import so.yogurt.android.ui.Type
import so.yogurt.kit.onboarding.StepFlow
import so.yogurt.kit.sync.ConnectionStatus

private enum class Step { Welcome, Microphone, Notifications, Computer, Ready }

/**
 * First run, modelled on desktop's Onboarding: a welcome, then one screen per thing still to ask (the microphone,
 * notifications, the computer), each with a picture of what it does, then Ready. Every step can be put off with
 * "Not now"; Settings has them all again. Permissions already on and a computer already paired are skipped.
 */
@Composable
fun OnboardingScreen(model: AppModel, connect: () -> Unit, done: () -> Unit) {
    val y = Theme.colors
    val context = LocalContext.current
    val status by model.engine.status.collectAsState()
    val flow = remember {
        val list = mutableListOf(Step.Welcome)
        if (Permission.Microphone.access(context) != Permission.Access.On) list.add(Step.Microphone)
        if (Build.VERSION.SDK_INT >= 33 && Permission.Notifications.access(context) != Permission.Access.On) list.add(Step.Notifications)
        if (status == ConnectionStatus.NotPaired) list.add(Step.Computer)
        list.add(Step.Ready)
        StepFlow(list)
    }
    // StepFlow isn't observable: this goes up when it moves
    var moved by remember { mutableIntStateOf(0) }
    var asking by remember { mutableStateOf(false) }
    var recheck by remember { mutableIntStateOf(0) }
    val step = remember(moved) { flow.current } ?: Step.Ready

    fun next(from: Step) {
        if (!flow.advance(from)) return
        moved += 1
        if (flow.finished) done()
    }

    val asker = rememberPermissionAsker {
        asking = false
        // yes or no, the next screen comes; a no can be changed in Settings
        next(step)
    }
    // back from Android's Settings with access turned on: move along by itself
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, step) {
        val o = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) {
                recheck += 1
                val p = permission(step)
                if (!asking && p != null && p.access(context) == Permission.Access.On) next(step)
            }
        }
        lifecycle.addObserver(o)
        onDispose { lifecycle.removeObserver(o) }
    }
    val pairedName = if (status == ConnectionStatus.NotPaired) null else status.computerName ?: ""
    val access = remember(step, recheck, asking) { permission(step)?.access(context) }

    Column(Modifier.fillMaxSize().background(y.bg).statusBarsPadding().navigationBarsPadding()) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                Wordmark()
                Spacer(Modifier.weight(1f))
                val canLater = (permission(step) != null) || (step == Step.Computer && pairedName == null)
                if (canLater) TextButton(onClick = { next(step) }, enabled = !asking) { Text(stringResource(R.string.not_now), color = y.muted) }
            }
            Steps(flow.index, flow.count)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
            AnimatedContent(step, transitionSpec = { fadeIn(tween(280)) togetherWith fadeOut(tween(200)) }, label = "step") { s ->
                Column {
                    val (title, text) = words(s, pairedName)
                    Text(title, style = Type.largeTitle, color = y.heading, modifier = Modifier.semantics { heading() })
                    Text(text, style = Type.body, color = y.written, modifier = Modifier.padding(top = 10.dp))
                    Box(Modifier.fillMaxWidth().heightIn(min = 230.dp).padding(vertical = 24.dp), contentAlignment = Alignment.Center) { Art(s) }
                    val note = when {
                        permission(s) != null && access == Permission.Access.Off -> stringResource(R.string.turned_off_before)
                        s == Step.Computer && pairedName == null -> stringResource(R.string.local_network_note)
                        else -> null
                    }
                    if (note != null) Text(note, style = Type.footnote, color = y.muted, modifier = Modifier.padding(top = 12.dp))
                }
            }
        }
        Box(Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) {
            when (step) {
                Step.Welcome -> PrimaryButton(stringResource(R.string.get_started), {
                    // onboarding shows once: from the moment it's started, a restart goes straight to Home
                    model.setPreference(AppModel.ONBOARDED, true)
                    next(step)
                })
                Step.Microphone, Step.Notifications -> {
                    val p = permission(step)!!
                    if (access == Permission.Access.Off) PrimaryButton(stringResource(R.string.open_settings), { Permission.openSettings(context) })
                    else PrimaryButton(stringResource(R.string.allow), { asking = true; asker.request(p) }, busy = asking)
                }
                Step.Computer -> if (pairedName != null) PrimaryButton(stringResource(R.string.continue_on), { next(step) })
                else PrimaryButton(stringResource(R.string.connect), connect)
                Step.Ready -> PrimaryButton(stringResource(R.string.start_using), done)
            }
        }
    }
}

private fun permission(s: Step): Permission? = when (s) {
    Step.Microphone -> Permission.Microphone
    Step.Notifications -> Permission.Notifications
    else -> null
}

@Composable
private fun words(step: Step, pairedName: String?): Pair<String, String> = when (step) {
    Step.Welcome -> stringResource(R.string.welcome_title) to stringResource(R.string.welcome_text)
    Step.Microphone -> stringResource(R.string.mic_title) to stringResource(R.string.mic_text)
    Step.Notifications -> stringResource(R.string.notif_title) to stringResource(R.string.notif_text)
    Step.Computer -> if (pairedName != null) stringResource(R.string.all_set) to stringResource(R.string.connected_to_settings, pairedName)
    else stringResource(R.string.computer_title) to stringResource(R.string.computer_text)
    Step.Ready -> stringResource(R.string.ready_title) to
        (if (!pairedName.isNullOrEmpty()) stringResource(R.string.ready_text_paired, pairedName) else stringResource(R.string.ready_text))
}

/** A quiet bar of segments: the ones done and this one filled, the rest waiting. */
@Composable
private fun Steps(n: Int, total: Int) {
    val y = Theme.colors
    val label = stringResource(R.string.step_of, n + 1, total)
    Row(Modifier.semantics { contentDescription = label }, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        repeat(total) { k -> Box(Modifier.width(18.dp).height(3.dp).background(if (k <= n) y.accent else y.line, RoundedCornerShape(50))) }
    }
}

/** The app's mark and name, desktop's Wordmark. */
@Composable
fun Wordmark() {
    val y = Theme.colors
    Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "Yogurt" }, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Image(painterResource(R.mipmap.ic_launcher), null, Modifier.size(26.dp).clip(RoundedCornerShape(6.dp)))
        Text("Yogurt", style = Type.title3, color = y.heading)
    }
}

/** A simple picture of what each step does, in the onboarding purple (simplified from the iPhone's drawings). */
@Composable
private fun Art(step: Step) {
    val y = Theme.colors
    val card = Modifier.widthIn(max = 320.dp).fillMaxWidth().background(y.float, RoundedCornerShape(18.dp)).padding(18.dp)
    Box(Modifier.fillMaxWidth().background(y.artSoft, RoundedCornerShape(24.dp)).padding(24.dp), contentAlignment = Alignment.Center) {
        when (step) {
            Step.Welcome, Step.Ready -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MeetingCard(card, stringResource(R.string.art_meeting), stringResource(R.string.art_when),
                    listOf(stringResource(R.string.art_point1), stringResource(R.string.art_point2)))
                if (step == Step.Ready) MeetingCard(card, stringResource(R.string.art_meeting2), stringResource(R.string.art_when2), emptyList())
            }
            Step.Microphone -> Column(card, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Circle(Icons.Outlined.Mic)
                    Text(stringResource(R.string.art_you), style = Type.subheadline.copy(fontWeight = FontWeight.SemiBold), color = y.ink)
                }
                Bubble(stringResource(R.string.art_line1))
                Bubble(stringResource(R.string.art_line2))
            }
            Step.Notifications -> Row(card, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Circle(Icons.Outlined.Notifications)
                Column {
                    Text(stringResource(R.string.recording_now), style = Type.subheadline.copy(fontWeight = FontWeight.SemiBold), color = y.ink)
                    Text(stringResource(R.string.recording_tap_to_open), style = Type.footnote, color = y.muted)
                }
            }
            Step.Computer -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Circle(Icons.Outlined.PhoneAndroid, 64)
                Icon(Icons.Outlined.SyncAlt, null, tint = y.art)
                Circle(Icons.Outlined.Laptop, 64)
                Icon(Icons.Outlined.Wifi, null, tint = y.art)
            }
        }
    }
}

@Composable
private fun MeetingCard(modifier: Modifier, title: String, time: String, points: List<String>) {
    val y = Theme.colors
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = Type.headline, color = y.ink)
        Text(time, style = Type.footnote, color = y.muted)
        for (p in points) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.padding(top = 7.dp).size(6.dp).background(y.art, CircleShape))
            Text(p, style = Type.subheadline, color = y.written)
        }
    }
}

@Composable
private fun Bubble(text: String) {
    val y = Theme.colors
    Text(text, style = Type.subheadline, color = y.ink, modifier = Modifier.background(y.control, RoundedCornerShape(9.dp)).padding(horizontal = 10.dp, vertical = 6.dp))
}

@Composable
private fun Circle(icon: androidx.compose.ui.graphics.vector.ImageVector, size: Int = 40) {
    val y = Theme.colors
    Box(Modifier.size(size.dp).background(y.artSoft, CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = y.art, modifier = Modifier.size((size / 2).dp))
    }
}
