package dev.pov.tv

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.Outline
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.pov.tv.data.MediaItemData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w320dp-h720dp-port-mdpi")
class MobileGlassNavigationTest {
    @Test fun `glass capsule keeps five labeled touch targets clear of folded screen edges`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            for (theme in MobileCameoTheme.selectable.filter { it.design.isGlass }) {
                var selected = "series"
                val actions = mutableListOf<String>()
                val routes = listOf("home", "movie", "anime", "library", "search")
                val destinations = routes.map { key -> ConceptDestination(key, key) { actions.add(key); selected = key } }
                val shell = MobileCameoRenderer(controller.get(), theme).shell(destinations) { selected }
                shell.root.setPadding(3, 26, 7, 22)
                layout(shell.root, 320, 720)
                val navigation = shell.root.findViewWithTag<View>("mobile:bottom-nav")
                assertTrue(navigation.left > shell.root.paddingLeft)
                assertTrue(navigation.right < 320 - shell.root.paddingRight)
                assertEquals(720 - 22 - 8, navigation.bottom)
                // The page may stand on a stage inside the root, so its place is taken in the root's coordinates.
                val page = android.graphics.Rect(0, 0, shell.scroller.width, shell.scroller.height)
                    .also { shell.root.offsetDescendantRectToMyCoords(shell.scroller, it) }
                assertTrue(page.bottom > navigation.bottom)
                assertEquals(theme.bottomNavigationClearanceDp, shell.scroller.paddingBottom)
                assertTrue(page.bottom - shell.scroller.paddingBottom < navigation.top)
                assertEquals(listOf("Home", "Browse", "Anime", "Library", "Search"),
                    shell.navigationViews.values.map { it.contentDescription.toString() })
                assertTrue(shell.navigationViews.getValue("movie").isSelected)
                shell.navigationViews.forEach { (key, cell) ->
                    assertTrue("${theme.title} $key keeps a minimum 48dp touch target", cell.width >= 48 && cell.height >= 48)
                    assertTrue(cell.performClick())
                    assertEquals(listOf(key), shell.navigationViews.filterValues { it.isSelected }.keys.toList())
                    val label = (cell as LinearLayout).getChildAt(1) as TextView
                    // The glass plate glides to the tab; the tint arrives with it.
                    org.robolectric.shadows.ShadowLooper.idleMainLooper(CameoLensLayout.GLIDE_MS + 100, java.util.concurrent.TimeUnit.MILLISECONDS)
                    // iOS 27's tab bar tints the chosen tab's symbol and label.
                    assertEquals(theme.palette.accent, label.currentTextColor)
                    assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, label.importantForAccessibility)
                }
                assertEquals(routes, actions)
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(sdk = [33])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `glass navigation samples fractional artwork transforms and effective opacity`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val shell = MobileCameoRenderer(activity, MobileCameoTheme.MIDNIGHT_PREMIERE).shell(emptyList()) { "home" }
            val root = shell.root
            val stage = FrameLayout(activity)
            shell.body.addView(stage, LinearLayout.LayoutParams(-1, 1050))
            val card = FrameLayout(activity).apply { alpha = .5f }
            stage.addView(card, FrameLayout.LayoutParams(126, 120).apply { leftMargin = 40; topMargin = 700 })
            val artwork = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.MATRIX
                alpha = .8f
                clipToOutline = true
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, 9f)
                    }
                }
                setImageBitmap(Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888))
            }
            card.addView(artwork, FrameLayout.LayoutParams(-1, -1))
            activity.setContentView(root)
            shadowOf(Looper.getMainLooper()).idle()
            layout(root, 320, 720)

            // The glass is the capsule that holds the tabs; Search is a circle of glass of its own beside it.
            val nav = root.findViewWithTag<View>("mobile:tab-capsule")
            assertTrue(nav.isAttachedToWindow)
            val layers = (nav.background as RippleDrawable).getDrawable(0) as LayerDrawable
            val backdrop = layers.getDrawable(0)
            assertEquals("CameoGlassBackdrop", backdrop.javaClass.simpleName)
            val artworkOrigin = IntArray(2)
            val navOrigin = IntArray(2)
            artwork.getLocationOnScreen(artworkOrigin)
            nav.getLocationOnScreen(navOrigin)
            shell.scroller.scrollTo(0, artworkOrigin[1] - navOrigin[1] + 5)
            assertTrue(shell.scroller.scrollY > 0)

            fun band(): Any = ReflectionHelpers.getField(backdrop, "current")
            fun count(): Int = ReflectionHelpers.getField(band(), "size")
            fun sample(): Any {
                assertEquals(1, count())
                return ReflectionHelpers.getField<Array<Any>>(band(), "samples")[0]
            }
            fun preDraw() { root.viewTreeObserver.dispatchOnPreDraw() }
            fun points() = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f).apply {
                ReflectionHelpers.getField<Matrix>(sample(), "transform").mapPoints(this)
            }
            fun opacity(): Int = ReflectionHelpers.getField(sample(), "opacity")

            preDraw()
            val initial = points()
            assertEquals(102, opacity()) // .5 ancestor × .8 artwork
            assertEquals(9f, ReflectionHelpers.getField<Float>(sample(), "outlineRadius"), .01f)
            assertTrue(!ReflectionHelpers.getField<Rect>(sample(), "clip").isEmpty)

            shell.scroller.scrollBy(0, 7)
            preDraw()
            val scrolled = points()
            assertEquals(-7f, scrolled[1] - initial[1], .01f)

            card.translationY = .40f
            preDraw()
            val translated = points()
            assertEquals(.40f, translated[1] - scrolled[1], .01f)
            assertEquals(scrolled[0], translated[0], .01f)

            card.scaleX = 1.2f
            artwork.imageMatrix = Matrix().apply { setScale(1.5f, .75f) }
            preDraw()
            val scaled = points()
            assertEquals((initial[2] - initial[0]) * 1.2f * 1.5f, scaled[2] - scaled[0], .01f)
            assertEquals((initial[5] - initial[1]) * .75f, scaled[5] - scaled[1], .01f)

            card.alpha = .25f
            preDraw()
            assertEquals(51, opacity())
            card.alpha = 0f
            preDraw()
            assertEquals("A fully transparent ancestor cannot leave a stale sample", 0, count())
            card.alpha = .25f
            preDraw()
            assertEquals(1, count())
            artwork.visibility = View.INVISIBLE
            preDraw()
            assertEquals("A hidden source clears the sampled backdrop", 0, count())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test @Config(qualifiers = "w720dp-h780dp-port-mdpi")
    fun `unfolded glass capsule stays centered over the immersive Home layout`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val renderer = MobileCameoRenderer(controller.get(), MobileCameoTheme.MIDNIGHT_PREMIERE)
            val shell = renderer.shell(emptyList()) { "home" }
            layout(shell.root, 720, 780)
            val navigation = shell.root.findViewWithTag<View>("mobile:bottom-nav")
            // No wider than Apple's foldable shows the bar when held upright.
            assertEquals(CameoPhoneKit.TAB_BAR_WIDEST, navigation.width)
            assertTrue(kotlin.math.abs(navigation.left - (720 - navigation.right)) <= 1)
            val featured = MediaItemData("tt1234567", "movie", "Test movie")
            renderer.home(shell.body, ConceptHomeData(listOf(featured), emptyList(), emptyList(), emptyList()),
                ConceptHomeCallbacks({ _, _ -> }, {}, {}, {}, {}, { _, _ -> }, {}), {})
            assertEquals(View.VISIBLE, navigation.visibility)
            assertEquals(View.VISIBLE, shell.heroBackdrop.visibility)
            assertEquals(0, (shell.scroller.layoutParams as android.widget.FrameLayout.LayoutParams).bottomMargin)
            assertEquals(MobileCameoTheme.MIDNIGHT_PREMIERE.bottomNavigationClearanceDp, shell.scroller.paddingBottom)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test @Config(qualifiers = "w348dp-h686dp-port-mdpi")
    fun `compact Premiere follows reference geometry without shrinking touch targets`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val context = controller.get()
            val theme = MobileCameoTheme.MIDNIGHT_PREMIERE
            val featured = MediaItemData("tt1234567", "movie", "Nightfall Protocol")
            val renderer = MobileCameoRenderer(context, theme)
            val shell = renderer.shell(emptyList()) { "home" }
            val opened = mutableListOf<MediaItemData>()
            renderer.home(shell.body, ConceptHomeData(listOf(featured), emptyList(), emptyList(), emptyList()),
                ConceptHomeCallbacks({ _, _ -> }, { opened.add(it) }, {}, {}, {}, { _, _ -> }, {}), {})
            layout(shell.root, 348, 686)
            val categories = shell.root.findViewWithTag<View>("mobile:categories")
            val play = shell.root.findViewWithTag<View>("mobile:hero:explore")
            assertEquals(69, categories.top)
            assertEquals(14, categories.left)
            assertEquals(363, shell.heroBackdrop.height)
            assertEquals(35f, shell.root.findViewWithTag<TextView>("mobile:hero:title").textSize)
            assertTrue(play.height >= 48 && play.width >= 48)
            assertTrue(play.performClick())
            assertEquals(listOf(featured), opened)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun `Home strip taps and swipes select adjacent tabs without intercepting vertical drags or wrapping`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            var selected = "home"
            val calls = mutableListOf<String>()
            val destinations = (MobileCameoRenderer.homeCategoryKeys + "library").map { key ->
                ConceptDestination(key, key) { calls.add(key); selected = key }
            }
            val shell = MobileCameoRenderer(activity, MobileCameoTheme.DEEP_CURRENT).shell(destinations) { selected }
            activity.setContentView(shell.root)
            layout(shell.root, 320, 720)
            val strip = shell.root.findViewWithTag<View>("mobile:categories")
            fun tab(key: String) = strip.findViewWithTag<View>("mobile:category:$key")
            fun gesture(key: String, dx: Float = 0f, dy: Float = 0f) {
                val origin = tab(key)
                val x = (origin.left + origin.right) / 2f
                val y = strip.height / 2f
                val start = SystemClock.uptimeMillis()
                fun dispatch(action: Int, progress: Float, elapsed: Long) {
                    val event = MotionEvent.obtain(start, start + elapsed, action, x + dx * progress, y + dy * progress, 0)
                    try { strip.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                dispatch(MotionEvent.ACTION_DOWN, 0f, 0)
                if (dx != 0f || dy != 0f) dispatch(MotionEvent.ACTION_MOVE, 1f, 16)
                dispatch(MotionEvent.ACTION_UP, 1f, 32)
                shadowOf(Looper.getMainLooper()).idle()
            }

            assertTrue(tab("home").isSelected)
            gesture("movie")
            assertEquals(listOf("movie"), calls)
            gesture("movie", dx = -72f)
            assertEquals(listOf("movie", "anime"), calls)
            assertTrue(tab("anime").isSelected)
            gesture("anime", dx = -72f)
            gesture("anime", dy = 72f)
            val verticalDrag = ViewConfiguration.get(activity).scaledTouchSlop + 2f
            assertTrue(verticalDrag < strip.height / 2f)
            gesture("home", dy = verticalDrag)
            assertEquals(listOf("movie", "anime"), calls)
            gesture("anime", dx = 60f)
            assertEquals(listOf("movie", "anime", "movie"), calls)
            assertTrue(tab("movie").isSelected)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun layout(view: View, width: Int, height: Int) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, width, height)
    }
}
