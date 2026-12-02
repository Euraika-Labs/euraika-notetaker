package so.yogurt.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import so.yogurt.android.R
import so.yogurt.kit.text.MarkdownBlock
import so.yogurt.kit.text.markdownBlocks

/** The iPhone's text styles, in Material's terms. */
object Type {
    val largeTitle = TextStyle(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold)
    val title2 = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold)
    val title3 = TextStyle(fontSize = 20.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold)
    val headline = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    val body = TextStyle(fontSize = 17.sp, lineHeight = 24.sp)
    val bodyMedium = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)
    val subheadline = TextStyle(fontSize = 15.sp, lineHeight = 20.sp)
    val footnote = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
    val caption = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
}

/** A full-width purple button, like desktop's primary buttons. */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
    icon: ImageVector? = null,
    background: Color = Theme.colors.accent,
    foreground: Color = Theme.colors.onAccent,
) {
    val y = Theme.colors
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .scale(if (pressed) 0.98f else 1f)
            .alpha(if (pressed) 0.85f else 1f)
            .background(if (enabled) background else y.accentSoft, RoundedCornerShape(50))
            .clickable(interaction, null, enabled = enabled && !busy, role = Role.Button, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val color = if (enabled) foreground else y.accent
        if (busy) {
            CircularProgressIndicator(Modifier.size(16.dp), color = color, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        } else if (icon != null) {
            Icon(icon, null, tint = color, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = Type.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = color)
    }
}

/** A soft capsule button, for Pause and the like. */
@Composable
fun SoftButton(text: String, icon: ImageVector?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val y = Theme.colors
    Row(
        modifier
            .heightIn(min = 52.dp)
            .background(y.card, RoundedCornerShape(50))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) Icon(icon, null, tint = y.ink, modifier = Modifier.size(18.dp))
        Text(text, style = Type.subheadline.copy(fontWeight = FontWeight.Medium), color = y.ink)
    }
}

/** Equal-width choices in a soft well: the meeting's and the recording's tabs. */
@Composable
fun SegmentTabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val y = Theme.colors
    Row(
        modifier.fillMaxWidth().background(y.card, RoundedCornerShape(14.dp)).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        labels.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .background(if (on) y.float else Color.Transparent, RoundedCornerShape(11.dp))
                    .clickable(role = Role.Tab) { onSelect(i) }
                    .semantics { this.selected = on }
                    .padding(6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = Type.subheadline.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal),
                    color = if (on) y.ink else y.muted)
            }
        }
    }
}

/** A chip in a row of choices: folders on Home, the scope in Ask. */
@Composable
fun Chip(text: String, on: Boolean, onClick: () -> Unit, quiet: Boolean = false) {
    val y = Theme.colors
    Box(Modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = onClick).semantics { selected = on }, contentAlignment = Alignment.Center) {
        Text(
            text, maxLines = 1,
            style = (if (quiet) Type.footnote else Type.subheadline).copy(fontWeight = FontWeight.Medium),
            color = if (on) y.accent else if (quiet) y.muted else y.written,
            modifier = Modifier
                .background(if (on) y.accentSoft else if (quiet) Color.Transparent else y.card, RoundedCornerShape(50))
                .padding(horizontal = if (quiet) 11.dp else 13.dp, vertical = 6.dp),
        )
    }
}

/** A plain top bar: back, a title, and actions on the right. Draws below the status bar. */
@Composable
fun TopBar(title: String?, onBack: (() -> Unit)?, actions: @Composable () -> Unit = {}) {
    val y = Theme.colors
    Row(
        Modifier.fillMaxWidth().background(y.bg).statusBarsPadding().heightIn(min = 56.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = y.ink) }
        } else {
            Spacer(Modifier.width(16.dp))
        }
        Text(title ?: "", style = Type.headline, color = y.heading, modifier = Modifier.weight(1f).semantics { heading() }, maxLines = 2)
        actions()
    }
}

/** A short line at the foot for a few seconds. */
@Composable
fun Toast(text: String, modifier: Modifier = Modifier, leading: (@Composable () -> Unit)? = null) {
    val y = Theme.colors
    Row(
        modifier
            .padding(bottom = 16.dp, start = 20.dp, end = 20.dp)
            .background(y.float, RoundedCornerShape(50))
            .border(1.dp, y.line, RoundedCornerShape(50))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        leading?.invoke()
        Text(text, style = Type.footnote, color = y.ink)
    }
}

/** A small uppercase title over a group, as desktop's sidebar headings. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(), modifier = modifier.semantics { heading() },
        style = Type.caption.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp), color = Theme.colors.muted,
    )
}

/** **bold** and [links](url), as the desktop writes them; bold reads in full ink. */
fun inlineMarkdown(text: String, ink: Color, link: Color): AnnotatedString = buildAnnotatedString {
    val pattern = Regex("\\*\\*(.+?)\\*\\*|\\[([^\\]]+)]\\(([^)\\s]+)\\)")
    var at = 0
    for (m in pattern.findAll(text)) {
        append(text.substring(at, m.range.first))
        if (m.groupValues[1].isNotEmpty()) {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = ink)) { append(m.groupValues[1]) }
        } else {
            withLink(LinkAnnotation.Url(m.groupValues[3])) {
                withStyle(SpanStyle(color = link, textDecoration = TextDecoration.Underline)) { append(m.groupValues[2]) }
            }
        }
        at = m.range.last + 1
    }
    append(text.substring(at))
}

/** Renders the desktop's Markdown: headings, bullets (nested ones with a dash), numbers, tasks, bold and links. */
@Composable
fun MarkdownView(markdown: String, color: Color = Theme.colors.ink, modifier: Modifier = Modifier) {
    val y = Theme.colors
    val blocks = remember(markdown) { markdownBlocks(markdown) }
    SelectionContainer(modifier) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            blocks.forEachIndexed { i, block ->
                val top = if (i > 0 && block is MarkdownBlock.Heading) (if (block.level == 1) 18.dp else 16.dp) else 0.dp
                Box(Modifier.padding(top = top)) {
                    when (block) {
                        is MarkdownBlock.Heading -> Text(
                            inlineMarkdown(block.text, y.heading, y.accent),
                            style = when (block.level) { 1 -> Type.title2; 2 -> Type.title3; else -> Type.headline },
                            color = y.heading, modifier = Modifier.semantics { heading() },
                        )
                        is MarkdownBlock.Bullet -> Item(if (block.level == 0) "•" else "–", block.level, block.text, color)
                        is MarkdownBlock.Numbered -> Item("${block.number}.", block.level, block.text, color)
                        is MarkdownBlock.Task -> Row(Modifier.padding(start = indent(block.level)), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(if (block.done) Icons.Outlined.CheckBox else Icons.Outlined.CheckBoxOutlineBlank, null,
                                tint = y.muted, modifier = Modifier.padding(top = 3.dp).size(18.dp))
                            Text(inlineMarkdown(block.text, y.ink, y.accent), style = Type.body.copy(
                                textDecoration = if (block.done) TextDecoration.LineThrough else null), color = color)
                        }
                        is MarkdownBlock.Paragraph -> Text(inlineMarkdown(block.text, y.ink, y.accent), style = Type.body, color = color)
                        MarkdownBlock.Rule -> Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).heightIn(min = 1.dp).background(y.line))
                    }
                }
            }
        }
    }
}

/** deep nesting stops indenting at six levels, so odd input can't push text off screen */
private fun indent(level: Int) = (minOf(level, 6) * 18).dp

@Composable
private fun Item(marker: String, level: Int, text: String, color: Color) {
    val y = Theme.colors
    Row(Modifier.padding(start = indent(level)), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(marker, style = Type.body, color = y.muted, modifier = Modifier.width(16.dp))
        Text(inlineMarkdown(text, y.ink, y.accent), style = Type.body, color = color)
    }
}

/** A soft circle with an icon or two letters in it. */
@Composable
fun Tile(size: Int = 38, content: @Composable () -> Unit) {
    Box(Modifier.size(size.dp).background(Theme.colors.card, CircleShape), contentAlignment = Alignment.Center) { content() }
}
