package dev.pov.tv

import android.app.UiModeManager
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.os.Build
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.*
import dev.pov.tv.data.MediaItemData
import kotlin.math.roundToInt

internal object CameoDevice {
    fun isTelevision(context: Context) = (context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION ||
        (context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)
        ?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
        (!context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN) &&
            context.resources.configuration.screenWidthDp >= 600)
}

// Enum names are stored on phones. The current designs keep these preference keys.
internal enum class MobileCameoTheme(val design: CameoDesign, val foundation: ThemeSpec) {
    GLASS(CameoDesign.AFTER_HOURS, ThemeSpec.GLASS), CINEMA(CameoDesign.MARQUEE, ThemeSpec.PREMIERE),
    SLATE(CameoDesign.STILLWATER, ThemeSpec.ESSENTIAL), PEARL(CameoDesign.PRINT_EDITION, ThemeSpec.ATELIER),
    AURORA(CameoDesign.SIGNAL, ThemeSpec.HORIZON),
    MIDNIGHT_PREMIERE(CameoDesign.MIDNIGHT_PREMIERE, ThemeSpec.CAMEO_GLASS),
    VELVET_HOUSE(CameoDesign.VELVET_HOUSE, ThemeSpec.CAMEO_CINEMA),
    DEEP_CURRENT(CameoDesign.DEEP_CURRENT, ThemeSpec.CAMEO_SLATE);
    val title get() = design.title
    val palette get() = design.palette
    /** Space page content keeps at the bottom for the tab bar on an upright screen. */
    val bottomNavigationClearanceDp get() = if (design.isGlass) CameoPhoneKit.TAB_BAR_ABOVE + CameoPhoneKit.TAB_BAR + 8 else 64
    /** The same for the screen as it is now: one wider than tall has the tabs at its side, not along the bottom. */
    fun bottomClearanceDp(context: Context) = if (design.isGlass) CameoPhoneKit.screen(context).bottomClearance else 64

    companion object {
        /** The phone uses one dark appearance with glass controls and a blue accent. */
        val only get() = DEEP_CURRENT
        /** Every design the old chooser listed. The chooser is no longer reachable. */
        val selectable get() = listOf(GLASS, PEARL, AURORA, CINEMA, SLATE, MIDNIGHT_PREMIERE, VELVET_HOUSE, DEEP_CURRENT)
        fun from(theme: ThemeSpec) = entries.firstOrNull { it.foundation == theme } ?: GLASS
    }
}

/** Responsive native layouts for Cameo's phone designs. */
internal class MobileCameoRenderer(private val context: Context, private val theme: MobileCameoTheme) {
    private val p = theme.palette
    private val widthDp = context.resources.configuration.screenWidthDp.takeIf { it > 0 }
        ?: (context.resources.displayMetrics.widthPixels / context.resources.displayMetrics.density).roundToInt()
    private val scale = (widthDp / 390f).coerceIn(.82f, 1.25f)
    private val premiere = CameoPremiereLayout.forScreen(context, theme)
    private val glass = theme.design.isGlass
    /** Apple's iOS 27 measures for this screen. The glass designs are laid out to them. */
    private val kit = CameoPhoneKit.screen(context)
    /** The glass designs without their own reference layout follow the kit throughout. */
    private val kitLayout = glass && premiere == null
    private val inset = premiere?.contentInset ?: when {
        glass -> kit.margin
        theme == MobileCameoTheme.CINEMA -> 10
        theme == MobileCameoTheme.SLATE -> 11
        theme == MobileCameoTheme.AURORA -> 14
        else -> 12
    }
    /** What page content keeps clear at the right edge: the rail's column on a screen wider than tall. */
    private val endClearance = if (glass) kit.endClearance else 0
    private var navigationBar: View? = null
    private var heroBackdrop: MobileHeroBackdrop? = null
    private var topFade: View? = null
    private var toolbar: View? = null
    private var toolbarTitle: TextView? = null
    private var categoryBar: View? = null
    /** The tab bar's (or the rail's) capsule, whose selection glides, and where a place stands in it. */
    private var tabCapsule: CameoLensLayout? = null
    private var tabIndex: (String) -> Int = { -1 }
    /** Goes one place along the bar across the top: 1 towards Library, -1 towards Home. */
    private var stepCategory: ((Int) -> Unit)? = null
    /** The places of the bar across the top, in its order. */
    private var barKeys: List<String> = emptyList()
    private var currentPlace: () -> String = { "" }
    private var pageStage: FrameLayout? = null
    /** The slide between two places that a finger is making, or that is settling after it let go. */
    private var sliding: PageSlide? = null
    /**
     * Shows another place's page in a host of its own, so the page slides with the finger instead of changing
     * after it. Set by the screen that owns the pages; without it a swipe still goes to the next place on release.
     */
    var pageSlide: MobilePageSlide? = null

    private class PageSlide(val from: String, val to: String?, val side: Int, val outgoing: ScrollView,
        val incoming: MobilePageHost?, val picture: Int) {
        var offset = 0f
        var settling = false
    }
    /**
     * How tall Home's picture stands below the status bar on the iOS 27 layout: half of an upright screen and a
     * little over half of one held sideways, so the shelves under it are in view without scrolling.
     */
    private val kitHeroHeight = if (kit.widthDp > kit.heightDp) (kit.heightDp * .54f).roundToInt().coerceAtLeast(230)
        else (kit.heightDp * .5f).roundToInt().coerceIn(340, 560)
    /** A shelf's poster: a little over three across a phone, wider on a foldable's larger screens. */
    private val kitPosterWidth = if (kit.large) 144 else 112
    private val chrome by lazy { CameoGlassChrome(context, theme.design) }
    private val glassRadius = if (theme == MobileCameoTheme.VELVET_HOUSE) 8 else 26
    private val glassHeroHeight get() = premiere?.browseHero ?: scaled(393)
    private val glassContentTop get() = premiere?.browseContentTop ?: kit.contentTop
    private val immersive = theme == MobileCameoTheme.GLASS || glass
    private val contentTop = if (kitLayout) kit.contentTop else if (theme == MobileCameoTheme.SLATE) 96 else 92
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
    private fun scaled(value: Int) = (value * scale).roundToInt()
    private fun shape(color: Int, radius: Int, border: Int = Color.TRANSPARENT) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (border != Color.TRANSPARENT) setStroke(dp(1), border)
    }
    private fun gradient(colors: IntArray, radius: Int = 0, border: Int = Color.TRANSPARENT) = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM, colors).apply {
        cornerRadius = dp(radius).toFloat(); if (border != Color.TRANSPARENT) setStroke(dp(1), border)
    }
    private fun font(weight: Int = 400, serif: Boolean = false): Typeface {
        val path = if (serif) "fonts/InstrumentSerif-Regular.ttf" else "fonts/Inter-Variable.ttf"
        return synchronized(fonts) { fonts.getOrPut("$path:$weight") {
            runCatching { Typeface.Builder(context.assets, path).apply {
                if (!serif) setFontVariationSettings("'wght' $weight")
            }.setWeight(if (serif) 400 else weight).build() }
                .getOrElse { Typeface.create(if (serif) "serif" else "sans-serif", if (weight >= 600 && !serif) Typeface.BOLD else Typeface.NORMAL) }
        } }
    }
    private fun text(value: String, size: Int, color: Int = p.text, weight: Int = 400, serif: Boolean = false) = TextView(context).apply {
        text = value; setTextSize(TypedValue.COMPLEX_UNIT_SP, size.toFloat()); setTextColor(color)
        typeface = font(weight, serif); includeFontPadding = false
        if (kitLayout && !serif) CameoPhoneKit.apply(this, CameoPhoneKit.nearest(size.toFloat()), weight = weight)
    }
    private fun action(value: String, primary: Boolean = false, run: () -> Unit): TextView = text(value, 15,
        if (primary) p.buttonText else p.text, if (primary) 650 else 500).apply {
        minHeight = dp(48); gravity = Gravity.CENTER; isClickable = true; isFocusable = true
        setPadding(dp(10), 0, dp(10), 0); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        val radius = if (theme == MobileCameoTheme.PEARL) 5 else 10
        val background = if (primary) shape(p.primaryButton, radius) else shape(p.panel, radius, p.border)
        // Keep the native hit area taller than the visible button.
        this.background = android.graphics.drawable.InsetDrawable(background, 0, dp(4), 0, dp(4))
        // Assigning a drawable background can replace View padding with its own empty padding.
        setPadding(dp(10), 0, dp(10), 0)
        if (kitLayout) {
            // The kit's large button: a capsule 50 points tall, on the tint when prominent and on the tertiary
            // fill with its label in the tint otherwise.
            CameoPhoneKit.apply(this, CameoPhoneKit.BODY, weight = if (primary) 500 else 400)
            setTextColor(if (primary) p.buttonText else p.accent)
            minHeight = dp(CameoPhoneKit.BUTTON_LARGE)
            this.background = CameoPhoneKit.pressable(
                CameoPhoneKit.capsule(if (primary) p.primaryButton else CameoPhoneKit.FILL_TERTIARY), CameoPhoneKit.capsule(Color.WHITE))
            setPadding(dp(20), 0, dp(20), 0)
        }
        setOnClickListener { run() }
    }

    fun shell(destinations: List<ConceptDestination>, selected: () -> String): ConceptShellViews {
        val root = object : FrameLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                placeNavigation(this)
                if (kitLayout) placeUnderStatusBar(this)
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            setBackgroundColor(p.background); tag = "mobile:root"
            // As on iOS, a page runs on under the toolbar and the status bar instead of being cut off below them.
            if (kitLayout) { clipChildren = false; clipToPadding = false }
        }
        val backdrop = MobileHeroBackdrop(context).apply {
            visibility = View.GONE; tag = "mobile:hero-backdrop"; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        heroBackdrop = backdrop
        val art = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; tag = "mobile:backdrop-art" }
        backdrop.addView(art, FrameLayout.LayoutParams(-1, -1))
        backdrop.addView(View(context).apply {
            background = premiere?.scrim() ?: if (kitLayout) GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(
                // Dark enough behind the status bar to read it, clear across the picture, then into the page.
                0x66000000, Color.TRANSPARENT, Color.TRANSPARENT, (p.background and 0x00FFFFFF) or (0xB8 shl 24), p.background))
            else GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(
                if (glass) 0x52090412 else Color.TRANSPARENT, 0x08000000, 0x55000000, p.background))
        }, FrameLayout.LayoutParams(-1, -1))
        root.addView(backdrop, FrameLayout.LayoutParams(-1, dp(scaled(440))))
        if (glass) addArtworkPlane(root, ARTWORK_TRANSITION_BACK)
        currentPlace = selected
        val host = pageHost()
        val body = host.body
        val scroller = host.scroller
        val pageParams = FrameLayout.LayoutParams(-1, -1).apply {
            topMargin = dp(contentTop)
            bottomMargin = if (glass) 0 else dp(theme.bottomNavigationClearanceDp)
        }
        // On the iOS 27 layout the pages stand on a stage, so that two can be on screen while a finger slides from
        // one place to the next. The glass of the tab bar looks at the stage, whichever page is on it.
        val stage = if (kitLayout) FrameLayout(context).apply {
            tag = "mobile:stage"
            clipChildren = false
            clipToPadding = false
        } else null
        pageStage = stage
        if (stage != null) {
            stage.addView(scroller, pageParams)
            root.addView(stage, FrameLayout.LayoutParams(-1, -1))
        } else root.addView(scroller, pageParams)
        if (glass) addArtworkPlane(root, ARTWORK_TRANSITION_FRONT)
        if (kitLayout) {
            // iOS's soft edge under the toolbar: what scrolls up under it fades into the page's own colour.
            val ground = p.background and 0x00FFFFFF
            topFade = View(context).apply {
                tag = "mobile:top-fade"
                alpha = 0f
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(p.background, ground or (0xEB shl 24), ground or (0x99 shl 24), ground))
            }.also { root.addView(it, FrameLayout.LayoutParams(-1, dp(kit.toolbar + 28))) }
            kitHeader(root, destinations, art)
            categories(root, destinations, selected, art)
        } else {
            header(root, destinations, art)
            categories(root, destinations, selected, art)
        }
        val navigation = bottomNavigation(root, stage ?: scroller, destinations, selected)
        installInsets(root)
        val badge = text("", 10).apply { visibility = View.GONE }
        return ConceptShellViews(root, body, scroller, backdrop, art, badge, navigation)
    }

    /** One page: what scrolls, and the column its content is built in. */
    private fun pageHost(): MobilePageHost {
        // Rows of artwork run on under the rail to the screen's edge, so the page's own padding must not cut them.
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            if (glass) clipToPadding = false
            // A page's own picture (a title's) may reach up past the page, behind the status bar.
            if (kitLayout) clipChildren = false
        }
        val scroller = (if (kitLayout) PageScroller() else ScrollView(context)).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            if (kitLayout) clipChildren = false
            if (glass) setPadding(0, 0, 0, dp(theme.bottomClearanceDp(context)))
        }
        scroller.addView(body)
        return MobilePageHost(scroller, body)
    }

    /**
     * A page of the iOS 27 layout. A sideways movement of the finger slides it towards the next place of the bar
     * across the top (Home, Shows, Movies, Anime, Library) or the one before, with the neighbouring page coming
     * with it under the finger, as pages do on iOS. A shelf of posters under the finger keeps the movement while it
     * can still scroll that way; scrolling up and down is untouched.
     */
    private inner class PageScroller : ScrollView(context) {
        private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var screenX = 0f
        private var screenY = 0f
        /** One finger is down and its movement may still turn out to be a slide across the page. */
        private var watching = false
        /** This touch slides the page: what is on the page no longer gets it. */
        private var dragging = false
        /** This touch began while another slide was settling and is left out. */
        private var ignored = false
        private var speed: android.view.VelocityTracker? = null
        /** Where a pull down past the top of a title's page began, on the screen; NaN while there is none. */
        private var pullFrom = Float.NaN

        /** The picture at the top of a title's page, if this page has one. */
        private fun topPicture(): ViewGroup? {
            val page = getChildAt(0) as? ViewGroup ?: return null
            for (index in 0 until minOf(page.childCount, 3)) {
                val child = page.getChildAt(index)
                if (child.tag == DETAIL_PICTURE) return child as? ViewGroup
            }
            return null
        }

        /**
         * A pull down past the top of a title's page, answered as iOS does: the page follows the finger at half its
         * way and the picture grows from its foot, so its top stays at the screen's edge and nothing opens above it.
         * Android's own stretch is not used on such a page: it draws the page on a layer of the page's own size, which
         * cut off the part of the picture behind the status bar and showed a black band there while a finger pulled.
         */
        private fun pull(give: Float, animate: Boolean) {
            val page = getChildAt(0) ?: return
            val picture = topPicture() ?: return
            // The picture's layers are the ones that reach up behind the status bar.
            val layers = (0 until picture.childCount).map(picture::getChildAt).filter { layer ->
                ((layer.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0) < 0 && layer.height > 0
            }
            if (animate) {
                val ease = android.view.animation.DecelerateInterpolator(1.8f)
                page.animate().translationY(0f).setDuration(PULL_RETURN_MS).setInterpolator(ease).start()
                layers.forEach { it.animate().scaleX(1f).scaleY(1f).setDuration(PULL_RETURN_MS).setInterpolator(ease).start() }
                return
            }
            page.animate().cancel()
            page.translationY = give
            layers.forEach { layer ->
                layer.animate().cancel()
                layer.pivotX = layer.width / 2f
                layer.pivotY = layer.height.toFloat()
                val scale = (layer.height + give) / layer.height
                layer.scaleX = scale
                layer.scaleY = scale
            }
        }

        override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
            super.onSizeChanged(width, height, oldWidth, oldHeight)
            // A page draws only within its own width. Its rows of posters run on past the screen's edge, and while a
            // finger slides the page aside they must not draw over the page coming in beside it. Up and down it
            // still reaches under the bars, as a title's picture does under the status bar.
            clipBounds = android.graphics.Rect(0, -height * 4, width, height * 5)
        }

        override fun onScrollChanged(left: Int, top: Int, oldLeft: Int, oldTop: Int) {
            super.onScrollChanged(left, top, oldLeft, oldTop)
            followScroll(this, top)
        }

        /** The finger's speed is measured on the screen, since the page itself moves under it. */
        private fun track(event: android.view.MotionEvent) {
            val copy = android.view.MotionEvent.obtain(event)
            copy.setLocation(event.rawX, event.rawY)
            speed?.addMovement(copy)
            copy.recycle()
        }

        override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    ignored = sliding != null
                    if (ignored) return true
                    downX = event.x
                    downY = event.y
                    screenX = event.rawX
                    screenY = event.rawY
                    dragging = false
                    watching = barKeys.isNotEmpty() && categoryBar?.visibility == View.VISIBLE
                    pullFrom = Float.NaN
                    overScrollMode = if (topPicture() != null) View.OVER_SCROLL_NEVER else View.OVER_SCROLL_IF_CONTENT_SCROLLS
                    speed?.recycle()
                    speed = android.view.VelocityTracker.obtain()
                    track(event)
                }
                android.view.MotionEvent.ACTION_POINTER_DOWN -> if (!dragging) watching = false
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (ignored) return true
                    track(event)
                    val across = event.rawX - screenX
                    val along = event.rawY - screenY
                    if (dragging) {
                        moveSlide(across)
                        return true
                    }
                    if (watching) {
                        if (kotlin.math.abs(along) > slop && kotlin.math.abs(along) >= kotlin.math.abs(across)) watching = false
                        else if (kotlin.math.abs(across) > slop * 2 && kotlin.math.abs(across) > kotlin.math.abs(along) * 2) {
                            val shelf = under(this, downX + scrollX, downY + scrollY) { it is HorizontalScrollView }
                            // A bar whose glass selection a finger can carry keeps the finger too.
                            val bar = under(this, downX + scrollX, downY + scrollY) { it is CameoLensLayout && it.carries }
                            if (bar != null || shelf != null && shelf.canScrollHorizontally(if (across < 0) 1 else -1)) watching = false
                            else {
                                dragging = true
                                // What was under the finger lets go: no poster opens at the end of a slide.
                                val cancel = android.view.MotionEvent.obtain(event)
                                cancel.action = android.view.MotionEvent.ACTION_CANCEL
                                super.dispatchTouchEvent(cancel)
                                cancel.recycle()
                                parent?.requestDisallowInterceptTouchEvent(true)
                                beginSlide(this, across)
                                moveSlide(across)
                                return true
                            }
                        }
                    }
                    if (!pullFrom.isNaN()) {
                        // The rest of this touch is the pull's: back above where it began, the page is simply at rest.
                        pull(((event.rawY - pullFrom) / 2f).coerceAtLeast(0f), animate = false)
                        return true
                    }
                    if (overScrollMode == View.OVER_SCROLL_NEVER && scrollY <= 0 && along > slop && topPicture() != null) {
                        // The page is at its top and the finger goes on down: from here the page follows it. What
                        // was under the finger lets go, so a button the pull began on is not pressed.
                        pullFrom = screenY + slop
                        val cancel = android.view.MotionEvent.obtain(event)
                        cancel.action = android.view.MotionEvent.ACTION_CANCEL
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                        parent?.requestDisallowInterceptTouchEvent(true)
                        pull(((event.rawY - pullFrom) / 2f).coerceAtLeast(0f), animate = false)
                        return true
                    }
                }
                android.view.MotionEvent.ACTION_UP -> {
                    if (ignored) { ignored = false; return true }
                    if (!pullFrom.isNaN()) {
                        pullFrom = Float.NaN
                        speed?.recycle()
                        speed = null
                        pull(0f, animate = true)
                        return true
                    }
                    if (dragging) {
                        track(event)
                        speed?.computeCurrentVelocity(1000)
                        val velocity = speed?.xVelocity ?: 0f
                        dragging = false
                        watching = false
                        speed?.recycle()
                        speed = null
                        endSlide(event.rawX - screenX, velocity, abandoned = false)
                        return true
                    }
                    speed?.recycle()
                    speed = null
                }
                android.view.MotionEvent.ACTION_CANCEL -> {
                    if (ignored) { ignored = false; return true }
                    if (!pullFrom.isNaN()) {
                        pullFrom = Float.NaN
                        speed?.recycle()
                        speed = null
                        pull(0f, animate = true)
                        return true
                    }
                    speed?.recycle()
                    speed = null
                    if (dragging) {
                        dragging = false
                        watching = false
                        endSlide(0f, 0f, abandoned = true)
                        return true
                    }
                }
            }
            return super.dispatchTouchEvent(event)
        }

        /** The view under a point of [group]'s content that [wanted] names, such as a row of posters, if there is one. */
        private fun under(group: ViewGroup, x: Float, y: Float, wanted: (View) -> Boolean): View? {
            for (index in group.childCount - 1 downTo 0) {
                val child = group.getChildAt(index)
                if (child.visibility != View.VISIBLE) continue
                val inX = x - child.left
                val inY = y - child.top
                if (inX < 0 || inY < 0 || inX > child.width || inY > child.height) continue
                if (wanted(child)) return child
                if (child is ViewGroup) under(child, inX + child.scrollX, inY + child.scrollY, wanted)?.let { return it }
            }
            return null
        }
    }

    /** A finger has begun to slide [page] sideways by [across]: the neighbouring place's page is made and set beside it. */
    private fun beginSlide(page: ScrollView, across: Float) {
        val from = currentPlace()
        val index = barKeys.indexOf(from)
        val forward = (across < 0) != (page.layoutDirection == View.LAYOUT_DIRECTION_RTL)
        val to = if (index < 0) null else barKeys.getOrNull(index + if (forward) 1 else -1)
        val side = if (across < 0) 1 else -1
        val owner = pageSlide
        val stage = pageStage
        if (to == null || owner == null || stage == null) {
            // Nothing lies that way, or nobody can show a second page: the page only resists, or steps on release.
            sliding = PageSlide(from, to, side, page, null, 0)
            return
        }
        val fresh = pageHost()
        fresh.scroller.translationX = side * stage.width.toFloat()
        stage.addView(fresh.scroller, 0, FrameLayout.LayoutParams(page.layoutParams as FrameLayout.LayoutParams))
        // Home's picture is one view shared by the pages; it travels with Home.
        val picture = when {
            heroBackdrop?.visibility == View.VISIBLE -> 1
            to == "home" -> 2
            else -> 0
        }
        sliding = PageSlide(from, to, side, page, fresh, picture)
        owner.show(to, fresh, keepPicture = picture == 1)
    }

    private fun moveSlide(across: Float) {
        val slide = sliding ?: return
        if (slide.settling) return
        val width = (pageStage?.width ?: slide.outgoing.width).toFloat()
        // Only towards the side the slide began on, and never further than one page.
        var offset = if (slide.side > 0) across.coerceIn(-width, 0f) else across.coerceIn(0f, width)
        if (slide.incoming == null) offset *= .28f
        placeSlide(slide, offset)
    }

    private fun placeSlide(slide: PageSlide, offset: Float) {
        slide.offset = offset
        // With nobody to show a second page the page itself stays put and the place changes on release.
        if (pageSlide == null) return
        val width = (pageStage?.width ?: slide.outgoing.width).toFloat()
        slide.outgoing.translationX = offset
        slide.incoming?.scroller?.translationX = offset + slide.side * width
        when (slide.picture) {
            1 -> heroBackdrop?.translationX = offset
            2 -> heroBackdrop?.translationX = offset + slide.side * width
        }
        val strip = categoryBar as? HomeCategoryStrip
        val to = slide.to
        if (to != null && slide.incoming != null && width > 0) {
            val part = kotlin.math.abs(offset) / width
            strip?.slide(barKeys.indexOf(slide.from), barKeys.indexOf(to), part)
            // Shows and Movies share one tab below, so the plate there only moves when the tab changes.
            val first = tabIndex(slide.from)
            val second = tabIndex(to)
            if (first != second) tabCapsule?.slide(first, second, part)
        }
    }

    /** The finger let go after moving [across] at [velocity] (pixels a second), or the touch was taken away. */
    private fun endSlide(across: Float, velocity: Float, abandoned: Boolean) {
        val slide = sliding ?: return
        val owner = pageSlide
        if (owner == null) {
            // No second page to show: the place changes now, as a plain swipe.
            sliding = null
            if (!abandoned && slide.to != null && kotlin.math.abs(across) >= dp(64)) {
                val forward = (across < 0) != (slide.outgoing.layoutDirection == View.LAYOUT_DIRECTION_RTL)
                stepCategory?.invoke(if (forward) 1 else -1)
            }
            return
        }
        val width = (pageStage?.width ?: slide.outgoing.width).toFloat()
        val towards = (velocity < 0) == (slide.side > 0)
        val quick = kotlin.math.abs(velocity) > dp(500) && towards
        val goes = !abandoned && slide.incoming != null && (kotlin.math.abs(slide.offset) > width * .33f || quick) &&
            !(kotlin.math.abs(velocity) > dp(500) && !towards)
        val start = slide.offset
        val end = if (goes) -slide.side * width else 0f
        slide.settling = true
        val finish = {
            placeSlide(slide, end)
            if (goes) completeSlide(slide) else undoSlide(slide, owner)
        }
        val distance = kotlin.math.abs(end - start)
        if (distance < 1f || !android.animation.ValueAnimator.areAnimatorsEnabled()) { finish(); return }
        android.animation.ValueAnimator.ofFloat(start, end).apply {
            // The further it still has to go, the longer it takes, within what feels like one movement.
            duration = (140L + 200L * distance / width.coerceAtLeast(1f)).toLong().coerceIn(140L, 340L)
            interpolator = android.view.animation.PathInterpolator(.2f, .8f, .2f, 1f)
            addUpdateListener { placeSlide(slide, it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) { finish() }
            })
            start()
        }
    }

    /** The new place has arrived: the page that left is let go. */
    private fun completeSlide(slide: PageSlide) {
        pageStage?.removeView(slide.outgoing)
        slide.incoming?.scroller?.translationX = 0f
        heroBackdrop?.let { picture ->
            picture.translationX = 0f
            // Home has left: its picture goes with it.
            if (slide.picture == 1) {
                picture.visibility = View.GONE
                picture.translationY = 0f
                picture.release()
            }
        }
        sliding = null
        val index = barKeys.indexOf(slide.to)
        if (index >= 0) (categoryBar as? HomeCategoryStrip)?.select(index, animate = true)
        slide.to?.let { tabCapsule?.select(tabIndex(it), animate = true) }
    }

    /**
     * The finger let go before half way: the page it began on is back in place. That page is still whole in its own
     * host; the owner draws the place again in the other host behind it, and the two change over once it is ready.
     */
    private fun undoSlide(slide: PageSlide, owner: MobilePageSlide) {
        val incoming = slide.incoming
        val stage = pageStage
        heroBackdrop?.translationX = 0f
        if (incoming == null || stage == null) {
            slide.outgoing.translationX = 0f
            sliding = null
            return
        }
        // The page that never arrived was Home: its picture leaves with it.
        if (slide.picture == 2) heroBackdrop?.let { it.visibility = View.GONE; it.release() }
        incoming.scroller.visibility = View.INVISIBLE
        incoming.scroller.translationX = 0f
        slide.outgoing.translationX = 0f
        owner.show(slide.from, incoming, keepPicture = slide.picture == 1)
        val began = android.os.SystemClock.uptimeMillis()
        val changeOver = object : Runnable {
            override fun run() {
                if (!owner.settled() && android.os.SystemClock.uptimeMillis() - began < 900L && stage.isAttachedToWindow) {
                    stage.postOnAnimation(this)
                    return
                }
                incoming.scroller.visibility = View.VISIBLE
                stage.removeView(slide.outgoing)
                sliding = null
                val index = barKeys.indexOf(slide.from)
                if (index >= 0) (categoryBar as? HomeCategoryStrip)?.select(index, animate = true)
                tabCapsule?.select(tabIndex(slide.from), animate = true)
            }
        }
        if (stage.isAttachedToWindow) stage.postOnAnimation(changeOver) else changeOver.run()
    }

    private fun addArtworkPlane(root: FrameLayout, layerTag: String) {
        root.addView(View(context).apply {
            tag = layerTag
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(-1, -1))
    }

    /** The backdrop and the top fade start at the very top of the screen, above the padding the status bar is given. */
    private fun placeUnderStatusBar(root: FrameLayout) {
        val bar = root.paddingTop
        heroBackdrop?.let { backdrop ->
            val height = backdrop.bleedHeight ?: return@let
            (backdrop.layoutParams as? FrameLayout.LayoutParams)?.let { it.topMargin = -bar; it.height = height + bar }
        }
        // Under a toolbar the fade covers it; on a page without one (a title's) it covers the status bar alone.
        val reach = if (toolbar?.visibility == View.VISIBLE) kit.toolbar + 28 else 28
        (topFade?.layoutParams as? FrameLayout.LayoutParams)?.let { it.topMargin = -bar; it.height = dp(reach) + bar }
    }

    /** The toolbar's fade and its small title follow the page as it scrolls. */
    private fun followScroll(scroller: ScrollView, y: Int) {
        val fade = topFade ?: return
        if (toolbar?.visibility != View.VISIBLE) {
            // A page with no toolbar: its picture stays clear behind the status bar; the fade arrives when the
            // picture's end nears the bar, so that text never runs under the clock.
            val page = scroller.getChildAt(0) as? ViewGroup
            var picture: View? = null
            if (page != null) for (index in 0 until minOf(page.childCount, 3)) {
                if (page.getChildAt(index).tag == DETAIL_PICTURE) { picture = page.getChildAt(index); break }
            }
            fade.alpha = if (picture != null) ((y - (picture.bottom - dp(96))) / dp(48).toFloat()).coerceIn(0f, 1f)
                else (y / dp(24).toFloat()).coerceIn(0f, 1f)
            return
        }
        val hero = heroBackdrop?.takeIf { it.visibility == View.VISIBLE }?.bleedHeight
        fade.alpha = if (hero != null) {
            // Over Home's picture the toolbar stands clear; the fade arrives as the picture's end nears it.
            ((y - (hero - dp(kit.toolbar + 88))) / dp(60).toFloat()).coerceIn(0f, 1f)
        } else (y / dp(20).toFloat()).coerceIn(0f, 1f)
        val title = toolbarTitle ?: return
        val body = scroller.getChildAt(0) as? ViewGroup
        var large: View? = null
        if (body != null) for (index in 0 until minOf(body.childCount, 3)) {
            if (body.getChildAt(index).tag == LARGE_TITLE) { large = body.getChildAt(index); break }
        }
        // The small title takes over once the large one has gone under the toolbar.
        title.alpha = if (large == null || title.text.isNullOrEmpty() || categoryBar?.visibility == View.VISIBLE) 0f
            else ((y - (large.bottom - dp(12))) / dp(14).toFloat()).coerceIn(0f, 1f)
    }

    /** A circle of glass holding one symbol, [size] across, in a touch area of at least 48. */
    private fun glassSymbol(description: String, artwork: ImageView, symbol: android.graphics.drawable.Drawable, size: Int,
        place: Int = Gravity.CENTER, act: () -> Unit) = FrameLayout(context).apply {
        isFocusable = true; contentDescription = description
        setOnClickListener { act() }
        val surface = FrameLayout(context).apply {
            addView(ImageView(context).apply {
                setImageDrawable(symbol)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            chrome.frost(this, artwork, size / 2)
        }
        addView(surface, FrameLayout.LayoutParams(dp(size), dp(size), place))
    }

    /**
     * The kit's toolbar: no brand and no second row of tabs. Glass buttons stand at the page margins (Back on a
     * page reached from another, Settings at the end) and the page's title shows between them once its large
     * title has scrolled away.
     */
    private fun kitHeader(root: FrameLayout, destinations: List<ConceptDestination>, art: ImageView) {
        val header = FrameLayout(context).apply {
            tag = "mobile:header"
            clipToPadding = false
            headerPadding(context, theme, premiere).let { setPadding(it.left, it.top, it.right, it.bottom) }
        }
        val title = CameoPhoneKit.text(context, "", CameoPhoneKit.HEADLINE, CameoPhoneKit.LABEL).apply {
            tag = "mobile:toolbar-title"
            alpha = 0f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        // The bar across the top and the row's buttons share one centre line.
        val drop = dp((maxOf(TOP_TABS, kit.control) - kit.control) / 2)
        header.addView(title, FrameLayout.LayoutParams(-1, dp(kit.control), Gravity.TOP).apply {
            leftMargin = dp(60); rightMargin = dp(60); topMargin = drop
        })
        val density = context.resources.displayMetrics.density
        val back = glassSymbol("Back", art, CameoPhoneKit.Chevron(CameoPhoneKit.VIBRANT, back = true, density = density),
            kit.control, Gravity.TOP or Gravity.CENTER_HORIZONTAL) {
            destinations.firstOrNull { it.key == "back" }?.action?.invoke()
        }.apply { tag = "mobile:toolbar-back"; visibility = View.GONE }
        header.addView(back, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.START).apply {
            leftMargin = -dp((48 - kit.control) / 2); topMargin = drop
        })
        val settings = glassIcon("settings", "Settings", art, kit.control, Gravity.TOP or Gravity.CENTER_HORIZONTAL) {
            destinations.firstOrNull { it.key == "settings" }?.action?.invoke()
        }.apply { tag = "mobile:settings" }
        header.addView(settings, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END).apply { topMargin = drop })
        root.addView(header, FrameLayout.LayoutParams(-1, dp(headerHeight(context, theme, premiere))))
        toolbar = header
        toolbarTitle = title
    }

    private fun header(root: FrameLayout, destinations: List<ConceptDestination>, art: ImageView) {
        val header = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL; tag = "mobile:header"
            headerPadding(context, theme, premiere).let { setPadding(it.left, it.top, it.right, it.bottom) }
            setBackgroundColor(p.background)
        }
        val brand = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; contentDescription = "Cameo" }
        val markSize = dp(premiere?.units(27) ?: 30)
        brand.addView(CameoMotion.mark(context), LinearLayout.LayoutParams(markSize, markSize))
        brand.addView(text(if (glass) "Cameo" else "CAMEO", premiere?.units(19) ?: if (glass) 19 else 21,
            p.text, if (premiere == null) 650 else 760).apply {
            letterSpacing = if (premiere != null) -.047f else if (glass) 0f else .09f
            // The kit's toolbar title: 17 on 22, Semibold.
            if (kitLayout) CameoPhoneKit.apply(this, CameoPhoneKit.HEADLINE)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(7) })
        if (glass) {
            brand.setOnClickListener { destinations.firstOrNull { it.key == "home" }?.action?.invoke() }
            brand.isFocusable = true
        }
        header.addView(brand, LinearLayout.LayoutParams(0, -1, 1f).apply {
            // The brand centres on the toolbar's buttons, which stand at the top of their touch area.
            if (kitLayout) bottomMargin = dp(48 - kit.control)
        })
        // Search is a tab of its own in the kit's tab bar, so the toolbar keeps one button.
        if (glass && !kitLayout) header.addView(glassIcon("search", "Search", art) {
            destinations.firstOrNull { it.key == "search" }?.action?.invoke()
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        val openSettings = { destinations.firstOrNull { it.key == "settings" }?.action?.invoke(); Unit }
        val settings = if (kitLayout) glassIcon("settings", "Settings", art, kit.control, Gravity.TOP or Gravity.CENTER_HORIZONTAL, openSettings)
            else if (glass) glassIcon("settings", "Settings", art, act = openSettings) else FrameLayout(context).apply {
            isFocusable = true; contentDescription = "Settings"
            addView(NavigationIconView(context, "settings", p.text), FrameLayout.LayoutParams(dp(23), dp(23), Gravity.CENTER))
            setOnClickListener { openSettings() }
        }
        settings.tag = "mobile:settings"
        header.addView(settings, LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(header, FrameLayout.LayoutParams(-1, dp(headerHeight(context, theme, premiere))))
    }

    private fun categories(root: FrameLayout, destinations: List<ConceptDestination>, selected: () -> String, artwork: ImageView) {
        fun openCategory(key: String) {
            destinations.firstOrNull { it.key == key }?.action?.invoke()
            updateCategories(root, selected())
            root.findViewWithTag<LinearLayout>("mobile:bottom-nav")?.let { nav ->
                for (index in 0 until nav.childCount) {
                    nav.getChildAt(index).let { it.onFocusChangeListener?.onFocusChange(it, it.hasFocus()) }
                }
            }
        }
        val categories = HomeCategoryStrip(context) { step ->
            val index = homeCategoryKeys.indexOf(selected())
            if (index >= 0) homeCategoryKeys.getOrNull(index + step)?.let(::openCategory)
        }.apply {
            gravity = Gravity.CENTER_VERTICAL; tag = "mobile:categories"
            setPadding(dp(if (theme == MobileCameoTheme.GLASS) 14 else 12), 0, dp(12), 0)
        }
        if (theme == MobileCameoTheme.AURORA) {
            categories.background = shape(p.panel, 22, p.border)
            categories.setPadding(dp(3), 0, dp(3), 0)
        }
        val items = if (glass) homeCategories + ("Library" to "library") else homeCategories
        items.forEachIndexed { index, (name, key) ->
            val active = selected() == key
            val label = text(name, 14, if (active && theme == MobileCameoTheme.SLATE) p.buttonText else if (active && theme == MobileCameoTheme.PEARL) p.accent else p.text,
                if (active || theme == MobileCameoTheme.SLATE) 650 else 400).apply {
                gravity = Gravity.CENTER; minHeight = dp(48); isClickable = true; isFocusable = true
                maxLines = 1; tag = "mobile:category:$key"; isSelected = active
                ellipsize = TextUtils.TruncateAt.END
                setOnClickListener { openCategory(key) }
                if (glass) {
                    // The kit's segmented control: 13.33 point labels, Semibold for the chosen one, in the glass's ink.
                    CameoPhoneKit.apply(this, CameoPhoneKit.SEGMENT_LABEL, weight = if (active) 600 else 500)
                    setTextColor(CameoPhoneKit.VIBRANT)
                }
                background = categoryBackground(active)
            }
            val height = premiere?.categoryHeight ?: if (glass) CameoPhoneKit.SEGMENTED_LARGE else 48
            categories.addView(label, LinearLayout.LayoutParams(0, dp(height), 1f).apply {
                if (index < items.lastIndex && theme in setOf(MobileCameoTheme.GLASS, MobileCameoTheme.SLATE)) marginEnd = dp(8)
            })
        }
        if (glass) {
            // The options keep 2 points from the track's edge and 4 from each other; their own inset supplies both.
            categories.setPadding(0, 0, 0, 0)
            chrome.frost(categories, artwork, CameoPhoneKit.SEGMENTED_LARGE / 2)
            if (kitLayout) {
                // The kit's top tab bar ("Tab Bar - iPad"), in the toolbar's row beside the Settings button: a glass
                // capsule 44 points tall with 4 inside it; each tab 36 tall and as wide as its label with 18 at both
                // ends; labels 15 on 20, Medium in #8A8A8A, the chosen one Bold in the tint on a #121212 plate.
                val medium = CameoPhoneKit.font(context, 500)
                val bold = CameoPhoneKit.font(context, 700)
                val density = context.resources.displayMetrics
                val measure = android.graphics.Paint().apply {
                    typeface = bold
                    textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, CameoPhoneKit.SUBHEADLINE.size, density)
                }
                // Each tab keeps the width of its Bold label, so nothing shifts when the choice changes.
                val widths = items.map { (name, _) -> kotlin.math.ceil(measure.measureText(name) / density.density).toInt() + 1 + 36 }
                val natural = widths.sum() + 8
                val beside = (if (kit.rail) CameoPhoneKit.RAIL_MARGIN else kit.margin) + kit.control + 12
                // Centred when it fits between the row's buttons; otherwise from the page margin; and on a narrow
                // phone the tabs share what room there is.
                val middle = natural <= widthDp - beside * 2
                val leading = widthDp - kit.margin - beside
                val fits = natural <= leading
                val wide = middle
                categories.setPadding(dp(4), dp(4), dp(4), dp(4))
                for (index in 0 until categories.childCount) {
                    val label = categories.getChildAt(index) as TextView
                    CameoPhoneKit.apply(label, CameoPhoneKit.SUBHEADLINE, weight = 500)
                    label.background = null
                    label.minHeight = 0
                    label.layoutParams = if (fits) LinearLayout.LayoutParams(dp(widths[index]), dp(36))
                        else LinearLayout.LayoutParams(0, dp(36), widths[index].toFloat())
                }
                categoryBar = categories
                barKeys = items.map { it.second }
                categories.glassTabs(CameoPhoneKit.TAB_SELECTION, CameoPhoneKit.VIBRANT_SECONDARY, p.accent, medium, bold)
                categories.select(barKeys.indexOf(selected()).coerceAtLeast(0), animate = false)
                stepCategory = { step ->
                    val keys = items.map { it.second }
                    val index = keys.indexOf(selected())
                    if (index >= 0) keys.getOrNull(index + step)?.let(::openCategory)
                }
                root.addView(categories, FrameLayout.LayoutParams(if (fits) -2 else dp(leading), dp(TOP_TABS),
                    Gravity.TOP or if (wide) Gravity.CENTER_HORIZONTAL else Gravity.START).apply {
                    if (!wide) leftMargin = dp(kit.margin)
                    // The bar and the row's buttons share one centre line.
                    topMargin = dp((maxOf(TOP_TABS, kit.control) - TOP_TABS) / 2)
                })
                return
            }
            val outerInset = premiere?.categoryInset ?: kit.margin
            // Centred, and clear of the rail's column where there is one.
            root.addView(categories, FrameLayout.LayoutParams(dp(minOf(widthDp - outerInset * 2 - endClearance * 2, 700)),
                dp(premiere?.categoryHeight ?: CameoPhoneKit.SEGMENTED_LARGE), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = dp(premiere?.categoryTop ?: kit.segmentedTop)
            })
            return
        }
        if (theme in setOf(MobileCameoTheme.CINEMA, MobileCameoTheme.PEARL)) root.addView(rule(p.border).apply { tag = "mobile:category-divider" },
            FrameLayout.LayoutParams(-1, dp(1)).apply { leftMargin = dp(12); rightMargin = dp(12); topMargin = dp(91) })
        root.addView(categories, FrameLayout.LayoutParams(-1, dp(48)).apply {
            topMargin = dp(if (theme == MobileCameoTheme.SLATE) 48 else 44)
            if (theme == MobileCameoTheme.AURORA) { leftMargin = dp(14); rightMargin = dp(14) }
        })
    }

    private fun categoryBackground(active: Boolean): android.graphics.drawable.Drawable = when (theme) {
        MobileCameoTheme.MIDNIGHT_PREMIERE, MobileCameoTheme.VELVET_HOUSE, MobileCameoTheme.DEEP_CURRENT ->
            // The kit's chosen option: a capsule of white at 27%.
            if (active) android.graphics.drawable.InsetDrawable(
                RippleDrawable(ColorStateList.valueOf(0x19000000), CameoPhoneKit.capsule(CameoPhoneKit.SEGMENT_SELECTED), null),
                dp(2), dp(2), dp(2), dp(2))
            else android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        MobileCameoTheme.GLASS -> android.graphics.drawable.InsetDrawable(
            shape(if (active) p.navSelected else p.background, 18, if (active) p.accent else p.border), 0, dp(8), 0, dp(8))
        MobileCameoTheme.SLATE -> android.graphics.drawable.InsetDrawable(shape(if (active) p.accent else p.panel, 24), 0, dp(7), 0, dp(7))
        else -> if (active) android.graphics.drawable.LayerDrawable(arrayOf(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT), android.graphics.drawable.ColorDrawable(p.accent))).apply {
            setLayerInset(1, dp(if (theme == MobileCameoTheme.CINEMA) 3 else 18), dp(45), dp(if (theme == MobileCameoTheme.CINEMA) 3 else 18), 0)
        } else android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
    }
    private fun updateCategories(root: FrameLayout, selected: String) {
        if (kitLayout && sliding == null) {
            val index = barKeys.indexOf(selected)
            if (index >= 0) (categoryBar as? HomeCategoryStrip)?.select(index, animate = true)
        }
        (if (glass) homeCategoryKeys + "library" else homeCategoryKeys).forEach { key ->
            val label = root.findViewWithTag<TextView>("mobile:category:$key") ?: return@forEach
            val active = key == selected
            if (label.isSelected != active) {
                label.isSelected = active
                // On the iOS 27 layout the strip draws the selection itself and inks its own labels.
                if (kitLayout) return@forEach
                label.background = categoryBackground(active)
                label.setTextColor(if (glass) CameoPhoneKit.VIBRANT else if (active && theme == MobileCameoTheme.SLATE) p.buttonText else if (active && theme == MobileCameoTheme.PEARL) p.accent else p.text)
                label.typeface = if (glass) CameoPhoneKit.font(context, if (active) 600 else 500)
                    else font(if (active || theme == MobileCameoTheme.SLATE) 650 else 400)
            }
        }
    }

    private fun bottomNavigation(root: FrameLayout, scroller: View, destinations: List<ConceptDestination>, selected: () -> String): Map<String, View> {
        if (glass) return floatingNavigation(root, scroller, destinations, selected)
        val nav = LinearLayout(context).apply { gravity = Gravity.CENTER; tag = "mobile:bottom-nav"; setPadding(dp(4), dp(2), dp(4), dp(2)) }
        nav.background = shape(if (theme == MobileCameoTheme.AURORA) p.panel else p.background,
            if (theme == MobileCameoTheme.AURORA) 22 else 0, p.border)
        val navigation = linkedMapOf<String, View>()
        bottomDestinations.forEach { (name, key) ->
            val cell = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; isClickable = true; isFocusable = true; tag = "nav:$key"; contentDescription = name }
            val glyph = MobileCameoGlyph(context, key, p.muted, theme)
            val caption = text(name, 11, p.muted, 500)
            cell.addView(glyph, LinearLayout.LayoutParams(dp(24), dp(24)))
            cell.addView(caption, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(3) })
            fun paint() { val active = selected() == key || key == "movie" && selected() == "series"; val color = if (active) p.accent else p.text
                glyph.tint = color; caption.setTextColor(color); cell.isSelected = active; updateCategories(root, selected()) }
            cell.setOnFocusChangeListener { _, _ -> paint() }; cell.setOnClickListener {
                destinations.firstOrNull { it.key == key }?.action?.invoke()
                navigation.values.forEach { it.onFocusChangeListener?.onFocusChange(it, it.hasFocus()) }
            }; paint()
            nav.addView(cell, LinearLayout.LayoutParams(0, dp(58), 1f)); navigation[key] = cell
        }
        root.addView(nav, FrameLayout.LayoutParams(-1, dp(62), Gravity.BOTTOM).apply {
            if (theme == MobileCameoTheme.AURORA) { leftMargin = dp(8); rightMargin = dp(8); bottomMargin = dp(3) }
        })
        return navigation
    }

    /**
     * iOS 27's tab bar with the Search role, to the measure of Apple's design kit: a glass capsule holds the tabs
     * and Search is a glass circle of its own beside it. On an upright screen it lies along the bottom, 21 points
     * from the edges and no wider than Apple's foldable shows it. On a screen wider than tall it stands at the
     * right edge as the kit's foldable rail: the same capsule turned upright, symbols only.
     */
    private fun floatingNavigation(root: FrameLayout, scroller: View, destinations: List<ConceptDestination>, selected: () -> String): Map<String, View> {
        val rail = kit.rail
        val bar = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                if (rail) { super.onMeasure(widthMeasureSpec, heightMeasureSpec); return }
                val offered = MeasureSpec.getSize(widthMeasureSpec)
                val width = if (kit.large) minOf(offered, dp(CameoPhoneKit.TAB_BAR_WIDEST)) else offered
                super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
            }
        }.apply {
            orientation = if (rail) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            tag = "mobile:bottom-nav"
            clipChildren = false
            clipToPadding = false
        }
        // Neighbouring tabs overlap: the selected tab's plate reaches a little past its own cell, as in the kit.
        val overlap = if (rail) 4 else 6
        // The selection is one plate of glass that glides between the tabs (see CameoLensLayout).
        val capsule = CameoLensLayout(context).apply {
            orientation = bar.orientation
            tag = "mobile:tab-capsule"
            clipChildren = false
            clipToPadding = false
            if (rail) setPadding(0, dp(1 + overlap), 0, dp(1 + overlap)) else setPadding(dp(4 + overlap), dp(4), dp(4 + overlap), dp(4))
        }
        val lensTabs = kitLayout
        val tabKeys = bottomDestinations.map { it.second }.filter { it != "search" }
        val tabInks = ArrayList<(Float) -> Unit>()
        if (lensTabs) {
            tabCapsule = capsule
            tabIndex = { key -> tabKeys.indexOf(if (key == "series") "movie" else key) }
            capsule.ink = { index, near -> tabInks.getOrNull(index)?.invoke(near) }
            // The kit's plate: #121212, 2 points inside the rail's sides; raised, it grows by 3 but stays in the bar.
            capsule.glassPlate(CameoPhoneKit.TAB_SELECTION, insetAcross = if (rail) 2f else 0f, insetAlong = 0f, grow = 3f)
            capsule.carries = true
        }
        chrome.frost(capsule, scroller, CameoPhoneKit.TAB_BAR / 2, navigation = true)
        val searchCircle = FrameLayout(context).apply { tag = "mobile:tab-search" }
        chrome.frost(searchCircle, scroller, CameoPhoneKit.TAB_BAR / 2, navigation = true)
        val navigation = linkedMapOf<String, View>()
        bottomDestinations.forEach { (label, key) ->
            val search = key == "search"
            val glyph = MobileCameoGlyph(context, key, CameoPhoneKit.VIBRANT, theme, 2f)
            val caption = CameoPhoneKit.text(context, label, CameoPhoneKit.TAB_LABEL, CameoPhoneKit.VIBRANT).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                if (rail || search) visibility = View.GONE
            }
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = if (rail || search) Gravity.CENTER else Gravity.CENTER_HORIZONTAL
                tag = "nav:$key"
                contentDescription = label
                isFocusable = true
                glyph.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                // The kit's symbol sits in a 28 point band 6 under the plate's top, the label 35 under it.
                // A tab's symbol is 18 points, Search's 17.
                val symbol = dp(if (search) 21 else 22)
                addView(glyph, LinearLayout.LayoutParams(symbol, symbol).apply { if (!rail && !search) topMargin = dp(9) })
                addView(caption, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            }
            val plate = CameoPhoneKit.capsule(CameoPhoneKit.TAB_SELECTION)
            val sides = if (rail && !search) dp(2) else 0
            val selectedSurface = android.graphics.drawable.InsetDrawable(
                RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), plate, null), sides, 0, sides, 0)
            val restingSurface = android.graphics.drawable.InsetDrawable(
                RippleDrawable(ColorStateList.valueOf(0x32FFFFFF), null, CameoPhoneKit.capsule(Color.WHITE)), sides, 0, sides, 0)
            // On the iOS 27 layout a tab takes the tint as far as the glass plate stands on it.
            if (lensTabs && !search) tabInks += { near ->
                val shade = CameoLensLayout.blend(CameoPhoneKit.VIBRANT, p.accent, near)
                glyph.tint = shade
                caption.setTextColor(shade)
                caption.letterSpacing = if (near >= .5f) CameoPhoneKit.TAB_LABEL.tracking / CameoPhoneKit.TAB_LABEL.size else 0f
            }
            fun paint() {
                val destination = selected()
                val active = key == destination || key == "movie" && destination == "series"
                if (lensTabs && !search) {
                    // The plate is the capsule's own; the tab keeps only its press ripple.
                    if (cell.background == null) cell.background = restingSurface
                    cell.isSelected = active
                    if (sliding == null) capsule.select(tabIndex(destination), animate = true)
                    updateCategories(root, destination)
                    return
                }
                if (cell.background == null || cell.isSelected != active) {
                    // The kit tints the selected tab's symbol and label; the others stay the glass's own ink.
                    val ink = if (active) p.accent else CameoPhoneKit.VIBRANT
                    cell.isSelected = active
                    cell.background = if (active) selectedSurface else restingSurface
                    glyph.tint = ink
                    caption.setTextColor(ink)
                    // The kit tightens the chosen tab's label by a tenth of a point and leaves the others at none.
                    caption.letterSpacing = if (active) CameoPhoneKit.TAB_LABEL.tracking / CameoPhoneKit.TAB_LABEL.size else 0f
                }
                updateCategories(root, destination)
            }
            cell.setOnFocusChangeListener { _, _ -> paint() }
            cell.setOnClickListener {
                destinations.firstOrNull { it.key == key }?.action?.invoke()
                navigation.values.forEach { it.onFocusChangeListener?.onFocusChange(it, it.hasFocus()) }
            }
            paint()
            when {
                search -> searchCircle.addView(cell, FrameLayout.LayoutParams(-1, -1).apply {
                    val ring = dp(if (rail) 0 else 4)
                    setMargins(ring, ring, ring, ring)
                })
                rail -> capsule.addView(cell, LinearLayout.LayoutParams(dp(CameoPhoneKit.RAIL), dp(CameoPhoneKit.RAIL_PITCH + 2 * overlap)).apply {
                    topMargin = -dp(overlap); bottomMargin = -dp(overlap)
                })
                else -> capsule.addView(cell, LinearLayout.LayoutParams(0, -1, 1f).apply {
                    leftMargin = -dp(overlap); rightMargin = -dp(overlap)
                })
            }
            navigation[key] = cell
        }
        if (rail) {
            bar.addView(capsule, LinearLayout.LayoutParams(dp(CameoPhoneKit.RAIL), -2))
            bar.addView(searchCircle, LinearLayout.LayoutParams(dp(CameoPhoneKit.RAIL), dp(CameoPhoneKit.RAIL)).apply {
                topMargin = dp(CameoPhoneKit.RAIL_SEARCH_GAP)
            })
            root.addView(bar, FrameLayout.LayoutParams(dp(CameoPhoneKit.RAIL), -2, Gravity.BOTTOM or Gravity.END).apply {
                rightMargin = dp(CameoPhoneKit.RAIL_MARGIN)
                bottomMargin = dp(CameoPhoneKit.RAIL_MARGIN)
            })
        } else {
            bar.addView(capsule, LinearLayout.LayoutParams(0, -1, 1f))
            bar.addView(searchCircle, LinearLayout.LayoutParams(dp(CameoPhoneKit.TAB_BAR), -1).apply {
                leftMargin = dp(CameoPhoneKit.TAB_SEARCH_GAP)
            })
            root.addView(bar, FrameLayout.LayoutParams(-1, dp(CameoPhoneKit.TAB_BAR), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                val side = dp(CameoPhoneKit.TAB_BAR_MARGIN)
                leftMargin = side
                rightMargin = side
                bottomMargin = dp(CameoPhoneKit.TAB_BAR_MARGIN)
            })
        }
        navigationBar = bar
        return navigation
    }

    /**
     * The kit keeps the tab bar 21 points from the screen's bottom edge, and the rail 24 from the bottom and the
     * right. The root is already padded by the system bars, so only what that padding leaves is added, and never
     * less than 8.
     */
    private fun placeNavigation(root: FrameLayout) {
        val bar = navigationBar ?: return
        val params = bar.layoutParams as? FrameLayout.LayoutParams ?: return
        val least = dp(8)
        if (kit.rail) {
            params.bottomMargin = maxOf(dp(CameoPhoneKit.RAIL_MARGIN) - root.paddingBottom, least)
            params.rightMargin = maxOf(dp(CameoPhoneKit.RAIL_MARGIN) - root.paddingRight, least)
        } else params.bottomMargin = maxOf(dp(CameoPhoneKit.TAB_BAR_MARGIN) - root.paddingBottom, least)
    }

    fun home(body: LinearLayout, data: ConceptHomeData, callbacks: ConceptHomeCallbacks, save: (MediaItemData) -> Unit) {
        var ancestor = body.parent
        while (ancestor is View && ancestor.tag != ROOT) ancestor = ancestor.parent
        val root = ancestor as? FrameLayout ?: (body.parent as? ViewGroup)?.parent as? FrameLayout
        val backdrop = root?.findViewWithTag<FrameLayout>("mobile:hero-backdrop")
        val backdropArt = root?.findViewWithTag<ImageView>("mobile:backdrop-art")
        if (kitLayout) { kitHome(body, backdrop as? MobileHeroBackdrop, backdropArt, data, callbacks, save); return }
        body.removeAllViews(); body.setPadding(dp(inset), dp(if (immersive) 0 else if (theme == MobileCameoTheme.PEARL) 6 else 12), dp(inset + endClearance), dp(24))
        val featured = data.movies.firstOrNull() ?: data.shows.firstOrNull()
        if (immersive && featured != null) {
            root?.findViewWithTag<View>("mobile:header")?.setBackgroundColor(Color.TRANSPARENT)
        }
        backdrop?.visibility = if (immersive && featured != null) View.VISIBLE else View.GONE
        if (featured != null && immersive && backdrop != null && backdropArt != null) {
            (backdrop.layoutParams as FrameLayout.LayoutParams).apply {
                val top = if (theme == MobileCameoTheme.VELVET_HOUSE) 38 else 0
                height = dp(if (glass) glassHeroHeight - top else scaled(430))
                topMargin = dp(top)
                leftMargin = dp(if (theme == MobileCameoTheme.VELVET_HOUSE) 12 else 0)
                rightMargin = leftMargin
            }.also { backdrop.layoutParams = it }
            backdropArt.setTag(R.id.cameo_artwork_origin, "hero:${featured.type}:${featured.imdbId.ifBlank { featured.title }}")
            callbacks.loadImage(backdropArt, featured.background.ifBlank { featured.poster })
        }
        val featuredView = featured?.let { if (glass && backdropArt != null) glassFeature(it, backdropArt, callbacks, save) else feature(it, callbacks, save) }
        if (featuredView != null && theme != MobileCameoTheme.SLATE) body.addView(featuredView, LinearLayout.LayoutParams(-1, -2))
        if (glass && data.movies.isNotEmpty()) {
            section(body, "Discover", first = true)
            posterRow(body, data.movies, callbacks)
        }
        if (data.recent.isNotEmpty()) {
            section(body, "Continue Watching", first = true)
            val row = row(body); val width = cardWidth()
            data.recent.take(12).forEach { saved ->
                val item = (data.movies + data.shows).firstOrNull { it.imdbId == saved.identity?.imdbId && it.type == saved.identity?.type }
                    ?: MediaItemData(saved.identity?.imdbId.orEmpty(), saved.identity?.type ?: "movie", saved.title,
                        poster = saved.identity?.imdbId?.takeIf { it.matches(Regex("tt[0-9]+")) }?.let { "https://images.metahub.space/poster/medium/$it/img" }.orEmpty())
                val progress = if (saved.duration > 0) saved.position.toDouble() / saved.duration else null
                val card = if (premiere != null) premiereResumeCard(item, saved, callbacks, progress)
                    else card(item, callbacks, false, progress, if (theme == MobileCameoTheme.PEARL) "${time(saved.position)} / ${time(saved.duration)}" else null) { callbacks.resume(saved) }
                callbacks.bindContinue(card, saved)
                val rowWidth = if (premiere != null) widthDp - inset * 2 else width
                val rowHeight = premiere?.units(55) ?: cardHeight(width, if (theme == MobileCameoTheme.CINEMA) 114 else 102)
                row.addView(card, LinearLayout.LayoutParams(dp(rowWidth), dp(rowHeight)).apply { marginEnd = dp(8) })
            }
        }
        if (featuredView != null && theme == MobileCameoTheme.SLATE) body.addView(featuredView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        if (theme == MobileCameoTheme.CINEMA) {
            val picks = (data.movies + data.shows).filter { it != featured }.take(2)
            if (picks.isNotEmpty()) {
                section(body, "Tonight")
                val lineup = LinearLayout(context)
                picks.forEachIndexed { index, pick ->
                    lineup.addView(card(pick, callbacks, true) { callbacks.details(pick) }.apply { tag = "mobile:lineup:${pick.imdbId}" },
                        LinearLayout.LayoutParams(0, dp(scaled(122)), 1f).apply { if (index == 0 && picks.size > 1) marginEnd = dp(8) })
                }
                body.addView(lineup, LinearLayout.LayoutParams(-1, -2))
            }
        }
        if (!glass && data.movies.isNotEmpty()) {
            section(body, "Discover")
            posterRow(body, data.movies, callbacks)
        }
        if (data.upNext.isNotEmpty()) {
            section(body, "Up Next")
            data.upNext.take(6).forEach { episode -> body.addView(action("${episode.title} · S${episode.season} E${episode.episode}") { callbacks.episode(episode) },
                LinearLayout.LayoutParams(-1, dp(if (kitLayout) CameoPhoneKit.BUTTON_LARGE else 52)).apply { bottomMargin = dp(8) }) }
        }
        if (data.shows.isNotEmpty()) { section(body, "Popular Shows"); posterRow(body, data.shows, callbacks) }
        body.addView(text("Standalone app made by Mark Mateo", 11, p.muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(22), 0, dp(12)) })
    }

    /**
     * Home as an iOS 27 app lays it out: one picture from the top edge of the screen with the title, a line about
     * it and its buttons set straight on it, then shelves of posters under headers.
     */
    private fun kitHome(body: LinearLayout, backdrop: MobileHeroBackdrop?, art: ImageView?, data: ConceptHomeData,
        callbacks: ConceptHomeCallbacks, save: (MediaItemData) -> Unit) {
        body.removeAllViews()
        body.setPadding(dp(inset), 0, dp(inset + endClearance), dp(24))
        val featured = featuredTitles(data)
        val hero = featured.isNotEmpty() && backdrop != null && art != null
        backdrop?.visibility = if (hero) View.VISIBLE else View.GONE
        if (featured.isNotEmpty() && backdrop != null && art != null) {
            backdrop.bleedHeight = dp(kitHeroHeight)
            backdrop.layoutParams = (backdrop.layoutParams as FrameLayout.LayoutParams).apply { leftMargin = 0; rightMargin = 0 }
            body.addView(kitFeature(featured, backdrop, art, callbacks, save), LinearLayout.LayoutParams(-1, -2))
        }
        if (data.recent.isNotEmpty()) {
            shelf(body, "Continue Watching", first = !hero)
            val row = row(body)
            data.recent.take(20).forEach { saved ->
                val item = (data.movies + data.shows).firstOrNull { it.imdbId == saved.identity?.imdbId && it.type == saved.identity?.type }
                    ?: MediaItemData(saved.identity?.imdbId.orEmpty(), saved.identity?.type ?: "movie", saved.title)
                val progress = if (saved.duration > 0) saved.position.toDouble() / saved.duration else null
                val identity = saved.identity
                val detail = if (identity != null && identity.episode > 0) "S${identity.season} E${identity.episode}"
                    else "${(saved.duration - saved.position).coerceAtLeast(0) / 60_000} min left"
                val card = kitPoster(callbacks, "mobile:resume:${item.type}:${item.imdbId}", saved.title, detail, posterOf(item),
                    progress, "Resume ${saved.title}") { callbacks.resume(saved) }
                callbacks.bindContinue(card, saved)
                row.addView(card, LinearLayout.LayoutParams(dp(kitPosterWidth), -2).apply { marginEnd = dp(12) })
            }
        }
        if (data.upNext.isNotEmpty()) {
            shelf(body, "Up Next", first = !hero && data.recent.isEmpty())
            val row = row(body)
            data.upNext.take(12).forEach { episode ->
                val card = kitPoster(callbacks, "mobile:next:${episode.imdbId}:${episode.season}:${episode.episode}", episode.title,
                    "S${episode.season} E${episode.episode}", posterOf(MediaItemData(episode.imdbId, episode.type, episode.title)),
                    null, "${episode.title}, season ${episode.season} episode ${episode.episode}") { callbacks.episode(episode) }
                row.addView(card, LinearLayout.LayoutParams(dp(kitPosterWidth), -2).apply { marginEnd = dp(12) })
            }
        }
        if (data.movies.isNotEmpty()) {
            shelf(body, "Popular Movies") { callbacks.browse("movie") }
            kitPosterRow(body, data.movies, callbacks)
        }
        if (data.shows.isNotEmpty()) {
            shelf(body, "Popular Shows") { callbacks.browse("series") }
            kitPosterRow(body, data.shows, callbacks)
        }
        body.addView(text("Standalone app made by Mark Mateo", 11, p.muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(22), 0, dp(12)) })
    }

    /** A title's poster: its own, or the catalog's poster for its id. Never a wide still. */
    private fun posterOf(item: MediaItemData) = item.poster.ifBlank {
        if (item.imdbId.matches(Regex("tt[0-9]+"))) "https://images.metahub.space/poster/medium/${item.imdbId}/img" else item.background
    }

    /** What Home puts forward: up to six titles, films first with a show after every second one. */
    private fun featuredTitles(data: ConceptHomeData): List<MediaItemData> {
        val mixed = ArrayList<MediaItemData>()
        data.movies.take(4).forEachIndexed { index, film ->
            mixed += film
            if (index % 2 == 1) data.shows.getOrNull(index / 2)?.let { mixed += it }
        }
        if (data.movies.size < 2) mixed += data.shows.take(if (mixed.isEmpty()) 6 else 2)
        return mixed.distinctBy { "${it.type}:${it.imdbId.ifBlank { it.title }}" }.take(6)
    }

    /**
     * Home's picture and what stands on it. Several titles take turns: each has its own picture in the backdrop,
     * a swipe or the passing of a few seconds brings the next, and iOS's page dots show which one is up.
     */
    private fun kitFeature(featured: List<MediaItemData>, backdrop: MobileHeroBackdrop, art: ImageView, callbacks: ConceptHomeCallbacks,
        save: (MediaItemData) -> Unit): View {
        // On a wide screen the words stand at the page margin; on a phone they are centred, as in Apple's own apps.
        val leading = kit.large && widthDp >= 600
        val align = if (leading) Gravity.START else Gravity.CENTER_HORIZONTAL
        // The backdrop holds the first picture and its shade; the other titles' pictures go between them.
        while (backdrop.childCount > 2) backdrop.removeViewAt(1)
        val pictures = featured.mapIndexed { index, item ->
            val picture = if (index == 0) art else ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                alpha = 0f
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }.also { backdrop.addView(it, index, FrameLayout.LayoutParams(-1, -1)) }
            picture.setTag(R.id.cameo_artwork_origin, "hero:${item.type}:${item.imdbId.ifBlank { item.title }}")
            picture
        }
        fun address(item: MediaItemData) = item.background.ifBlank { item.poster }
        art.animate().cancel()
        art.alpha = 1f
        callbacks.loadImage(art, address(featured[0]))
        // The others are asked for once the backdrop has its size, so they are read at full sharpness.
        if (pictures.size > 1) backdrop.post {
            for (index in 1 until pictures.size) callbacks.loadImage(pictures[index], address(featured[index]))
        }
        var current = 0
        val many = featured.size > 1
        val hero = FrameLayout(context).apply {
            tag = "mobile:hero:overlay"
            minimumHeight = dp(kitHeroHeight - kit.contentTop)
            isFocusable = true
            setOnClickListener {
                val item = featured[current]
                callbacks.openArtwork?.invoke(item, pictures[current]) ?: callbacks.details(item)
            }
        }
        val shade = 0xB3000000.toInt()
        val copy = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = align; tag = "mobile:glass-caption" }
        val title = CameoPhoneKit.text(context, "", kit.titleStyle, CameoPhoneKit.LABEL, emphasized = true).apply {
            tag = "mobile:hero:title"; maxLines = 2; ellipsize = TextUtils.TruncateAt.END; gravity = align
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setShadowLayer(dp(10).toFloat(), 0f, dp(1).toFloat(), shade)
        }
        copy.addView(title, LinearLayout.LayoutParams(-1, -2))
        val meta = CameoPhoneKit.text(context, "", CameoPhoneKit.SUBHEADLINE, CameoPhoneKit.LABEL_SECONDARY, weight = 500).apply {
            tag = "mobile:hero:metadata"; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = align
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setShadowLayer(dp(8).toFloat(), 0f, dp(1).toFloat(), shade)
        }
        copy.addView(meta, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        // The kit's large prominent button, on the tint, and a glass circle beside it for adding.
        val play = LinearLayout(context).apply {
            tag = "mobile:hero:explore"
            gravity = Gravity.CENTER
            isFocusable = true
            minimumWidth = dp(if (leading) 168 else 200)
            setPadding(dp(24), 0, dp(24), 0)
            background = CameoPhoneKit.pressable(CameoPhoneKit.capsule(p.primaryButton), CameoPhoneKit.capsule(Color.WHITE))
            addView(ImageView(context).apply {
                setImageDrawable(MobilePlayGlyph(p.buttonText))
                scaleType = ImageView.ScaleType.FIT_XY
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(12), dp(14)))
            addView(CameoPhoneKit.text(context, "Play", CameoPhoneKit.BODY, p.buttonText, weight = 600).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            setOnClickListener { callbacks.play(featured[current]) }
        }
        val add = glassSymbol("Add to library", art,
            CameoPhoneKit.Plus(CameoPhoneKit.VIBRANT, context.resources.displayMetrics.density), CameoPhoneKit.BUTTON_LARGE) { save(featured[current]) }
            .apply { tag = "mobile:hero:save" }
        val buttons = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; tag = "mobile:hero:controls" }
        buttons.addView(play, LinearLayout.LayoutParams(-2, dp(CameoPhoneKit.BUTTON_LARGE)))
        buttons.addView(add, LinearLayout.LayoutParams(dp(CameoPhoneKit.BUTTON_LARGE), dp(CameoPhoneKit.BUTTON_LARGE)).apply { marginStart = dp(12) })
        copy.addView(buttons, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(16) })
        hero.addView(copy, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = dp(if (many) 36 else 20) })
        // iOS's page control: a dot a title, the one in turn at full strength.
        val dots = LinearLayout(context).apply { tag = "mobile:hero:pages"; gravity = Gravity.CENTER_VERTICAL }
        val dotViews = featured.indices.map { index ->
            View(context).also { dots.addView(it, LinearLayout.LayoutParams(dp(8), dp(8)).apply { if (index > 0) marginStart = dp(8) }) }
        }
        // The kit's page control: the dots (8 across, 8 apart) on a capsule platter 24 tall, 12 in from its ends,
        // of the thinnest material. It stands 6 above the picture's end, in a touch area tall enough for a thumb.
        dots.setPadding(dp(12), dp(8), dp(12), dp(8))
        dots.background = android.graphics.drawable.InsetDrawable(CameoPhoneKit.capsule(0x33000000), 0, dp(6), 0, dp(6))
        dots.setPadding(dp(12), dp(14), dp(12), dp(14))
        if (many) hero.addView(dots, FrameLayout.LayoutParams(-2, dp(36), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))

        fun show(index: Int, animate: Boolean) {
            val target = ((index % featured.size) + featured.size) % featured.size
            val item = featured[target]
            title.text = item.title
            val line = listOf(item.genres.firstOrNull().orEmpty(), item.runtime, item.year).filter(String::isNotBlank).joinToString(" · ")
            meta.text = line
            meta.visibility = if (line.isEmpty()) View.GONE else View.VISIBLE
            hero.contentDescription = item.title
            play.contentDescription = "Play ${item.title}"
            dots.contentDescription = "${target + 1} of ${featured.size}"
            val leaving = pictures[current]
            val arriving = pictures[target]
            pictures.forEach { it.animate().cancel() }
            if (!animate || leaving === arriving || !android.animation.ValueAnimator.areAnimatorsEnabled()) {
                pictures.forEach { it.alpha = if (it === arriving) 1f else 0f }
            } else {
                // The upper picture does the fading, so the one under it is never seen through a gap.
                pictures.forEach { if (it !== leaving && it !== arriving) it.alpha = 0f }
                leaving.alpha = 1f
                if (target > current) arriving.animate().alpha(1f).setDuration(420L).withEndAction { leaving.alpha = 0f }.start()
                else { arriving.alpha = 1f; leaving.animate().alpha(0f).setDuration(420L).start() }
            }
            // The kit: the dot in turn white, the others Labels/Tertiary (#EBEBF5 at 30%).
            dotViews.forEachIndexed { dot, view -> view.background = CameoPhoneKit.capsule(if (dot == target) CameoPhoneKit.LABEL else CameoPhoneKit.LABEL_TERTIARY) }
            current = target
        }
        show(0, animate = false)

        if (many) {
            // The next title after eight seconds, while the picture is in view and nobody is touching it.
            val turn = object : Runnable {
                override fun run() {
                    if (!hero.isAttachedToWindow) return
                    val seen = android.graphics.Rect()
                    if (hero.isShown && hero.hasWindowFocus() && hero.getGlobalVisibleRect(seen) && seen.height() > hero.height / 2) {
                        show(current + 1, animate = true)
                    }
                    hero.postDelayed(this, HERO_TURN_MS)
                }
            }
            fun restart() { hero.removeCallbacks(turn); hero.postDelayed(turn, HERO_TURN_MS) }
            hero.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) { if (android.animation.ValueAnimator.areAnimatorsEnabled()) restart() }
                override fun onViewDetachedFromWindow(view: View) { hero.removeCallbacks(turn) }
            })
            // A swipe across the page goes to the next place (Shows, Movies...), on the picture too, so the titles
            // are stepped through with the page dots: a tap on their right half for the next, their left for the last.
            // Pressed without a finger's place being known (a switch or a screen reader), the dots go on to the next.
            var pressedAt = Float.MAX_VALUE
            @Suppress("ClickableViewAccessibility")
            dots.setOnTouchListener { _, event ->
                if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) pressedAt = event.x
                false
            }
            dots.setOnClickListener {
                show(current + if (pressedAt < dots.width / 2f) -1 else 1, animate = true)
                pressedAt = Float.MAX_VALUE
                if (android.animation.ValueAnimator.areAnimatorsEnabled()) restart()
            }
        }
        return hero
    }

    /** A shelf's header: the kit's Title 2, Bold, with the drill-in mark when the whole shelf can be opened. */
    private fun shelf(body: LinearLayout, value: String, first: Boolean = false, open: (() -> Unit)? = null) {
        val header = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            tag = "mobile:section:$value"
            minimumHeight = dp(44)
            addView(CameoPhoneKit.text(context, value, CameoPhoneKit.TITLE2, p.text, emphasized = true).apply {
                if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            })
            if (open != null) {
                addView(ImageView(context).apply {
                    setImageDrawable(CameoPhoneKit.Chevron(CameoPhoneKit.LABEL_SECONDARY, back = false,
                        density = context.resources.displayMetrics.density, sizeDp = 15f))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(7); topMargin = dp(1) })
                isFocusable = true
                contentDescription = "$value, show all"
                setOnClickListener { open() }
            }
        }
        body.addView(header, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(if (first) 6 else 16); bottomMargin = dp(4) })
    }

    private fun kitPosterRow(body: LinearLayout, items: List<MediaItemData>, callbacks: ConceptHomeCallbacks) {
        val row = row(body)
        items.take(20).forEach { item ->
            val card = kitPoster(callbacks, "mobile:poster:${item.type}:${item.imdbId.ifBlank { item.title }}", item.title, "",
                posterOf(item), null, item.title) { art -> callbacks.openArtwork?.invoke(item, art) ?: callbacks.details(item) }
            row.addView(card, LinearLayout.LayoutParams(dp(kitPosterWidth), -2).apply { marginEnd = dp(12) })
        }
    }

    /** One poster of a shelf, two by three, with its title under it and what is left of it when it was begun. */
    private fun kitPoster(callbacks: ConceptHomeCallbacks, key: String, title: String, detail: String, address: String,
        progress: Double?, description: String, open: (ImageView) -> Unit): View {
        val art = ImageView(context).apply {
            setTag(R.id.cameo_artwork_origin, key)
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        callbacks.loadImage(art, address)
        val frame = FrameLayout(context).apply {
            background = shape(p.panel, 12)
            clipToOutline = true
            addView(art, FrameLayout.LayoutParams(-1, -1))
            if (progress != null && progress.isFinite()) {
                addView(View(context).apply {
                    background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xB3000000.toInt(), Color.TRANSPARENT))
                }, FrameLayout.LayoutParams(-1, dp(40), Gravity.BOTTOM))
                addView(MobileResumeProgress(context, progress, p.accent, 0x66FFFFFF), FrameLayout.LayoutParams(-1, dp(4), Gravity.BOTTOM).apply {
                    leftMargin = dp(8); rightMargin = dp(8); bottomMargin = dp(8)
                })
            }
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = key
            contentDescription = listOf(description, detail).filter(String::isNotBlank).joinToString(", ")
            isFocusable = true
            setOnClickListener { open(art) }
            addView(frame, LinearLayout.LayoutParams(-1, dp(kitPosterWidth * 3 / 2)))
            addView(CameoPhoneKit.text(context, title, CameoPhoneKit.FOOTNOTE, p.text, emphasized = true).apply {
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            if (detail.isNotBlank()) addView(CameoPhoneKit.text(context, detail, CameoPhoneKit.CAPTION1, CameoPhoneKit.LABEL_SECONDARY).apply {
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(1) })
        }
    }

    /** A glass symbol button. [size] is the glass itself; the view it sits in is the touch area. */
    private fun glassIcon(name: String, description: String, artwork: ImageView, size: Int = 34, place: Int = Gravity.CENTER,
        act: () -> Unit) = FrameLayout(context).apply {
        isFocusable = true; contentDescription = description
        setOnClickListener { act() }
        val mark = NavigationIconView(context, name, if (kitLayout) CameoPhoneKit.VIBRANT else p.text).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val surface = FrameLayout(context).apply {
            addView(mark, FrameLayout.LayoutParams(dp(if (size > 34) 22 else 20), dp(if (size > 34) 22 else 20), Gravity.CENTER))
            // A toolbar button in the kit is a circle of glass.
            chrome.frost(this, artwork, if (kitLayout) size / 2 else glassRadius)
        }
        addView(surface, FrameLayout.LayoutParams(dp(size), dp(size), place))
    }

    private fun glassFeature(item: MediaItemData, artwork: ImageView, callbacks: ConceptHomeCallbacks, save: (MediaItemData) -> Unit): View {
        val hero = FrameLayout(context).apply {
            tag = "mobile:hero:overlay"
            minimumHeight = dp(glassHeroHeight - glassContentTop)
        }
        val caption = LinearLayout(context).apply { gravity = Gravity.BOTTOM; tag = "mobile:glass-caption" }
        if (theme == MobileCameoTheme.DEEP_CURRENT) {
            caption.setPadding(dp(12), dp(10), dp(4), dp(10))
            chrome.frost(caption, artwork, 14)
        }
        val copy = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        copy.addView(text(item.title, premiere?.displayTitle ?: if (theme.design.serifTitle) 44 else 37, p.text,
            if (premiere != null) 800 else if (theme.design.serifTitle) 400 else 700, theme.design.serifTitle).apply {
            tag = "mobile:hero:title"; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            if (premiere != null) { letterSpacing = premiere.titleSpacing; setLineSpacing(0f, .95f) }
            // The kit's Large Title: 34 on 41, Bold. (A serif design keeps its own display face.)
            if (kitLayout && !theme.design.serifTitle) CameoPhoneKit.apply(this, kit.titleStyle, emphasized = true)
            setShadowLayer(dp(2).toFloat(), 0f, dp(1).toFloat(), 0xC0000000.toInt())
        })
        val meta = listOf(item.genres.firstOrNull().orEmpty(), item.runtime, item.year).filter(String::isNotBlank)
        if (meta.isNotEmpty()) copy.addView(text(meta.joinToString(" · "), premiere?.units(12) ?: 12,
            if (premiere == null) p.muted else 0xFFE5E0DD.toInt(), 500).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            // The kit's subtitle under a large title: Subheadline, Medium.
            if (kitLayout) CameoPhoneKit.apply(this, CameoPhoneKit.SUBHEADLINE, weight = 500)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(premiere?.units(9) ?: if (kitLayout) 2 else 6) })
        caption.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        // The kit's glass symbol buttons are 50 across.
        val symbol = if (kitLayout) CameoPhoneKit.BUTTON_LARGE else 48
        caption.addView(if (kitLayout) glassIcon("library", "Add to library", artwork, symbol) { save(item) }
            else glassIcon("library", "Add to library", artwork) { save(item) },
            LinearLayout.LayoutParams(dp(symbol), dp(symbol)).apply { if (kitLayout) marginEnd = dp(8) })
        val visual = premiere?.units(44) ?: symbol
        val touch = maxOf(48, visual)
        val play = text("▶", 16, p.buttonText, 700).apply {
            tag = "mobile:hero:explore"; contentDescription = "Explore ${item.title}"
            isFocusable = true; gravity = Gravity.CENTER
            background = premiere?.coralAction(visual, touch, circular = true)
                ?: chrome.surface(if (kitLayout) symbol / 2 else glassRadius, primary = true)
            setOnClickListener { callbacks.openArtwork?.invoke(item, artwork) ?: callbacks.details(item) }
        }
        caption.addView(play, LinearLayout.LayoutParams(dp(touch), dp(touch)))
        hero.addView(caption, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = dp(premiere?.captionBottom ?: 10) })
        return hero
    }

    private fun feature(item: MediaItemData, callbacks: ConceptHomeCallbacks, save: (MediaItemData) -> Unit): View {
        val copy = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; tag = "mobile:hero:copy" }
        val title = text(item.title, if (theme == MobileCameoTheme.AURORA) 32 else 39, p.text,
            if (theme.design.serifTitle) 400 else 700, theme.design.serifTitle).apply {
            tag = "mobile:hero:title"; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            if (theme == MobileCameoTheme.GLASS) setLineSpacing(-dp(3).toFloat(), 1f)
        }
        copy.addView(title, LinearLayout.LayoutParams(-1, -2))
        copy.addView(text(listOf(item.year, item.genres.firstOrNull().orEmpty(), item.runtime).filter(String::isNotBlank).joinToString(" • "), 13, p.muted).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END; tag = "mobile:hero:metadata"
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        val controls = LinearLayout(context).apply {
            tag = "mobile:hero:controls"
            if (theme == MobileCameoTheme.AURORA) {
                background = shape(p.background, 10, p.border)
                setPadding(dp(7), dp(3), dp(7), dp(3))
            }
        }
        val explore = action("Explore", true) { callbacks.details(item) }.apply { tag = "mobile:hero:explore" }
        controls.addView(explore, LinearLayout.LayoutParams(0, dp(48), if (theme == MobileCameoTheme.GLASS) 1.2f else 1f).apply { marginEnd = dp(10) })
        controls.addView(action("+ Library") { save(item) }.apply { tag = "mobile:hero:save" }, LinearLayout.LayoutParams(0, dp(48), 1f))
        copy.addView(controls, LinearLayout.LayoutParams(if (theme == MobileCameoTheme.GLASS) dp(scaled(252)) else -1, -2).apply { topMargin = dp(6) })
        if (immersive) {
            val frame = FrameLayout(context).apply { tag = "mobile:hero:overlay"; minimumHeight = dp(scaled(300)) }
            frame.addView(copy, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { leftMargin = dp(3); rightMargin = dp(3) })
            return frame
        }
        val split = theme == MobileCameoTheme.PEARL && widthDp >= 600
        val panel = LinearLayout(context).apply {
            orientation = if (split) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "mobile:hero:framed"
            background = shape(p.panel, if (theme == MobileCameoTheme.PEARL) 5 else 12, p.border)
            clipToOutline = true
        }
        val artwork = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; contentDescription = item.title; tag = "mobile:hero:art"
            background = shape(p.panel, 10); clipToOutline = true
        }
        explore.setOnClickListener { callbacks.openArtwork?.invoke(item, artwork) ?: callbacks.details(item) }
        callbacks.loadImage(artwork, item.background.ifBlank { item.poster })
        copy.setPadding(dp(14), dp(11), dp(14), dp(9))
        val imageHeight = dp(scaled(if (theme == MobileCameoTheme.SLATE) 147 else 190))
        if (split) {
            panel.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
            panel.addView(artwork, LinearLayout.LayoutParams(0, imageHeight, 1.2f))
        } else {
            panel.addView(artwork, LinearLayout.LayoutParams(-1, imageHeight))
            panel.addView(copy, LinearLayout.LayoutParams(-1, -2))
        }
        return panel
    }

    /**
     * Cards across the screen, each about as wide as on a phone (180 units): two on a phone, three on a wide cover
     * screen, four to six on an unfolded foldable or a tablet.
     */
    private val columns = ((widthDp - inset * 2 - endClearance) / 180f).roundToInt().coerceIn(2, 7)
    private fun cardWidth(): Int = (widthDp - inset * 2 - endClearance - (premiere?.imageGap ?: 8) * (columns - 1)) / columns
    /**
     * A card's height on a wide screen keeps the shape it has on a phone (where a card is 179 units wide), so more
     * cards fit across instead of the same few growing taller.
     */
    private fun cardHeight(width: Int, phoneHeight: Int) = if (columns > 2) (width * phoneHeight / 179f).roundToInt() else scaled(phoneHeight)
    private fun posterRow(body: LinearLayout, items: List<MediaItemData>, callbacks: ConceptHomeCallbacks) {
        val row = row(body); val height = when (theme) { MobileCameoTheme.GLASS -> 200; MobileCameoTheme.CINEMA -> 196; MobileCameoTheme.SLATE -> 204; MobileCameoTheme.PEARL -> 180; MobileCameoTheme.AURORA -> 194; else -> 122 }
        val width = cardWidth()
        val cardHeight = premiere?.let { (width / 1.8f).roundToInt() + it.units(20) } ?: cardHeight(width, height)
        items.take(14).forEach { item -> row.addView(if (glass) glassPoster(item, callbacks) else card(item, callbacks, true) { callbacks.details(item) },
            LinearLayout.LayoutParams(dp(width), dp(cardHeight)).apply { marginEnd = dp(premiere?.imageGap ?: 8) }) }
    }

    private fun glassPoster(item: MediaItemData, callbacks: ConceptHomeCallbacks) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val artworkKey = "mobile:poster:${item.type}:${item.imdbId.ifBlank { item.title }}"
        tag = artworkKey; contentDescription = item.title
        isFocusable = true
        val art = ImageView(context).apply {
            setTag(R.id.cameo_artwork_origin, artworkKey)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = shape(p.panel, 8)
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        setOnClickListener { callbacks.openArtwork?.invoke(item, art) ?: callbacks.details(item) }
        callbacks.loadImage(art, item.background.ifBlank { item.poster })
        addView(art, LinearLayout.LayoutParams(-1, 0, 1f))
        addView(text(item.title, premiere?.units(11) ?: 13, p.text, if (premiere == null) 550 else 660).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            // The kit's Footnote, emphasized.
            if (kitLayout) CameoPhoneKit.apply(this, CameoPhoneKit.FOOTNOTE, emphasized = true)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5); bottomMargin = dp(2) })
    }

    private fun premiereResumeCard(item: MediaItemData, saved: PlaybackStore.Recent, callbacks: ConceptHomeCallbacks, progress: Double?): View {
        val reference = requireNotNull(premiere)
        val cover = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = shape(p.panel, reference.units(7))
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        callbacks.loadImage(cover, item.background.ifBlank { item.poster })
        val copy = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(text(saved.title, reference.units(11), p.text, 660).apply {
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            })
            val caption = saved.identity?.episode?.takeIf { it > 0 }?.let { "Episode $it" }
                ?: "${((saved.duration - saved.position).coerceAtLeast(0) / 60_000)} min left"
            addView(text(caption, reference.units(10), p.muted), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(reference.units(4)) })
            if (progress != null) {
                val width = reference.units(70)
                val track = FrameLayout(context).apply {
                    background = shape(0xFF424044.toInt(), 3)
                    addView(View(context).apply { background = shape(p.progress, 3) },
                        FrameLayout.LayoutParams(dp((width * progress.coerceIn(0.0, 1.0)).roundToInt()), -1))
                }
                addView(track, LinearLayout.LayoutParams(dp(width), dp(reference.units(3))).apply { topMargin = dp(reference.units(7)) })
            }
        }
        return LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            tag = "mobile:resume:${saved.key}"
            isFocusable = true
            contentDescription = "Resume ${saved.title}"
            setOnClickListener { callbacks.resume(saved) }
            addView(cover, LinearLayout.LayoutParams(dp(reference.units(93)), -1))
            addView(copy, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(reference.units(10)) })
        }
    }

    private fun section(body: LinearLayout, value: String, first: Boolean = false) {
        val group = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; tag = "mobile:section:$value" }
        if (theme == MobileCameoTheme.PEARL) group.addView(rule(0xFFC8C7C5.toInt()), LinearLayout.LayoutParams(-1, dp(1)).apply { bottomMargin = dp(6) })
        group.addView(text(value, premiere?.units(16) ?: if (theme == MobileCameoTheme.PEARL) 24 else 19, p.text,
            if (premiere != null) 720 else if (theme == MobileCameoTheme.PEARL) 400 else 650, theme == MobileCameoTheme.PEARL).apply {
            if (premiere != null) letterSpacing = -.028f
            // The kit's most prominent list header: 22 on 28, Bold, with 10 above and below.
            if (kitLayout) CameoPhoneKit.apply(this, CameoPhoneKit.TITLE2, emphasized = true)
        })
        body.addView(group, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(premiere?.units(if (value == "Discover") 7 else 20)
                ?: if (kitLayout) 20 else if (first && theme == MobileCameoTheme.GLASS) 14 else if (theme == MobileCameoTheme.PEARL) 12 else 18)
            bottomMargin = dp(premiere?.units(8) ?: if (theme == MobileCameoTheme.GLASS && first) 6 else 10)
        })
    }
    private fun row(body: LinearLayout): LinearLayout {
        val scroller = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; clipToPadding = true }
        val row = LinearLayout(context); scroller.addView(row)
        // Beside a rail the row runs on to the screen's edge under the glass, and its last card can be pulled clear.
        val under = if (endClearance > 0) dp(inset + endClearance) else 0
        if (under > 0) { scroller.clipToPadding = false; scroller.setPadding(0, 0, under, 0) }
        body.addView(scroller, LinearLayout.LayoutParams(-1, -2).apply { rightMargin = -under }); return row
    }
    private fun card(item: MediaItemData, callbacks: ConceptHomeCallbacks, poster: Boolean, progress: Double? = null,
        timing: String? = null, run: () -> Unit): View {
        val frame = FrameLayout(context).apply {
            background = shape(p.panel, if (theme == MobileCameoTheme.CINEMA) 6 else 10,
                if (theme == MobileCameoTheme.AURORA) 0xFF586B88.toInt() else Color.TRANSPARENT)
            clipToOutline = true; isClickable = true; isFocusable = true; contentDescription = item.title
            tag = if (poster) "mobile:poster:${item.type}:${item.imdbId}" else "mobile:resume:${item.type}:${item.imdbId}"
            if (theme == MobileCameoTheme.PEARL) elevation = dp(2).toFloat()
        }
        val art = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        frame.setOnClickListener {
            val open = callbacks.openArtwork
            if (poster && open != null) open(item, art) else run()
        }
        callbacks.loadImage(art, (if (poster) item.poster else item.background).ifBlank { item.poster })
        frame.addView(art, FrameLayout.LayoutParams(-1, -1))
        frame.addView(View(context).apply { background = GradientDrawable(if (poster) GradientDrawable.Orientation.TOP_BOTTOM else GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(if (poster && theme == MobileCameoTheme.PEARL) 0xCCFAF6F0.toInt() else if (poster) 0x55000000 else 0xCC000000.toInt(), Color.TRANSPARENT)) }, FrameLayout.LayoutParams(-1, -1))
        val caption = text(if (kitLayout) item.title else item.title.uppercase(java.util.Locale.ROOT), if (poster) 16 else 13, if (poster && theme == MobileCameoTheme.PEARL) p.text else Color.WHITE,
            if (theme in setOf(MobileCameoTheme.CINEMA, MobileCameoTheme.PEARL)) 400 else if (poster) 450 else 650, theme == MobileCameoTheme.PEARL).apply {
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            if (kitLayout && !poster) CameoPhoneKit.apply(this, CameoPhoneKit.FOOTNOTE, emphasized = true)
            if (poster) { gravity = Gravity.CENTER; letterSpacing = if (theme == MobileCameoTheme.GLASS) .13f else .04f }
            if (theme == MobileCameoTheme.CINEMA) { typeface = Typeface.create("sans-serif-condensed", Typeface.NORMAL); if (poster) textScaleX = .85f }
        }
        frame.addView(caption, FrameLayout.LayoutParams(-1, -2, if (poster) Gravity.TOP else Gravity.BOTTOM).apply {
            leftMargin = dp(10); rightMargin = dp(8)
            if (poster) topMargin = dp(14) else bottomMargin = dp(if (timing != null) 26 else 17)
        })
        if (timing != null) frame.addView(text(timing, 10, Color.WHITE), FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { leftMargin = dp(10); bottomMargin = dp(14) })
        if (progress != null && progress.isFinite()) frame.addView(MobileResumeProgress(context, progress, p.accent,
            if (kitLayout) CameoPhoneKit.FILL_PRIMARY else 0x888C99A7.toInt()), FrameLayout.LayoutParams(-1, dp(4), Gravity.BOTTOM).apply {
            leftMargin = dp(10); rightMargin = dp(10); bottomMargin = dp(7)
        })
        return frame
    }
    private fun time(milliseconds: Long): String { val minutes = (milliseconds.coerceAtLeast(0) / 60_000).toInt(); return if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m" }
    private fun rule(color: Int) = View(context).apply { setBackgroundColor(color) }

    /** Insets apply only where this root really intersects system bars, avoiding double padding on API26. */
    private fun installInsets(root: FrameLayout) {
        MobileCameoInsetBinding(root)
    }
    companion object {
        internal const val ARTWORK_TRANSITION_BACK = "mobile:artwork-transition-back"
        internal const val ARTWORK_TRANSITION_FRONT = "mobile:artwork-transition-front"
        private val homeCategories = listOf("Home" to "home", "Shows" to "series", "Movies" to "movie", "Anime" to "anime")
        internal val homeCategoryKeys = homeCategories.map { it.second }
        private val fonts = mutableMapOf<String, Typeface>()
        private val bottomDestinations = listOf("Home" to "home", "Browse" to "movie", "Anime" to "anime", "Library" to "library", "Search" to "search")
        /** The kit's top tab bar ("Tab Bar - iPad") is 44 points tall. */
        private const val TOP_TABS = 44
        /** The tag of the phone layout's root, which is padded for the system bars. */
        internal const val ROOT = "mobile:root"
        /** The tag of a title page's picture. */
        internal const val DETAIL_PICTURE = "mobile:glass-detail-hero"
        /** How long a pulled title page takes to settle back, as iOS's bounce. */
        internal const val PULL_RETURN_MS = 380L
        /** How long one title stays on Home's picture before the next takes its turn. */
        private const val HERO_TURN_MS = 8_000L
        /** The tag of a page's large title, which the toolbar's small title replaces once it has scrolled away. */
        internal const val LARGE_TITLE = "mobile:large-title"

        /** How tall the header is, in dp: the kit's toolbar on the glass designs laid out to it. */
        internal fun headerHeight(context: Context, theme: MobileCameoTheme, premiere: CameoPremiereLayout?): Int =
            if (theme.design.isGlass && premiere == null) CameoPhoneKit.screen(context).toolbar else 48

        /**
         * The header's padding in pixels. To the kit: the page margin at the start, the button's glass at the page
         * margin at the end (on the rail's axis when there is a rail), and the kit's space under the controls.
         */
        internal fun headerPadding(context: Context, theme: MobileCameoTheme, premiere: CameoPremiereLayout?): android.graphics.Rect {
            val density = context.resources.displayMetrics.density
            fun px(value: Int) = (value * density).roundToInt()
            if (premiere != null) return android.graphics.Rect(px(premiere.contentInset), 0, px(premiere.categoryInset), 0)
            if (!theme.design.isGlass) return android.graphics.Rect(px(12), 0, px(5), 0)
            val kit = CameoPhoneKit.screen(context)
            val end = if (kit.rail) CameoPhoneKit.RAIL_MARGIN else kit.margin - (48 - kit.control) / 2
            return android.graphics.Rect(px(kit.margin), 0, px(end), px(kit.toolbar - 48))
        }
    }
}

/** One page of the phone layout: what scrolls, and the column its content is built in. */
internal class MobilePageHost(val scroller: ScrollView, val body: LinearLayout)

/** What the screen that owns the pages does for a slide between two places. */
internal interface MobilePageSlide {
    /**
     * Shows the place [key] in [host] at once and with no motion of its own. The page that was showing stays whole
     * in its own host. [keepPicture] leaves Home's picture as it is, because it is still in view.
     */
    fun show(key: String, host: MobilePageHost, keepPicture: Boolean)

    /** Whether the page last shown has finished arriving. */
    fun settled(): Boolean
}

/** Home's picture. On the iOS 27 layout it reaches up under the status bar, as a picture at the top of an iOS page does. */
internal class MobileHeroBackdrop(context: Context) : FrameLayout(context) {
    /** Its height below the status bar in pixels while it reaches up under the bar; null leaves it where it is laid out. */
    var bleedHeight: Int? = null

    /** Back to an ordinary view for a page that sizes it itself. */
    fun release() {
        if (bleedHeight == null) return
        bleedHeight = null
        (layoutParams as? MarginLayoutParams)?.topMargin = 0
    }
}

/** An initial child dispatch may be consumed by DecorView; attachment supplies the full window data. */
internal class MobileCameoInsetBinding(
    private val root: View,
    private val currentWindow: () -> MobileCameoWindowInsets? = { MobileCameoInsets.windowMetrics(root.context) },
    private val fullWindowInsets: () -> WindowInsets? = { root.rootWindowInsets ?: root.rootView.rootWindowInsets },
) {
    private var dispatched: WindowInsets? = null
    private var lastDebugState: String? = null
    private var pendingPadding: android.graphics.Rect? = null
    private var paddingCommitPosted = false
    private val commitPadding = Runnable {
        paddingCommitPosted = false
        val desired = pendingPadding
        pendingPadding = null
        if (desired != null && root.isAttachedToWindow && !matchesPadding(desired)) {
            // View.layout clears FORCE_LAYOUT after layout listeners. Mutate padding in the next UI task.
            root.setPadding(desired.left, desired.top, desired.right, desired.bottom)
            root.requestLayout()
            root.invalidate()
        }
    }

    init {
        root.setOnApplyWindowInsetsListener { _, insets ->
            dispatched = insets
            refresh(); root.post { refresh() }
            insets
        }
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> refresh() }
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                view.requestApplyInsets()
                refresh()
                // The first traversal can populate rootWindowInsets after the attach callback.
                view.post { if (view.isAttachedToWindow) { view.requestApplyInsets(); refresh() } }
            }
            override fun onViewDetachedFromWindow(view: View) {
                view.removeCallbacks(commitPadding); paddingCommitPosted = false; pendingPadding = null
            }
        })
        if (root.isAttachedToWindow) { root.requestApplyInsets(); refresh() }
    }

    private fun refresh() {
        if (!root.isAttachedToWindow || root.width <= 0 || root.height <= 0) return
        val window = root.rootView
        if (window.width <= 0 || window.height <= 0) return
        val complete = fullWindowInsets()?.let(MobileCameoInsets::bars)
        val child = dispatched?.let(MobileCameoInsets::bars)
        // WindowManager supplies current, unconsumed data even if a rebuilt view root has a zero placeholder.
        val metrics = if (!MobileCameoInsets.hasBars(complete)) currentWindow() else null
        val useMetrics = metrics != null && MobileCameoInsets.hasBars(metrics.bars) && metrics.frame.width() > 0 && metrics.frame.height() > 0
        val bars = when {
            MobileCameoInsets.hasBars(complete) -> requireNotNull(complete)
            useMetrics -> requireNotNull(metrics).bars
            MobileCameoInsets.hasBars(child) -> requireNotNull(child)
            complete != null -> complete
            child != null -> child
            else -> return
        }
        val here = IntArray(2); val origin = IntArray(2)
        root.getLocationOnScreen(here); window.getLocationOnScreen(origin)
        val rootFrame = android.graphics.Rect(here[0], here[1], here[0] + root.width, here[1] + root.height)
        val windowFrame = if (useMetrics) requireNotNull(metrics).frame
            else android.graphics.Rect(origin[0], origin[1], origin[0] + window.width, origin[1] + window.height)
        val overlap = MobileCameoInsets.overlap(
            rootFrame, windowFrame, bars)
        pendingPadding = if (matchesPadding(overlap)) null else android.graphics.Rect(overlap)
        if (pendingPadding != null && !paddingCommitPosted) {
            paddingCommitPosted = true
            root.post(commitPadding)
        }
        if (BuildConfig.DEBUG) {
            fun bounds(tag: String) = root.findViewWithTag<View>(tag)?.let { android.graphics.Rect(it.left, it.top, it.right, it.bottom) }
            val actual = android.graphics.Rect(root.paddingLeft, root.paddingTop, root.paddingRight, root.paddingBottom)
            val state = "source=${if (useMetrics) "window-metrics" else if (MobileCameoInsets.hasBars(complete)) "view-root" else "child"} root=$rootFrame window=$windowFrame bars=$bars padding=$overlap actual=$actual header=${bounds("mobile:header")} nav=${bounds("mobile:bottom-nav") }"
            if (lastDebugState != state) { android.util.Log.d("CameoInsets", state); lastDebugState = state }
        }
    }

    private fun matchesPadding(value: android.graphics.Rect) = root.paddingLeft == value.left && root.paddingTop == value.top &&
        root.paddingRight == value.right && root.paddingBottom == value.bottom
}

internal data class MobileCameoWindowInsets(val frame: android.graphics.Rect, val bars: android.graphics.Rect)

internal object MobileCameoInsets {
    fun hasBars(insets: android.graphics.Rect?) = insets != null && (insets.left > 0 || insets.top > 0 || insets.right > 0 || insets.bottom > 0)

    fun windowMetrics(context: Context): MobileCameoWindowInsets? {
        if (Build.VERSION.SDK_INT < 30) return null
        return runCatching {
            val metrics = requireNotNull(context.getSystemService(WindowManager::class.java)).currentWindowMetrics
            MobileCameoWindowInsets(android.graphics.Rect(metrics.bounds), bars(metrics.windowInsets))
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    fun bars(insets: WindowInsets): android.graphics.Rect {
        if (Build.VERSION.SDK_INT >= 30) return insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            .let { android.graphics.Rect(it.left, it.top, it.right, it.bottom) }
        val bars = if (insets.hasStableInsets()) android.graphics.Rect(insets.stableInsetLeft, insets.stableInsetTop, insets.stableInsetRight, insets.stableInsetBottom)
            else android.graphics.Rect(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
        if (Build.VERSION.SDK_INT >= 28) insets.displayCutout?.let { cutout ->
            bars.set(maxOf(bars.left, cutout.safeInsetLeft), maxOf(bars.top, cutout.safeInsetTop), maxOf(bars.right, cutout.safeInsetRight), maxOf(bars.bottom, cutout.safeInsetBottom))
        }
        return bars
    }
    fun overlap(root: android.graphics.Rect, window: android.graphics.Rect, bars: android.graphics.Rect) = android.graphics.Rect(
        (window.left + bars.left - root.left).coerceAtLeast(0),
        (window.top + bars.top - root.top).coerceAtLeast(0),
        (root.right - (window.right - bars.right)).coerceAtLeast(0),
        (root.bottom - (window.bottom - bars.bottom)).coerceAtLeast(0))
}

private class MobileResumeProgress(context: Context, private val value: Double, private val color: Int,
    private val track: Int = 0x888C99A7.toInt()) : View(context) {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onDraw(canvas: android.graphics.Canvas) {
        paint.color = track; canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), height / 2f, height / 2f, paint)
        paint.color = color; canvas.drawRoundRect(0f, 0f, (width * value.coerceIn(0.0, 1.0)).toFloat(), height.toFloat(), height / 2f, height / 2f, paint)
    }
}

private class MobilePlayGlyph(private val tint: Int) : android.graphics.drawable.Drawable() {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = tint }
    override fun draw(canvas: android.graphics.Canvas) {
        val path = android.graphics.Path().apply {
            moveTo(bounds.left.toFloat(), bounds.top.toFloat()); lineTo(bounds.right.toFloat(), bounds.exactCenterY()); lineTo(bounds.left.toFloat(), bounds.bottom.toFloat()); close()
        }
        canvas.drawPath(path, paint)
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Suppress("DEPRECATION") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/** Native geometry for the references' brand, clapperboard, anime, bookmark and search symbols. */
private class MobileCameoGlyph(context: Context, private val key: String, color: Int, private val theme: MobileCameoTheme,
    private val stroke: Float = 1.7f) : View(context) {
    var tint = color; set(value) { field = value; invalidate() }
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = stroke; strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND }
    override fun onDraw(canvas: android.graphics.Canvas) {
        val size = minOf(width, height).toFloat(); if (size <= 0) return; val save = canvas.save()
        canvas.translate((width - size) / 2, (height - size) / 2); canvas.scale(size / 24, size / 24)
        paint.shader = null; paint.color = tint; paint.style = android.graphics.Paint.Style.STROKE
        val path = android.graphics.Path()
        when (key) {
            "brand" -> {
                paint.strokeWidth = if (theme == MobileCameoTheme.PEARL || theme == MobileCameoTheme.CINEMA) 1.8f else 5.2f
                paint.strokeCap = android.graphics.Paint.Cap.BUTT
                if (theme in setOf(MobileCameoTheme.GLASS, MobileCameoTheme.AURORA)) paint.shader = android.graphics.SweepGradient(12f, 12f,
                    if (theme == MobileCameoTheme.GLASS) intArrayOf(0xFF79C8FF.toInt(), 0xFFD7F5FF.toInt(), 0xFF4AA7E4.toInt(), 0xFF79C8FF.toInt())
                    else intArrayOf(0xFF6542E9.toInt(), 0xFF9859F5.toInt(), 0xFF09DCE9.toInt(), 0xFF6542E9.toInt()), null)
                canvas.drawArc(android.graphics.RectF(4f, 4f, 20f, 20f), 37f, 286f, false, paint)
                paint.shader = null; paint.strokeCap = android.graphics.Paint.Cap.ROUND; paint.strokeWidth = stroke
            }
            "home" -> {
                path.moveTo(3f, 10f); path.lineTo(12f, 3f); path.lineTo(21f, 10f); path.lineTo(21f, 21f); path.lineTo(15f, 21f); path.lineTo(15f, 14f); path.lineTo(9f, 14f); path.lineTo(9f, 21f); path.lineTo(3f, 21f); path.close()
                if (theme != MobileCameoTheme.SLATE) paint.style = android.graphics.Paint.Style.FILL; canvas.drawPath(path, paint)
            }
            "movie" -> {
                canvas.drawRoundRect(3f, 8f, 21f, 21f, 1.5f, 1.5f, paint)
                path.moveTo(3f, 8f); path.lineTo(2f, 3f); path.lineTo(20f, 1f); path.lineTo(21f, 6f); path.close(); canvas.drawPath(path, paint)
                canvas.drawLine(7f, 3f, 10f, 7f, paint); canvas.drawLine(14f, 2f, 17f, 6f, paint)
                if (theme != MobileCameoTheme.SLATE) { path.reset(); path.moveTo(10f, 12f); path.lineTo(16f, 15f); path.lineTo(10f, 18f); path.close(); canvas.drawPath(path, paint) }
            }
            "series" -> {
                canvas.drawRoundRect(2f, 4f, 22f, 17f, 2.5f, 2.5f, paint)
                canvas.drawLine(12f, 17f, 12f, 21f, paint); canvas.drawLine(7.5f, 21f, 16.5f, 21f, paint)
            }
            "anime" -> if (theme == MobileCameoTheme.AURORA) {
                canvas.drawLine(2f, 6f, 22f, 6f, paint); canvas.drawLine(5f, 10f, 19f, 10f, paint)
                canvas.drawLine(7f, 6f, 6f, 22f, paint); canvas.drawLine(17f, 6f, 18f, 22f, paint)
            } else {
                path.moveTo(3f, 10f); path.lineTo(3f, 3f); path.lineTo(8f, 7f); path.quadTo(12f, 5f, 16f, 7f); path.lineTo(21f, 3f); path.lineTo(21f, 10f)
                path.cubicTo(25f, 24f, -1f, 24f, 3f, 10f); canvas.drawPath(path, paint)
                canvas.drawCircle(8f, 13f, .8f, paint); canvas.drawCircle(16f, 13f, .8f, paint)
            }
            "library" -> if (theme in setOf(MobileCameoTheme.GLASS, MobileCameoTheme.AURORA)) {
                path.moveTo(5f, 3f); path.lineTo(19f, 3f); path.lineTo(19f, 22f); path.lineTo(12f, 17f); path.lineTo(5f, 22f); path.close(); canvas.drawPath(path, paint)
            } else {
                canvas.drawRoundRect(2f, 3f, 6f, 22f, .5f, .5f, paint); canvas.drawRoundRect(8f, 3f, 12f, 22f, .5f, .5f, paint)
                path.moveTo(14f, 4f); path.lineTo(18f, 3f); path.lineTo(23f, 21f); path.lineTo(19f, 22f); path.close(); canvas.drawPath(path, paint)
            }
            "search" -> { canvas.drawCircle(10f, 10f, 7f, paint); canvas.drawLine(15f, 15f, 22f, 22f, paint) }
        }
        canvas.restoreToCount(save)
    }
}
