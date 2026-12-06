package dev.pov.tv

import android.app.Activity
import android.app.Dialog
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.widget.FrameLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * On the Quest one pinch presses a control in a dialog. Cameo's pop-ups are windows of their own; a key that takes
 * focus on a first press (Search's keyboard) needed two pinches for each letter there (the owner's report, 2026-12-06).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-xhdpi")
class CameoQuestDialogPressTest {
    @Test fun `one pinch types a key in a dialog`() {
        assertTrue(CameoSpatial.active)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        var typed = 0
        val key = TextView(activity).apply {
            text = "a"
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            setOnClickListener { typed++ }
        }
        val other = TextView(activity).apply { text = "b"; isFocusable = true; isFocusableInTouchMode = true }
        val dialog = Dialog(activity).apply {
            setContentView(FrameLayout(activity).apply {
                addView(other, FrameLayout.LayoutParams(200, 100))
                addView(key, FrameLayout.LayoutParams(200, 100).apply { leftMargin = 300 })
            })
        }
        CameoSpatial.pointerFocus(dialog)
        dialog.show()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("focus starts elsewhere", other.requestFocus())

        val place = IntArray(2).also(key::getLocationInWindow)
        val x = place[0] + 100f
        val y = place[1] + 50f
        val callback = requireNotNull(dialog.window).callback
        fun press(action: Int) {
            val now = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(now, now, action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            callback.dispatchTouchEvent(event)
            event.recycle()
        }
        press(MotionEvent.ACTION_DOWN)
        press(MotionEvent.ACTION_UP)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("the key took focus as the pinch began", key.isFocused)
        assertEquals("one pinch typed one letter", 1, typed)
        dialog.dismiss()
    }
}
