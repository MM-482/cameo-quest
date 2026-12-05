package dev.pov.tv

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import dev.pov.tv.data.SourceItem
import java.util.Locale

internal class CameoTvSourceComparison(private val context: Context, theme: ThemeSpec) {
    private val ui = ConceptUi(context, theme)
    private val palette = theme.palette
    private val controls = CameoTvControlStyle(ui, palette)

    enum class Availability(val label: String, val confirmed: Boolean = false) {
        DIRECT("Direct", true), READY("Ready", true), MAY_TRANSFER("May need a transfer"),
        UNKNOWN("Check on select"), EXACT_FILE("File in transfer", true),
    }

    data class Entry(
        val key: String,
        val source: SourceItem,
        val availability: Availability,
        val sizeBytes: Long? = null,
        /** This version weighs more than the connection carried the last time a video kept pausing. */
        val mayPause: Boolean = false,
        val select: () -> Unit,
    )

    data class Specs(val quality: String, val video: String, val range: String, val audio: String, val size: String)

    fun render(body: LinearLayout, entries: List<Entry>) {
        val headings = row().apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            cell("Version", 46f)
            cell("Quality", 11f)
            cell("Video / audio", 25f)
            cell("Availability", 18f)
        }
        body.addView(headings, LinearLayout.LayoutParams(-1, ui.px(34)))
        val choices = TvChoiceList(context)
        var previous: View? = null
        for (entry in entries) {
            val specs = specs(entry)
            val technical = listOf(specs.video, specs.range, specs.audio).filter(String::isNotBlank).joinToString(" · ")
            val card = row().apply {
                id = View.generateViewId()
                tag = entry.key
                isFocusable = true
                isFocusableInTouchMode = true
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                val pausing = if (entry.mayPause) MAY_PAUSE else ""
                contentDescription = listOf(entry.source.title, specs.quality, technical, entry.availability.label, specs.size, pausing)
                    .filter(String::isNotBlank).joinToString(". ")
                background = controls.buttonSurface(12)
                cell(entry.source.title, 46f, 15, palette.text, true, maxLines = 2)
                cell(if (specs.quality == CameoSourceQuality.UNKNOWN) "Unlisted" else specs.quality, 11f, 14, palette.text)
                cell(technical.ifBlank { "Not listed" }, 25f, 13, palette.muted, maxLines = 2)
                val availability = listOf(entry.availability.label, specs.size, pausing).filter(String::isNotBlank).joinToString("\n")
                cell(availability, 18f, 13, if (entry.availability.confirmed && !entry.mayPause) controls.activeAccent else palette.muted,
                    maxLines = 3)
                setOnFocusChangeListener { view, focused -> controls.moveFocus(view, focused) }
                setOnClickListener { entry.select() }
            }
            previous?.nextFocusDownId = card.id
            card.nextFocusUpId = previous?.id ?: View.NO_ID
            choices.addView(card, LinearLayout.LayoutParams(-1, ui.px(66)).apply { bottomMargin = ui.px(8) })
            previous = card
        }
        body.addView(choices, LinearLayout.LayoutParams(-1, -2))
    }

    private fun row() = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(ui.px(13), ui.px(5), ui.px(10), ui.px(5))
    }

    private fun LinearLayout.cell(
        label: String, weight: Float, size: Int = 13, ink: Int = palette.muted, bold: Boolean = false, maxLines: Int = 1,
    ) {
        addView(ui.text(label, size, ink, bold).apply {
            this.maxLines = maxLines
            isDuplicateParentStateEnabled = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setTextColor(controls.labelColors(ink))
            setPaddingRelative(0, 0, ui.px(8), 0)
        }, LinearLayout.LayoutParams(0, -2, weight))
    }

    companion object {
        const val MAY_PAUSE = "May keep pausing"

        private fun advertised(pattern: String) =
            Regex("(?<![A-Za-z0-9])(?:$pattern)(?![A-Za-z0-9])", RegexOption.IGNORE_CASE)

        private val video = listOf(
            "AV1" to advertised("av1"), "HEVC" to advertised("hevc|[xh][. ]?265"),
            "AVC" to advertised("avc|[xh][. ]?264"), "VP9" to advertised("vp9"),
        )
        private val range = listOf(
            "Dolby Vision" to advertised("dolby[ ._-]*vision|dovi"),
            "HDR10+" to advertised("hdr10[+]|hdr10plus"),
            "HDR10" to advertised("hdr10"), "HLG" to advertised("hlg"),
            "HDR" to advertised("hdr"), "SDR" to advertised("sdr"),
        )
        private val audio = listOf(
            "Atmos" to advertised("atmos"), "TrueHD" to advertised("true[ ._-]*hd"),
            "DTS-HD MA" to advertised("dts[ ._-]*hd[ ._-]*ma|dts[ ._-]*ma"),
            "DTS:X" to advertised("dts[ :._-]*x"), "DTS" to advertised("dts"),
            "Dolby Digital Plus" to advertised("eac3|ddp|dolby[ ._-]*digital[ ._-]*plus"),
            "Dolby Digital" to advertised("ac3|dolby[ ._-]*digital"),
            "AAC" to advertised("aac"), "FLAC" to advertised("flac"),
        )
        private val advertisedBytes = Regex("(?i)(?<![A-Za-z0-9_])([0-9]+(?:[.,][0-9]{1,3})?)[ \\u00a0]*(TiB|GiB|MiB|TB|GB|MB)(?![A-Za-z0-9])")

        fun specs(entry: Entry): Specs {
            val source = entry.source
            val text = source.title + "\n" + source.detail
            fun find(options: List<Pair<String, Regex>>) = options.firstOrNull { it.second.containsMatchIn(text) }?.first.orEmpty()
            val size = entry.sizeBytes?.takeIf { it > 0 }?.let { bytes ->
                if (bytes >= 1_000_000_000) String.format(Locale.getDefault(), "%.2f GB", bytes / 1_000_000_000.0)
                else String.format(Locale.getDefault(), "%.1f MB", bytes / 1_000_000.0)
            } ?: advertisedBytes.find(text)?.let { "${it.groupValues[1]} ${it.groupValues[2]}" }.orEmpty()
            return Specs(CameoSourceQuality.label(source), find(video), find(range), find(audio), size)
        }
    }
}
