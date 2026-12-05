package dev.pov.tv

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

/** Photo attribution and provider links for portraits displayed in a cast section. */
internal object CameoPortraitCredits {
    const val TMDB_NOTICE = "This product uses the TMDb API but is not endorsed or certified by TMDb."

    fun action(context: Context, people: List<CameoPersonCredit>, tvTheme: ThemeSpec? = null): Button? {
        val credits = people.mapNotNull { person -> person.portrait?.let { person.name to it } }
            .distinctBy { (name, image) -> name to image.sourceUrl }
        if (credits.isEmpty()) return null

        return Button(context).apply {
            id = View.generateViewId()
            tag = "cast:photo-credits"
            text = "Photo credits"
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            isFocusable = true
            isFocusableInTouchMode = true
            includeFontPadding = false
            stateListAnimator = null
            backgroundTintList = null
            if (tvTheme != null) {
                val ui = ConceptUi(context, tvTheme)
                val controls = CameoTvControlStyle(ui, tvTheme.palette)
                minimumHeight = ui.px(36)
                setPaddingRelative(ui.px(14), 0, ui.px(14), 0)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(ui.px(13).toFloat()))
                typeface = ui.font(600)
                setTextColor(controls.labelColors())
                background = controls.buttonSurface(10)
                defaultFocusHighlightEnabled = false
            } else {
                CameoPhoneKit.apply(this, CameoPhoneKit.FOOTNOTE)
                minimumHeight = dp(context, 44)
                val inset = dp(context, 16)
                setPaddingRelative(inset, 0, inset, 0)
                setTextColor(MobileCameoTheme.only.palette.accent)
                background = CameoPhoneKit.pressable(CameoPhoneKit.capsule(CameoPhoneKit.FILL_SECONDARY),
                    CameoPhoneKit.capsule(Color.WHITE))
            }
            setOnClickListener {
                CameoPanels.builder(context, tvTheme, television = tvTheme != null)
                    .setTitle("Photo credits")
                    .setItems(credits.map { (name, image) -> "$name · ${image.title}" }.toTypedArray()) { _, index ->
                        val (name, image) = credits[index]
                        showCredit(context, name, image, tvTheme)
                    }
                    .setNegativeButton("Close", null)
                    .show()
            }
        }
    }

    private fun showCredit(context: Context, name: String, image: CameoPortrait, tvTheme: ThemeSpec?) {
        val ui = tvTheme?.let { ConceptUi(context, it) }
        fun field(value: String, heading: Boolean): TextView = (if (ui != null) {
            ui.text(value, if (heading) 15 else 14, ThemeSpec.CAMEO_GLASS.palette.text, heading)
        } else {
            CameoPhoneKit.text(context, value, if (heading) CameoPhoneKit.HEADLINE else CameoPhoneKit.BODY,
                CameoPhoneKit.LABEL)
        }).apply {
            maxLines = Int.MAX_VALUE
            ellipsize = null
            if (heading && android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }

        val details = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(field(image.title, heading = true))
            addView(field(image.credit, heading = false))
            addView(field(image.licenseLabel, heading = true))
            addView(field(image.licenseUrl, heading = false))
            addView(field(image.provider.sourceLabel, heading = true))
            addView(field(image.sourceUrl, heading = false))
            addView(field("Displayed as a cropped thumbnail.", heading = false))
            for (index in 1 until childCount) {
                val item = getChildAt(index)
                item.layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = ui?.px(7) ?: dp(context, 7)
                }
            }
        }
        val scroll = ScrollView(context).apply {
            id = View.generateViewId()
            tag = "cast:photo-credit-detail"
            isFocusable = tvTheme != null
            isFocusableInTouchMode = tvTheme != null
            addView(details, FrameLayout.LayoutParams(-1, -2))
        }
        val dialog = CameoPanels.builder(context, tvTheme, television = tvTheme != null)
            .setTitle("Photo credit for $name")
            .setView(scroll)
            .setNeutralButton("Photo page") { _, _ -> openLink(context, image.sourceUrl) }
            .setNegativeButton(if (image.provider == CameoPortraitProvider.TMDB) "Terms" else "License") { _, _ ->
                openLink(context, image.licenseUrl)
            }
            .setPositiveButton("Done", null)
            .show()
        if (tvTheme != null) {
            // The text scrolls with the D-pad before focus moves to the links below it.
            scroll.requestFocus()
            for (action in listOf(DialogInterface.BUTTON_NEUTRAL, DialogInterface.BUTTON_NEGATIVE, DialogInterface.BUTTON_POSITIVE)) {
                dialog.getButton(action)?.nextFocusUpId = scroll.id
            }
        }
    }

    private fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density).roundToInt()

    private fun openLink(context: Context, address: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "Open this link in a web browser.", Toast.LENGTH_SHORT).show()
        }
    }
}
