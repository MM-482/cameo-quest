package dev.pov.tv

import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class CameoTvPosterDepthTest {
    @Test fun `focused poster perspective stays inside its measured gutter and resets for reuse`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val slot = FrameLayout(activity).apply { setPadding(6, 6, 6, 6) }
            val image = FrameLayout(activity).apply {
                background = GradientDrawable().apply { setColor(0xFF202020.toInt()); cornerRadius = 10f }
                clipToOutline = true
            }
            slot.addView(image, FrameLayout.LayoutParams(-1, -1))
            activity.setContentView(slot)
            val depth = CameoTvPosterDepth(image, 10)
            val highlight = checkNotNull(image.foreground)
            slot.measure(View.MeasureSpec.makeMeasureSpec(172, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(252, View.MeasureSpec.EXACTLY))
            slot.layout(0, 0, 172, 252)
            val sample = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            highlight.setBounds(0, 0, sample.width, sample.height)
            depth.focus(true, animate = false)
            assertSame(highlight, image.foreground)
            assertFalse(image.isLayoutRequested)
            highlight.draw(Canvas(sample))
            assertTrue(Color.alpha(sample.getPixel(16, 1)) > 0)
            assertEquals(1f, slot.scaleX, .001f)
            assertEquals(1f, slot.scaleY, .001f)
            if (ValueAnimator.areAnimatorsEnabled()) {
                val corners = floatArrayOf(0f, 0f, image.width.toFloat(), 0f, image.width.toFloat(), image.height.toFloat(), 0f, image.height.toFloat())
                Matrix(image.matrix).mapPoints(corners)
                for (index in corners.indices step 2) {
                    assertTrue(corners[index] + image.left >= 0f)
                    assertTrue(corners[index] + image.left <= slot.width)
                    assertTrue(corners[index + 1] + image.top >= 0f)
                    assertTrue(corners[index + 1] + image.top <= slot.height)
                }
            }
            depth.reset()
            assertSame(highlight, image.foreground)
            assertFalse(image.isLayoutRequested)
            sample.eraseColor(Color.TRANSPARENT)
            highlight.draw(Canvas(sample))
            assertEquals(Color.TRANSPARENT, sample.getPixel(16, 1))
            assertEquals(1f, image.scaleX, .001f)
            assertEquals(0f, image.rotationX, .001f)
            assertEquals(0f, image.rotationY, .001f)
            assertEquals(0f, image.translationZ, .001f)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun `light sweeps across a poster once each time it gains focus`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val slot = FrameLayout(activity).apply { setPadding(6, 6, 6, 6) }
            val image = FrameLayout(activity).apply {
                background = GradientDrawable().apply { setColor(0xFF202020.toInt()); cornerRadius = 10f }
                clipToOutline = true
            }
            slot.addView(image, FrameLayout.LayoutParams(-1, -1))
            activity.setContentView(slot)
            shadowOf(Looper.getMainLooper()).idle()
            val depth = CameoTvPosterDepth(image, 10)
            val highlight = checkNotNull(image.foreground)
            slot.measure(View.MeasureSpec.makeMeasureSpec(172, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(252, View.MeasureSpec.EXACTLY))
            slot.layout(0, 0, 172, 252)
            assertTrue(image.isAttachedToWindow && image.isLaidOut)
            val sample = Bitmap.createBitmap(60, 90, Bitmap.Config.ARGB_8888)
            highlight.setBounds(0, 0, sample.width, sample.height)
            fun centreLight(): Int {
                // The view sets its foreground to its own size whenever it draws; measure on the sample's size.
                highlight.setBounds(0, 0, sample.width, sample.height)
                sample.eraseColor(Color.TRANSPARENT)
                highlight.draw(Canvas(sample))
                return Color.alpha(sample.getPixel(30, 45))
            }
            depth.focus(true, animate = false)
            val resting = centreLight()
            assertFalse("an instant focus change does not sweep", depth.sweepRunning)
            // The band lights the middle halfway along its path and is off the image at both ends.
            depth.paintSweepAt(.5f)
            val middle = centreLight()
            assertTrue("the band brightens the middle of the poster: $middle, $resting at rest", middle >= resting + 0x30)
            for (end in floatArrayOf(0f, 1f)) {
                depth.paintSweepAt(end)
                assertEquals("the band starts and ends off the image", resting, centreLight())
            }
            depth.paintSweepAt(-1f)
            depth.focus(false, animate = false)

            depth.focus(true)
            if (!ValueAnimator.areAnimatorsEnabled()) {
                assertFalse(depth.sweepRunning)
                return
            }
            assertTrue(depth.sweepRunning)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
            assertFalse(depth.sweepRunning)
            assertEquals("the band has left the poster", resting, centreLight())

            depth.focus(true)
            assertFalse("staying focused does not replay it", depth.sweepRunning)

            depth.focus(false)
            depth.focus(true)
            assertTrue("gaining focus again replays it", depth.sweepRunning)
            depth.focus(false)
            assertFalse(depth.sweepRunning)
            assertEquals(Color.TRANSPARENT, centreLight())
        } finally { controller.pause().stop().destroy() }
    }
}
