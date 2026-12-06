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
    /** A focused alert button or option: white at 75% (visionOS's hover on the Quest). */
    val PLATE_ALERT: Int get() = if (CameoSpatial.active) VISION_HOVER else 0xBFFFFFFF.toInt()
    /** A focused button or list row: white at 90% (visionOS's hover on the Quest). */
    val PLATE: Int get() = if (CameoSpatial.active) VISION_HOVER else 0xE6FFFFFF.toInt()
    /** A focused context-menu row: white at 95% (visionOS's hover on the Quest). */
    val PLATE_MENU: Int get() = if (CameoSpatial.active) VISION_HOVER else 0xF2FFFFFF.toInt()
    /**
     * visionOS (Apple's visionOS 26 kit), as Cameo's Quest window shows it: a control at rest stands on a soft platter
     * (white at 6% lightened and #5E5E5E at 18% in Colour Dodge over the glass, about white at 10% here); what the
     * pointer rests on brightens with the kit's hover glow (about white at 22%) and keeps its white type, instead of
     * tvOS's white plate with black type. Lists' symbols are the kit's blue.
     */
    const val VISION_PLATTER = 0x1AFFFFFF
    const val VISION_HOVER = 0x38FFFFFF
    const val VISION_TEXT = 0xF5FFFFFF.toInt()
    const val VISION_BLUE = 0xFF0091FF.toInt()
    /** A focused player tab. */
    const val PLATE_PLAYER = 0xFFEBEBEB.toInt()
    /** Type on a focused plate: black on tvOS's white plate; white on visionOS's hover. */
    val INK: Int get() = if (CameoSpatial.active) VISION_TEXT else 0xFF000000.toInt()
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
