package dev.pov.tv

import android.app.Activity
import android.content.res.Configuration
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w320dp-h720dp-port-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class CameoGlassEpisodeRowTest {
    @Test fun `narrow episode leaves room for full text and separates playback from options`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val context = activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
                fontScale = 1.6f
            })
            val title = "An episode title that stays fully readable with large text"
            val detail = "Entry episode 4 · Overall episode 79 · 2024-12-01"
            var played = 0
            var opened = 0
            val art = mutableListOf<String>()
            val key = "episode:tt1234567:4:20"
            val row = cameoGlassEpisodeRow(context, MobileCameoTheme.DEEP_CURRENT, "S4 · E20", title,
                detail, "https://example.test/episode.jpg", key, { _, url -> art += url },
                play = { played++ }, more = { opened++ }) as LinearLayout
            activity.setContentView(row)
            layoutRow(row)

            val main = row.findViewWithTag<LinearLayout>(key)
            val overflow = row.getChildAt(1) as ImageButton
            val still = main.getChildAt(0) as ImageView
            val copy = main.getChildAt(1) as LinearLayout
            val titleView = copy.getChildAt(1) as TextView
            assertEquals(title, titleView.text.toString())
            assertTrue(titleView.width > 0)
            assertEquals(Int.MAX_VALUE, titleView.maxLines)
            assertNull(titleView.ellipsize)
            assertTrue(copy.right <= main.width)
            assertEquals(listOf("https://example.test/episode.jpg"), art)
            assertFalse(still.isClickable)
            assertFalse(still.isFocusable)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, still.importantForAccessibility)
            assertEquals("S4 · E20. $title. $detail", main.contentDescription)
            assertEquals(48, overflow.width)
            assertEquals(48, overflow.height)
            assertNotNull(overflow.drawable)
            assertEquals(overflow.id, main.nextFocusForwardId)

            tap(row, main.left + still.left + still.width / 2f, main.top + still.top + still.height / 2f)
            assertEquals(1, played)
            assertEquals(0, opened)
            tap(row, overflow.left + overflow.width / 2f, overflow.top + overflow.height / 2f)
            assertEquals(1, played)
            assertEquals(1, opened)
            assertTrue(main.performLongClick())
            assertEquals(2, opened)

            val upcoming = cameoGlassEpisodeRow(context, MobileCameoTheme.DEEP_CURRENT, "S4 · E21", "Next",
                "Not yet released", "", "future", { _, _ -> error("No artwork expected") },
                play = { played++ }, more = null) as LinearLayout
            assertEquals(1, upcoming.childCount)
            val upcomingMain = upcoming.findViewWithTag<View>("future")
            assertFalse(upcomingMain.isLongClickable)
            assertTrue(upcomingMain.performClick())
            assertEquals(2, played)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun layoutRow(row: View) {
        row.measure(View.MeasureSpec.makeMeasureSpec(288, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(650, View.MeasureSpec.AT_MOST))
        row.layout(0, 0, row.measuredWidth, row.measuredHeight)
    }

    private fun tap(row: View, x: Float, y: Float) {
        val start = SystemClock.uptimeMillis()
        for ((action, time) in listOf(MotionEvent.ACTION_DOWN to start, MotionEvent.ACTION_UP to start + 45)) {
            val event = MotionEvent.obtain(start, time, action, x, y, 0)
            try { assertTrue(row.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
        shadowOf(Looper.getMainLooper()).idle()
    }
}
