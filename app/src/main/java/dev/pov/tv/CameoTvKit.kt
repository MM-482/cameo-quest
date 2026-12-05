package dev.pov.tv

/**
 * The colours of Apple's tvOS design kit (the tvOS UI library for Figma), read from the kit itself. Sizes are kept
 * beside the views they measure, in Cameo's 960-wide units (kit points / 2).
 */
internal object CameoTvKit {
    /** The kit's material behind bars, panels, alerts and resting buttons: #1E1E1E at 50% over a blur. */
    const val MATERIAL = 0x801E1E1E.toInt()
    /** The hairline of light on a panel's edge: white at 10%. */
    const val MATERIAL_EDGE = 0x1AFFFFFF
    /** The dimmed screen behind an alert or a full-screen entry: #1E1E1E at 70%. */
    const val DIM = 0xB31E1E1E.toInt()
    /** A focused tab. */
    const val PLATE_TAB = 0xFFD0D1D3.toInt()
    /** The selected tab while focus is elsewhere: the same at 50%. */
    const val PLATE_TAB_SELECTED = 0x80D0D1D3.toInt()
    /** A focused alert button or option: white at 75%. */
    const val PLATE_ALERT = 0xBFFFFFFF.toInt()
    /** A focused button or list row: white at 90%. */
    const val PLATE = 0xE6FFFFFF.toInt()
    /** A focused context-menu row: white at 95%. */
    const val PLATE_MENU = 0xF2FFFFFF.toInt()
    /** A focused player tab. */
    const val PLATE_PLAYER = 0xFFEBEBEB.toInt()
    /** Type on a focused plate. */
    const val INK = 0xFF000000.toInt()
    const val TEXT = 0xFFFFFFFF.toInt()
    /** Secondary type: white at 50%. Tertiary: white at 30%. */
    const val TEXT_SECONDARY = 0x80FFFFFF.toInt()
    const val TEXT_TERTIARY = 0x4DFFFFFF
    /** A tab that is neither selected nor focused. */
    const val TAB_RESTING = 0xFF999999.toInt()
    /** Glyphs and labels over video. */
    const val PLAYER_TEXT = 0xFFEBEBEB.toInt()
    /** A resting alert button (#2C2C2E) and option row (#0F0F0F), which the kit adds to what lies behind. */
    const val ALERT_BUTTON = 0xFF2C2C2E.toInt()
    const val ALERT_OPTION = 0xFF0F0F0F.toInt()
    /** A picture's inner hairline (white at 16%) and a progress bar's track and fill. */
    const val PICTURE_EDGE = 0x29FFFFFF
    const val PROGRESS_TRACK = 0x80828282.toInt()
    const val PROGRESS = 0x80FEFDFF.toInt()
    /** A sidebar glyph's circle at rest (white at 10%) and under focus. */
    const val GLYPH_DISC = 0x1AFFFFFF
    const val GLYPH_DISC_FOCUSED = 0xFFD1D1D6.toInt()

    /** A rounded plate that is added to the colours behind it (the kit's Linear Dodge), for resting alert buttons. */
    class Added(private val color: Int, private val radius: Float) : android.graphics.drawable.Drawable() {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            this.color = this@Added.color
            if (android.os.Build.VERSION.SDK_INT >= 29) blendMode = android.graphics.BlendMode.PLUS
            else this.color = (this@Added.color and 0x00FFFFFF) or 0x33000000
        }
        override fun draw(canvas: android.graphics.Canvas) {
            val box = bounds
            canvas.drawRoundRect(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat(), radius, radius, paint)
        }
        override fun getOutline(outline: android.graphics.Outline) = outline.setRoundRect(bounds, radius)
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: android.graphics.ColorFilter?) = Unit
        @Deprecated("Drawable opacity") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }
}
