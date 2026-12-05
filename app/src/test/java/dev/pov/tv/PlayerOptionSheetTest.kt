package dev.pov.tv

import android.app.Activity
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.view.FocusFinder
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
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
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class PlayerOptionSheetTest {
    @Test fun `unavailable track remains focusable without selecting it or closing the explanation`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        var unsupportedRequests = 0
        var supportedRequests = 0
        val dialog = PlayerOptionSheet.create(owner.get(), "Audio", "2 tracks · 1 unavailable", listOf(
            PlayerSheetChoice("Japanese · Unavailable: unsupported codec", selectable = false) { unsupportedRequests++ },
            PlayerSheetChoice("English · AAC") { supportedRequests++ }
        ), 0xFF00D5ED.toInt())
        try {
            dialog.show()
            shadowOf(Looper.getMainLooper()).idle()
            val unavailable = dialog.window!!.decorView.findViewWithTag<Button>("pov_sheet_choice_0")
            assertTrue(unavailable.isFocusable)
            assertTrue(unavailable.requestFocus())
            unavailable.performClick()
            assertEquals(0, unsupportedRequests)
            assertTrue(dialog.isShowing)
            dialog.window!!.decorView.findViewWithTag<Button>("pov_sheet_choice_1").performClick()
            assertEquals(1, supportedRequests)
            assertFalse(dialog.isShowing)
        } finally { dialog.dismiss(); owner.pause().stop().destroy() }
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-port-mdpi")
    fun `glass sheet keeps a narrow large text list scrollable and preserves choice state`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val label = "Japanese commentary and surround sound\nDetailed codec information\nOriginal spoken language"
        var requests = 0
        val dialog = PlayerOptionSheet.create(owner.get(), "Audio tracks", "Choose the spoken language.",
            listOf(PlayerSheetChoice(label, checked = true) { requests++ },
                PlayerSheetChoice("Unavailable track", selectable = false) { requests++ }) +
                List(15) { PlayerSheetChoice("Alternative language ${it + 1}") {} },
            0xFF00D5ED.toInt(), CameoDesign.MIDNIGHT_PREMIERE)
        try {
            dialog.show()
            shadowOf(Looper.getMainLooper()).idle()
            val window = dialog.window!!
            val content = window.decorView.findViewWithTag<LinearLayout>("pov_player_sheet")
            val selected = content.findViewWithTag<Button>("pov_sheet_choice_0")
            val unavailable = content.findViewWithTag<Button>("pov_sheet_choice_1")
            val scroll = content.getChildAt(1) as ScrollView
            selected.textSize = 27f
            content.measure(View.MeasureSpec.makeMeasureSpec(window.attributes.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.AT_MOST))
            content.layout(0, 0, content.measuredWidth, content.measuredHeight)

            assertEquals(296, window.attributes.width)
            assertEquals("Audio tracks", content.accessibilityPaneTitle)
            assertTrue(content.height < 500)
            assertTrue(scroll.height > 0 && scroll.getChildAt(0).height > scroll.height)
            assertTrue(selected.lineCount > 2 && selected.height > 48)
            assertEquals(label, selected.text.toString())
            assertTrue(selected.createAccessibilityNodeInfo().isSelected)
            assertTrue(unavailable.isFocusable)
            assertFalse(unavailable.createAccessibilityNodeInfo().isEnabled)
            unavailable.performClick()
            assertEquals(0, requests)
            assertTrue(dialog.isShowing)
            selected.performClick()
            assertEquals(1, requests)
            assertFalse(dialog.isShowing)
        } finally { dialog.dismiss(); owner.pause().stop().destroy() }
    }

    @Test
    @Config(qualifiers = "w700dp-h320dp-land-mdpi")
    fun `glass track list keeps its heading and actions usable in short landscape`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        var selections = 0
        val dialog = PlayerOptionSheet.create(owner.get(), "Audio", "Choose a track.",
            List(12) { index -> PlayerSheetChoice("Language ${index + 1}", checked = index == 4) { selections++ } },
            0xFF00D5ED.toInt(), CameoDesign.DEEP_CURRENT)
        try {
            dialog.show()
            shadowOf(Looper.getMainLooper()).idle()
            val window = dialog.window!!
            val content = window.decorView.findViewWithTag<LinearLayout>("pov_player_sheet")
            val scroll = content.findViewWithTag<ScrollView>("pov_player_sheet_scroll")
            content.measure(View.MeasureSpec.makeMeasureSpec(window.attributes.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.AT_MOST))
            content.layout(0, 0, content.measuredWidth, content.measuredHeight)

            assertTrue(content.height <= 296)
            assertTrue("The list must have room for at least two full choices", scroll.height >= 96)
            assertTrue(scroll.getChildAt(0).height > scroll.height)
            val selected = content.findViewWithTag<Button>("pov_sheet_choice_4")
            assertEquals("Language 5", selected.text.toString())
            assertTrue(selected.isSelected)
            selected.performClick()
            assertEquals(1, selections)
            assertFalse(dialog.isShowing)
        } finally { dialog.dismiss(); owner.pause().stop().destroy() }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun `remote focus follows audio or Cast choice when the live list is refreshed`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val dialog = PlayerOptionSheet.create(owner.get(), "Audio", "Choose a track.",
            listOf(PlayerSheetChoice("New track") {}, PlayerSheetChoice("Default", checked = true) {},
                PlayerSheetChoice("Playing", focusKey = "same track") {}),
            0xFF00D5ED.toInt(), preferredKey = "same track", continuing = true)
        try {
            dialog.show()
            shadowOf(Looper.getMainLooper()).idle()
            val choice = dialog.window!!.decorView.findViewWithTag<Button>("pov_sheet_choice_2")
            assertSame(choice, dialog.currentFocus)
            dialog.onBackPressed()
            assertFalse(dialog.isShowing)
        } finally { dialog.dismiss(); owner.pause().stop().destroy() }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun `fullscreen More and refreshing Audio share one window until a track is picked`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val dialog = FullscreenPlayerOptionDialog(owner.get())
        val looper = shadowOf(Looper.getMainLooper())
        val design = CameoDesign.MIDNIGHT_PREMIERE
        var dismissals = 0
        var detaches = 0
        var selections = 0
        val preferredTrack = "track:alternate"
        val automatic = PlayerSheetChoice("Automatic", checked = true) {}
        val alternate = PlayerSheetChoice("English · Commentary", focusKey = preferredTrack) { selections++ }
        dialog.setOnDismissListener { dismissals++ }

        fun panel() = requireNotNull(dialog.window!!.decorView.findViewWithTag<View>("pov_player_sheet"))
        fun choice(index: Int) = requireNotNull(panel().findViewWithTag<Button>("pov_sheet_choice_$index"))

        try {
            PlayerOptionSheet.presentFullscreen(dialog, "Playback options", "", listOf(
                PlayerSheetChoice("Audio") {
                    PlayerOptionSheet.presentFullscreen(dialog, "Audio", "", listOf(automatic, alternate),
                        design.palette.accent, design)
                },
            ), design.palette.accent, design)
            dialog.show()
            looper.idle()
            val decor = dialog.window!!.decorView
            assertTrue(decor.isAttachedToWindow)
            decor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) = Unit
                override fun onViewDetachedFromWindow(view: View) { detaches++ }
            })

            assertEquals("Playback options", panel().accessibilityPaneTitle)
            choice(0).performClick()
            looper.idle()
            assertTrue(dialog.isShowing)
            assertSame(decor, dialog.window!!.decorView)
            assertEquals(0, detaches)
            assertEquals(0, dismissals)
            assertEquals("Audio", panel().accessibilityPaneTitle)
            assertTrue(choice(1).requestFocus())

            PlayerOptionSheet.presentFullscreen(dialog, "Audio", "", listOf(
                PlayerSheetChoice("New track") {}, automatic, alternate,
            ), design.palette.accent, design, preferredKey = preferredTrack, continuing = true)
            val refreshed = panel()
            assertEquals(1f, refreshed.alpha, 0f)
            assertEquals(0f, refreshed.translationY, 0f)
            looper.idle()
            assertSame(decor, dialog.window!!.decorView)
            assertEquals(0, detaches)
            assertEquals(0, dismissals)
            assertEquals(1f, refreshed.alpha, 0f)
            assertEquals(0f, refreshed.translationY, 0f)
            val chosenTrack = choice(2)
            assertSame(chosenTrack, dialog.currentFocus)

            chosenTrack.performClick()
            if (dialog.isShowing) chosenTrack.performClick()
            looper.idleFor(Duration.ofMillis(500))
            assertEquals(1, selections)
            assertFalse(dialog.isShowing)
            assertEquals(1, dismissals)
            assertEquals(1, detaches)
        } finally { dialog.dismiss(); owner.pause().stop().destroy() }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun `Back dismisses the fullscreen options once without selecting a row`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val dialog = FullscreenPlayerOptionDialog(owner.get())
        val looper = shadowOf(Looper.getMainLooper())
        val design = CameoDesign.MIDNIGHT_PREMIERE
        var dismissals = 0
        var selections = 0
        dialog.setOnDismissListener { dismissals++ }
        try {
            PlayerOptionSheet.presentFullscreen(dialog, "Audio", "",
                listOf(PlayerSheetChoice("English") { selections++ }), design.palette.accent, design)
            dialog.show()
            looper.idle()
            assertTrue(dialog.isShowing)
            dialog.onBackPressed()
            looper.idleFor(Duration.ofMillis(500))
            assertFalse(dialog.isShowing)
            assertEquals(0, selections)
            assertEquals(1, dismissals)
        } finally { dialog.dismiss(); owner.pause().stop().destroy() }
    }

    @Test fun `track rows show playback state plainly and preserve the full accessibility label`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val description = "1. English [en] · AAC · 2 ch · Selected for playback"
        val design = CameoDesign.PRINT_EDITION
        val dialog = PlayerOptionSheet.create(owner.get(), "Audio", "", listOf(
            PlayerSheetChoice("Automatic", checked = true, presentation = PlayerSheetRowText("Automatic")) {},
            PlayerSheetChoice(description, presentation = PlayerSheetRowText("English", "AAC · Stereo", "Playing")) {}
        ), design.palette.accent, design)
        try {
            dialog.show()
            shadowOf(Looper.getMainLooper()).idle()
            val sheet = dialog.window!!.decorView
            val automatic = sheet.findViewWithTag<Button>("pov_sheet_choice_0")
            val english = sheet.findViewWithTag<Button>("pov_sheet_choice_1")
            assertTrue(automatic.isSelected)
            assertFalse(english.isSelected)
            assertEquals("English  Playing\nAAC · Stereo", english.text.toString())
            assertEquals(description, english.contentDescription.toString())
            assertTrue(Color.luminance(english.currentTextColor) > .75f)
        } finally { dialog.dismiss(); owner.pause().stop().destroy() }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun `themed TV sheet keeps Print Edition controls readable and remote choices reachable`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val unavailableLabel = "Japanese commentary\nUnavailable codec\nAlternate spoken language"
        var unavailableActions = 0
        var acceptedActions = 0
        val choices = listOf(
            PlayerSheetChoice("English AAC", checked = true) {},
            PlayerSheetChoice(unavailableLabel, selectable = false) { unavailableActions++ }
        ) + List(12) { index -> PlayerSheetChoice("Alternative track ${index + 1}") { acceptedActions++ } }
        val design = CameoDesign.PRINT_EDITION
        val dialog = PlayerOptionSheet.create(owner.get(), "Audio tracks", "Choose the spoken language.", choices,
            design.palette.accent, design, continuing = true)
        try {
            dialog.show()
            shadowOf(Looper.getMainLooper()).idle()
            val window = dialog.window!!
            val content = window.decorView.findViewWithTag<LinearLayout>("pov_player_sheet")
            val scroll = content.findViewWithTag<ScrollView>("pov_player_sheet_scroll")
            fun choice(index: Int) = content.findViewWithTag<Button>("pov_sheet_choice_$index")
            val selected = choice(0)
            val unavailable = choice(1)
            val last = choice(choices.lastIndex)
            content.measure(View.MeasureSpec.makeMeasureSpec(window.attributes.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.AT_MOST))
            content.layout(0, 0, content.measuredWidth, content.measuredHeight)

            assertEquals(568, window.attributes.width)
            @Suppress("DEPRECATION")
            assertEquals(android.graphics.PixelFormat.TRANSLUCENT, content.background.opacity)
            assertEquals(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, window.attributes.gravity)
            assertEquals("Audio tracks", content.accessibilityPaneTitle)
            assertTrue(content.height + window.attributes.y <= 540)
            assertTrue(scroll.height >= 104 && scroll.getChildAt(0).height > scroll.scrollY + scroll.height)
            assertSame(selected, dialog.currentFocus)
            assertTrue(selected.createAccessibilityNodeInfo().isSelected)
            assertTrue(selected.isFocusableInTouchMode)
            assertFalse(selected.defaultFocusHighlightEnabled)
            assertTrue(selected.height >= 52)
            assertTrue(Color.luminance(selected.currentTextColor) > .75f)

            assertEquals(unavailableLabel, unavailable.text.toString())
            assertTrue(unavailable.lineCount >= 3 && unavailable.height > 52)
            assertTrue(unavailable.isFocusableInTouchMode)
            assertFalse(unavailable.createAccessibilityNodeInfo().isEnabled)
            assertTrue(Color.luminance(unavailable.currentTextColor) > .4f)
            assertSame(unavailable, FocusFinder.getInstance().findNextFocus(scroll, selected, View.FOCUS_DOWN))
            assertTrue(unavailable.requestFocus())
            assertSame(unavailable, dialog.currentFocus)
            unavailable.performClick()
            assertEquals(0, unavailableActions)
            assertTrue(dialog.isShowing)

            scroll.scrollTo(0, scroll.getChildAt(0).height - scroll.height)
            assertTrue(scroll.scrollY > 0)
            assertTrue(last.requestFocus())
            assertSame(last, dialog.currentFocus)
            val lastBounds = Rect().also { last.getDrawingRect(it); scroll.offsetDescendantRectToMyCoords(last, it) }
            val viewport = Rect().also { scroll.getDrawingRect(it) }
            assertTrue(viewport.contains(lastBounds))
            last.performClick()
            assertEquals(1, acceptedActions)
            assertFalse(dialog.isShowing)
        } finally { dialog.dismiss(); owner.pause().stop().destroy() }
    }

    @Test
    @Config(qualifiers = "w720dp-h820dp-port-mdpi")
    fun `glass sheet stays capped and centered across an unfolded display`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val dialog = PlayerOptionSheet.create(owner.get(), "Playback options", "",
            listOf(PlayerSheetChoice("Return to video") {}), 0xFF00D5ED.toInt(), CameoDesign.DEEP_CURRENT)
        try {
            dialog.show()
            shadowOf(Looper.getMainLooper()).idle()
            val attributes = dialog.window!!.attributes
            assertEquals(560, attributes.width)
            assertEquals(android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL, attributes.gravity)
        } finally { dialog.dismiss(); owner.pause().stop().destroy() }
    }
}
