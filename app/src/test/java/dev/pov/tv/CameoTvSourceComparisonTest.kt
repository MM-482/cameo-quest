package dev.pov.tv

import android.app.Activity
import android.view.View
import android.widget.LinearLayout
import dev.pov.tv.data.SourceItem
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-television-mdpi")
class CameoTvSourceComparisonTest {
    @Test fun `comparison reports only technical details explicitly available for the version`() {
        val advertised = CameoTvSourceComparison.Entry("known",
            SourceItem("Film.2160p.x265.HDR10+.TrueHD.mkv", "Provider", detail = "2.34 GiB"),
            CameoTvSourceComparison.Availability.READY) {}
        assertEquals(CameoTvSourceComparison.Specs("4K", "HEVC", "HDR10+", "TrueHD", "2.34 GiB"),
            CameoTvSourceComparison.specs(advertised))

        val opaque = CameoTvSourceComparison.Entry("unknown",
            SourceItem("Film.mkv", "4K Dolby Vision provider", directUrl = "https://example.invalid/1080p-av1"),
            CameoTvSourceComparison.Availability.UNKNOWN) {}
        assertEquals(CameoTvSourceComparison.Specs(CameoSourceQuality.UNKNOWN, "", "", "", ""),
            CameoTvSourceComparison.specs(opaque))
    }

    @Test fun `comparison exposes versions beyond the default list and selecting a row opens that exact version`() {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { owner ->
            val activity = owner.get()
            val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            activity.setContentView(body)
            var selected = -1
            val entries = (0..74).map { index ->
                CameoTvSourceComparison.Entry("version:$index", SourceItem("Edition $index · 1080p · AVC", "Fixture"),
                    CameoTvSourceComparison.Availability.DIRECT) { selected = index }
            }
            CameoTvSourceComparison(activity, ThemeSpec.CAMEO_GLASS).render(body, entries)
            val first = requireNotNull(body.findViewWithTag<View>("version:0"))
            assertEquals((body.findViewWithTag<View>("version:1")).id, first.nextFocusDownId)
            val beyondDefault = requireNotNull(body.findViewWithTag<View>("version:74"))
            assertTrue(beyondDefault.contentDescription.contains("Direct"))
            assertTrue(beyondDefault.performClick())
            assertEquals(74, selected)
        }
    }

    @Test fun `a version too heavy for the connection says that it may keep pausing`() {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { owner ->
            val activity = owner.get()
            val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            activity.setContentView(body)
            val entries = listOf(
                CameoTvSourceComparison.Entry("heavy", SourceItem("Film 2160p REMUX", "Fixture", detail = "58.2 GB"),
                    CameoTvSourceComparison.Availability.READY, mayPause = true) {},
                CameoTvSourceComparison.Entry("light", SourceItem("Film 2160p WEB-DL", "Fixture", detail = "18 GB"),
                    CameoTvSourceComparison.Availability.READY) {})
            CameoTvSourceComparison(activity, ThemeSpec.CAMEO_GLASS).render(body, entries)
            assertTrue(body.findViewWithTag<View>("heavy").contentDescription.contains(CameoTvSourceComparison.MAY_PAUSE))
            assertFalse(body.findViewWithTag<View>("light").contentDescription.contains(CameoTvSourceComparison.MAY_PAUSE))
        }
    }
}
