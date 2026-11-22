package ai.gravityfield.gravity_sdk.assistant.text

/** Text format of assistant answers; anything except `markdown` is plain text. */
internal enum class AssistantMessageFormat {
    PlainText,
    Markdown;

    companion object {
        fun from(raw: String?): AssistantMessageFormat = if (raw == "markdown") Markdown else PlainText
    }
}

/** Run of text with one style; [url] is set for a clickable HTTP(S) link. */
internal data class AssistantTextSpan(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val url: String? = null,
)

internal sealed interface AssistantTextBlock {
    data class Paragraph(val spans: List<AssistantTextSpan>) : AssistantTextBlock

    data class BulletList(val items: List<List<AssistantTextSpan>>) : AssistantTextBlock

    data class OrderedList(
        val start: Int,
        val delimiter: Char,
        val items: List<List<AssistantTextSpan>>,
    ) : AssistantTextBlock
}

/**
 * Parses assistant answers. Markdown supports paragraphs, line breaks, bold, italic,
 * bullet and ordered lists and backslash escapes; headings, tables, link syntax and HTML
 * stay plain text. Absolute HTTP(S) URLs are clickable in both formats.
 */
internal object AssistantMarkdown {

    private val bulletItem = Regex("""^ {0,3}[-*+][ \t]+(.*)$""")
    private val orderedItem = Regex("""^ {0,3}(\d{1,9})([.)])[ \t]+(.*)$""")
    private val urlScheme = Regex("""(?i)https?://""")

    private const val ASCII_PUNCTUATION = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"
    private const val URL_TRAILING_PUNCTUATION = ".,:;!?*_'"

    fun parse(text: String, format: AssistantMessageFormat): List<AssistantTextBlock> {
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        return when (format) {
            AssistantMessageFormat.PlainText -> listOf(AssistantTextBlock.Paragraph(linkify(normalized)))
            AssistantMessageFormat.Markdown -> parseBlocks(normalized)
        }
    }

    /** Text for the clipboard: no markup, `•` for bullets, list numbering kept, blank line between blocks. */
    fun plainText(blocks: List<AssistantTextBlock>): String {
        return blocks.joinToString("\n\n") { block ->
            when (block) {
                is AssistantTextBlock.Paragraph -> block.spans.text()
                is AssistantTextBlock.BulletList -> block.items.joinToString("\n") { "• ${it.text()}" }
                is AssistantTextBlock.OrderedList -> block.items
                    .mapIndexed { index, item -> "${block.start + index}${block.delimiter} ${item.text()}" }
                    .joinToString("\n")
            }
        }
    }

    private fun List<AssistantTextSpan>.text() = joinToString("") { it.text }

    private fun parseBlocks(text: String): List<AssistantTextBlock> {
        val blocks = mutableListOf<AssistantTextBlock>()
        val paragraph = mutableListOf<String>()
        val listItems = mutableListOf<String>()
        var orderedStart: Int? = null
        var orderedDelimiter: Char? = null

        fun flushParagraph() {
            if (paragraph.isEmpty()) return
            blocks += AssistantTextBlock.Paragraph(parseInline(paragraph.joinToString("\n")))
            paragraph.clear()
        }

        fun flushList() {
            if (listItems.isEmpty()) return
            val items = listItems.map { parseInline(it) }
            val start = orderedStart
            val delimiter = orderedDelimiter
            blocks += if (start != null && delimiter != null) {
                AssistantTextBlock.OrderedList(start, delimiter, items)
            } else {
                AssistantTextBlock.BulletList(items)
            }
            listItems.clear()
            orderedStart = null
            orderedDelimiter = null
        }

        for (line in text.split('\n')) {
            if (line.isBlank()) {
                flushParagraph()
                flushList()
                continue
            }

            val bullet = bulletItem.matchEntire(line)
            if (bullet != null) {
                flushParagraph()
                if (orderedStart != null) flushList()
                listItems += bullet.groupValues[1].trimEnd()
                continue
            }

            val ordered = orderedItem.matchEntire(line)
            val number = ordered?.groupValues?.get(1)?.toInt()
            // As in CommonMark, only a list starting at 1 may interrupt a paragraph.
            if (ordered != null && number != null && (paragraph.isEmpty() || number == 1)) {
                flushParagraph()
                val delimiter = ordered.groupValues[2][0]
                if (orderedStart == null || orderedDelimiter != delimiter) {
                    flushList()
                    orderedStart = number
                    orderedDelimiter = delimiter
                }
                listItems += ordered.groupValues[3].trimEnd()
                continue
            }

            flushList()
            paragraph += line.trim()
        }

        flushParagraph()
        flushList()
        return blocks
    }

    private fun linkify(text: String): List<AssistantTextSpan> {
        val spans = mutableListOf<AssistantTextSpan>()
        var position = 0
        for (url in findUrls(text)) {
            if (url.first > position) spans += AssistantTextSpan(text.substring(position, url.first))
            val value = text.substring(url.first, url.last + 1)
            spans += AssistantTextSpan(value, url = value)
            position = url.last + 1
        }
        if (position < text.length) spans += AssistantTextSpan(text.substring(position))
        return spans
    }

    private fun parseInline(text: String): List<AssistantTextSpan> {
        val parser = InlineParser(text, findUrls(text))
        parser.parse(0, text.length, bold = false, italic = false)
        return parser.spans
    }

    /** Ranges of absolute HTTP(S) URLs, without trailing punctuation and unbalanced brackets. */
    private fun findUrls(text: String): List<IntRange> {
        val urls = mutableListOf<IntRange>()
        var from = 0
        while (from < text.length) {
            val match = urlScheme.find(text, from) ?: break
            val start = match.range.first
            from = match.range.last + 1
            if (start > 0 && text[start - 1].isLetterOrDigit()) continue

            var end = from
            while (end < text.length && !text[end].isWhitespace() && text[end] !in "<>\"") end++
            end = trimUrlEnd(text, start, end)

            val authority = text.substring(from, end).takeWhile { it !in "/?#" }
            if (authority.isEmpty() || !authority[0].isLetterOrDigit()) continue

            urls += start until end
            from = end
        }
        return urls
    }

    private fun trimUrlEnd(text: String, start: Int, end: Int): Int {
        var last = end
        while (last > start) {
            val char = text[last - 1]
            val unbalanced = when (char) {
                ')' -> text.count(start, last, '(') < text.count(start, last, ')')
                ']' -> text.count(start, last, '[') < text.count(start, last, ']')
                else -> false
            }
            if (char in URL_TRAILING_PUNCTUATION || unbalanced) last-- else break
        }
        return last
    }

    private fun String.count(start: Int, end: Int, char: Char): Int =
        (start until end).count { this[it] == char }

    private class InlineParser(
        private val text: String,
        private val urls: List<IntRange>,
    ) {
        val spans = mutableListOf<AssistantTextSpan>()

        fun parse(start: Int, end: Int, bold: Boolean, italic: Boolean) {
            val buffer = StringBuilder()

            fun flush() {
                if (buffer.isEmpty()) return
                append(AssistantTextSpan(buffer.toString(), bold, italic))
                buffer.clear()
            }

            var index = start
            while (index < end) {
                val url = urlAt(index)
                if (url != null && url.last < end) {
                    flush()
                    val value = text.substring(url.first, url.last + 1)
                    append(AssistantTextSpan(value, bold, italic, url = value))
                    index = url.last + 1
                    continue
                }

                val char = text[index]
                if (isEscape(index, end)) {
                    buffer.append(text[index + 1])
                    index += 2
                    continue
                }

                if (char == '*' || char == '_') {
                    val run = runLength(index, end)
                    if (run <= 3 && canOpen(index, run, end)) {
                        val close = findCloser(index + run, end, char, run)
                        if (close >= 0) {
                            flush()
                            parse(index + run, close, bold || run >= 2, italic || run != 2)
                            index = close + run
                            continue
                        }
                    }
                    buffer.append(text, index, index + run)
                    index += run
                    continue
                }

                buffer.append(char)
                index++
            }

            flush()
        }

        private fun append(span: AssistantTextSpan) {
            val previous = spans.lastOrNull()
            if (previous != null && previous.url == null && span.url == null &&
                previous.bold == span.bold && previous.italic == span.italic
            ) {
                spans[spans.lastIndex] = previous.copy(text = previous.text + span.text)
            } else {
                spans += span
            }
        }

        private fun urlAt(index: Int): IntRange? = urls.firstOrNull { it.first == index }

        private fun isEscape(index: Int, end: Int): Boolean =
            text[index] == '\\' && index + 1 < end && text[index + 1] in ASCII_PUNCTUATION

        private fun runLength(index: Int, end: Int): Int {
            var length = 0
            while (index + length < end && text[index + length] == text[index]) length++
            return length
        }

        /** Underscores inside words and article numbers never open emphasis. */
        private fun canOpen(index: Int, run: Int, end: Int): Boolean {
            val next = index + run
            if (next >= end || text[next].isWhitespace()) return false
            return text[index] != '_' || index == 0 || !text[index - 1].isLetterOrDigit()
        }

        /** Start of the closing marker; a longer run closes with its last characters, as in `**a *b***`. */
        private fun findCloser(from: Int, end: Int, char: Char, run: Int): Int {
            var index = from
            while (index < end) {
                val url = urlAt(index)
                if (url != null) {
                    index = url.last + 1
                    continue
                }
                if (isEscape(index, end)) {
                    index += 2
                    continue
                }
                if (text[index] != char) {
                    index++
                    continue
                }

                val length = runLength(index, end)
                val after = index + length
                val closes = length >= run &&
                    index > from &&
                    !text[index - 1].isWhitespace() &&
                    (char != '_' || after >= text.length || !text[after].isLetterOrDigit())
                if (closes) return after - run
                index = after
            }
            return -1
        }
    }
}
