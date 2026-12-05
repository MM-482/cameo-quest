package dev.pov.tv

import android.view.View
import android.widget.TextView
import dev.pov.tv.data.SourceItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w320dp-h640dp-port-mdpi")
class CameoPlaybackChoiceListTest {
    @Test fun `glass sources retain full metadata, order and distinct callbacks on a narrow phone`() {
        val theme = MobileCameoTheme.MIDNIGHT_PREMIERE
        val choices = CameoPlaybackChoiceList(RuntimeEnvironment.getApplication(), theme.palette, theme)
        val selected = mutableListOf<Int>()
        repeat(70) { index ->
            val source = SourceItem(
                "Version ${index + 1} · Film.Extended.Directors.Cut.2160p.HEVC.Multilingual.Audio.mkv\nExtended international cut",
                "Fixture",
                detail = "Alternate edition · 25.32 GB\nTest metadata stays readable in the source list",
            )
            choices.addSource("fixture:$index", source, "TRANSFER MAY BE NEEDED · Fixture", confirmed = false) {
                selected += index
            }
        }
        val list = choices.view
        list.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        list.layout(0, 0, list.measuredWidth, list.measuredHeight)
        assertEquals(70, list.childCount)
        val ids = (0 until list.childCount).map { list.getChildAt(it).id }
        assertEquals(70, ids.distinct().size)
        for (index in ids.indices) {
            val row = list.getChildAt(index)
            assertEquals("fixture:$index", row.tag)
            assertEquals(ids.getOrNull(index + 1) ?: View.NO_ID, row.nextFocusDownId)
            assertEquals(ids.getOrNull(index - 1) ?: View.NO_ID, row.nextFocusUpId)
            assertTrue(row.height >= 48)
            assertFalse(row.isFocusableInTouchMode)
            val description = row.contentDescription.toString()
            assertTrue(description.startsWith("4K. TRANSFER MAY BE NEEDED"))
            assertTrue(description.endsWith("Test metadata stays readable in the source list"))
        }
        val card = list.getChildAt(0)
        val title = card.findViewWithTag<TextView>("mobile:playback-choice-title")
        val detail = card.findViewWithTag<TextView>("mobile:playback-choice-detail")
        assertTrue(title.lineCount > 1)
        assertTrue(detail.lineCount > 1)
        assertEquals(title.text.length, title.layout.getLineEnd(title.lineCount - 1))
        assertEquals(detail.text.length, detail.layout.getLineEnd(detail.lineCount - 1))
        list.getChildAt(35).performClick()
        list.getChildAt(69).performClick()
        assertEquals(listOf(35, 69), selected)
    }

    @Test fun `glass files distinguish advertised resolution and leave legacy TV rows intact`() {
        val context = RuntimeEnvironment.getApplication()
        val theme = MobileCameoTheme.DEEP_CURRENT
        val choices = CameoPlaybackChoiceList(context, theme.palette, theme)
        var selected: String? = null
        choices.addFile("file:one", "Film.1080p.mkv", "2.00 GB") { selected = "one" }
        choices.addFile("file:two", "Different cut.mkv", "4.00 GB") { selected = "two" }
        assertEquals("1080p. Film.1080p.mkv. 2.00 GB", choices.view.getChildAt(0).contentDescription)
        assertEquals("Different cut.mkv. 4.00 GB", choices.view.getChildAt(1).contentDescription)
        choices.view.getChildAt(1).performClick()
        assertEquals("two", selected)

        val legacy = CameoPlaybackChoiceList(context, theme.palette, null)
        legacy.addFile("file:one", "Film.1080p.mkv", "2.00 GB") {}
        val row = legacy.view.getChildAt(0) as TvChoiceRow
        assertEquals("Film.1080p.mkv. 2.00 GB", row.contentDescription)
        assertEquals(row.cardHeight, row.layoutParams.height)
        assertSame(legacy.view, row.parent)
    }
}
