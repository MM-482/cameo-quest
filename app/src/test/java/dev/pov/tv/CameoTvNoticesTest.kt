package dev.pov.tv

import android.app.Activity
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class CameoTvNoticesTest {
    @Test fun `notices stay in the current window and preserve the focused TV action`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val action = Button(activity).apply { text = "Keep browsing"; isFocusableInTouchMode = true }
            activity.setContentView(FrameLayout(activity).apply { addView(action, FrameLayout.LayoutParams(220, 48)) })
            shadowOf(Looper.getMainLooper()).idle()
            val decor = activity.window.decorView as ViewGroup
            assertTrue(action.requestFocus())
            assertSame("The attached hierarchy starts with the action focused", action, decor.findFocus())
            CameoTvNotices.show(activity, "Added to your library", long = false)
            shadowOf(Looper.getMainLooper()).idle()
            val notice = requireNotNull(decor.findViewWithTag<ViewGroup>(CameoTvNotices.TAG))
            assertSame(decor, notice.parent)
            assertSame("The notice preserves the actual decor focus", action, decor.findFocus())
            assertFalse(notice.isFocusable)
            assertFalse(notice.isClickable)
            assertEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, notice.descendantFocusability)
            assertEquals("Added to your library", notice.contentDescription)
            val params = notice.layoutParams as FrameLayout.LayoutParams
            assertEquals(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, params.gravity)
            assertTrue(params.bottomMargin >= 48)
            assertEquals("Added to your library", notice.findViewWithTag<TextView>("cameo-tv:notice-message").text.toString())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun `consecutive messages replace one notice and paused activities discard it`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = controller.get()
            CameoTvNotices.show(activity, "First", long = false)
            shadowOf(Looper.getMainLooper()).idle()
            val decor = activity.window.decorView as ViewGroup
            val first = requireNotNull(decor.findViewWithTag<View>(CameoTvNotices.TAG))
            CameoTvNotices.show(activity, "Second", long = true)
            shadowOf(Looper.getMainLooper()).idle()
            assertSame(first, decor.findViewWithTag<View>(CameoTvNotices.TAG))
            assertEquals("Second", first.contentDescription)
            controller.pause()
            assertNull(decor.findViewWithTag<View>(CameoTvNotices.TAG))
            CameoTvNotices.show(activity, "Late background result", long = false)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(decor.findViewWithTag<View>(CameoTvNotices.TAG))
            controller.resume()
            CameoTvNotices.show(activity, "Back in Cameo", long = false)
            shadowOf(Looper.getMainLooper()).idle()
            assertNotNull(decor.findViewWithTag<View>(CameoTvNotices.TAG))
        } finally { controller.pause().stop().destroy() }
    }
}
