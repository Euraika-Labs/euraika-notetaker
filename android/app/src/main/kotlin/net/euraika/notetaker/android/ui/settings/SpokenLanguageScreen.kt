package net.euraika.notetaker.android.ui.settings

import android.content.Context
import android.content.Intent
import android.os.Build
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import net.euraika.notetaker.android.R
import net.euraika.notetaker.android.ui.Theme
import net.euraika.notetaker.android.ui.TopBar
import net.euraika.notetaker.android.ui.Type
import net.euraika.notetaker.kit.language.SpokenLanguage
import java.util.Locale
import kotlin.coroutines.resume

/** The spoken language picked in Settings, read where recording needs it. */
object Spoken {
    /** "Same as phone (English)", or the picked language's name. */
    fun selectionName(context: Context, id: String): String {
        val ui = Locale.getDefault()
        if (id.isEmpty()) return context.getString(R.string.same_as_phone, SpokenLanguage.name(ui, ui))
        return Locale.forLanguageTag(id).getDisplayName(ui).ifEmpty { id }
    }

    /** Languages most phones transcribe, for phones that can't say which ones they have. */
    private val COMMON = listOf(
        "en-US", "en-GB", "nl-NL", "de-DE", "fr-FR", "es-ES", "it-IT", "pt-BR", "pt-PT", "sv-SE", "da-DK", "nb-NO", "fi-FI",
        "pl-PL", "ja-JP", "ko-KR", "zh-CN", "hi-IN", "tr-TR", "ru-RU",
    )

    /** Every language this phone can transcribe on the device (Android 13+ says), else a common list. */
    suspend fun supported(context: Context): List<Locale> {
        val fallback = COMMON.map(Locale::forLanguageTag)
        if (Build.VERSION.SDK_INT < 33 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return fallback
        val found = withTimeoutOrNull(3000) {
            suspendCancellableCoroutine<List<Locale>?> { cont ->
                val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                cont.invokeOnCancellation { runCatching { r.destroy() } }
                r.checkRecognitionSupport(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), context.mainExecutor,
                    object : RecognitionSupportCallback {
                        override fun onSupportResult(s: RecognitionSupport) {
                            val tags = s.installedOnDeviceLanguages + s.supportedOnDeviceLanguages + s.pendingOnDeviceLanguages
                            runCatching { r.destroy() }
                            if (cont.isActive) cont.resume(tags.map(Locale::forLanguageTag))
                        }

                        override fun onError(error: Int) {
                            runCatching { r.destroy() }
                            if (cont.isActive) cont.resume(null)
                        }
                    })
            }
        }
        return found?.takeIf { it.isNotEmpty() } ?: fallback
    }
}

/** "Same as phone (…)" first, then every language this phone transcribes; picking one returns to the screen before. */
@Composable
fun SpokenLanguageScreen(selection: String, hint: String? = null, title: String? = null, onBack: (() -> Unit)?, pick: (String) -> Unit) {
    val y = Theme.colors
    val context = LocalContext.current
    var languages by remember { mutableStateOf<List<SpokenLanguage.Option>>(emptyList()) }
    LaunchedEffect(Unit) { languages = SpokenLanguage.options(Spoken.supported(context), Locale.getDefault()) }
    val rows = buildList {
        add("" to Spoken.selectionName(context, ""))
        // a pick this phone no longer lists still shows, so the row never reads blank
        if (selection.isNotEmpty() && languages.isNotEmpty() && languages.none { it.id == selection }) add(selection to Spoken.selectionName(context, selection))
        languages.forEach { add(it.id to it.name) }
    }
    Column(Modifier.fillMaxSize().background(y.bg)) {
        if (onBack != null || title != null) TopBar(title ?: stringResource(R.string.spoken_language), onBack)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
            if (hint != null) item { Text(hint, style = Type.subheadline, color = y.muted, modifier = Modifier.padding(bottom = 8.dp)) }
            items(rows, key = { it.first }) { (id, name) ->
                val on = id == selection
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 50.dp).clickable(role = Role.RadioButton) { pick(id) }.semantics { selected = on },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(name, style = Type.body, color = y.ink, modifier = Modifier.weight(1f))
                    Box(Modifier.size(24.dp)) { if (on) Icon(Icons.Outlined.Check, null, tint = y.accent) }
                }
            }
        }
    }
}
