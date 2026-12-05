package dev.pov.tv

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.pov.tv.data.MediaItemData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w320dp-h640dp-port-mdpi")
class CameoGlassDetailRendererTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test fun `compact series tabs expose related titles and title actions separately`() {
        val body = column()
        val episodes = column()
        val related = column()
        val options = column()
        var playbackOpens = 0
        CameoGlassDetailRenderer(context, MobileCameoTheme.DEEP_CURRENT).render(
            body, MediaItemData("tt10200304", "series", "The Mountain Archive"), false,
            { _, _ -> }, {}, {}, { playbackOpens++ }, episodes, options,
            relatedSection = related, metadataItems = listOf("Series / season", "2026"),
        )
        body.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        body.layout(0, 0, body.measuredWidth, body.measuredHeight)

        val episodeTab = body.control("Episodes")
        val relatedTab = body.control("Related titles")
        val optionsTab = body.control("Title options")
        for (tab in listOf(episodeTab, relatedTab, optionsTab)) {
            assertTrue(tab.height >= 48)
            assertTrue(tab.width >= 48)
        }
        assertTrue(episodeTab.isSelected)
        assertEquals(View.VISIBLE, episodes.visibility)
        assertEquals(View.GONE, related.visibility)
        relatedTab.performClick()
        assertTrue(relatedTab.isSelected)
        assertEquals(View.GONE, episodes.visibility)
        assertEquals(View.VISIBLE, related.visibility)
        optionsTab.performClick()
        assertTrue(optionsTab.isSelected)
        assertEquals(View.GONE, related.visibility)
        assertEquals(View.VISIBLE, options.visibility)
        body.control("Start watching").performClick()
        assertEquals(1, playbackOpens)
    }

    @Test fun `related anime movie has no episodes tab`() {
        val body = column()
        val related = column()
        val options = column()
        CameoGlassDetailRenderer(context, MobileCameoTheme.VELVET_HOUSE).render(
            body, MediaItemData("tt10200305", "movie", "The Mountain Archive Film"), false,
            { _, _ -> }, {}, {}, null, null, options, relatedSection = related,
            metadataItems = listOf("Anime movie", "2026"),
        )

        assertNull(body.descendants().firstOrNull { it.contentDescription == "Episodes" })
        assertTrue(body.control("Related titles").isSelected)
        assertEquals(View.VISIBLE, related.visibility)
        body.control("Title options").performClick()
        assertEquals(View.GONE, related.visibility)
        assertEquals(View.VISIBLE, options.visibility)
    }

    @Test fun `rebuilding a title keeps the selected panel and expanded synopsis for that visit`() {
        val state = CameoGlassDetailState()
        val item = MediaItemData("tt10200304", "series", "The Mountain Archive",
            description = "Two archivists follow a lost expedition deep into the mountains. ".repeat(12))
        fun render(visit: CameoGlassDetailState, watchlisted: Boolean): LinearLayout {
            val body = column()
            val renderer = CameoGlassDetailRenderer(context, MobileCameoTheme.MIDNIGHT_PREMIERE)
            renderer.render(body, item, watchlisted, { _, _ -> }, {}, {}, null, column(), column(),
                relatedSection = column(), state = visit)
            body.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            body.layout(0, 0, body.measuredWidth, body.measuredHeight)
            assertEquals(renderer.heroHeightPx(), body.getChildAt(0).height)
            return body
        }

        val first = render(state, watchlisted = false)
        first.control("Related titles").performClick()
        val toggleTag = "mobile:glass-detail-synopsis-toggle"
        first.findViewWithTag<TextView>(toggleTag).performClick()
        assertEquals(CameoGlassDetailSection.RELATED, state.section)
        assertTrue(state.synopsisExpanded)

        val rebuilt = render(state, watchlisted = true)
        assertTrue(rebuilt.findViewWithTag<View>("mobile:glass-detail-tab:related").isSelected)
        assertEquals("Show less", rebuilt.findViewWithTag<TextView>(toggleTag).text.toString())

        val newVisit = render(CameoGlassDetailState(), watchlisted = false)
        assertTrue(newVisit.control("Episodes").isSelected)
        assertEquals("Read more", newVisit.findViewWithTag<TextView>(toggleTag).text.toString())
    }

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    private fun View.control(description: String): View = descendants().single { it.contentDescription == description }

    private fun View.descendants(): Sequence<View> = sequence {
        val view = this@descendants
        yield(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) yieldAll(view.getChildAt(index).descendants())
        }
    }
}
