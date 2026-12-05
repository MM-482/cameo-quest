package dev.pov.tv

import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.drawable.Animatable
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.ProgressBar
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class CameoTvProgressTest {
    @Test fun `Cameo spinner does not take focus and stops on hide and detach`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val host = FrameLayout(activity)
            val spinner = ProgressBar(activity).apply { useCameoTvProgress(0xFFF5F5F7.toInt()) }
            host.addView(spinner, FrameLayout.LayoutParams(32, 32))
            activity.setContentView(host)
            shadowOf(Looper.getMainLooper()).idle()
            host.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, 960, 540)
            host.dispatchWindowVisibilityChanged(View.VISIBLE)
            val arc = spinner.indeterminateDrawable
            assertTrue(arc is Animatable)
            assertNull(spinner.background)
            assertFalse(spinner.isFocusable)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, spinner.importantForAccessibility)
            assertTrue(spinner.isAttachedToWindow)
            assertTrue(spinner.isShown)
            assertSame(spinner, arc.callback)
            // Installing a ProgressBar drawable before attachment initially hides it.
            // Establish its first visible frame before testing Animatable semantics.
            arc.setVisible(true, false)
            (arc as Animatable).start()
            assertTrue(arc.isVisible)
            arc.setVisible(false, false)
            assertFalse(arc.isRunning)
            arc.setVisible(true, false)
            assertTrue(arc.isVisible)
            host.removeView(spinner)
            assertFalse(arc.isRunning)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun `reapplying a spinner theme stops the previous drawable`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val spinner = ProgressBar(activity)
            activity.setContentView(spinner)
            spinner.useCameoTvProgress(0xFFF5F5F7.toInt())
            val previous = spinner.indeterminateDrawable as Animatable
            previous.start()
            spinner.useCameoTvProgress(0xFFD8B878.toInt())
            assertNotSame(previous, spinner.indeterminateDrawable)
            assertFalse(previous.isRunning)
            (spinner.indeterminateDrawable as Animatable).stop()
        } finally { controller.pause().stop().destroy() }
    }
}
