package net.euraika.notetaker.android.ui.note

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import net.euraika.notetaker.android.ui.Format
import net.euraika.notetaker.android.ui.Theme
import net.euraika.notetaker.android.ui.Type
import net.euraika.notetaker.kit.recording.RoomBubble

/**
 * A stretch of a one-microphone recording, as a soft bubble: nobody is named, the time shows when a pause came before
 * it. While recording, the words still being heard trail in grey with three pulsing dots.
 */
@Composable
fun RoomTranscriptBubble(bubble: RoomBubble, marked: Boolean = false, play: (() -> Unit)? = null) {
    val y = Theme.colors
    Column(
        Modifier.fillMaxWidth().padding(end = 48.dp, top = if (bubble.showsTime && bubble.id != 0) 3.dp else 0.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (bubble.showsTime) Text(Format.offset(bubble.startMs), style = Type.caption, color = y.muted)
        val spoken = listOf(bubble.text, bubble.liveText).filter { it.isNotEmpty() }.joinToString(" ")
        val base = Modifier
            .widthIn(min = 44.dp, max = 560.dp)
            .heightIn(min = 44.dp)
            .background(if (marked) y.accentSoft else y.control, RoundedCornerShape(9.dp))
            .let { if (play != null) it.clickable(onClick = play) else it }
            .padding(horizontal = 10.dp, vertical = 9.dp)
        if (bubble.liveText.isEmpty()) {
            SelectionContainer(base) { Text(bubble.text, style = Type.body, color = y.ink) }
        } else {
            val pulse by rememberInfiniteTransition(label = "dots").animateFloat(
                0.3f, 1f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "dots",
            )
            Text(
                buildAnnotatedString {
                    if (bubble.text.isNotEmpty()) append(bubble.text + " ")
                    withStyle(SpanStyle(color = y.muted)) { append(bubble.liveText) }
                    withStyle(SpanStyle(color = y.muted.copy(alpha = pulse))) { append(" •••") }
                },
                style = Type.body, color = y.ink,
                modifier = base.semantics { contentDescription = spoken },
            )
        }
    }
}
