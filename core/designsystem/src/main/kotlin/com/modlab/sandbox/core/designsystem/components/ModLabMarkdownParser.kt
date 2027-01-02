package com.modlab.sandbox.core.designsystem.components

internal enum class MarkdownAlertType(val tag: String, val label: String) {
    NOTE("NOTE", "提示"),
    TIP("TIP", "技巧"),
    IMPORTANT("IMPORTANT", "重要"),
    WARNING("WARNING", "注意"),
    CAUTION("CAUTION", "警告"),
    ;

    companion object {
        fun fromTag(tag: String): MarkdownAlertType? = entries.firstOrNull { it.tag.equals(tag, ignoreCase = true) }
    }
}

internal sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock

    data class Alert(val type: MarkdownAlertType, val lines: List<String>) : MarkdownBlock

    data class BlockQuote(val lines: List<String>) : MarkdownBlock

    data class BulletItem(val indentLevel: Int, val text: String) : MarkdownBlock

    data class OrderedItem(val number: String, val indentLevel: Int, val text: String) : MarkdownBlock

    data object Divider : MarkdownBlock

    data class Paragraph(val text: String) : MarkdownBlock
}

internal sealed interface MarkdownInlineToken {
    data class Plain(val text: String) : MarkdownInlineToken

    data class Bold(val text: String) : MarkdownInlineToken

    data class Italic(val text: String) : MarkdownInlineToken

    data class Code(val text: String) : MarkdownInlineToken

    data class Link(val label: String, val url: String) : MarkdownInlineToken
}

/**
 * Pure-JVM lightweight Markdown block and inline tokenizer tailored for GitHub Release notes
 * and `CHANGELOG.md` entries (headings, alerts, blockquotes, lists, dividers, and inline spans).
 */
internal object ModLabMarkdownParser {
    private val HEADING_REGEX = Regex("""^(#{1,6})\s+(.*)$""")
    private val DIVIDER_REGEX = Regex("""^(\s*([-*_])\s*){3,}$""")
    private val ALERT_REGEX = Regex("""^\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)]\s*(.*)$""", RegexOption.IGNORE_CASE)
    private val BULLET_REGEX = Regex("""^(\s*)[-*+]\s+(.*)$""")
    private val ORDERED_REGEX = Regex("""^(\s*)(\d+)\.\s+(.*)$""")

    fun parseBlocks(markdown: String): List<MarkdownBlock> {
        val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val blocks = mutableListOf<MarkdownBlock>()
        var index = 0
        while (index < lines.size) {
            val line = lines[index]
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> index++

                trimmed.startsWith('>') -> {
                    val (quoteBlock, nextIndex) = readQuoteBlock(lines, index)
                    blocks += quoteBlock
                    index = nextIndex
                }

                DIVIDER_REGEX.matches(trimmed) -> {
                    blocks += MarkdownBlock.Divider
                    index++
                }

                else -> {
                    val (singleBlock, nextIndex) = parseNonQuoteBlock(lines, index)
                    blocks += singleBlock
                    index = nextIndex
                }
            }
        }
        return blocks
    }

    fun parseInline(text: String): List<MarkdownInlineToken> {
        val tokens = mutableListOf<MarkdownInlineToken>()
        val plainBuffer = StringBuilder()
        var index = 0
        while (index < text.length) {
            val match = matchInlineAt(text, index)
            if (match != null) {
                if (plainBuffer.isNotEmpty()) {
                    tokens += MarkdownInlineToken.Plain(plainBuffer.toString())
                    plainBuffer.clear()
                }
                tokens += match.token
                index = match.nextIndex
            } else {
                plainBuffer.append(text[index])
                index++
            }
        }
        if (plainBuffer.isNotEmpty()) {
            tokens += MarkdownInlineToken.Plain(plainBuffer.toString())
        }
        return tokens
    }

    private fun readQuoteBlock(lines: List<String>, startIndex: Int): Pair<MarkdownBlock, Int> {
        val rawLines = mutableListOf<String>()
        var index = startIndex
        while (index < lines.size && lines[index].trimStart().startsWith('>')) {
            val stripped = lines[index].trimStart().removePrefix(">").let {
                if (it.startsWith(' ')) it.substring(1) else it
            }
            rawLines += stripped.trimEnd()
            index++
        }
        val firstLine = rawLines.firstOrNull()?.trim().orEmpty()
        val alertMatch = ALERT_REGEX.matchEntire(firstLine)
        if (alertMatch != null) {
            val alertType = MarkdownAlertType.fromTag(alertMatch.groupValues[1]) ?: MarkdownAlertType.NOTE
            val inlineTail = alertMatch.groupValues[2].trim()
            val bodyLines = buildList {
                if (inlineTail.isNotEmpty()) add(inlineTail)
                addAll(rawLines.drop(1).dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() })
            }
            return MarkdownBlock.Alert(type = alertType, lines = bodyLines) to index
        }
        val cleanLines = rawLines.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
        return MarkdownBlock.BlockQuote(lines = cleanLines) to index
    }

    private fun parseNonQuoteBlock(lines: List<String>, startIndex: Int): Pair<MarkdownBlock, Int> {
        val line = lines[startIndex]
        val heading = HEADING_REGEX.matchEntire(line.trim())
        val bullet = BULLET_REGEX.matchEntire(line)
        val ordered = ORDERED_REGEX.matchEntire(line)
        return when {
            heading != null -> MarkdownBlock.Heading(
                level = heading.groupValues[1].length,
                text = heading.groupValues[2].trim(),
            ) to (startIndex + 1)

            bullet != null -> MarkdownBlock.BulletItem(
                indentLevel = computeIndentLevel(bullet.groupValues[1]),
                text = bullet.groupValues[2].trim(),
            ) to (startIndex + 1)

            ordered != null -> MarkdownBlock.OrderedItem(
                number = ordered.groupValues[2],
                indentLevel = computeIndentLevel(ordered.groupValues[1]),
                text = ordered.groupValues[3].trim(),
            ) to (startIndex + 1)

            else -> readParagraph(lines, startIndex)
        }
    }

    private fun readParagraph(lines: List<String>, startIndex: Int): Pair<MarkdownBlock.Paragraph, Int> {
        val buffer = mutableListOf(lines[startIndex].trim())
        var index = startIndex + 1
        while (index < lines.size) {
            val candidate = lines[index]
            val trimmed = candidate.trim()
            if (trimmed.isEmpty() || startsSpecialBlock(candidate, trimmed)) break
            buffer += trimmed
            index++
        }
        return MarkdownBlock.Paragraph(buffer.joinToString(" ")) to index
    }

    private fun startsSpecialBlock(rawLine: String, trimmed: String): Boolean = trimmed.startsWith('>') ||
        DIVIDER_REGEX.matches(trimmed) ||
        HEADING_REGEX.matches(trimmed) ||
        BULLET_REGEX.matches(rawLine) ||
        ORDERED_REGEX.matches(rawLine)

    private fun computeIndentLevel(whitespace: String): Int {
        val spaces = whitespace.sumOf { ch -> if (ch == '\t') 2 else 1 }
        return (spaces / 2).coerceAtMost(MAX_INDENT_LEVEL)
    }

    private fun matchInlineAt(text: String, index: Int): InlineMatch? = when (text[index]) {
        '`' -> matchDelimited(text, index, "`") { MarkdownInlineToken.Code(it) }

        '*' -> if (text.startsWith("**", index)) {
            matchDelimited(text, index, "**") { MarkdownInlineToken.Bold(it) }
        } else {
            matchSingleItalic(text, index)
        }

        '[' -> matchLink(text, index)

        else -> null
    }

    private fun matchDelimited(
        text: String,
        start: Int,
        delimiter: String,
        factory: (String) -> MarkdownInlineToken,
    ): InlineMatch? {
        val contentStart = start + delimiter.length
        val closeIndex = text.indexOf(delimiter, startIndex = contentStart)
        if (closeIndex <= contentStart) return null
        return InlineMatch(
            token = factory(text.substring(contentStart, closeIndex)),
            nextIndex = closeIndex + delimiter.length,
        )
    }

    private fun matchSingleItalic(text: String, start: Int): InlineMatch? {
        val contentStart = start + 1
        val closeIndex = text.indexOf('*', startIndex = contentStart)
        if (closeIndex <= contentStart) return null
        val content = text.substring(contentStart, closeIndex)
        if (content.startsWith(' ') || content.endsWith(' ')) return null
        return InlineMatch(
            token = MarkdownInlineToken.Italic(content),
            nextIndex = closeIndex + 1,
        )
    }

    private fun matchLink(text: String, start: Int): InlineMatch? {
        val labelEnd = text.indexOf("](", startIndex = start + 1)
        val urlStart = if (labelEnd > start + 1) labelEnd + 2 else -1
        val urlEnd = if (urlStart > 0) text.indexOf(')', startIndex = urlStart) else -1
        if (urlStart <= 0 || urlEnd <= urlStart) return null
        val url = text.substring(urlStart, urlEnd).trim()
        if (url.isEmpty() || url.contains(' ')) return null
        return InlineMatch(
            token = MarkdownInlineToken.Link(label = text.substring(start + 1, labelEnd), url = url),
            nextIndex = urlEnd + 1,
        )
    }

    private data class InlineMatch(val token: MarkdownInlineToken, val nextIndex: Int)

    private const val MAX_INDENT_LEVEL = 4
}
