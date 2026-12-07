package net.euraika.notetaker.android.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import net.euraika.notetaker.android.R
import net.euraika.notetaker.android.app.AppModel
import net.euraika.notetaker.android.app.LockController
import net.euraika.notetaker.android.ui.ask.AskScreen
import net.euraika.notetaker.android.ui.home.HomeActions
import net.euraika.notetaker.android.ui.home.HomeScreen
import net.euraika.notetaker.android.ui.note.NoteScreen
import net.euraika.notetaker.android.ui.onboarding.OnboardingScreen
import net.euraika.notetaker.android.ui.pairing.ConnectScreen
import net.euraika.notetaker.android.ui.record.RecordScreen
import net.euraika.notetaker.android.ui.search.SearchScreen
import net.euraika.notetaker.android.ui.settings.SettingsActions
import net.euraika.notetaker.android.ui.settings.SettingsScreen
import net.euraika.notetaker.android.ui.settings.SpokenLanguageScreen
import net.euraika.notetaker.kit.language.SpokenLanguage

/** The screens, as the iPhone's navigation: Home, a meeting, Search, Ask, Record, Settings, Connect. */
object Routes {
    const val ONBOARDING = "onboarding"
    const val HOME = "home"
    const val NOTE = "note/{id}?atMs={atMs}&claim={claim}"
    const val SEARCH = "search"
    const val ASK = "ask?meeting={meeting}"
    const val RECORD = "record"
    const val SETTINGS = "settings"
    const val CONNECT = "connect"
    const val LANGUAGE = "language"

    fun note(id: String, atMs: Int? = null, claim: String? = null): String =
        "note/${Uri.encode(id)}?atMs=${atMs ?: -1}" + (claim?.let { "&claim=${Uri.encode(it)}" } ?: "")

    fun ask(meetingId: String?) = if (meetingId == null) "ask" else "ask?meeting=${Uri.encode(meetingId)}"
}

@Composable
fun EuraikaNotetakerApp(model: AppModel?, lock: LockController?, activity: FragmentActivity) {
    EuraikaNotetakerTheme {
        if (model == null || lock == null) {
            // the meetings file didn't open: say so plainly
            Box(Modifier.fillMaxSize().background(Theme.colors.bg).padding(32.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.store_failed), color = Theme.colors.muted, textAlign = TextAlign.Center)
            }
            return@EuraikaNotetakerTheme
        }
        // the sample meetings have a file of their own: switching rebuilds the screens over it
        val previewKey by model.previewKey.collectAsState()
        Box(Modifier.fillMaxSize().background(Theme.colors.bg)) {
            key(previewKey) { Screens(model, lock, activity) }
            AnimatedVisibility(lock.showing, enter = fadeIn(tween(0)), exit = fadeOut(tween(180))) {
                LockScreen(lock) { lock.authenticate(activity) }
            }
        }
    }
}

@Composable
private fun Screens(model: AppModel, lock: LockController, activity: FragmentActivity) {
    val nav = rememberNavController()
    val onboarded = remember { model.prefs.getBoolean(AppModel.ONBOARDED, false) }
    var trashed by remember { mutableStateOf<String?>(null) }

    // a recording still going (Euraika-Notetaker reopened from its notification): back to it
    LaunchedEffect(Unit) {
        if (model.recording?.isLive == true && nav.currentDestination?.route != Routes.RECORD) nav.navigate(Routes.RECORD)
    }

    NavHost(nav, startDestination = if (onboarded) Routes.HOME else Routes.ONBOARDING) {
        composable(Routes.ONBOARDING) {
            OnboardingScreen(model, connect = { nav.navigate(Routes.CONNECT) }, done = {
                model.setPreference(AppModel.ONBOARDED, true)
                nav.navigate(Routes.HOME) { popUpTo(Routes.ONBOARDING) { inclusive = true } }
            })
        }
        composable(Routes.HOME) {
            HomeScreen(model, HomeActions(
                open = { nav.navigate(Routes.note(it)) },
                search = { nav.navigate(Routes.SEARCH) },
                ask = { nav.navigate(Routes.ask(null)) },
                settings = { nav.navigate(Routes.SETTINGS) },
                record = { nav.navigate(Routes.RECORD) },
            ), trashed, trashedShown = { trashed = null })
        }
        composable(
            Routes.NOTE,
            arguments = listOf(
                navArgument("id") { type = NavType.StringType },
                navArgument("atMs") { type = NavType.IntType; defaultValue = -1 },
                navArgument("claim") { type = NavType.StringType; nullable = true; defaultValue = null },
            ),
        ) { entry ->
            val args = entry.arguments
            val id = args?.getString("id") ?: return@composable
            val atMs = args.getInt("atMs", -1).takeIf { it >= 0 }
            NoteScreen(model, id, atMs, args.getString("claim"),
                onBack = { nav.popBackStack() },
                onAsk = { nav.navigate(Routes.ask(id)) },
                onTrashed = { trashed = it })
        }
        composable(Routes.SEARCH) {
            SearchScreen(model, onBack = { nav.popBackStack() }, open = { nav.navigate(Routes.note(it)) })
        }
        composable(Routes.ASK, arguments = listOf(navArgument("meeting") { type = NavType.StringType; nullable = true; defaultValue = null })) { entry ->
            AskScreen(model, entry.arguments?.getString("meeting"), onBack = { nav.popBackStack() }) { source ->
                nav.navigate(Routes.note(source.meetingId, source.atMs, source.claim))
            }
        }
        composable(Routes.RECORD) {
            RecordScreen(model,
                saved = { id -> nav.navigate(Routes.note(id)) { popUpTo(Routes.RECORD) { inclusive = true } } },
                trashed = { trashed = it },
                close = { nav.popBackStack() })
        }
        composable(Routes.SETTINGS) {
            SettingsScreen(model, SettingsActions(
                back = { nav.popBackStack() },
                connect = { nav.navigate(Routes.CONNECT) },
                language = { nav.navigate(Routes.LANGUAGE) },
                lockChanged = { lock.settingChanged(activity) },
            ))
        }
        composable(Routes.CONNECT) {
            ConnectScreen(model, onDone = { nav.popBackStack() })
        }
        composable(Routes.LANGUAGE) {
            val current = remember { model.prefs.getString(SpokenLanguage.PREFERENCES_KEY, "") ?: "" }
            SpokenLanguageScreen(current, onBack = { nav.popBackStack() }) { picked ->
                model.prefs.edit().putString(SpokenLanguage.PREFERENCES_KEY, picked).apply()
                nav.popBackStack()
            }
        }
    }
}

@Suppress("unused")
private fun NavHostController.atHome() = currentDestination?.route == Routes.HOME

/**
 * Covers the meetings until the fingerprint, face or PIN says it's the owner: the launch purple and mark, and an
 * Unlock button once the prompt was put away.
 */
@Composable
private fun LockScreen(lock: LockController, unlock: () -> Unit) {
    // nothing behind the lock can be reached with Back
    BackHandler {}
    Box(Modifier.fillMaxSize().background(LockBlue), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Image(painterResource(R.mipmap.ic_launcher), null, Modifier.size(64.dp).clip(RoundedCornerShape(14.dp)))
            Spacer(Modifier.height(24.dp))
            if (lock.authenticating) {
                CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
            } else {
                Text(stringResource(R.string.locked), style = Type.title3, color = Color.White, textAlign = TextAlign.Center)
            }
        }
        if (!lock.authenticating) {
            Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 32.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                lock.failure?.let { Text(it, style = Type.subheadline, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 16.dp)) }
                PrimaryButton(stringResource(R.string.unlock), unlock, background = Color.White, foreground = LockBlue)
            }
        }
    }
}
