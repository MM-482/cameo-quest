package dev.pov.tv

import android.app.Activity
import android.app.UiModeManager
import android.content.res.Configuration
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Point
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.view.InputDevice
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.media3.ui.PlayerView
import dev.pov.tv.data.CatalogApi
import dev.pov.tv.data.MdbListApi
import dev.pov.tv.data.SecureStore
import dev.pov.tv.data.SimklApi
import dev.pov.tv.data.TraktApi
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowInstrumentation
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Native down/up input, from another focused control: performClick would conceal the first-tap bug. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w390dp-h844dp-port-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class MobileTouchNavigationTest {
    @Test fun `reused Home artwork keeps its lookup tag and clears an outdated image`() {
        val main = Robolectric.buildActivity(MainActivity::class.java).get()
        try {
            val art = ImageView(main).apply { tag = "mobile:backdrop-art" }
            val address = "https://example.test/cameo-test-art"
            val bitmap = Bitmap.createBitmap(12, 8, Bitmap.Config.ARGB_8888)
            @Suppress("UNCHECKED_CAST")
            val cache = MainActivity::class.java.getDeclaredField("bitmapCache").apply { isAccessible = true }
                .get(main) as LruCache<String, Bitmap>
            cache.put(address, bitmap)
            val load = MainActivity::class.java.getDeclaredMethod("image", ImageView::class.java, String::class.java)
                .apply { isAccessible = true }
            load.invoke(main, art, address)
            assertEquals("mobile:backdrop-art", art.tag)
            assertNotNull(art.drawable)
            load.invoke(main, art, "")
            assertEquals("mobile:backdrop-art", art.tag)
            assertNull(art.drawable)
        } finally { closeMainWorkers(main) }
    }

    @Test fun `first mobile touch activates actual Main generic and primary buttons`() {
        for (factory in listOf("button", "primaryButton")) {
            val main = Robolectric.buildActivity(MainActivity::class.java).get()
            main.setTheme(R.style.AppTheme)
            var calls = 0
            try {
                val action: () -> Unit = { calls++ }
                val control = MainActivity::class.java.getDeclaredMethod(factory, String::class.java, Function0::class.java)
                    .apply { isAccessible = true }.invoke(main, "First touch fixture", action) as View
                withAttachedControl(control) { target ->
                    assertFalse("$factory must not consume touch to acquire focus", target.isFocusableInTouchMode)
                    touchOnce(target)
                    assertEquals("$factory must run on the first down/up gesture", 1, calls)
                }
            } finally { closeMainWorkers(main) }
        }
    }

    @Test fun `phone title preload preserves its Home shelf and Back cancels the pending open`() {
        ShadowInstrumentation.getInstrumentation().setInTouchMode(true)
        val owner = Robolectric.buildActivity(MainActivity::class.java)
        val main = owner.get()
        val requests = List(2) { CountDownLatch(1) }
        val responses = List(2) { CountDownLatch(1) }
        val lookups = AtomicInteger()
        try {
            main.setTheme(R.style.AppTheme)
            shadowOf(main.packageManager).setSystemFeature(PackageManager.FEATURE_TOUCHSCREEN, true)
            shadowOf(requireNotNull(main.getSystemService(UiModeManager::class.java)))
                .setCurrentModeType(Configuration.UI_MODE_TYPE_NORMAL)
            assertFalse(CameoDevice.isTelevision(main))
            val store = SecureStore(main)
            setMainField(main, "theme", MobileCameoTheme.MIDNIGHT_PREMIERE.foundation)
            setMainField(main, "publicPreview", true)
            setMainField(main, "playbackPreferences", PlaybackPreferences(main))
            setMainField(main, "history", PlaybackStore(main))
            setMainField(main, "library", CameoLibraryStore(store))
            setMainField(main, "trakt", TraktApi(store))
            setMainField(main, "mdblist", MdbListApi(store))
            setMainField(main, "simkl", SimklApi(store))
            val artwork = "https://fixture.invalid/phone-opening.png"
            @Suppress("UNCHECKED_CAST")
            val cache = mainField(main, "bitmapCache") as LruCache<String, Bitmap>
            cache.put(artwork, Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888))
            val movie = JSONObject().put("id", "tt1234581").put("type", "movie")
                .put("name", "Phone shelf title").put("poster", artwork)
            val show = JSONObject().put("id", "tt1234582").put("type", "series")
                .put("name", "Phone shelf show").put("poster", artwork)
            setMainField(main, "catalog", CatalogApi { url ->
                when {
                    url.contains("/catalog/movie/") -> JSONObject().put("metas", JSONArray().put(movie))
                    url.contains("/catalog/series/") -> JSONObject().put("metas", JSONArray().put(show))
                    url.endsWith("/meta/movie/tt1234581.json") -> {
                        val index = lookups.getAndIncrement()
                        check(index in requests.indices) { "Unexpected follow-on metadata request" }
                        requests[index].countDown()
                        // Return the late answer even if cancellation interrupts this fake transport.
                        try { check(responses[index].await(5, TimeUnit.SECONDS)) }
                        catch (_: InterruptedException) { check(responses[index].await(5, TimeUnit.SECONDS)) }
                        val title = if (index == 0) "Canceled metadata" else "Ready phone detail"
                        JSONObject().put("meta", JSONObject(movie.toString()).put("name", title))
                    }
                    else -> error("Unexpected offline phone request")
                }
            })
            val worker = Executors.newSingleThreadExecutor()
            (mainField(main, "worker") as ExecutorService).shutdownNow()
            setMainField(main, "worker", worker)
            MainActivity::class.java.getDeclaredMethod("shell").apply { isAccessible = true }.invoke(main)
            owner.visible().windowFocusChanged(true)
            setMainField(main, "publicPreview", false)
            val root = mainField(main, "shellRoot") as FrameLayout
            val body = mainField(main, "body") as LinearLayout
            val scroll = mainField(main, "scroller") as ScrollView
            fun frame() {
                stabilize(main.window.decorView)
                body.viewTreeObserver.dispatchOnPreDraw()
            }
            fun renderCompletedWork() {
                worker.submit {}.get(5, TimeUnit.SECONDS)
                frame()
            }
            fun poster() = body.findViewWithTag<ViewGroup>("mobile:poster:movie:tt1234581")
            fun hero() = body.findViewWithTag<ViewGroup>("mobile:glass-detail-hero")

            MainActivity::class.java.getDeclaredMethod("home").apply { isAccessible = true }.invoke(main)
            renderCompletedWork()
            scroll.scrollTo(0, 45)
            frame()
            val original = requireNotNull(poster())
            val art = original.getChildAt(0) as ImageView
            assertNotNull(art.drawable)
            assertTrue(original.isAttachedToWindow && original.isInTouchMode)
            val savedY = scroll.scrollY
            val previousFocus = root.findFocus()
            fun assertNoLoadingTitle() {
                assertTrue(body.findViewsWithText("Loading title…").isEmpty())
            }
            fun assertHome() {
                assertSame(original, poster())
                assertSame(previousFocus, root.findFocus())
                assertFalse(original.isFocused)
                assertEquals(savedY, scroll.scrollY)
                assertNull(hero())
                assertNoLoadingTitle()
            }
            fun tapPoster() {
                val visible = Rect()
                val origin = Point()
                assertTrue(original.getGlobalVisibleRect(visible))
                assertTrue(root.getGlobalVisibleRect(Rect(), origin))
                touchOnce(root, (visible.centerX() - origin.x).toFloat(), (visible.centerY() - origin.y).toFloat())
            }

            tapPoster()
            assertTrue(requests[0].await(5, TimeUnit.SECONDS))
            frame()
            assertHome()
            main.onBackPressed()
            frame()
            assertHome()
            assertFalse(ShadowDialog.getLatestDialog()?.isShowing == true)
            responses[0].countDown()
            renderCompletedWork()
            assertHome()

            art.setImageDrawable(null)
            tapPoster()
            assertTrue(requests[1].await(5, TimeUnit.SECONDS))
            frame()
            assertHome()
            responses[1].countDown()
            renderCompletedWork()
            assertNull(poster())
            assertTrue(requireNotNull(hero()).findViewsWithText("Ready phone detail").isNotEmpty())
            assertNoLoadingTitle()
            worker.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals("Each tap resolves metadata once, even without artwork", 2, lookups.get())
        } finally {
            responses.forEach(CountDownLatch::countDown)
            closeMainWorkers(main)
            main.finish()
            ShadowInstrumentation.getInstrumentation().setInTouchMode(false)
        }
    }

    @Test @Config(qualifiers = "w555dp-h876dp-port-mdpi")
    fun `a finger slides the real pages from Home to Shows and back`() {
        ShadowInstrumentation.getInstrumentation().setInTouchMode(true)
        val owner = Robolectric.buildActivity(MainActivity::class.java)
        val main = owner.get()
        try {
            main.setTheme(R.style.AppTheme)
            shadowOf(main.packageManager).setSystemFeature(PackageManager.FEATURE_TOUCHSCREEN, true)
            shadowOf(requireNotNull(main.getSystemService(UiModeManager::class.java)))
                .setCurrentModeType(Configuration.UI_MODE_TYPE_NORMAL)
            val store = SecureStore(main)
            setMainField(main, "theme", MobileCameoTheme.DEEP_CURRENT.foundation)
            setMainField(main, "publicPreview", true)
            setMainField(main, "playbackPreferences", PlaybackPreferences(main))
            setMainField(main, "history", PlaybackStore(main))
            setMainField(main, "library", CameoLibraryStore(store))
            setMainField(main, "trakt", TraktApi(store))
            setMainField(main, "mdblist", MdbListApi(store))
            setMainField(main, "simkl", SimklApi(store))
            val artwork = "https://fixture.invalid/slide.png"
            @Suppress("UNCHECKED_CAST")
            val cache = mainField(main, "bitmapCache") as LruCache<String, Bitmap>
            cache.put(artwork, Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888))
            val movie = JSONObject().put("id", "tt1234581").put("type", "movie").put("name", "Slide film").put("poster", artwork).put("background", artwork)
            val show = JSONObject().put("id", "tt1234582").put("type", "series").put("name", "Slide show").put("poster", artwork)
            setMainField(main, "catalog", CatalogApi { url ->
                when {
                    url.contains("/catalog/movie/") -> JSONObject().put("metas", JSONArray().put(movie))
                    url.contains("/catalog/series/") -> JSONObject().put("metas", JSONArray().put(show))
                    else -> error("Unexpected offline phone request")
                }
            })
            val worker = Executors.newSingleThreadExecutor()
            (mainField(main, "worker") as ExecutorService).shutdownNow()
            setMainField(main, "worker", worker)
            MainActivity::class.java.getDeclaredMethod("shell").apply { isAccessible = true }.invoke(main)
            owner.visible().windowFocusChanged(true)
            setMainField(main, "publicPreview", false)
            val root = mainField(main, "shellRoot") as FrameLayout
            fun page() = mainField(main, "scroller") as ScrollView
            fun body() = mainField(main, "body") as LinearLayout
            fun place() = mainField(main, "destination") as String
            fun frame() {
                stabilize(main.window.decorView)
                body().viewTreeObserver.dispatchOnPreDraw()
            }
            fun finishWork() {
                repeat(2) { worker.submit {}.get(5, TimeUnit.SECONDS); frame() }
            }
            fun settle() {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(700))
                finishWork()
            }
            MainActivity::class.java.getDeclaredMethod("home").apply { isAccessible = true }.invoke(main)
            finishWork()
            val stage = root.findViewWithTag<ViewGroup>("mobile:stage")
            val picture = mainField(main, "heroBackdrop") as View
            val width = stage.width.toFloat()
            assertTrue("The stage has a width to slide across", width > 300f)
            assertEquals("Home shows its picture", View.VISIBLE, picture.visibility)
            assertNotNull(body().findViewWithTag<View>("mobile:hero:overlay"))
            val start = android.os.SystemClock.uptimeMillis()
            var clock = 0L
            fun touch(target: View, action: Int, x: Float, y: Float) {
                clock += 16
                val event = MotionEvent.obtain(start, start + clock, action, x, y, 0)
                try { target.dispatchTouchEvent(event) } finally { event.recycle() }
            }

            // A finger moves left on Home.
            val home = page()
            touch(home, MotionEvent.ACTION_DOWN, width - 60f, 500f)
            touch(home, MotionEvent.ACTION_MOVE, width - 110f, 502f)
            touch(home, MotionEvent.ACTION_MOVE, width - 160f, 503f)
            assertEquals("Shows is the place now, drawn in a page of its own", "series", place())
            assertNotSame(home, page())
            assertEquals(2, stage.childCount)
            assertEquals("Home follows the finger", -100f, home.translationX, 0f)
            assertEquals("Home draws only within its own width, so its rows cannot spill over Shows",
                android.graphics.Rect(0, -home.height * 4, home.width, home.height * 5), home.clipBounds)
            assertEquals("and Shows comes with it from the right", width - 100f, page().translationX, 0f)
            assertEquals("Home's picture is still showing", View.VISIBLE, picture.visibility)
            assertEquals("and travels with Home", -100f, picture.translationX, 0f)
            assertNotNull("Home's page is still whole", home.findViewWithTag<View>("mobile:hero:overlay"))
            finishWork()
            assertNotNull("Shows has its titles while the finger is still down", body().findViewWithTag<View>("media:series:tt1234582"))
            assertEquals("Shows keeps to its own width too", page().width, requireNotNull(page().clipBounds).right)
            assertEquals(View.VISIBLE, picture.visibility)
            touch(home, MotionEvent.ACTION_MOVE, 60f, 503f)
            repeat(8) { touch(home, MotionEvent.ACTION_MOVE, 60f, 503f) }
            touch(home, MotionEvent.ACTION_UP, 60f, 503f)
            settle()
            assertEquals("series", place())
            assertEquals("Only Shows is left on the stage", 1, stage.childCount)
            assertSame(page(), stage.getChildAt(0))
            assertEquals(0f, page().translationX, 0f)
            assertEquals("Home's picture left with Home", View.GONE, picture.visibility)
            assertEquals(0f, picture.translationX, 0f)
            assertNotNull(body().findViewWithTag<View>("media:series:tt1234582"))

            // And right again, back to Home.
            val shows = page()
            touch(shows, MotionEvent.ACTION_DOWN, 60f, 500f)
            touch(shows, MotionEvent.ACTION_MOVE, 110f, 502f)
            touch(shows, MotionEvent.ACTION_MOVE, 160f, 503f)
            assertEquals("home", place())
            assertEquals(2, stage.childCount)
            assertEquals(100f, shows.translationX, 0f)
            assertEquals(100f - width, page().translationX, 0f)
            finishWork()
            assertNotNull("Home is drawn again beside Shows", body().findViewWithTag<View>("mobile:hero:overlay"))
            assertEquals("with its picture, which comes in with it", View.VISIBLE, picture.visibility)
            touch(shows, MotionEvent.ACTION_MOVE, 170f, 503f)
            assertEquals(110f - width, picture.translationX, 0f)
            touch(shows, MotionEvent.ACTION_MOVE, width - 40f, 503f)
            repeat(8) { touch(shows, MotionEvent.ACTION_MOVE, width - 40f, 503f) }
            touch(shows, MotionEvent.ACTION_UP, width - 40f, 503f)
            settle()
            assertEquals("home", place())
            assertEquals(1, stage.childCount)
            assertEquals(View.VISIBLE, picture.visibility)
            assertEquals(0f, picture.translationX, 0f)
            assertEquals(0f, page().translationX, 0f)
            assertTrue(root.findViewWithTag<View>("mobile:category:home").isSelected)

            // Back steps back on the phone: from Settings to the place it was opened from, from there to Home, and
            // only Home asks whether to leave.
            assertTrue(root.findViewWithTag<View>("mobile:category:series").performClick())
            settle()
            assertEquals("series", place())
            // Settings reads the stored accounts.
            setMainField(main, "store", store)
            setMainField(main, "torbox", dev.pov.tv.data.TorBoxApi(store))
            setMainField(main, "providers", dev.pov.tv.data.ProviderHub(store))
            setMainField(main, "desktopServices", dev.pov.tv.data.DesktopServiceHub(store))
            setMainField(main, "addons", dev.pov.tv.data.AddonCatalogApi(store))
            assertTrue(root.findViewWithTag<View>("mobile:settings").performClick())
            settle()
            assertEquals("settings", place())
            main.onBackPressed()
            settle()
            assertEquals("Back from Settings returns to Shows", "series", place())
            assertFalse(ShadowDialog.getLatestDialog()?.isShowing == true)
            main.onBackPressed()
            settle()
            assertEquals("Back from Shows goes Home", "home", place())
            assertFalse(ShadowDialog.getLatestDialog()?.isShowing == true)
            main.onBackPressed()
            settle()
            assertTrue("Only Home asks whether to leave", ShadowDialog.getLatestDialog()?.isShowing == true)
            ShadowDialog.getLatestDialog()?.dismiss()
        } finally {
            closeMainWorkers(main)
            main.finish()
            ShadowInstrumentation.getInstrumentation().setInTouchMode(false)
        }
    }

    @Test fun `first mobile touch activates a source or file choice`() {
        var calls = 0
        withHost { activity ->
            val row = TvChoiceRow(activity, "fixture:source", "1080p fixture", "A selectable source edition") { calls++ }
            attachControl(activity, row)
            assertFalse(row.isFocusableInTouchMode)
            touchOnce(row)
            assertEquals(1, calls)
        }
    }

    @Test
    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    fun `mini player video and caption respond on first touch after focus router initialization`() {
        for (captionTouch in listOf(false, true)) withHost { activity ->
            var calls = 0
            val mini = FrameLayout(activity).apply {
                isFocusable = true; isFocusableInTouchMode = false; isClickable = true
                setOnClickListener { calls++ }
            }
            mini.addView(PlayerView(activity).apply {
                useController = false; isClickable = false; isFocusable = false; isFocusableInTouchMode = false
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            }, FrameLayout.LayoutParams(-1, -1))
            val caption = LinearLayout(activity).apply {
                isClickable = false; isFocusable = false
                addView(TextView(activity).apply { text = "Tap to return"; isClickable = false; isFocusable = false }, LinearLayout.LayoutParams(-1, -1))
            }
            mini.addView(caption, FrameLayout.LayoutParams(-1, 28, Gravity.BOTTOM))
            MiniPlayerFocusRouter(LinearLayout(activity), mini)
            assertFalse("Router must preserve the mini player's mobile touch behavior", mini.isFocusableInTouchMode)
            attachControl(activity, mini)
            touchOnce(mini, mini.width / 2f, if (captionTouch) mini.height - 14f else mini.height / 3f)
            assertEquals("One ${if (captionTouch) "caption" else "video-area"} touch returns to playback", 1, calls)
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h820dp-port-mdpi")
    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    fun `glass mini player clears the cover navigation and returns on one touch`() {
        withHost { activity ->
            var returns = 0
            var options = 0
            val theme = MobileCameoTheme.MIDNIGHT_PREMIERE
            val chrome = CameoGlassMiniPlayerChrome(activity, theme)
            val root = FrameLayout(activity).apply { setPadding(6, 0, 6, 20) }
            val mini = chrome.frame().apply {
                setOnClickListener { returns++ }
                setOnLongClickListener { options++; true }
            }
            val video = PlayerView(activity).apply { useController = false; isFocusable = false }
            val title = chrome.populate(mini, video).apply { text = "A title long enough to need ellipsis on the cover" }
            val more = mini.findViewWithTag<View>("mobile:mini-player-options")
            root.addView(mini, chrome.layout())
            activity.setContentView(root)
            shadowOf(Looper.getMainLooper()).idle()
            root.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 320, 700)

            assertEquals(22, mini.left)
            assertEquals(298, mini.right)
            assertEquals(700 - 20 - theme.bottomNavigationClearanceDp - 8, mini.bottom)
            assertEquals(48, more.width)
            assertEquals(48, more.height)
            assertEquals(more.id, mini.nextFocusForwardId)
            assertEquals("Playback options", more.contentDescription)
            val moreBounds = Rect(0, 0, more.width, more.height).apply {
                mini.offsetDescendantRectToMyCoords(more, this)
            }
            val previewBounds = Rect(0, 0, video.width, video.height).apply {
                mini.offsetDescendantRectToMyCoords(video, this)
            }
            val titleBounds = Rect(0, 0, title.width, title.height).apply {
                mini.offsetDescendantRectToMyCoords(title, this)
            }
            touchOnce(mini, previewBounds.exactCenterX(), previewBounds.exactCenterY())
            touchOnce(mini, titleBounds.exactCenterX(), titleBounds.exactCenterY())
            touchOnce(mini, moreBounds.exactCenterX(), moreBounds.exactCenterY())
            assertEquals(2, returns)
            assertEquals(1, options)
            assertTrue(mini.createAccessibilityNodeInfo().actionList.any { it.label == "Playback options" })
            assertTrue(mini.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
            assertEquals(2, options)

            // An immersive title has no floating navigation bar to clear.
            mini.layoutParams = chrome.layout(navigationVisible = false)
            title.textSize = 30f
            root.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 320, 700)
            assertEquals(700 - 20 - 8, mini.bottom)
            assertEquals(mini.height + 8, chrome.contentClearancePx(mini))
            assertTrue(title.height > 30 && mini.height >= title.height + 16)
            assertEquals(video.width * 9 / 16f, video.height.toFloat(), 1f)
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    fun `TV mini player keeps video metadata and options separate and returns to the browse item`() {
        withHost(television = true, touchMode = true) { activity ->
            var returns = 0
            var options = 0
            val root = FrameLayout(activity)
            val content = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            val first = Button(activity).apply { text = "First title"; isFocusableInTouchMode = true }
            val last = Button(activity).apply { text = "Last title"; isFocusableInTouchMode = true }
            content.addView(first, LinearLayout.LayoutParams(150, 60))
            content.addView(last, LinearLayout.LayoutParams(150, 60))
            root.addView(content, FrameLayout.LayoutParams(400, 90))
            val chrome = CameoGlassMiniPlayerChrome(activity, CameoDesign.AFTER_HOURS)
            val mini = chrome.frame().apply {
                tag = "return-to-video"
                setOnClickListener { returns++ }
            }
            val video = PlayerView(activity).apply {
                useController = false
                isFocusable = false
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            }
            val title = chrome.populate(mini, video) { options++ }.apply {
                text = "A long title with an episode number"
            }
            root.addView(mini, chrome.layout(navigationVisible = false))
            activity.setContentView(root)
            val more = requireNotNull(root.findViewWithTag<View>("cameo-tv:mini-player-options"))
            val focus = MiniPlayerFocusRouter(content, mini, more)
            shadowOf(Looper.getMainLooper()).idle()
            root.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 960, 540)

            fun bounds(view: View) = Rect(0, 0, view.width, view.height).apply {
                root.offsetDescendantRectToMyCoords(view, this)
            }
            val videoBounds = bounds(video)
            val titleBounds = bounds(title)
            val moreBounds = bounds(more)
            val cardBounds = bounds(mini)
            assertEquals(366, mini.width)
            assertTrue(mini.height in 100..124)
            assertTrue(cardBounds.contains(videoBounds) && cardBounds.contains(titleBounds) && cardBounds.contains(moreBounds))
            assertTrue(videoBounds.width() > 0 && titleBounds.width() > 0)
            assertEquals(2, title.maxLines)
            assertEquals(video.width * 9 / 16f, video.height.toFloat(), 1f)
            assertTrue(videoBounds.right <= titleBounds.left)
            assertTrue(titleBounds.right <= moreBounds.left)
            assertTrue(more.width >= 48 && more.height >= 48)
            assertFalse(video.requestFocus())

            assertTrue(last.requestFocus())
            assertTrue(focus.route(View.FOCUS_RIGHT, last))
            assertSame(mini, root.findFocus())
            assertTrue(focus.route(View.FOCUS_RIGHT, mini))
            assertSame(more, root.findFocus())
            touchOnce(root, moreBounds.exactCenterX(), moreBounds.exactCenterY())
            assertEquals(1, options)
            assertEquals(0, returns)

            assertTrue(focus.route(View.FOCUS_LEFT, more))
            assertSame(mini, root.findFocus())
            touchOnce(root, videoBounds.exactCenterX(), videoBounds.exactCenterY())
            assertEquals(1, returns)
            assertEquals(1, options)
            assertTrue(focus.route(View.FOCUS_UP, mini))
            assertSame(last, root.findFocus())
        }
    }

    @Test fun `first mobile touch selects an unfocused player option and closes its sheet`() {
        withHost { activity ->
            var calls = 0
            val dialog = PlayerOptionSheet.create(activity, "Audio", "Controlled track choices", listOf(
                PlayerSheetChoice("English", checked = true) {},
                PlayerSheetChoice("Japanese") { calls++ }
            ), 0xFF00D5ED.toInt())
            try {
                dialog.show(); shadowOf(Looper.getMainLooper()).idle()
                val decor = dialog.window!!.decorView
                measure(decor)
                val target = decor.findViewWithTag<Button>("pov_sheet_choice_1")
                assertFalse(target.isFocusableInTouchMode)
                assertFalse("Second track starts unfocused", target.isFocused)
                touchOnce(target)
                assertEquals("One touch chooses the requested track", 1, calls)
                assertFalse(dialog.isShowing)
            } finally { dialog.dismiss() }
        }
    }

    @Test fun `native touch fixture exposes focus consuming controls rather than invoking clicks directly`() {
        var calls = 0
        withHost { activity ->
            val oldBehavior = TextView(activity).apply {
                text = "Focusable touch fixture"; isFocusable = true; isFocusableInTouchMode = true; isClickable = true
                setOnClickListener { calls++ }
            }
            attachControl(activity, oldBehavior)
            touchOnce(oldBehavior)
            assertEquals("Native first touch is consumed acquiring focus for the old behavior", 0, calls)
            assertTrue(oldBehavior.isFocused)
            touchOnce(oldBehavior)
            assertEquals("The same old behavior requires a second touch", 1, calls)
        }
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun `television choices Main buttons and player options retain remote focus`() {
        withHost(television = true) { activity ->
            val main = Robolectric.buildActivity(MainActivity::class.java).get()
            main.setTheme(R.style.AppTheme)
            try {
                for (factory in listOf("button", "primaryButton")) {
                    val action: () -> Unit = {}
                    val button = MainActivity::class.java.getDeclaredMethod(factory, String::class.java, Function0::class.java)
                        .apply { isAccessible = true }.invoke(main, "Remote fixture", action) as View
                    attachControl(activity, button)
                    assertTrue(button.isFocusable && button.isFocusableInTouchMode)
                    assertTrue(button.requestFocus())
                }
                val row = TvChoiceRow(activity, "fixture:tv-source", "Source") {}
                attachControl(activity, row)
                assertTrue(row.isFocusable && row.isFocusableInTouchMode)
                assertTrue(row.requestFocus())
                val dialog = PlayerOptionSheet.create(activity, "Audio", "", listOf(PlayerSheetChoice("Track") {}), 0xFF00D5ED.toInt())
                try {
                    dialog.show(); shadowOf(Looper.getMainLooper()).idle()
                    val option = dialog.window!!.decorView.findViewWithTag<Button>("pov_sheet_choice_0")
                    assertTrue(option.isFocusable && option.isFocusableInTouchMode)
                    assertTrue(option.requestFocus())
                } finally { dialog.dismiss() }
            } finally { closeMainWorkers(main) }
        }
    }

    @Test @Config(qualifiers = "w360dp-h820dp-port-mdpi")
    fun `active playback keeps all five mobile navigation targets on cover displays`() { assertMobilePlaybackNavigation() }

    @Test @Config(qualifiers = "w720dp-h780dp-port-mdpi")
    fun `active playback keeps all five mobile navigation targets on unfolded displays`() { assertMobilePlaybackNavigation() }

    @Test fun `mobile render completion preserves touch scrolling and restores saved position without first row focus`() {
        withHost { activity ->
            val main = Robolectric.buildActivity(MainActivity::class.java).get()
            main.setTheme(R.style.AppTheme)
            try {
                val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                repeat(30) { index -> body.addView(TextView(activity).apply {
                    text = "Row $index"; tag = "fixture:$index"; isFocusable = true; isFocusableInTouchMode = false; isClickable = true
                }, LinearLayout.LayoutParams(-1, 70)) }
                val scroll = ScrollView(activity).apply { addView(body) }
                val focus = TvFocusController(body, scroll)
                activity.setContentView(scroll); measure(activity.window.decorView)
                shadowOf(Looper.getMainLooper()).idle()
                assertTrue(body.isInTouchMode)
                setMainField(main, "body", body); setMainField(main, "scroller", scroll); setMainField(main, "focusController", focus)
                setMainField(main, "generation", 42); setMainField(main, "wantsContentFocus", true); setMainField(main, "pendingFocus", null)
                scroll.scrollTo(0, 300); assertEquals(300, scroll.scrollY)
                invokeMain(main, "focusAfterRender", Integer.TYPE, 42)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals("An asynchronous render must preserve the reader's touch scroll", 300, scroll.scrollY)
                assertFalse("Render must not focus the first row", body.getChildAt(0).isFocused)
                assertNull(mainField(main, "pendingFocus")); assertEquals(false, mainField(main, "wantsContentFocus"))
                scroll.scrollTo(0, 650)
                setMainField(main, "pendingFocus", TvFocusSnapshot("fixture:0", 470)); setMainField(main, "wantsContentFocus", true)
                invokeMain(main, "focusAfterRender", Integer.TYPE, 42)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals("Saved mobile position is restored without revealing the top row", 470, scroll.scrollY)
                assertFalse(body.getChildAt(0).isFocused)
                assertNull(mainField(main, "pendingFocus")); assertEquals(false, mainField(main, "wantsContentFocus"))
            } finally { closeMainWorkers(main) }
        }
    }

    @Test fun `mobile render completion cannot replace a restored unkeyed input caret in keyboard mode`() {
        withHost(touchMode=false) { activity ->
            val main=Robolectric.buildActivity(MainActivity::class.java).get()
            main.setTheme(R.style.AppTheme)
            try {
                val body=LinearLayout(activity).apply {orientation=LinearLayout.VERTICAL}
                val name=EditText(activity).apply {hint="Display name";setText("Synthetic server")}
                val password=EditText(activity).apply {hint="Password";setText("fixture-only-password")}
                body.addView(name,LinearLayout.LayoutParams(-1,60));body.addView(password,LinearLayout.LayoutParams(-1,60))
                val scroll=ScrollView(activity).apply{addView(body)}
                activity.setContentView(scroll);measure(activity.window.decorView);shadowOf(Looper.getMainLooper()).idle()
                assertTrue(password.requestFocus());password.setSelection(3,11)
                assertFalse(body.isInTouchMode)
                setMainField(main,"body",body);setMainField(main,"scroller",scroll)
                val focus=TvFocusController(body,scroll)
                setMainField(main,"focusController",focus);setMainField(main,"generation",43)
                // This is the real legacy capture for an untagged EditText, not a row identity.
                val restore=focus.capture();assertNull(restore.key)
                setMainField(main,"pendingFocus",restore);setMainField(main,"wantsContentFocus",true)
                repeat(3){invokeMain(main,"focusAfterRender",Integer.TYPE,43);shadowOf(Looper.getMainLooper()).idle()}
                assertTrue("Late render callbacks must keep the restored password field focused",password.hasFocus())
                assertFalse(name.hasFocus());assertEquals(3,password.selectionStart);assertEquals(11,password.selectionEnd)
                assertNull(mainField(main,"pendingFocus"));assertEquals(false,mainField(main,"wantsContentFocus"))
            } finally {closeMainWorkers(main)}
        }
    }

    @Test fun `legacy mobile window consistently leaves system bar padding to the mobile root`() {
        val main=Robolectric.buildActivity(MainActivity::class.java).get()
        main.setTheme(R.style.AppTheme)
        try {
            for(theme in listOf(MobileCameoTheme.GLASS,MobileCameoTheme.PEARL)) {
                setMainField(main,"theme",theme.foundation)
                MainActivity::class.java.getDeclaredMethod("applyMobileSystemBars").apply{isAccessible=true}.invoke(main)
                val flags=main.window.decorView.systemUiVisibility
                assertTrue(flags and View.SYSTEM_UI_FLAG_LAYOUT_STABLE!=0)
                assertTrue(flags and View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN!=0)
                assertTrue(flags and View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION!=0)
                assertEquals(theme==MobileCameoTheme.PEARL,flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR!=0)
                assertEquals(0,flags and (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION))
            }
        } finally {closeMainWorkers(main)}
    }

    private fun assertMobilePlaybackNavigation() {
        MobileCameoTheme.entries.forEach { theme -> withHost { activity ->
            val main = Robolectric.buildActivity(MainActivity::class.java).get()
            main.setTheme(R.style.AppTheme)
            try {
                setMainField(main, "theme", theme.foundation)
                val destinations = listOf("home", "movie", "series", "anime", "library", "search", "settings").map { key -> ConceptDestination(key, key) {} }
                val shell = MobileCameoRenderer(activity, theme).shell(destinations) { "home" }
                activity.setContentView(shell.root); stabilize(activity.window.decorView)
                @Suppress("UNCHECKED_CAST")
                val navigation = mainField(main, "navigationViews") as MutableMap<String, View>
                navigation.putAll(shell.navigationViews)
                val expectedKeys = listOf("home", "movie", "anime", "library", "search")
                fun bounds(view: View) = Rect(0, 0, view.width, view.height).also { shell.root.offsetDescendantRectToMyCoords(view, it) }
                val original = navigation.mapValues { bounds(it.value) }
                for (active in listOf(true, false, true, true, false, true)) {
                    invokeMain(main, "updatePlaybackNavigation", java.lang.Boolean.TYPE, active)
                    stabilize(activity.window.decorView)
                    assertEquals("${theme.title} retains exactly its five phone destinations", expectedKeys, navigation.keys.toList())
                    navigation.forEach { (key, cell) ->
                        assertTrue("${theme.title} $key remains visible and tappable", cell.width > 0 && cell.height > 0 && cell.isClickable)
                        assertEquals("${theme.title} $key is not squeezed by a Now playing row", original[key], bounds(cell))
                    }
                }
                val host = requireNotNull(navigation["home"]?.parent as? LinearLayout)
                val stale = TextView(activity).apply { tag = "nav:nowplaying"; text = "Stale Now playing" }
                host.addView(stale, LinearLayout.LayoutParams(-1, 35)); navigation["nowplaying"] = stale
                invokeMain(main, "updatePlaybackNavigation", java.lang.Boolean.TYPE, true)
                stabilize(activity.window.decorView)
                assertNull("${theme.title} removes a stale full-width playback cell", stale.parent)
                assertEquals(expectedKeys, navigation.keys.toList())
                navigation.forEach { (key, cell) -> assertEquals(original[key], bounds(cell)) }
            } finally { closeMainWorkers(main) }
        } }
    }

    private fun setMainField(main: MainActivity, name: String, value: Any?) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.set(main, value)
    private fun mainField(main: MainActivity, name: String): Any? = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(main)
    private fun invokeMain(main: MainActivity, name: String, type: Class<*>, value: Any) = MainActivity::class.java.getDeclaredMethod(name, type).apply { isAccessible = true }.invoke(main, value)

    private fun withAttachedControl(control: View, test: (View) -> Unit) = withHost { activity ->
        attachControl(activity, control); test(control)
    }

    private fun withHost(television: Boolean = false, touchMode: Boolean = !television, test: (Activity) -> Unit) {
        ShadowInstrumentation.getInstrumentation().setInTouchMode(touchMode)
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(R.style.AppTheme)
        shadowOf(activity.packageManager).setSystemFeature(PackageManager.FEATURE_TOUCHSCREEN, !television)
        shadowOf(requireNotNull(activity.getSystemService(UiModeManager::class.java))).setCurrentModeType(
            if (television) Configuration.UI_MODE_TYPE_TELEVISION else Configuration.UI_MODE_TYPE_NORMAL)
        controller.setup().visible()
        try { test(activity) }
        finally { controller.pause().stop().destroy(); ShadowInstrumentation.getInstrumentation().setInTouchMode(false) }
    }

    private fun attachControl(activity: Activity, target: View) {
        val container = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val sentinel = TextView(activity).apply {
            text = "Other focused control"; isFocusable = true; isFocusableInTouchMode = true
        }
        container.addView(sentinel, LinearLayout.LayoutParams(-1, 60))
        container.addView(target, LinearLayout.LayoutParams(-1, 90))
        activity.setContentView(container)
        measure(activity.window.decorView)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Control is attached to a real Android view root", target.isAttachedToWindow)
        assertTrue(sentinel.requestFocus())
        assertFalse("Target begins without focus", target.isFocused)
    }

    private fun measure(root: View) {
        val width = root.resources.displayMetrics.widthPixels.coerceAtLeast(390)
        val height = root.resources.displayMetrics.heightPixels.coerceAtLeast(540)
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, width, height)
    }

    private fun stabilize(root: View) {
        // The mobile shell applies inset padding after attachment, then requests another layout.
        repeat(3) { measure(root); shadowOf(Looper.getMainLooper()).idle() }
    }

    private fun touchOnce(target: View, x: Float = target.width / 2f, y: Float = target.height / 2f) {
        assertTrue("Touch target has a measured hit area", target.width > 0 && target.height > 0)
        assertTrue("Native touch dispatch uses touch mode", target.isInTouchMode)
        val start = SystemClock.uptimeMillis()
        for ((action, time) in listOf(MotionEvent.ACTION_DOWN to start, MotionEvent.ACTION_UP to start + 40)) {
            val event = MotionEvent.obtain(start, time, action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(target.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
    }

    private fun closeMainWorkers(main: MainActivity) {
        for (name in listOf("worker", "images", "authWorker")) (MainActivity::class.java.getDeclaredField(name)
            .apply { isAccessible = true }.get(main) as ExecutorService).shutdownNow()
    }

    private fun View.findViewsWithText(text: String): List<View> = arrayListOf<View>().also {
        findViewsWithText(it, text, View.FIND_VIEWS_WITH_TEXT)
    }
}
