package dev.pov.tv

import android.app.Activity
import android.content.DialogInterface
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-television-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class CameoPanelsTest {
    @Test fun `TV lists keep native adapter access and apply ordinary and single-choice callbacks`() {
        withActivity { activity ->
            var chosen = -1
            val plain = CameoPanels.builder(activity).setTitle("Choose a format")
                .setItems(arrayOf("Series", "Movies")) { _, index -> chosen = index }
                .setNegativeButton("Cancel", null)
                .show()
            assertSame(plain, ShadowAlertDialog.getLatestAlertDialog())
            assertNotNull(plain.window?.decorView?.findViewWithTag<View>("cameo:tv-panel"))
            assertEquals("Movies", plain.listView.adapter.getItem(1))
            assertTrue(plain.listView.performItemClick(null, 1, 1))
            assertEquals(1, chosen)
            assertFalse(plain.isShowing)

            val single = CameoPanels.builder(activity).setTitle("Choose a genre")
                .setSingleChoiceItems(arrayOf("All", "Drama", "Fantasy"), 1) { _, index -> chosen = index }
                .setNegativeButton("Done", null)
                .show()
            try {
                assertTrue(single.listView.isItemChecked(1))
                assertTrue(single.listView.performItemClick(null, 2, 2))
                assertEquals(2, chosen)
                assertTrue(single.listView.isItemChecked(2))
                assertTrue(single.isShowing)
                assertTrue(single.getButton(DialogInterface.BUTTON_NEGATIVE).performClick())
                assertFalse(single.isShowing)
            } finally {
                single.dismiss()
            }
        }
    }

    @Test fun `TV forms mount the original input and permit the caller to replace Save behavior`() {
        withActivity { activity ->
            val entry = EditText(activity).apply { tag = "test:panel-input" }
            var saved = ""
            val dialog = CameoPanels.builder(activity).setTitle("Edit value").setView(entry)
                .setPositiveButton("Save", null).setNegativeButton("Cancel", null).create()
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            dialog.show()
            try {
                shadowOf(Looper.getMainLooper()).idle()
                val panel = requireNotNull(dialog.window?.decorView?.findViewWithTag<View>("cameo:tv-panel"))
                assertSame(entry, panel.findViewWithTag<EditText>("test:panel-input"))
                assertTrue(dialog.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                assertEquals(0, dialog.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
                val save = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
                save.setOnClickListener {
                    if (entry.text.isEmpty()) entry.error = "Enter a value"
                    else {
                        saved = entry.text.toString()
                        dialog.dismiss()
                    }
                }
                save.performClick()
                assertEquals("Enter a value", entry.error.toString())
                assertTrue(dialog.isShowing)
                entry.setText("Sample value")
                save.performClick()
                assertEquals("Sample value", saved)
                assertFalse(dialog.isShowing)
            } finally {
                dialog.dismiss()
            }
        }
    }

    @Test fun `progress messages update while open and cancellation dispatches both listeners`() {
        withActivity { activity ->
            val events = mutableListOf<String>()
            val dialog = CameoPanels.builder(activity).setTitle("Scanning folder").setMessage("Finding videos")
                .setOnCancelListener { events += "cancel" }.setOnDismissListener { events += "dismiss" }.show()
            try {
                dialog.setMessage("Found 4 videos")
                val message = dialog.window!!.decorView.findViewWithTag<TextView>("cameo:tv-panel:message")
                assertEquals("Found 4 videos", message.text.toString())
                dialog.cancel()
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(listOf("cancel", "dismiss"), events)
            } finally {
                dialog.dismiss()
            }
        }
    }

    @Test fun `a phone shows the iOS 27 alert of its one look`() {
        withActivity { activity ->
            val dialog = CameoPanels.builder(activity, television = false).setTitle("Confirmation")
                .setMessage("Proceed?").setPositiveButton("Continue", null).show()
            try {
                assertNull(dialog.window?.decorView?.findViewWithTag<View>("cameo:tv-panel"))
                assertNotNull(dialog.window?.decorView?.findViewWithTag<View>("cameo:phone-panel"))
                assertEquals("Continue", dialog.getButton(DialogInterface.BUTTON_POSITIVE).text.toString())
            } finally {
                dialog.dismiss()
            }
        }
    }

    @Test fun `a phone alert is answered with a button and an action sheet closes at a touch beside it`() {
        withActivity { activity ->
            val alert = CameoPanels.builder(activity, television = false).setTitle("Resume watching?")
                .setPositiveButton("Resume", null).setNegativeButton("Cancel", null).show() as CameoPhonePanel
            val sheet = CameoPanels.builder(activity, television = false).setTitle("Fool Night")
                .setItems(arrayOf("Play", "Mark watched"), null).show() as CameoPhonePanel
            try {
                fun outside(panel: CameoPhonePanel): Boolean {
                    val decor = panel.window!!.decorView
                    val start = android.os.SystemClock.uptimeMillis()
                    val event = android.view.MotionEvent.obtain(start, start, android.view.MotionEvent.ACTION_OUTSIDE, -40f, -40f, 0)
                    try { panel.onTouchEvent(event) } finally { event.recycle() }
                    shadowOf(Looper.getMainLooper()).idle()
                    return decor.isAttachedToWindow && panel.isShowing
                }
                assertTrue("A touch beside an alert leaves it up, as on iOS", outside(alert))
                assertFalse("A touch beside an action sheet closes it", outside(sheet))
            } finally {
                alert.dismiss()
                sheet.dismiss()
            }
        }
    }

    @Test fun `a phone alert with three actions runs the one that is touched`() {
        withActivity { activity ->
            val names = mapOf(DialogInterface.BUTTON_POSITIVE to "resume", DialogInterface.BUTTON_NEUTRAL to "start over",
                DialogInterface.BUTTON_NEGATIVE to "cancel")
            for ((which, name) in names) {
                val pressed = mutableListOf<String>()
                val dialog = CameoPanels.builder(activity, television = false).setTitle("Resume watching?")
                    .setMessage("Continue from 10:03?")
                    .setPositiveButton("Resume") { _, _ -> pressed += "resume" }
                    .setNeutralButton("Start over") { _, _ -> pressed += "start over" }
                    .setNegativeButton("Cancel") { _, _ -> pressed += "cancel" }.show()
                try {
                    shadowOf(Looper.getMainLooper()).idle()
                    val decor = dialog.window!!.decorView
                    decor.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST))
                    decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
                    val button = decor.findViewWithTag<View>("cameo:phone-panel:button:$which")
                    val box = android.graphics.Rect(0, 0, button.width, button.height)
                    (decor as android.view.ViewGroup).offsetDescendantRectToMyCoords(button, box)
                    assertTrue("$name has a size and a place inside the card: $box of ${decor.width}x${decor.height}",
                        box.width() > 100 && box.height() == 48 && box.bottom <= decor.height)
                    // A finger on the button, as the screen delivers it.
                    val start = android.os.SystemClock.uptimeMillis()
                    for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                        val event = android.view.MotionEvent.obtain(start, start + 40, action, box.exactCenterX(), box.exactCenterY(), 0)
                        try { decor.dispatchTouchEvent(event) } finally { event.recycle() }
                    }
                    shadowOf(Looper.getMainLooper()).idle()
                    assertEquals(listOf(name), pressed)
                    assertFalse(dialog.isShowing)
                } finally {
                    dialog.dismiss()
                }
            }
        }
    }

    private fun withActivity(block: (Activity) -> Unit) {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { owner -> block(owner.get()) }
    }
}
