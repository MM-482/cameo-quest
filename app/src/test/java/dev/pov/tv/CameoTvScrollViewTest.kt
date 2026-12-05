package dev.pov.tv

import android.animation.ValueAnimator
import android.app.Activity
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-mdpi")
class CameoTvScrollViewTest {
    @Test fun `a second remote move redirects the same scroll without snapping the viewport`() {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { activityController ->
            val activity = activityController.get()
            val scroll = CameoTvScrollView(activity)
            val list = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                repeat(12) { index ->
                    addView(Button(activity).apply {
                        text = "Episode ${index + 1}"
                        isFocusableInTouchMode = true
                    }, LinearLayout.LayoutParams(-1, 100))
                }
            }
            scroll.addView(list)
            val host = FrameLayout(activity)
            host.addView(scroll, FrameLayout.LayoutParams(-1, 250))
            activity.setContentView(host)
            val focus = TvFocusController(list, scroll)
            val looper = shadowOf(Looper.getMainLooper())
            looper.idle()
            host.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, 960, 540)
            assertEquals(250, scroll.height)

            assertTrue(focus.first())
            focus.moveTo(list.getChildAt(2))
            assertSame(list.getChildAt(2), list.findFocus())
            assertEquals(0, scroll.scrollY)
            val animationField = CameoTvScrollView::class.java.getDeclaredField("animation").apply { isAccessible = true }
            val firstScroll = animationField.get(scroll) as ValueAnimator
            firstScroll.currentPlayTime = 38L
            val inProgress = scroll.scrollY
            // A focused row keeps the shared gutter between it and the viewport's edge (logical pixels; this screen is 960 wide).
            val gutter = CameoTvSafeArea.FOCUS_GUTTER
            assertTrue("Expected an intermediate scroll offset, found $inProgress", inProgress in 1 until 300 + gutter - 250)

            focus.moveTo(list.getChildAt(3))
            assertSame(list.getChildAt(3), list.findFocus())
            assertEquals(inProgress, scroll.scrollY)
            val redirectedScroll = animationField.get(scroll) as ValueAnimator
            redirectedScroll.end()
            assertEquals(400 + gutter - 250, scroll.scrollY)
            scroll.setRemoteRepeating(true)
            focus.moveTo(list.getChildAt(7))
            val heldScroll = animationField.get(scroll) as ValueAnimator
            assertEquals(115L, heldScroll.duration)
            heldScroll.currentPlayTime = 35L
            val releasePosition = scroll.scrollY
            scroll.settleRemoteScroll()
            assertEquals("Release does not jump the current frame", releasePosition, scroll.scrollY)
            val settling = animationField.get(scroll) as ValueAnimator
            assertEquals(110L, settling.duration)
            settling.end()
            assertEquals(800 + gutter - 250, scroll.scrollY)
            assertSame(list.getChildAt(7), list.findFocus())
        }
    }
}
