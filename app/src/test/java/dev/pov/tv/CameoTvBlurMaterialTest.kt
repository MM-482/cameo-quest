package dev.pov.tv

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

/** The kit's material over Home's picture shows that picture, blurred, under its tint; on a plain page only the tint. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class CameoTvBlurMaterialTest {
    @Test fun `a button over Home's picture shows the picture blurred under the kit's tint`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(activity)
        val feather = CameoTvHomeFeather(activity)
        root.addView(feather, FrameLayout.LayoutParams(-1, -1))
        val button = View(activity).apply { background = CameoTvBlurMaterial(CameoTvKit.MATERIAL, 24f) }
        root.addView(button, FrameLayout.LayoutParams(384, 84).apply { leftMargin = 90; topMargin = 600 })
        activity.setContentView(root)
        fun layout() {
            root.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 1920, 1080)
            shadowOf(Looper.getMainLooper()).idle()
        }
        layout()
        fun middle(): Int = Bitmap.createBitmap(384, 84, Bitmap.Config.ARGB_8888).also { button.draw(Canvas(it)) }.getPixel(192, 42)
        val plain = middle()
        assertEquals("Without a picture only the tint", 0x80, Color.alpha(plain))
        val red = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        feather.follow(BitmapDrawable(activity.resources, red))
        val deadline = System.currentTimeMillis() + 5_000
        var shown = middle()
        while (Color.red(shown) < 60 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            layout()
            shown = middle()
        }
        assertEquals("The material is opaque over the picture", 255, Color.alpha(shown))
        // The picture is toned down (to 60%) before the tint, as tvOS's dark material keeps dark over bright art.
        assertTrue("The red picture shows through the tint: ${Integer.toHexString(shown)}", Color.red(shown) in 60..120 && Color.green(shown) < 40)
    }
}
