package dev.pov.tv

import android.app.Activity
import android.content.DialogInterface
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-television-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class CameoPortraitCreditsTest {
    private val image = CameoPortrait(
        thumbnailUrl = "https://upload.wikimedia.org/wikipedia/commons/thumb/1/12/Example_cast_photo.jpg/240px-Example_cast_photo.jpg",
        sourceUrl = "https://commons.wikimedia.org/wiki/File:Example_cast_photo.jpg",
        title = "Example cast photo",
        credit = "Portrait by a sample photographer with another creator credited for the original color adaptation. ".repeat(6).trim(),
        licenseLabel = "CC BY-SA 4.0",
        licenseUrl = "https://creativecommons.org/licenses/by-sa/4.0/",
    )
    private val credited = CameoPersonCredit("Q11", "Sample Actor", "cast", portrait = image)
    private val initialsOnly = CameoPersonCredit("Q12", "Another Actor", "cast")

    @Test fun `TV title cards reach photo credits and show the entire credit with its license and source`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        try {
            val section = LinearLayout(activity)
            activity.setContentView(section)
            val requests = mutableListOf<String>()
            var selected: CameoPersonCredit? = null
            CameoTvTitleExtras(activity, ThemeSpec.CAMEO_GLASS, { _, url -> requests += url })
                .cast(section, listOf(credited, initialsOnly)) { selected = it }

            val actor = section.findViewWithTag<View>("cameo-tv:cast:cast:${credited.name}")
            val button = section.findViewWithTag<Button>("cast:photo-credits")
            assertEquals(listOf(image.thumbnailUrl), requests)
            assertTrue(button.isFocusable)
            assertEquals(button.id, actor.nextFocusDownId)
            assertTrue(actor.performClick())
            assertEquals(credited, selected)

            assertTrue(button.performClick())
            val choices = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals(1, choices.listView.adapter.count)
            assertEquals("${credited.name} · ${image.title}", choices.listView.adapter.getItem(0))
            assertTrue(choices.listView.performItemClick(null, 0, 0))
            assertFalse(choices.isShowing)

            val detail = ShadowAlertDialog.getLatestAlertDialog()
            try {
                val scroll = detail.window!!.decorView.findViewWithTag<ScrollView>("cast:photo-credit-detail")
                assertTrue(scroll.isFocusable)
                val copy = scroll.getChildAt(0) as LinearLayout
                val credit = copy.getChildAt(1) as TextView
                assertEquals(image.credit, credit.text.toString())
                assertEquals(Int.MAX_VALUE, credit.maxLines)
                assertNull(credit.ellipsize)
                val lines = (0 until copy.childCount).map { (copy.getChildAt(it) as TextView).text.toString() }
                assertTrue(lines.containsAll(listOf(image.title, image.licenseLabel, image.licenseUrl, image.sourceUrl,
                    "Displayed as a cropped thumbnail.")))
                assertEquals("Photo page", detail.getButton(DialogInterface.BUTTON_NEUTRAL).text.toString())
                assertEquals("License", detail.getButton(DialogInterface.BUTTON_NEGATIVE).text.toString())
            } finally {
                detail.dismiss()
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun `phone photo credits omit people with initials and open on tap`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        try {
            assertNull(CameoPortraitCredits.action(activity, listOf(initialsOnly)))
            val button = requireNotNull(CameoPortraitCredits.action(activity, listOf(initialsOnly, credited)))
            activity.setContentView(button)
            assertTrue(button.performClick())
            val choices = ShadowAlertDialog.getLatestAlertDialog()
            try {
                assertNotNull(choices.window?.decorView?.findViewWithTag<View>("cameo:phone-panel"))
                assertEquals(1, choices.listView.adapter.count)
                assertTrue(choices.listView.adapter.getItem(0).toString().startsWith(credited.name))
            } finally {
                choices.dismiss()
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun `TMDb photo credits identify the provider and open terms from the credit details`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val tmdbImage = CameoPortrait(
            thumbnailUrl = "https://image.tmdb.org/t/p/w185/sample.jpg",
            sourceUrl = "https://www.themoviedb.org/person/12",
            title = "Sample Actor",
            credit = "Photo supplied by The Movie Database (TMDb).",
            licenseLabel = "TMDB Terms of Use",
            licenseUrl = "https://www.themoviedb.org/terms-of-use",
            provider = CameoPortraitProvider.TMDB,
        )
        try {
            val action = requireNotNull(CameoPortraitCredits.action(activity, listOf(credited.copy(portrait = tmdbImage)),
                ThemeSpec.CAMEO_GLASS))
            activity.setContentView(action)
            assertTrue(action.performClick())
            val list = ShadowAlertDialog.getLatestAlertDialog().listView
            assertTrue(list.performItemClick(null, 0, 0))
            val detail = ShadowAlertDialog.getLatestAlertDialog()
            try {
                val scroll = detail.window!!.decorView.findViewWithTag<ScrollView>("cast:photo-credit-detail")
                val copy = scroll.getChildAt(0) as LinearLayout
                val lines = (0 until copy.childCount).map { (copy.getChildAt(it) as TextView).text.toString() }
                assertTrue(lines.containsAll(listOf(CameoPortraitProvider.TMDB.sourceLabel, tmdbImage.credit,
                    tmdbImage.licenseLabel, tmdbImage.sourceUrl)))
                assertEquals("Terms", detail.getButton(DialogInterface.BUTTON_NEGATIVE).text.toString())
            } finally {
                detail.dismiss()
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
