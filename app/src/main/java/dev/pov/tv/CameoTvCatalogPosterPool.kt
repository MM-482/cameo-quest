package dev.pov.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout

/** The remote sees a stable slot for every title. Only nearby slots own a rendered poster. */
internal class CameoTvCatalogPosterPool(
    private val context: Context,
    theme: ThemeSpec,
    private val loadArtwork: (ImageView, String) -> Unit,
    private val releaseArtwork: (ImageView) -> Unit,
) {
    private val ui = ConceptUi(context, theme)
    private val palette = theme.palette
    private val controls = CameoTvControlStyle(ui, palette)
    private val available = ArrayDeque<Poster>()

    fun slot(
        tag: String,
        title: String,
        detail: String,
        artwork: String,
        artworkOrigin: String,
        onSelect: (ImageView) -> Unit,
    ): Slot = Slot(tag, title, detail, artwork, artworkOrigin, onSelect)

    internal inner class Slot(
        tag: String,
        private val title: String,
        private val detail: String,
        private val artwork: String,
        private val artworkOrigin: String,
        onSelect: (ImageView) -> Unit,
    ) : FrameLayout(this@CameoTvCatalogPosterPool.context) {
        private var content: Poster? = null
        private var inArtworkWindow = false
        val view: View get() = this

        init {
            this.tag = tag
            contentDescription = listOf(title, detail).filter(String::isNotBlank).joinToString(", ")
            descendantFocusability = FOCUS_BLOCK_DESCENDANTS
            isFocusable = true
            isFocusableInTouchMode = true
            // The focused picture grows over its neighbours and its name steps down below the cell.
            clipChildren = false
            clipToPadding = false
            setOnFocusChangeListener { view, focused ->
                view.translationZ = if (focused) ui.px(4).toFloat() else 0f
                content?.showFocus(focused, animate = true)
                if (!focused && !inArtworkWindow) releasePoster()
            }
            setOnClickListener {
                // Title loading follows this attached origin. Offscreen activation needs no artwork download.
                onSelect(attachPoster().art)
            }
        }

        fun attachedArtwork(): ImageView = attachPoster().art

        fun setInArtworkWindow(active: Boolean) {
            if (active == inArtworkWindow) return
            inArtworkWindow = active
            if (active) loadArtwork(attachPoster().art, artwork)
            else if (!isFocused) releasePoster()
        }

        override fun onDetachedFromWindow() {
            inArtworkWindow = false
            releasePoster()
            super.onDetachedFromWindow()
        }

        private fun attachPoster(): Poster {
            content?.let { return it }
            val poster = available.removeFirstOrNull() ?: Poster()
            content = poster
            poster.bind(title, detail, artworkOrigin)
            addViewInLayout(poster.view, -1, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT), true)
            if (width > 0 && height > 0) {
                poster.view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
                poster.view.layout(0, 0, width, height)
            }
            // After it is in its cell: at the page's edge the focused picture leans inward.
            poster.showFocus(isFocused, animate = false)
            invalidate()
            return poster
        }

        private fun releasePoster() {
            val poster = content ?: return
            content = null
            removeViewInLayout(poster.view)
            poster.unbind()
            if (available.size < MAX_SPARE_POSTERS) available.addLast(poster)
            invalidate()
        }
    }

    private inner class Poster {
        val view = FrameLayout(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            clipChildren = false
            clipToPadding = false
        }
        val art = FixedPosterArtwork(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val image = FrameLayout(context).apply {
            background = ui.rounded(controls.panel, 6)
            clipToOutline = true
            addView(art, FrameLayout.LayoutParams(-1, -1))
        }
        private val depth = CameoTvPosterDepth(image, 6,
            if (android.graphics.Color.luminance(palette.background) > .5f) 0xFF1C1C1E.toInt() else 0xFFF5F5F7.toInt(),
            growth = CameoTvRenderer.FOCUS_GROWTH)
        private val title = ui.text("", 14, palette.text, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val detail = ui.text("", 11, palette.muted).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val labels = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(ui.px(5), ui.px(7), ui.px(5), 0)
            addView(title, LinearLayout.LayoutParams(-1, -2))
            addView(detail, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.px(3) })
        }

        init {
            // The name and year step down as the grown picture reaches over their place.
            depth.follower = labels
            val gutter = ui.px(5)
            view.addView(image, FrameLayout.LayoutParams(-1, -1).apply { setMargins(gutter, gutter, gutter, 0) })
            view.addView(labels, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }

        fun bind(name: String, caption: String, origin: String) {
            title.text = name
            detail.text = caption
            detail.visibility = if (caption.isBlank()) View.GONE else View.VISIBLE
            val captionHeight = ui.px(if (caption.isBlank()) 31 else 43)
            image.layoutParams = (image.layoutParams as FrameLayout.LayoutParams).apply { bottomMargin = captionHeight }
            labels.layoutParams = labels.layoutParams.apply { height = captionHeight }
            art.setTag(R.id.cameo_artwork_origin, origin)
        }

        fun showFocus(focused: Boolean, animate: Boolean) {
            if (focused) depth.lean = lean()
            depth.focus(focused, animate)
        }

        /** The page cuts whatever passes its sides, so a picture in its first or last column grows inward. */
        private fun lean(): Int {
            val page = generateSequence(view.parent) { it.parent }.filterIsInstance<android.widget.ScrollView>().firstOrNull() ?: return 0
            if (!image.isLaidOut || image.width <= 0) return 0
            val at = IntArray(2).also(image::getLocationOnScreen)
            val edge = IntArray(2).also(page::getLocationOnScreen)
            val reach = ui.px(CameoTvRenderer.FOCUS_GROWTH) / 2 + ui.px(1)
            return when {
                at[0] - reach < edge[0] -> 1
                at[0] + image.width + reach > edge[0] + page.width -> -1
                else -> 0
            }
        }

        fun unbind() {
            releaseArtwork(art)
            art.setImageDrawable(null)
            art.setTag(R.id.cameo_artwork_origin, null)
            showFocus(focused = false, animate = false)
        }
    }

    private class FixedPosterArtwork(context: Context) : ImageView(context) {
        private var replacingArtwork = false

        override fun setImageDrawable(drawable: Drawable?) {
            val previous = replacingArtwork
            replacingArtwork = previous || isLaidOut && width > 0 && height > 0
            try { super.setImageDrawable(drawable) } finally { replacingArtwork = previous }
        }

        override fun setImageBitmap(bitmap: Bitmap?) {
            val previous = replacingArtwork
            replacingArtwork = previous || isLaidOut && width > 0 && height > 0
            try { super.setImageBitmap(bitmap) } finally { replacingArtwork = previous }
        }

        override fun requestLayout() {
            // The pooled card owns fixed bounds. An arriving image only changes its painted pixels.
            if (!replacingArtwork) super.requestLayout()
        }
    }

    private companion object {
        const val MAX_SPARE_POSTERS = 15
    }
}
