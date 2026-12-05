package dev.pov.tv.subtitles

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.extractor.text.SubtitleParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class Media3SubtitleParserFactoryTest {
    @Test fun embeddedDrawingCommandsNeverBecomeSubtitleText() {
        val sample = embedded("""{\an7\pos(570,48)\p3}m 574.24 48.06 l 589.60 64.55 b 600.02 99.78 606.9 134.64 607.3 135.83""")
        val padded = byteArrayOf(11, 22) + sample + byteArrayOf(33)
        val parser = Media3SubtitleParserFactory.create(embeddedFormat())
        assertTrue(cues(parser, padded, offset = 2, length = sample.size).isEmpty())
        parser.reset()
        assertEquals("The next caption", cues(parser, embedded("The next caption")).single().text.toString())
    }

    @Test fun dialogueAndSupportedPositionSurviveVectorRunsInTheSameEvent() {
        val text = """{\an7\pos(100,200)}迷う、{\p2\pbo10}m 10 2 l 100 20{\p0} Gojō, awaken!\N2 + 2 = 4"""
        val cue = cues(Media3SubtitleParserFactory.create(embeddedFormat()), embedded(text)).single()
        assertEquals("迷う、 Gojō, awaken!\n2 + 2 = 4", cue.text.toString())
        assertEquals(0.1f, cue.position, 0.0001f)
        assertEquals(0.2f, cue.line, 0.0001f)
    }

    @Test fun externalUtf16AssKeepsNumericTextAndOrdinarySignOverrides() {
        val header = "Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text"
        val removesDrawing = """Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,{\p1}m 1 2 l 3 4{\p0}\N"""
        val keepsSign = """Dialogue: 0,0:00:02.00,0:00:03.00,Default,,0,0,0,,{\pos(120,180)\pbo10\clip(m 0 0 l 10 20)}180.5 19.2"""
        val file = "\uFEFF[Script Info]\r\nPlayResX: 1000\r\nPlayResY: 1000\r\n[Events]\r\n" +
            "$header\r\n$removesDrawing\r\n$keepsSign\r\n"
        val format = Format.Builder().setSampleMimeType(MimeTypes.TEXT_SSA).build()
        val result = cues(Media3SubtitleParserFactory.create(format), file.toByteArray(Charsets.UTF_16LE))
        assertEquals(listOf("180.5 19.2"), result.map { it.text.toString() })
    }

    @Test fun ordinarySubRipStillUsesMedia3DefaultParsing() {
        val format = Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_SUBRIP).build()
        val raw = "1\n00:00:01,000 --> 00:00:02,000\nCaption remains available.\n\n"
        assertEquals("Caption remains available.", cues(Media3SubtitleParserFactory.create(format),
            raw.toByteArray()).single().text.toString())
    }

    private fun embeddedFormat() = Format.Builder().setSampleMimeType(MimeTypes.TEXT_SSA)
        .setInitializationData(listOf(
            "Format: Start, End, ReadOrder, Layer, Style, Name, MarginL, MarginR, MarginV, Effect, Text".toByteArray(),
            // Media3 checks the next line for a section marker before applying the current Script Info line.
            "[Script Info]\nPlayResX: 1000\nPlayResY: 1000\n\n[Events]\n".toByteArray(),
        )).build()

    private fun embedded(text: String) = "Dialogue: 0:00:00:00,0:00:03:00,0,0,Default,,0,0,0,,$text".toByteArray()

    private fun cues(parser: SubtitleParser, bytes: ByteArray, offset: Int = 0, length: Int = bytes.size): List<Cue> =
        buildList { parser.parse(bytes, offset, length, SubtitleParser.OutputOptions.allCues()) { addAll(it.cues) } }
}
