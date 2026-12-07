package net.euraika.notetaker.kit.text

/**
 * One block of the Markdown the desktop writes summaries and My notes in. Inline marks (bold, links) are left in
 * `text` for the view to render; only the block shapes the desktop editor makes are recognised.
 */
sealed class MarkdownBlock {
    /** level 1–3 (deeper headings read as 3) */
    data class Heading(val level: Int, val text: String) : MarkdownBlock()
    data class Bullet(val level: Int, val text: String) : MarkdownBlock()
    data class Numbered(val number: Int, val level: Int, val text: String) : MarkdownBlock()
    data class Task(val done: Boolean, val level: Int, val text: String) : MarkdownBlock()
    data class Paragraph(val text: String) : MarkdownBlock()
    data object Rule : MarkdownBlock()
}

/** Swift's CharacterSet.newlines, each one a line break of its own. */
private val NEWLINES = Regex("[\n\u000B\u000C\r\u0085  ]")

fun markdownBlocks(markdown: String): List<MarkdownBlock> {
    val blocks = ArrayList<MarkdownBlock>()
    val paragraph = ArrayList<String>()
    fun flush() {
        if (paragraph.isNotEmpty()) {
            blocks.add(MarkdownBlock.Paragraph(paragraph.joinToString("\n")))
            paragraph.clear()
        }
    }
    for (raw in markdown.split(NEWLINES)) {
        val line = raw.trimSpaces()
        if (line.isEmpty()) { flush(); continue }
        val block = block(line, indentLevel(raw))
        if (block != null) {
            flush()
            blocks.add(block)
        } else {
            paragraph.add(line)
        }
    }
    flush()
    return blocks
}

/** Two spaces or one tab per level. */
private fun indentLevel(raw: String): Int {
    var spaces = 0
    for (c in raw) {
        if (c == ' ') spaces += 1 else if (c == '\t') spaces += 2 else break
    }
    return spaces / 2
}

private fun block(line: String, level: Int): MarkdownBlock? {
    if (line.length >= 3 && line.all { it == '-' || it == '*' || it == '_' } && line.toSet().size == 1) return MarkdownBlock.Rule
    val hashes = line.indexOfFirst { it != '#' }
    if (hashes > 0 && line[hashes] == ' ' && hashes <= 6) {
        return MarkdownBlock.Heading(minOf(hashes, 3), line.substring(hashes).trimSpaces())
    }
    if (line.length >= 2 && line[0] in "-*+" && line[1] == ' ') {
        val rest = line.substring(2).trimSpaces()
        for ((mark, done) in listOf("[ ] " to false, "[x] " to true, "[X] " to true)) {
            if (rest.startsWith(mark)) return MarkdownBlock.Task(done, level, rest.substring(mark.length).trimSpaces())
        }
        return MarkdownBlock.Bullet(level, rest)
    }
    val digits = line.takeWhile { it.isDigit() }
    val number = if (digits.isNotEmpty() && digits.length <= 9) digits.toIntOrNull() else null
    if (number != null) {
        val rest = line.substring(digits.length)
        if (rest.length >= 2 && rest[0] in ".)" && rest[1] == ' ') {
            return MarkdownBlock.Numbered(number, level, rest.substring(2).trimSpaces())
        }
    }
    return null
}

/** Swift's trimmingCharacters(in: .whitespaces): spaces and tabs, not line breaks. */
internal fun String.trimSpaces(): String = trim { it == '\t' || Character.getType(it) == Character.SPACE_SEPARATOR.toInt() }
