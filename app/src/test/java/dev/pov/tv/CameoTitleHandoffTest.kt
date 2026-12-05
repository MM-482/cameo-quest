package dev.pov.tv

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w320dp-h640dp-port-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class CameoTitleHandoffTest {
    @Test fun `poster overlay preserves the real view tree and immediate native touch`() {
        withPoster { root, source ->
            var taps = 0
            source.setOnClickListener { taps++ }
            val handoff = requireNotNull(CameoTitleHandoff.capture(root, source))
            handoff.startTowards { null }
            assertEquals(1, root.childCount)

            val time = SystemClock.uptimeMillis()
            val x = source.left + source.width / 2f
            val y = source.top + source.height / 2f
            for ((action, whenMs) in listOf(MotionEvent.ACTION_DOWN to time, MotionEvent.ACTION_UP to time + 30)) {
                val event = MotionEvent.obtain(time, whenMs, action, x, y, 0)
                try { assertTrue(root.dispatchTouchEvent(event)) } finally { event.recycle() }
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, taps)
            handoff.cancel()
            handoff.cancel()
            assertEquals(1, root.childCount)
        }
    }

    @Test fun `missing or hidden artwork leaves the ordinary navigation available`() {
        withPoster { root, source ->
            assertNotNull(CameoTitleHandoff.capture(root, source)?.also { it.cancel() })
            source.visibility = View.INVISIBLE
            assertNull(CameoTitleHandoff.capture(root, source))
            source.visibility = View.VISIBLE
            source.setImageDrawable(ColorDrawable(Color.GRAY))
            assertNull(CameoTitleHandoff.capture(root, source))
        }
    }

    @Test fun `return covers the poster before calculating the restored crop`() {
        withPoster { root, source ->
            val handoff = requireNotNull(CameoTitleHandoff.capture(root, source))
            root.removeView(source)
            val target = ImageView(root.context).apply {
                background = GradientDrawable().apply { setColor(Color.GRAY); cornerRadius = 9f }
                clipToOutline = true
                alpha = .7f
            }
            root.addView(target, FrameLayout.LayoutParams(78, 105).apply { leftMargin = -15; topMargin = 285 })
            var lookups = 0
            handoff.startReturning { lookups++; target }
            val layer = ReflectionHelpers.getField<Drawable>(handoff, "poster")
            val original = ReflectionHelpers.getField<Any>(layer, "target")
            assertEquals(0, lookups)
            layout(root)
            root.viewTreeObserver.dispatchOnPreDraw()
            assertEquals(1, lookups)
            assertEquals(0f, target.alpha, 0f)
            assertSame(original, ReflectionHelpers.getField<Any>(layer, "target"))
            assertTrue(handoff.presentDestination())
            root.viewTreeObserver.dispatchOnPreDraw()
            val restored = ReflectionHelpers.getField<Any>(layer, "target")
            val box = ReflectionHelpers.getField<RectF>(restored, "box")
            val clip = ReflectionHelpers.getField<RectF>(restored, "clip")
            assertEquals(78f, box.width(), 0f)
            assertTrue(box.top > ReflectionHelpers.getField<RectF>(original, "box").top)
            assertTrue(clip.left > box.left)
            assertEquals(9f, ReflectionHelpers.getField<Float>(restored, "radius"), 0f)
            assertEquals(0f, target.alpha, 0f)
            handoff.cancel()
            assertEquals(.7f, target.alpha, 0f)
        }
    }

    @Test fun `return with no visible destination fades the captured crop instead of using a hero fallback`() {
        withPoster { root, source ->
            val handoff = requireNotNull(CameoTitleHandoff.capture(root, source))
            val hero = FrameLayout(root.context).apply { tag = "mobile:glass-detail-hero" }
            val hiddenPoster = ImageView(root.context).apply { visibility = View.INVISIBLE }
            handoff.startReturning { hiddenPoster }
            val layer = ReflectionHelpers.getField<Drawable>(handoff, "poster")
            val original = ReflectionHelpers.getField<Any>(layer, "target")
            hero.addView(hiddenPoster)
            root.addView(hero, FrameLayout.LayoutParams(140, 210))
            layout(root)
            assertTrue(handoff.presentDestination())
            root.viewTreeObserver.dispatchOnPreDraw()
            assertSame(original, ReflectionHelpers.getField<Any>(layer, "target"))
            handoff.cancel()
        }
    }

    @Test fun `return restores replaced posters and times out cleanly when the list is slow`() {
        withPoster { root, source ->
            source.alpha = .8f
            val handoff = requireNotNull(CameoTitleHandoff.capture(root, source))
            var destination = source
            handoff.startReturning { destination }
            root.viewTreeObserver.dispatchOnPreDraw()
            assertEquals(0f, source.alpha, 0f)
            val replacement = ImageView(root.context).apply { alpha = .6f }
            root.removeView(source)
            root.addView(replacement, FrameLayout.LayoutParams(78, 105))
            destination = replacement
            layout(root)
            root.viewTreeObserver.dispatchOnPreDraw()
            assertEquals(.8f, source.alpha, 0f)
            assertEquals(0f, replacement.alpha, 0f)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(420))
            assertEquals(.6f, replacement.alpha, 0f)
            assertNull(ReflectionHelpers.getField<Any?>(handoff, "poster"))
            assertFalse(handoff.presentDestination())
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun `TV handoff keeps a scaled poster below the header until the explicit hero is ready`() {
        withPoster { root, source ->
            root.removeView(source)
            val card = FrameLayout(root.context).apply {
                scaleX = 1.2f
                scaleY = 1.2f
                isFocusableInTouchMode = true
                background = GradientDrawable().apply { setColor(Color.BLACK); cornerRadius = 10f }
                clipToOutline = true
                addView(source, FrameLayout.LayoutParams(-1, -1))
            }
            root.addView(card, FrameLayout.LayoutParams(90, 135).apply { leftMargin = 16; topMargin = 56 })
            layout(root, 960, 540)
            assertTrue(card.requestFocus())

            val headerInset = 112
            val handoff = requireNotNull(CameoTitleHandoff.capture(root, source, topInset = headerInset))
            var destination: ImageView? = null
            handoff.startTowards { destination }
            val layer = ReflectionHelpers.getField<Drawable>(handoff, "poster")
            val sourceCrop = ReflectionHelpers.getField<Any>(layer, "target")
            val sourceBox = ReflectionHelpers.getField<RectF>(sourceCrop, "box")
            assertEquals(108f, sourceBox.width(), .01f)
            assertEquals(162f, sourceBox.height(), .01f)
            assertEquals(12f, ReflectionHelpers.getField<Float>(sourceCrop, "radius"), .01f)
            assertEquals(headerInset.toFloat(), ReflectionHelpers.getField<RectF>(sourceCrop, "clip").top, 0f)
            assertEquals(headerInset, layer.bounds.top)
            root.viewTreeObserver.dispatchOnPreDraw()
            assertSame(sourceCrop, ReflectionHelpers.getField<Any>(layer, "target"))
            assertSame(card, root.findFocus())

            val hero = ImageView(root.context).apply { alpha = .75f }
            val play = View(root.context).apply { isFocusableInTouchMode = true }
            root.addView(hero, FrameLayout.LayoutParams(680, 264).apply { leftMargin = 36; topMargin = 48 })
            root.addView(play, FrameLayout.LayoutParams(150, 44).apply { topMargin = 345 })
            layout(root, 960, 540)
            destination = hero
            assertTrue(play.requestFocus())
            root.viewTreeObserver.dispatchOnPreDraw()
            assertSame("A laid-out hero still waits for presentation", sourceCrop, ReflectionHelpers.getField<Any>(layer, "target"))
            assertEquals(.75f, hero.alpha, 0f)

            assertTrue(handoff.presentDestination())
            root.viewTreeObserver.dispatchOnPreDraw()
            val heroCrop = ReflectionHelpers.getField<Any>(layer, "target")
            assertEquals(680f, ReflectionHelpers.getField<RectF>(heroCrop, "box").width(), 0f)
            assertEquals(headerInset.toFloat(), ReflectionHelpers.getField<RectF>(heroCrop, "clip").top, 0f)
            assertEquals(0f, hero.alpha, 0f)
            assertSame(play, root.findFocus())
            assertFalse(handoff.presentDestination())
            handoff.cancel()
            assertEquals(.75f, hero.alpha, 0f)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `phone moving artwork stays behind title controls at the same padded window coordinates`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val shell = MobileCameoRenderer(activity, MobileCameoTheme.MIDNIGHT_PREMIERE).shell(emptyList()) { "home" }
            val root = shell.root
            activity.setContentView(root)
            shadowOf(Looper.getMainLooper()).idle()
            root.setPadding(17, 31, 13, 19)
            val back = requireNotNull(root.findViewWithTag<View>("mobile:artwork-transition-back"))
            val front = requireNotNull(root.findViewWithTag<View>("mobile:artwork-transition-front"))
            val header = requireNotNull(root.findViewWithTag<View>("mobile:header"))
            val navigation = requireNotNull(root.findViewWithTag<View>("mobile:bottom-nav"))
            val zOrder = listOf(shell.heroBackdrop, back, shell.scroller, front, header, navigation)
            assertTrue(zOrder.all { it.parent === root })
            assertTrue(zOrder.zipWithNext().all { (lower, upper) -> root.indexOfChild(lower) < root.indexOfChild(upper) })
            assertTrue(listOf(back, front).none { it.isClickable || it.isFocusable })

            val content = FrameLayout(activity)
            shell.body.addView(content, android.widget.LinearLayout.LayoutParams(-1, 340))
            val source = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageBitmap(Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) })
            }
            content.addView(source, FrameLayout.LayoutParams(96, 120).apply { leftMargin = 24; topMargin = 70 })
            layout(root)
            fun rootBounds(view: View) = Rect(0, 0, view.width, view.height).also {
                root.offsetDescendantRectToMyCoords(view, it)
            }
            val sourceBounds = rootBounds(source)
            val handoff = requireNotNull(CameoTitleHandoff.capture(root, source, artworkPlane = back))
            try {
                content.removeView(source)
                val hero = ImageView(activity).apply {
                    setImageDrawable(ColorDrawable(Color.BLUE))
                    alpha = .75f
                }
                val control = View(activity).apply { setBackgroundColor(Color.GREEN) }
                content.addView(hero, FrameLayout.LayoutParams(-1, 240))
                content.addView(control, FrameLayout.LayoutParams(40, 40).apply { leftMargin = 44; topMargin = 94 })
                layout(root)
                val controlBounds = rootBounds(control)
                assertTrue("The control overlaps the held source crop", sourceBounds.contains(controlBounds))
                handoff.startTowards { hero }
                root.viewTreeObserver.dispatchOnPreDraw()

                val layer = ReflectionHelpers.getField<Drawable>(handoff, "poster")
                val safeLocal = Rect(root.paddingLeft, root.paddingTop,
                    root.width - root.paddingRight, root.height - root.paddingBottom).apply {
                    offset(-back.left, -back.top)
                }
                assertEquals("Overlay bounds use the plane's local coordinates", safeLocal, layer.bounds)
                assertEquals("The real hero is covered before the first moving frame", 0f, hero.alpha, 0f)
                val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(bitmap))
                assertEquals("The held artwork has no added inset offset", Color.RED,
                    bitmap.getPixel(sourceBounds.left + 6, sourceBounds.top + 6))
                assertEquals("The real title control draws above the artwork", Color.GREEN,
                    bitmap.getPixel(controlBounds.centerX(), controlBounds.centerY()))
                handoff.cancel()
                assertEquals(.75f, hero.alpha, 0f)
            } finally { handoff.cancel() }
        } finally { controller.pause().stop().destroy() }
    }

    private fun withPoster(test: (FrameLayout, ImageView) -> Unit) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = controller.get()
        val root = FrameLayout(activity).apply { setPadding(12, 24, 12, 20) }
        val poster = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(Bitmap.createBitmap(80, 120, Bitmap.Config.ARGB_8888))
        }
        root.addView(poster, FrameLayout.LayoutParams(90, 135).apply { leftMargin = 16; topMargin = 56 })
        activity.setContentView(root)
        try {
            layout(root)
            assertTrue(root.isAttachedToWindow && poster.isLaidOut)
            test(root, poster)
        } finally { controller.pause().stop().destroy() }
    }

    private fun layout(root: FrameLayout, width: Int = 320, height: Int = 640) {
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    }
}
