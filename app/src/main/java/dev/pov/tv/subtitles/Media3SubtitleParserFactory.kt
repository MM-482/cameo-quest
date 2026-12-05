package dev.pov.tv.subtitles

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Consumer
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser

/** Media3 supports text ASS cues but interprets vector paths as text after removing overrides. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal object Media3SubtitleParserFactory : SubtitleParser.Factory {
    private val defaults = DefaultSubtitleParserFactory()

    override fun supportsFormat(format: Format) = defaults.supportsFormat(format)

    override fun getCueReplacementBehavior(format: Format) = defaults.getCueReplacementBehavior(format)

    override fun create(format: Format): SubtitleParser {
        val parser = defaults.create(format)
        return if (format.sampleMimeType == MimeTypes.TEXT_SSA) DrawingSafeAssParser(parser, format) else parser
    }

    private class DrawingSafeAssParser(
        private val delegate: SubtitleParser,
        format: Format,
    ) : SubtitleParser {
        private val embeddedFormat = format.initializationData.firstOrNull()?.toString(Charsets.UTF_8)?.let(EventFormat::read)

        override fun getCueReplacementBehavior() = delegate.cueReplacementBehavior
        override fun reset() = delegate.reset()

        override fun parse(
            data: ByteArray,
            offset: Int,
            length: Int,
            outputOptions: SubtitleParser.OutputOptions,
            output: Consumer<CuesWithTiming>,
        ) {
            val encoding = when {
                length >= 2 && data[offset] == 0xff.toByte() && data[offset + 1] == 0xfe.toByte() -> Charsets.UTF_16LE
                length >= 2 && data[offset] == 0xfe.toByte() && data[offset + 1] == 0xff.toByte() -> Charsets.UTF_16BE
                else -> Charsets.UTF_8
            }
            val text = String(data, offset, length, encoding)
            val cleaned = if ("\\p" in text) cleanEvents(text) else null
            if (cleaned == null) delegate.parse(data, offset, length, outputOptions, output)
            else delegate.parse(cleaned.toByteArray(encoding), outputOptions, output)
        }

        private fun cleanEvents(script: String): String? {
            var eventFormat = embeddedFormat
            var inEvents = embeddedFormat != null
            var changed = false
            val rewritten = buildString(script.length) {
                if (script.startsWith('\uFEFF')) append('\uFEFF')
                for (line in script.removePrefix("\uFEFF").lineSequence()) {
                    when {
                        line.startsWith("[") -> inEvents = line.equals("[Events]", ignoreCase = true)
                        inEvents && line.startsWith("Format:") -> eventFormat = EventFormat.read(line)
                    }
                    val range = if (inEvents && line.startsWith("Dialogue:") && "\\p" in line) {
                        eventFormat?.textRange(line)
                    } else null
                    if (range == null) appendLine(line)
                    else {
                        val cleaned = cleanDrawingRuns(line.substring(range))
                        if (cleaned == null) appendLine(line)
                        else {
                            changed = true
                            if (!cleaned.hasText) continue
                            append(line, 0, range.first)
                            append(cleaned.text)
                            appendLine(line.substring(range.last + 1))
                        }
                    }
                }
            }
            return rewritten.takeIf { changed }
        }
    }

    private data class EventFormat(val textIndex: Int, val textIsLast: Boolean) {
        fun textRange(line: String): IntRange? {
            var start = "Dialogue:".length
            repeat(textIndex) {
                val separator = line.indexOf(',', start)
                if (separator < 0) return null
                start = separator + 1
            }
            val end = if (textIsLast) line.length else line.indexOf(',', start)
            return if (end > start) start until end else null
        }

        companion object {
            fun read(line: String): EventFormat? {
                if (!line.startsWith("Format:")) return null
                val fields = line.substringAfter(':').split(',').map(String::trim)
                val index = fields.indexOfFirst { it.equals("Text", ignoreCase = true) }
                return if (index >= 0) EventFormat(index, index == fields.lastIndex) else null
            }
        }
    }

    private data class CleanedText(val text: String, val hasText: Boolean)

    private val whitespaceEscapes = Regex("""\\[Nnh]""")

    private fun cleanDrawingRuns(text: String): CleanedText? {
        var drawing = false
        var changed = false
        var hasText = false
        var cursor = 0
        val result = StringBuilder(text.length)
        fun appendText(end: Int) {
            if (end <= cursor) return
            if (drawing) changed = true
            else {
                result.append(text, cursor, end)
                if (!hasText) hasText = whitespaceEscapes.replace(text.substring(cursor, end), "").isNotBlank()
            }
        }
        while (cursor < text.length) {
            val open = text.indexOf('{', cursor)
            val close = if (open >= 0) text.indexOf('}', open + 1) else -1
            if (close < 0) break
            appendText(open)
            drawing = drawingMode(text, open + 1, close, drawing)
            result.append(text, open, close + 1)
            cursor = close + 1
        }
        appendText(text.length)
        return if (changed) CleanedText(result.toString(), hasText) else null
    }

    private fun drawingMode(script: String, start: Int, end: Int, initial: Boolean): Boolean {
        var drawing = initial
        var depth = 0
        for (index in start until end) {
            when (script[index]) {
                '(' -> depth++
                ')' -> if (depth > 0) depth--
                '\\' -> if (depth == 0 && index + 1 < end && script[index + 1] == 'p') {
                    var cursor = index + 2
                    while (cursor < end && script[cursor].isWhitespace()) cursor++
                    val negative = cursor < end && script[cursor] == '-'
                    if (cursor < end && (negative || script[cursor] == '+')) cursor++
                    val firstDigit = cursor
                    var positive = false
                    while (cursor < end && script[cursor] in '0'..'9') {
                        positive = positive || script[cursor] != '0'
                        cursor++
                    }
                    // A numeric argument identifies \p; \pos and \pbo are unrelated tags.
                    if (cursor > firstDigit) drawing = positive && !negative
                }
            }
        }
        return drawing
    }
}
