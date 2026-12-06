package dev.pov.tv

import android.animation.ValueAnimator
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.pov.tv.data.AnimeTitle
import dev.pov.tv.data.MediaItemData
import kotlin.math.roundToInt

/** Live Cameo home layouts with native focus and navigation. */
internal class CameoTvRenderer(private val context: Context, private val theme: ThemeSpec) {
    init { require(theme.isCameoTv) }
    private val p = theme.palette
    private val design = theme.cameoDesign
    private val scale = context.resources.displayMetrics.widthPixels / 960f
    private val glass get() = theme == ThemeSpec.CAMEO_GLASS
    private val cinema get() = theme == ThemeSpec.CAMEO_CINEMA
    private val slate get() = theme == ThemeSpec.CAMEO_SLATE
    private val pearl get() = theme == ThemeSpec.CAMEO_PEARL
    private val aurora get() = theme == ThemeSpec.CAMEO_AURORA
    private data class HomePreview(val item: MediaItemData, val open: () -> Unit, val save: (() -> Unit)?, val action: String = "Explore")
    private data class MountedHome(val body: LinearLayout, val canvas: FrameLayout, val anime: FrameLayout,
        val callbacks: ConceptHomeCallbacks, val preview: (HomePreview) -> Unit, var animeKeys: List<String> = emptyList())
    private var mountedHome: MountedHome? = null
    private var materialScene: CameoTvGlassScene? = null
    private fun px(value: Int) = (value * scale).roundToInt()
    private fun font(requested: Int = 400, serif: Boolean = false): Typeface {
        val weight = if (serif) requested else CameoTvTextStyle.weight(requested)
        val path = if (serif) "fonts/InstrumentSerif-Regular.ttf" else "fonts/Inter-Variable.ttf"
        return synchronized(fonts) { fonts.getOrPut("$path:$weight") {
            runCatching { Typeface.Builder(context.assets, path).apply {
                // The sans face is variable: without the axis it always draws at regular weight.
                if (!serif) setFontVariationSettings("'wght' $weight")
            }.setWeight(if (serif) 400 else weight).build() }
                .getOrElse { Typeface.create(if (serif) "serif" else "sans-serif", if (weight >= 600) Typeface.BOLD else Typeface.NORMAL) }
        } }
    }
    private fun text(value: String, size: Int, color: Int = p.text, weight: Int = 400, serif: Boolean = false) = TextView(context).apply {
        text = value; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(px(size).toFloat()))
        typeface = font(weight, serif); includeFontPadding = false; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
    }
    private fun shape(color: Int, radius: Int = 0, border: Int = Color.TRANSPARENT) = GradientDrawable().apply {
        setColor(color); cornerRadius = px(radius).toFloat()
        if (border != Color.TRANSPARENT) setStroke(px(1).coerceAtLeast(1), border)
    }
    private fun fade(colors: IntArray, direction: GradientDrawable.Orientation = GradientDrawable.Orientation.TOP_BOTTOM, radius: Int = 0) = GradientDrawable(direction, colors).apply { cornerRadius = px(radius).toFloat() }
    private fun place(parent: FrameLayout, view: View, x: Int, y: Int, width: Int, height: Int) {
        parent.addView(view, FrameLayout.LayoutParams(if (width < 0) width else px(width), if (height < 0) height else px(height)).apply {
            leftMargin = px(x); topMargin = px(y)
        })
    }
    private fun View.clipToViewport() {
        addOnLayoutChangeListener { target, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val width = right - left
            val height = bottom - top
            if (width != oldRight - oldLeft || height != oldBottom - oldTop) {
                target.clipBounds = Rect(0, 0, width, height)
            }
        }
    }
    private val focusSurface = 0xFFF5F5F7.toInt()
    private val focusInk = 0xFF1C1C1E.toInt()
    private fun focusOutline(radius: Int) = shape(Color.TRANSPARENT, radius).apply { setStroke(px(2).coerceAtLeast(1), focusSurface) }
    private fun focus(view: View, radius: Int = 10) {
        view.isFocusable = true; view.isFocusableInTouchMode = true; view.isClickable = true; view.id = View.generateViewId()
        view.setOnFocusChangeListener { target, active ->
            target.foreground = if (active) focusOutline(radius) else null
            target.elevation = if (active) px(5).toFloat() else 0f
        }
    }

    fun shell(destinations: List<ConceptDestination>, selected: () -> String): ConceptShellViews {
        val root = (if (CameoSpatial.active) CameoSpatial.RoundedWindowFrame(context) else FrameLayout(context)).apply {
            tag = "cameo-tv:root:${theme.id}"
            // The screen of Apple's tvOS kit behind pages without artwork of their own (the Library, Settings, lists):
            // its material over a blurred wallpaper. Pages with artwork cover it with their own.
            background = CameoTvKitBackdrop()
            clipChildren = false
        }
        // The shell paints the whole canvas itself. A window background underneath would be filled again every frame.
        (context as? android.app.Activity)?.window?.setBackgroundDrawable(null)
        val backdrop = FrameLayout(context).apply {
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        val art = CameoTvArtworkImage(context).apply {
            tag = "cameo-tv:backdrop-art"
        }
        val sideShade = View(context).apply {
            tag = "cameo-tv:backdrop-side-shade"
            background = fade(intArrayOf(p.background, (p.background and 0x00FFFFFF) or 0xBD000000.toInt(), Color.TRANSPARENT), GradientDrawable.Orientation.LEFT_RIGHT)
        }
        val floorShade = View(context).apply {
            tag = "cameo-tv:backdrop-floor-shade"
            background = fade(intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, p.background))
        }
        backdrop.addView(art, FrameLayout.LayoutParams(-1, -1))
        // The Apple TV Home's lower part: the featured picture blurred and darkened under the kit's feathered mask.
        val feather = CameoTvHomeFeather(context)
        art.onArtwork = feather::follow
        backdrop.addView(feather, FrameLayout.LayoutParams(-1, -1))
        backdrop.addView(sideShade, FrameLayout.LayoutParams(-1, -1))
        backdrop.addView(floorShade, FrameLayout.LayoutParams(-1, -1))
        root.addView(backdrop, FrameLayout.LayoutParams(-1, px(356)))
        materialScene = CameoTvGlassScene.install(root, art)
        root.addView(artworkPlane(ARTWORK_TRANSITION_BACK), FrameLayout.LayoutParams(-1, -1))
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val scroller = CameoTvScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            isFocusable = false
            clipChildren = false
            clipToPadding = false
        }
        // The page is drawn up into the header band too, so once the tab bar tucks away the rows run to the top
        // edge instead of stopping at a hard line under the hidden bar. Nothing is drawn outside the screen.
        scroller.addOnLayoutChangeListener { target, left, top, right, bottom, _, _, _, _ ->
            val above = (target.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0
            val clip = Rect(0, -above, right - left, bottom - top)
            if (target.clipBounds != clip) target.clipBounds = clip
        }
        scroller.addView(body)
        root.addView(scroller, FrameLayout.LayoutParams(-1, -1))
        ConceptShellRenderer.applyContentInsets(scroller, theme, false)
        // tvOS tucks the tab bar away once you browse down into a page, and brings it back at the top
        // or as soon as the remote returns to it.
        val barViews = mutableListOf<View>()
        var barTucked = false
        fun tuckBar(tucked: Boolean) {
            if (tucked == barTucked) return
            barTucked = tucked
            val lift = if (tucked) -px(BAR_TOP + BAR_HEIGHT + 22).toFloat() else 0f
            val alpha = if (tucked) 0f else 1f
            barViews.forEach { view ->
                view.animate().cancel()
                if (CameoTvGlassPreferences.motionEnabled(context) && view.isLaidOut) {
                    view.animate().translationY(lift).alpha(alpha).setDuration(if (tucked) 260L else 200L)
                        .setInterpolator(PathInterpolator(.3f, 0f, .2f, 1f)).start()
                } else { view.translationY = lift; view.alpha = alpha }
            }
        }
        fun barHasFocus() = barViews.any { it.hasFocus() }
        scroller.setOnScrollChangeListener { _, _, y, _, _ ->
            backdrop.translationY = -y.toFloat()
            tuckBar(y > px(TUCK_AFTER) && !barHasFocus())
        }
        // The Activity sets its own scroll listener on this page (a view holds only one), so the bar also follows
        // the page through the window's scroll notices: it tucks away as the page moves, not at the next key.
        val barScroll = android.view.ViewTreeObserver.OnScrollChangedListener {
            tuckBar(scroller.scrollY > px(TUCK_AFTER) && !barHasFocus())
        }
        val barFocus = android.view.ViewTreeObserver.OnGlobalFocusChangeListener { _, focused ->
            if (focused != null && barViews.any { it === focused || it.hasFocus() }) tuckBar(false)
            else if (focused != null && scroller.scrollY > px(TUCK_AFTER)) tuckBar(true)
        }
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                view.viewTreeObserver.addOnGlobalFocusChangeListener(barFocus)
                view.viewTreeObserver.addOnScrollChangedListener(barScroll)
            }
            override fun onViewDetachedFromWindow(view: View) {
                view.viewTreeObserver.takeIf { it.isAlive }?.removeOnGlobalFocusChangeListener(barFocus)
                view.viewTreeObserver.takeIf { it.isAlive }?.removeOnScrollChangedListener(barScroll)
            }
        })
        root.addView(artworkPlane(ARTWORK_TRANSITION_FRONT), FrameLayout.LayoutParams(-1, -1))
        // The kit's tab bar on a plain page ("Tab Bar/With Background"): a #2C2C2E band 157 points tall across the
        // screen, the capsule on it. Over Home's picture the band is hidden and the capsule's material blurs the art.
        place(root, View(context).apply {
            tag = "cameo-tv:header-shade"
            background = android.graphics.drawable.ColorDrawable(TAB_BAND)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, 0, 0, 960, TAB_BAND_HEIGHT)
        brand(root)
        // One floating glass bar holds every destination, centred as a television tab bar is.
        val tabs = destinations.filter { it.key !in setOf("trakt", "nowplaying", "quick") }
        // The kit's tab is its label (29 point Bold) with 36.5 points on either side; the tabs stand side by side,
        // 6 points inside a capsule 68 points tall whose top is 45 points down the screen.
        val tabType = android.graphics.Paint().apply { typeface = font(700); textSize = CameoTvTextStyle.size(14.5f * scale) }
        fun tabLabel(target: ConceptDestination) = if (target.key == "series") "Shows" else target.label
        fun tabWidth(target: ConceptDestination): Int {
            val content = tabType.measureText(tabLabel(target)) / scale + if (target.key in setOf("search", "settings")) 21 else 0
            return kotlin.math.ceil(content.toDouble()).toInt() + 37
        }
        val barWidth = tabs.sumOf(::tabWidth)
        val barStart = (960 - barWidth) / 2
        val barTop = (45f * scale / 2f).roundToInt()
        fun View.atBarTop(extra: Int = 0) { (layoutParams as FrameLayout.LayoutParams).topMargin = barTop + extra }
        place(root, View(context).apply {
            tag = "cameo-tv:navigation-bar"
            // The kit's material: over Home's picture it blurs what lies behind before its tint.
            background = CameoTvBlurMaterial(CameoTvKit.MATERIAL, px(BAR_HEIGHT / 2).toFloat())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, barStart - BAR_RIM, BAR_TOP, barWidth + BAR_RIM * 2, BAR_HEIGHT)
        root.findViewWithTag<View>("cameo-tv:navigation-bar")?.atBarTop()
        val navigation = linkedMapOf<String, View>()
        val captions = linkedMapOf<String, TextView>()
        val icons = linkedMapOf<String, NavigationIconView?>()
        val contentWidths = linkedMapOf<String, Float>()
        val colors = ArgbEvaluator()
        val focusPill = CameoTvNavigationFocus(context, scale).apply {
            tag = "cameo-tv:navigation-focus"
            isFocusable = false
            isClickable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        place(root, focusPill, 0, 0, 960, BAR_TOP + BAR_HEIGHT + 40)
        fun paintNavigationInk() {
            navigation.forEach { (key, cell) ->
                val caption = captions[key] ?: return@forEach
                val width = contentWidths[key] ?: 1f
                val left = cell.left + (cell.width - width) / 2f
                val overlap = (minOf(focusPill.frame.right, left + width) - maxOf(focusPill.frame.left, left)).coerceAtLeast(0f)
                val coverage = (overlap / width.coerceAtLeast(1f)).coerceIn(0f, 1f) * focusPill.alpha
                // Resting tabs are grey and the selected one white; under the focused pill the label is black.
                val resting = if (selected() == key) CameoTvKit.TEXT else CameoTvKit.TAB_RESTING
                val covered = if (focusPill.focused) CameoTvKit.INK else CameoTvKit.TEXT
                val ink = colors.evaluate(coverage, resting, covered) as Int
                caption.setTextColor(ink)
                icons[key]?.tint = ink
            }
        }
        focusPill.onFrameChanged = ::paintNavigationInk
        var settleFocus: Runnable? = null
        fun followFocus(cell: View) {
            settleFocus?.let(root::removeCallbacks)
            settleFocus = null
            val key = navigation.entries.firstOrNull { it.value === cell }?.key ?: return
            if (!cell.isLaidOut) {
                // A tab bar that is set aside (the Quest shows visionOS's tab bar in its place) is never laid out:
                // waiting for it would post this again on every pass of the main thread, for as long as Cameo runs.
                if (generateSequence(cell) { it.parent as? View }.any { it.visibility != View.VISIBLE }) return
                cell.post { if (cell.hasFocus() || navigation.values.none(View::hasFocus) && selected() == key) followFocus(cell) }
                return
            }
            // Under focus the kit's pill reaches 8 points past the tab's sides and 9 past its top and foot and casts
            // a shadow; for the selected tab without focus it is the tab's own 56 point capsule at half strength.
            val focusedTab = cell.hasFocus()
            val growX = if (focusedTab) 4f * scale else 0f
            val growY = if (focusedTab) 4.5f * scale else 0f
            focusPill.focused = focusedTab
            focusPill.moveTo(RectF(cell.left - growX, cell.top - growY, cell.right + growX, cell.bottom + growY))
        }
        fun settleIndicator() {
            val target = navigation.values.firstOrNull(View::hasFocus) ?: navigation[selected()]
            if (target != null) followFocus(target) else focusPill.hide()
        }
        val targets = tabs
        val tabFace = font(700)
        fun widthOf(target: ConceptDestination) = tabWidth(target)
        var navX = barStart
        targets.forEach { target ->
            val width = widthOf(target)
            val cell = FrameLayout(context).apply {
                tag = "nav:${target.key}"
                contentDescription = target.label
                clipChildren = false
                clipToPadding = false
            }
            focus(cell, 16)
            val line = LinearLayout(context).apply {
                gravity = Gravity.CENTER
                setPadding(px(4), 0, px(4), 0)
            }
            val icon = if (target.key in setOf("search", "settings")) NavigationIconView(context, target.key, p.text) else null
            icon?.let { line.addView(it, LinearLayout.LayoutParams(px(16), px(16)).apply { marginEnd = px(5) }) }
            // The kit's tab label is 29 points.
            val caption = text(tabLabel(target), 14, CameoTvKit.TAB_RESTING, 700).apply {
                maxLines = 1
                setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(14.5f * scale))
            }
            line.addView(caption, LinearLayout.LayoutParams(-2, -2))
            cell.addView(line, FrameLayout.LayoutParams(-1, -1))
            navigation[target.key] = cell
            captions[target.key] = caption
            icons[target.key] = icon
            fun paint(focused: Boolean) {
                val active = selected() == target.key
                cell.isSelected = active
                if (caption.typeface !== tabFace) caption.typeface = tabFace
                contentWidths[target.key] = caption.paint.measureText(caption.text.toString()) + if (icon != null) px(21) else 0
                cell.background = null
                cell.foreground = null
                cell.elevation = 0f
                paintNavigationInk()
            }
            cell.setOnFocusChangeListener { view, focused ->
                paint(focused)
                if (focused) followFocus(view)
                else {
                    settleFocus?.let(root::removeCallbacks)
                    settleFocus = Runnable {
                        settleIndicator()
                    }.also { root.post(it) }
                }
            }
            cell.setOnClickListener {
                target.action()
                navigation.values.forEach { it.onFocusChangeListener?.onFocusChange(it, it.hasFocus()) }
                settleIndicator()
            }
            cell.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> settleIndicator() }
            paint(false)
            place(root, cell, navX, BAR_TOP + BAR_RIM, width, BAR_HEIGHT - BAR_RIM * 2)
            cell.atBarTop(px(BAR_RIM))
            navX += width
        }
        targets.forEachIndexed { index, target -> navigation[target.key]?.let { cell ->
            cell.nextFocusLeftId = targets.getOrNull(index - 1)?.let { navigation[it.key]?.id } ?: cell.id
            cell.nextFocusRightId = targets.getOrNull(index + 1)?.let { navigation[it.key]?.id } ?: cell.id
            cell.nextFocusUpId = cell.id
        } }
        // tvOS shows who is watching at the end of the bar; it opens Control Center.
        destinations.firstOrNull { it.key == "quick" }?.let { quick ->
            val chosen = runCatching { CameoProfiles(context).let { it.picture(it.active().id) } }.getOrNull()
            val picture = CameoTvWhoIsWatching.monogram(quick.label, false, font(700), chosen)
            val avatar = View(context).apply {
                tag = "nav:quick"
                id = View.generateViewId()
                contentDescription = "${quick.label}, Control Center"
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                defaultFocusHighlightEnabled = false
                background = picture
                outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                setOnClickListener { quick.action() }
                setOnFocusChangeListener { view, focused ->
                    CameoTvWhoIsWatching.light(picture, focused)
                    val zoom = if (focused) 1.14f else 1f
                    view.animate().cancel()
                    if (CameoTvGlassPreferences.motionEnabled(context) && view.isLaidOut)
                        view.animate().scaleX(zoom).scaleY(zoom).translationZ(if (focused) px(6).toFloat() else 0f).setDuration(150L).start()
                    else { view.scaleX = zoom; view.scaleY = zoom; view.translationZ = if (focused) px(6).toFloat() else 0f }
                }
            }
            place(root, avatar, barStart + barWidth + BAR_RIM + 12, BAR_TOP - 2, 38, 38)
            val last = targets.lastOrNull()?.let { navigation[it.key] }
            last?.nextFocusRightId = avatar.id
            avatar.nextFocusLeftId = last?.id ?: avatar.id
            avatar.nextFocusRightId = avatar.id
            avatar.nextFocusUpId = avatar.id
        }
        val badge = text("", 10, p.muted).apply { visibility = View.GONE }
        place(root, badge, 652, 522, 260, 14)
        barViews += listOfNotNull<View>(root.findViewWithTag("cameo-tv:header-shade"), root.findViewWithTag("cameo-tv:brand"),
            root.findViewWithTag("cameo-tv:navigation-bar"), focusPill, root.findViewWithTag("nav:quick")) + navigation.values
        if (CameoSpatial.active) {
            // On the Quest Cameo is a visionOS window: its glass and corners (the kit's window is 1280 points wide),
            // and no tab bar inside it: visionOS's tab bar stands beside the window as an ornament.
            val pointPixels = context.resources.displayMetrics.widthPixels / 1280f
            val corner = CameoSpatial.WINDOW_CORNER_POINTS * pointPixels
            // Solid: a video in the window (the mini player) lies behind it and shows through its rounded cut-out, so
            // see-through glass let the video's square corners show around the mini player's round ones.
            root.background = CameoSpatial.WindowGlass(corner, 1.4f * pointPixels, CameoSpatial.WINDOW_FILL)
            CameoSpatial.roundWindow(root, corner)
            (root as? CameoSpatial.RoundedWindowFrame)?.corner(corner)
            barViews.forEach { it.visibility = View.GONE }
            root.findViewWithTag<View>("cameo-tv:profile")?.visibility = View.GONE
        }
        return ConceptShellViews(root, body, scroller, backdrop, art, badge, navigation)
    }

    private fun artworkPlane(layerTag: String) = View(context).apply {
        tag = layerTag
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun brand(root: FrameLayout) {
        val group = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; contentDescription = "Cameo"; tag = "cameo-tv:brand" }
        group.addView(CameoMotion.mark(context), LinearLayout.LayoutParams(px(30), px(30)))
        // Over Home's picture the wordmark stands on a soft shadow, as the hero's words do.
        val name = text("CAMEO", 17, p.text, 650).apply {
            letterSpacing = .06f; maxLines = 1
            setShadowLayer(6f * scale, 0f, scale, HERO_TEXT_SHADOW)
        }
        group.addView(name, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8) })
        place(root, group, CameoTvSafeArea.SIDE, BAR_TOP - 2, 160, 38)
    }

    fun titleHero(body: LinearLayout, item: MediaItemData, loadArt: (ImageView, String) -> Unit, format: String? = null) {
        val scroller = body.parent as? ScrollView
        val shellRoot = scroller?.parent as? FrameLayout
        if (scroller != null && shellRoot != null) { titleStage(shellRoot, scroller, body, item, loadArt, format); return }
        val frame = FrameLayout(context).apply {
            tag = "featured-hero"
            background = shape(0xFF18191D.toInt(), 19)
            clipToOutline = true
        }
        val art = ImageView(context).apply {
            id = R.id.cameo_detail_artwork
            tag = "cameo-tv:detail-backdrop"
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        frame.addView(art, FrameLayout.LayoutParams(-1, -1))
        loadArt(art, item.background.ifBlank { item.poster })
        CameoTvGlassScene.find(body)?.setArtwork(art)
        fun scrim(colors: IntArray, direction: GradientDrawable.Orientation) {
            frame.addView(View(context).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                background = fade(colors, direction)
            }, FrameLayout.LayoutParams(-1, -1))
        }
        scrim(intArrayOf(0xFC131416.toInt(), 0xE3131416.toInt(), 0x49131416, Color.TRANSPARENT),
            GradientDrawable.Orientation.LEFT_RIGHT)
        scrim(intArrayOf(Color.TRANSPARENT, 0x10131416, 0xC2131416.toInt()),
            GradientDrawable.Orientation.TOP_BOTTOM)
        val heroInk = 0xFFFFF8EF.toInt()
        val secondary = 0xFFE0D8D0.toInt()
        val copy = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val name = text(item.title, if (item.title.length > 52) 38 else 47, heroInk, 620, design.serifTitle).apply {
                letterSpacing = -.018f
                setLineSpacing(0f, 1.06f)
                maxLines = 2
                if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            }
            // The logo, or the name when there is none, in a box of fixed height so neither moves the copy below.
            addView(CameoTvTitleLogo(context, name).apply {
                tag = "cameo-tv:title-logo-box"
                show(item.title, item.imdbId, loadArt)
            }, LinearLayout.LayoutParams(-1, px(104)))
            val metadata = listOfNotNull(item.year, format?.takeIf(String::isNotBlank)
                ?: if (item.type == "movie") "Movie" else "TV show", item.runtime, item.genres.firstOrNull())
                .filter(String::isNotBlank).distinct().joinToString("  ·  ")
            addView(text(metadata, 16, secondary, 550).apply { maxLines = 1 }, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = px(10)
            })
            val synopsis = item.description.trim()
            if (synopsis.isNotBlank()) {
                addView(text(synopsis, 15, secondary).apply { setLineSpacing(px(3).toFloat(), 1f) },
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) })
            }
        }
        frame.addView(copy, FrameLayout.LayoutParams(px(455), -2, Gravity.START or Gravity.BOTTOM).apply {
            marginStart = px(30)
            bottomMargin = px(25)
        })
        body.addView(frame, LinearLayout.LayoutParams(-1, px(231)).apply { bottomMargin = px(8) })
    }

    /**
     * tvOS's title page: the artwork fills the screen behind the page, the logo, facts and buttons sit at the
     * foot of the first screen, and as the remote moves down into episodes the picture softens and darkens
     * behind them. The stage lives under the page's scroller and leaves with the page.
     */
    private fun titleStage(root: FrameLayout, scroller: ScrollView, body: LinearLayout, item: MediaItemData,
        loadArt: (ImageView, String) -> Unit, format: String?) {
        root.findViewWithTag<View>(TITLE_STAGE)?.let { old -> old.visibility = View.GONE; root.removeView(old) }
        val stage = FrameLayout(context).apply {
            tag = TITLE_STAGE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setBackgroundColor(p.background)
        }
        val soft = CameoTvArtworkImage(context).apply { tag = "cameo-tv:title-stage-soft"; alpha = 0f }
        val art = object : CameoTvArtworkImage(context) {
            override fun setImageDrawable(drawable: android.graphics.drawable.Drawable?) {
                super.setImageDrawable(drawable)
                CameoTvSoftArtwork.soften(drawable, soft)
            }
        }.apply {
            id = R.id.cameo_detail_artwork
            tag = "cameo-tv:detail-backdrop"
        }
        stage.addView(art, FrameLayout.LayoutParams(-1, -1))
        stage.addView(soft, FrameLayout.LayoutParams(-1, -1))
        fun scrim(colors: IntArray, direction: GradientDrawable.Orientation) = View(context).apply {
            background = fade(colors, direction)
        }.also { stage.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        scrim(intArrayOf(0xE6101012.toInt(), 0x99101012.toInt(), 0x1A101012, Color.TRANSPARENT), GradientDrawable.Orientation.LEFT_RIGHT)
        scrim(intArrayOf(Color.TRANSPARENT, 0x14101012, 0xB3101012.toInt(), p.background), GradientDrawable.Orientation.TOP_BOTTOM)
        val dim = View(context).apply { setBackgroundColor(0xFF000000.toInt()); alpha = 0f }
        stage.addView(dim, FrameLayout.LayoutParams(-1, -1))
        root.addView(stage, root.indexOfChild(scroller).coerceAtLeast(0), FrameLayout.LayoutParams(-1, -1))
        loadArt(art, item.background.ifBlank { item.poster })
        CameoTvGlassScene.find(body)?.setArtwork(art)

        // The first screen ends as tvOS's product page does (Apple's tvOS kit): the title's logo, and under it an
        // action area of three columns - the buttons stacked at the left, the description and one line of facts
        // in the middle, and more about the title at the right. The buttons arrive with the title's details.
        val spacer = FrameLayout(context).apply { tag = "featured-hero"; clipChildren = false; clipToPadding = false }
        val heroInk = 0xFFFFFFFF.toInt()
        val secondary = 0xE6EBEBF0.toInt()
        val quiet = 0x99EBEBF5.toInt()
        val name = text(item.title, if (item.title.length > 52) 38 else 47, heroInk, 700, design.serifTitle).apply {
            letterSpacing = -.018f
            setLineSpacing(0f, 1.06f)
            maxLines = 2
            setShadowLayer(px(8).toFloat(), 0f, px(2).toFloat(), 0x80000000.toInt())
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
        spacer.addView(CameoTvTitleLogo(context, name).apply {
            tag = "cameo-tv:title-logo-box"
            show(item.title, item.imdbId, loadArt)
        }, FrameLayout.LayoutParams(px(275), (165f * scale / 2f).roundToInt(), Gravity.START or Gravity.BOTTOM).apply {
            bottomMargin = px(12)
            marginStart = px(TITLE_INSET)
        })
        val pageTop = (scroller.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: px(64)
        val height = (px(TITLE_FOLD) - pageTop - body.paddingTop).coerceAtLeast(px(160))
        body.addView(spacer, LinearLayout.LayoutParams(-1, height))

        // The kit sets the action area's text in 29 point Medium on a 36 point line, the quiet parts at half strength.
        val kitQuiet = 0x80FFFFFF.toInt()
        fun kit(value: String, color: Int, weight: Int, lines: Int) = text(value, 14, color, weight).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(14.5f * scale))
            androidx.core.widget.TextViewCompat.setLineHeight(this, CameoTvTextStyle.size(18f * scale).toInt())
            maxLines = lines
            setShadowLayer(px(6).toFloat(), 0f, px(1).toFloat(), 0x80000000.toInt())
        }
        val vision = CameoSpatial.active
        val area = LinearLayout(context).apply {
            tag = TITLE_AREA
            clipChildren = false
            clipToPadding = false
            if (vision) orientation = LinearLayout.VERTICAL
        }
        // On the Quest the actions are visionOS's row of buttons, with the description and facts beneath them.
        val actionsHost = LinearLayout(context).apply {
            tag = TITLE_ACTIONS_HOST
            orientation = if (vision) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        if (vision) area.addView(actionsHost, LinearLayout.LayoutParams(-2, -2))
        else area.addView(actionsHost, LinearLayout.LayoutParams(px(TITLE_BUTTON_WIDTH), -2))
        val visionPoint = context.resources.displayMetrics.widthPixels / 1280f
        fun kitText(view: TextView, points: Float, line: Float) = view.apply {
            if (!vision) return@apply
            // visionOS Body (17 on a 22 line) for the description, Callout (15) for the facts; no shadow on glass.
            setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(points * visionPoint))
            androidx.core.widget.TextViewCompat.setLineHeight(this, CameoTvTextStyle.size(line * visionPoint).toInt())
            setShadowLayer(0f, 0f, 0f, 0)
            typeface = font(400)
        }
        val about = LinearLayout(context).apply {
            tag = "cameo-tv:title-about"
            orientation = LinearLayout.VERTICAL
            val synopsis = item.description.trim()
            if (synopsis.isNotBlank()) addView(kitText(kit(synopsis, if (vision) CameoTvKit.VISION_TEXT else heroInk, 500, if (vision) 3 else 4).apply {
                tag = "cameo-tv:title-synopsis"
            }, 17f, 22f), LinearLayout.LayoutParams(-1, -2))
            val facts = listOfNotNull(item.genres.firstOrNull(), item.year, item.runtime).filter(String::isNotBlank).distinct().joinToString("  \u00b7  ")
            if (facts.isNotBlank()) addView(kitText(kit(facts, if (vision) 0x99FFFFFF.toInt() else kitQuiet, 500, 1).apply { tag = "cameo-tv:title-facts" }, 15f, 20f),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(if (synopsis.isBlank()) 0 else 9) })
        }
        if (!vision) area.addView(about, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(20); topMargin = px(1) })
        val more = LinearLayout(context).apply {
            tag = "cameo-tv:title-more"
            orientation = LinearLayout.VERTICAL
            fun line(label: String, value: String) {
                if (value.isBlank()) return
                val styled = android.text.SpannableString("$label  $value").apply {
                    setSpan(android.text.style.ForegroundColorSpan(kitQuiet), 0, label.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                addView(kitText(kit("", heroInk, 500, 2).apply { text = styled }, 15f, 20f),
                    LinearLayout.LayoutParams(-1, -2))
            }
            line(if (item.genres.size > 1) "Genres" else "Genre", item.genres.take(3).joinToString(", "))
            line("Format", format?.takeIf(String::isNotBlank) ?: if (item.type == "movie") "Movie" else "TV Show")
            line("Rating", item.rating.takeIf(String::isNotBlank)?.let { "IMDb $it" }.orEmpty())
        }
        if (vision) {
            // Beneath the buttons: the description (at most 640 points wide) and, beside it, more about the title.
            val lower = LinearLayout(context).apply { clipChildren = false; clipToPadding = false }
            lower.addView(about, LinearLayout.LayoutParams((640f * visionPoint).roundToInt(), -2))
            lower.addView(more, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = (48f * visionPoint).roundToInt() })
            area.addView(lower, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (24f * visionPoint).roundToInt() })
        } else area.addView(more, LinearLayout.LayoutParams(px(200), -2).apply { marginStart = px(20); topMargin = px(1) })
        body.addView(area, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = px(22)
            marginStart = px(TITLE_INSET)
            marginEnd = px(TITLE_INSET)
        })

        // Moving down the page softens and darkens the picture, as tvOS does behind a title's episodes.
        val travel = px(200).toFloat()
        val follow = android.view.ViewTreeObserver.OnScrollChangedListener {
            val progress = (scroller.scrollY / travel).coerceIn(0f, 1f)
            if (soft.alpha != progress) soft.alpha = progress
            val shade = progress * .5f
            if (dim.alpha != shade) dim.alpha = shade
        }
        spacer.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) { view.viewTreeObserver.addOnScrollChangedListener(follow) }
            override fun onViewDetachedFromWindow(view: View) {
                view.viewTreeObserver.takeIf { it.isAlive }?.removeOnScrollChangedListener(follow)
                // The next page is being drawn; the stage goes with this one. Removal waits for the current walk.
                stage.visibility = View.GONE
                root.post { if (!spacer.isAttachedToWindow && stage.parent === root) root.removeView(stage) }
            }
        })
        if (CameoTvGlassPreferences.motionEnabled(context)) {
            stage.alpha = 0f
            stage.animate().alpha(1f).setDuration(240L).start()
        }
    }

    fun titleActions(body: LinearLayout, primary: Pair<String, () -> Unit>?, saved: Boolean,
        toggleWatchlist: () -> Boolean, browseEpisodes: Pair<String, () -> Unit>? = null, options: () -> Unit) {
        // On a title's page the buttons stack in the first column of tvOS's action area, which the stage laid out.
        val page = generateSequence(body as View) { it.parent as? View }.last()
        val host = page.findViewWithTag<View>(TITLE_ACTIONS_HOST) as? LinearLayout
        if (CameoSpatial.active && host != null) { visionTitleActions(host, primary, saved, toggleWatchlist, browseEpisodes, options); return }
        val stacked = host != null && host.orientation == LinearLayout.VERTICAL
        val row = if (stacked) requireNotNull(host).apply { removeAllViews() } else LinearLayout(context).apply {
            tag = TITLE_ACTIONS_HOST
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
        }
        val titleUi = ConceptUi(context, theme)
        // A stacked button is the kit's plain white plate under focus; the glass lens belongs to the row of capsules.
        if (!stacked) CameoTvFocusLens.install(row, theme) { (it.tag as? String)?.startsWith("cameo-tv:title-") == true }
        val actionViews = mutableListOf<Button>()
        fun add(key: String, label: String, width: Int, emphasized: Boolean = false, run: () -> Unit): Button {
            val fill = 0xFFF5F5F7.toInt()
            val ink = if (emphasized && !stacked) focusInk else p.text
            val radius = if (stacked) TITLE_BUTTON_RADIUS else 14
            val control = Button(context).apply {
                id = View.generateViewId()
                tag = "cameo-tv:title-$key"
                text = label
                contentDescription = label
                setTextColor(ink)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, if (stacked) CameoTvTextStyle.size(15.5f * scale) else px(if (emphasized) 18 else 16).toFloat())
                typeface = font(650)
                isAllCaps = false
                maxLines = 1
                includeFontPadding = false
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                minHeight = 0
                minimumHeight = 0
                setPadding(px(13), 0, px(13), 0)
                stateListAnimator = null
                // In the kit every button rests dark and only the focused one is lit; in a row the first stays lit.
                val surface = if (emphasized && !stacked) shape(fill, 16) else if (stacked) shape(CameoTvKit.MATERIAL, radius)
                    else CameoTvPane.surface(titleUi, p, 14, translucent = false)
                backgroundTintList = null
                background = RippleDrawable(ColorStateList.valueOf((ink and 0x00FFFFFF) or 0x24000000), surface, null)
                isFocusable = true
                isFocusableInTouchMode = true
                defaultFocusHighlightEnabled = false
                setOnFocusChangeListener { view, focused ->
                    background = if (focused) shape(if (stacked) CameoTvKit.PLATE else focusSurface, radius) else RippleDrawable(ColorStateList.valueOf((ink and 0x00FFFFFF) or 0x24000000), surface, null)
                    setTextColor(if (focused) (if (stacked) CameoTvKit.INK else focusInk) else ink)
                    if (stacked) {
                        // 384 grows to 405 in the kit, on a shadow, with no ring.
                        val zoom = if (focused) 405f / 384f else 1f
                        // It grows away from the page's left edge, where the page is clipped.
                        view.pivotX = 0f
                        view.pivotY = view.height / 2f
                        view.animate().cancel()
                        if (view.isLaidOut && CameoTvGlassPreferences.motionEnabled(context))
                            view.animate().scaleX(zoom).scaleY(zoom).translationZ(if (focused) px(5).toFloat() else 0f).setDuration(150L).start()
                        else { view.scaleX = zoom; view.scaleY = zoom; view.translationZ = if (focused) px(5).toFloat() else 0f }
                    } else view.foreground = if (focused) focusOutline(14) else null
                }
                setOnClickListener { run() }
            }
            actionViews += control
            if (stacked) row.addView(control, LinearLayout.LayoutParams(-1, px(TITLE_BUTTON)).apply {
                if (row.childCount > 0) topMargin = px(TITLE_BUTTON_GAP)
            }) else row.addView(control, LinearLayout.LayoutParams(px(width), px(51)).apply {
                if (row.childCount > 0) marginStart = px(10)
            })
            return control
        }

        primary?.let { (label, run) -> add("primary", label, 209, emphasized = true, run = run) }
        browseEpisodes?.let { (label, run) -> add("episodes", label, 162, run = run) }
        fun Button.paintWatchlist(isSaved: Boolean) {
            text = if (isSaved) "In watchlist" else "Add to watchlist"
            contentDescription = if (isSaved) "Remove from local watchlist" else "Add to local watchlist"
            isSelected = isSaved
        }
        val watchlist = add("watchlist", "", 168) {}
        watchlist.paintWatchlist(saved)
        watchlist.setOnClickListener { watchlist.paintWatchlist(toggleWatchlist()) }
        add("options", "More options", 149, run = options)
        actionViews.forEachIndexed { index, action ->
            if (stacked) {
                action.nextFocusUpId = actionViews.getOrNull(index - 1)?.id ?: View.NO_ID
                action.nextFocusDownId = actionViews.getOrNull(index + 1)?.id ?: View.NO_ID
                action.nextFocusLeftId = action.id
                action.nextFocusRightId = action.id
            } else {
                action.nextFocusLeftId = actionViews.getOrNull(index - 1)?.id ?: View.NO_ID
                action.nextFocusRightId = actionViews.getOrNull(index + 1)?.id ?: View.NO_ID
            }
        }
        if (!stacked) body.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(4); bottomMargin = px(15) })
    }

    /**
     * visionOS's buttons on a title page (Apple's visionOS 26 kit, Large: 52 points tall, 25 either side, Semibold 19,
     * capsules 16 points apart): Play is the kit's Selected button (white at 96%, black type); episodes stands on the
     * resting platter; the watchlist and more options are round 52 point platter buttons. Pointing lights a button
     * with the kit's hover; nothing grows.
     */
    private fun visionTitleActions(host: LinearLayout, primary: Pair<String, () -> Unit>?, saved: Boolean,
        toggleWatchlist: () -> Boolean, browseEpisodes: Pair<String, () -> Unit>?, options: () -> Unit) {
        host.removeAllViews()
        val point = context.resources.displayMetrics.widthPixels / 1280f
        fun pt(value: Float) = (value * point).roundToInt()
        val actions = mutableListOf<View>()
        fun place(view: View, wide: Int) {
            view.id = View.generateViewId()
            view.isFocusable = true
            view.isFocusableInTouchMode = true
            view.defaultFocusHighlightEnabled = false
            actions += view
            host.addView(view, LinearLayout.LayoutParams(wide, pt(52f)).apply { if (host.childCount > 0) marginStart = pt(16f) })
        }
        fun capsule(key: String, label: String, selected: Boolean, run: () -> Unit) = Button(context).apply {
            tag = "cameo-tv:title-$key"
            text = label
            contentDescription = label
            isAllCaps = false
            maxLines = 1
            includeFontPadding = false
            gravity = Gravity.CENTER
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            typeface = font(590)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(19f * point))
            setPadding(pt(25f), 0, pt(25f), 0)
            stateListAnimator = null
            backgroundTintList = null
            setTextColor(if (selected) 0xFF000000.toInt() else CameoTvKit.VISION_TEXT)
            background = if (selected) android.graphics.drawable.StateListDrawable().apply {
                fun fill(color: Int) = GradientDrawable().apply { cornerRadius = 26f * point; setColor(color) }
                addState(intArrayOf(android.R.attr.state_pressed), fill(0xD9FFFFFF.toInt()))
                addState(intArrayOf(android.R.attr.state_hovered), fill(0xFFFFFFFF.toInt()))
                addState(intArrayOf(android.R.attr.state_focused), fill(0xFFFFFFFF.toInt()))
                addState(intArrayOf(), fill(0xF5FFFFFF.toInt()))
            } else CameoSpatial.hoverPlate(oval = false, corner = 26f * point, rest = CameoTvKit.VISION_PLATTER)
            setOnClickListener { run() }
        }
        fun round(key: String, label: String, run: (TextView) -> Unit) = Button(context).apply {
            tag = "cameo-tv:title-$key"
            text = label
            isAllCaps = false
            includeFontPadding = false
            gravity = Gravity.CENTER
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            setPadding(0, 0, 0, 0)
            typeface = font(590)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(22f * point))
            setTextColor(CameoTvKit.VISION_TEXT)
            stateListAnimator = null
            backgroundTintList = null
            background = CameoSpatial.hoverPlate(oval = true, rest = CameoTvKit.VISION_PLATTER)
            setOnClickListener { run(this) }
        }
        primary?.let { (label, run) -> place(capsule("primary", label, selected = true, run = run), -2) }
        browseEpisodes?.let { (label, run) -> place(capsule("episodes", label, selected = false, run = run), -2) }
        fun TextView.paintWatchlist(isSaved: Boolean) {
            text = if (isSaved) "\u2713" else "+"
            contentDescription = if (isSaved) "Remove from local watchlist" else "Add to local watchlist"
            isSelected = isSaved
        }
        val watchlist = round("watchlist", "+") { it.paintWatchlist(toggleWatchlist()) }
        watchlist.paintWatchlist(saved)
        place(watchlist, pt(52f))
        place(round("options", "\u2026") { options() }.apply { contentDescription = "More options" }, pt(52f))
        actions.forEachIndexed { index, action ->
            action.nextFocusLeftId = actions.getOrNull(index - 1)?.id ?: action.id
            action.nextFocusRightId = actions.getOrNull(index + 1)?.id ?: action.id
        }
    }

    /** Builds rows below the first screen a frame after the rest (set by the Activity for Home's first showing). */
    var deferBelowFold = false

    fun home(body: LinearLayout, heroBackdrop: FrameLayout, backdropArt: ImageView, data: ConceptHomeData, callbacks: ConceptHomeCallbacks, save: (MediaItemData) -> Unit) {
        (body.parent as? ScrollView)?.let { ConceptShellRenderer.applyContentInsets(it, theme, true) }
        body.removeAllViews()
        body.setPadding(0, 0, 0, body.paddingBottom)
        val recent = data.recent.filter { it.duration > 0 && it.position >= 0 && it.position < it.duration }
        // tvOS's Up Next: what is in progress, then the next episodes of shows, then saved titles, in one row.
        val inProgress = recent.mapNotNull { it.identity?.imdbId }.toSet()
        val nextEpisodes = data.upNext.filter { it.imdbId !in inProgress }.distinctBy { it.imdbId }.take(8)
        val savedTitles = data.watchlist.filter { item -> item.imdbId !in inProgress && nextEpisodes.none { it.imdbId == item.imdbId } }
            .distinctBy { it.type to it.imdbId }.take(8)
        val upNextCount = recent.size + nextEpisodes.size + savedTitles.size
        // A fresh Home must show complete discovery art, rather than implying a shelf
        // below the screen edge. Up Next gets its own deliberate taller stage.
        val compactHero = upNextCount == 0
        // The Apple TV app's Home (the kit's "Sidebar with Up Next Videos"), on every theme: the first row's header
        // row starts 724 points down (its title at 738), its 320 x 180 lockups at 801. A fresh Home, with nothing
        // up next, shows Discover there as lockups; otherwise Discover's posters follow below the first screen.
        val sectionY = HOME_ROW
        val discoveryY = sectionY + UP_NEXT_ROW
        val posterY = discoveryY + 32
        val posterHeight = 252
        val canvasHeight = if (compactHero) sectionY + 32 + UP_NEXT_PICTURE + UP_NEXT_CAPTION + 52 else posterY + posterHeight + 52
        val canvas = FrameLayout(context).apply {
            tag = "cameo-tv:home:${theme.id}"
            clipChildren = false
            clipToPadding = false
        }
        body.addView(canvas, LinearLayout.LayoutParams(px(960), px(canvasHeight)).apply {
            topMargin = -px(requireNotNull(theme.conceptProfile).headerHeight)
        })
        val initialAnime = if (data.movies.isEmpty() && data.shows.isEmpty()) data.anime.firstOrNull() else null
        val featured = data.movies.firstOrNull() ?: data.shows.firstOrNull() ?: initialAnime?.let(::animeMedia)
            ?: MediaItemData("", "movie", "Find your next story")
        // The featured picture fills the screen behind the tab bar; its lower part is the kit's blurred, darkened
        // feather. Nothing else shades it.
        heroBackdrop.visibility = View.VISIBLE
        // It runs a little past the screen's foot, so the page settling a few pixels onto a grown Up Next card never
        // uncovers the gray beneath it.
        heroBackdrop.layoutParams = heroBackdrop.layoutParams.apply {
            height = ((heroBackdrop.parent as? View)?.height?.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels) + px(HOME_BLEED)
        }
        for (shade in listOf("cameo-tv:backdrop-side-shade", "cameo-tv:backdrop-floor-shade"))
            heroBackdrop.findViewWithTag<View>(shade)?.visibility = View.GONE
        // The kit's Home has no shade under the tab bar: its capsule's material carries it over the picture.
        (heroBackdrop.parent as? ViewGroup)?.findViewWithTag<View>("cameo-tv:header-shade")?.visibility = View.INVISIBLE
        callbacks.loadImage(backdropArt, featured.background.ifBlank { featured.poster })
        val initial = if (initialAnime != null) HomePreview(featured, {
            callbacks.openAnimeArtwork?.invoke(initialAnime, backdropArt) ?: callbacks.browse("anime")
        }, null) else if (featured.imdbId.isBlank()) HomePreview(featured, { callbacks.browse("movie") }, null, "Browse movies") else null
        val preview = feature(canvas, featured, backdropArt, data, callbacks, save, compactHero, initial)
        val left = CameoTvSafeArea.SIDE
        val width = 960 - CameoTvSafeArea.SIDE * 2
        if (upNextCount > 0) {
            heading(canvas, "Up Next", left, sectionY - 6, width)
            fun backdrop(id: String) = id.takeIf { it.matches(Regex("tt[0-9]+")) }?.let { "https://images.metahub.space/background/medium/$it/img" }.orEmpty()
            val nextCards = nextEpisodes.map { episode ->
                val item = (data.shows + data.movies).firstOrNull { it.imdbId == episode.imdbId }?.copy(type = "series")
                    ?: MediaItemData(episode.imdbId, "series", episode.title, background = backdrop(episode.imdbId))
                card(item, false, null, callbacks, "tv:home:upnext:series:${episode.imdbId}",
                    onPreview = { _ -> preview(HomePreview(item, { callbacks.episode(episode) }, null, "Play")) },
                    caption = "Next  \u00b7  S${episode.season}, E${episode.episode}") { callbacks.episode(episode) }.apply {
                    tag = "cameo-tv:next:${episode.imdbId}:${episode.season}:${episode.episode}"
                    contentDescription = "${item.title}, next: season ${episode.season}, episode ${episode.episode}"
                }
            }
            val savedCards = savedTitles.map { saved ->
                val item = saved.copy(background = saved.background.ifBlank { backdrop(saved.imdbId) })
                card(item, false, null, callbacks, "tv:home:upnext:${item.type}:${item.imdbId}",
                    onPreview = { art -> preview(HomePreview(item, { openArtwork(item, art, callbacks) }, null)) },
                    caption = "From your watchlist") { art -> openArtwork(item, art, callbacks) }.apply {
                    tag = "cameo-tv:upnext:saved:${item.type}:${item.imdbId}"
                    contentDescription = "${item.title}, from your watchlist"
                    callbacks.bindMediaOptions?.invoke(this, item, findViewWithTag("cameo-tv:card-art"))
                }
            }
            horizontal(canvas, CONTINUE_SHELF, left, sectionY + 32, width, UP_NEXT_PICTURE + UP_NEXT_CAPTION, 5, GUTTER,
                recent.take(12).map { saved ->
                    val item = (data.movies + data.shows).firstOrNull { it.imdbId == saved.identity?.imdbId && it.type == saved.identity?.type }
                        ?: MediaItemData(saved.identity?.imdbId.orEmpty(), saved.identity?.type ?: "movie", saved.title,
                            background = saved.identity?.imdbId?.takeIf { it.matches(Regex("tt[0-9]+")) }?.let { "https://images.metahub.space/background/medium/$it/img" }.orEmpty())
                    card(item, false, saved, callbacks, onPreview = { _ ->
                        preview(HomePreview(item, { callbacks.resume(saved) }, if (item.imdbId.startsWith("tt")) ({ save(item) }) else null, "Resume"))
                    }) { callbacks.resume(saved) }.also { callbacks.bindContinue(it, saved) }
                } + nextCards + savedCards)
        }
        val discovery = (data.movies.ifEmpty { data.shows }).distinctBy { it.type to it.imdbId.ifBlank { it.title } }.take(20)
        val seeAll = listOfNotNull(discovery.takeIf { it.isNotEmpty() }?.let {
            seeAllTile("discover", "Discover") { callbacks.browse(if (data.movies.isNotEmpty()) "movie" else "series") }
        })
        if (compactHero) {
            // Nothing up next: Discover takes the Up Next row's place, as the kit's lockups.
            heading(canvas, "Discover", left, sectionY - 6, width)
            horizontal(canvas, DISCOVER_SHELF, left, sectionY + 32, width, UP_NEXT_PICTURE + UP_NEXT_CAPTION, 5, GUTTER,
                discovery.map { item ->
                    card(item, false, null, callbacks, "tv:home:discover:${item.type}:${item.imdbId}",
                        onPreview = { art -> preview(HomePreview(item, { openArtwork(item, art, callbacks) }, { save(item) })) }) { art ->
                        openArtwork(item, art, callbacks)
                    }.apply {
                        tag = "cameo-tv:poster:${item.type}:${item.imdbId.ifBlank { item.title }}"
                        callbacks.bindMediaOptions?.invoke(this, item, findViewWithTag("cameo-tv:card-art"))
                    }
                } + seeAll)
        } else {
            heading(canvas, "Discover", left, discoveryY - 6, width)
            horizontal(canvas, DISCOVER_SHELF, left, posterY, width, posterHeight, 5, GUTTER,
                discovery.map { item -> detailCard(item, "discover", callbacks) { art ->
                    preview(HomePreview(item, { openArtwork(item, art, callbacks) }, { save(item) }))
                } } + seeAll)
        }
        place(canvas, text("Made by Mark Mateo", 11, p.muted).apply {
            tag = "cameo-tv:home-credit"
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            maxLines = 1
        }, left, canvasHeight - 28, 280, 16)
        val animeHost = FrameLayout(context).apply { tag = "cameo-tv:anime-host"; clipChildren = false; clipToPadding = false; visibility = View.GONE }
        // The two Top 10 rows sit below the first screen. While Home is first shown they are built a frame later, so
        // the first picture of Home has less to measure and draw; returning to a poster in them builds them at once.
        val ranked = {
            val at = body.indexOfChild(animeHost).takeIf { it >= 0 } ?: body.childCount
            val before = body.childCount
            homeShelf(body, MOVIES_SHELF, "Movies", data.movies, callbacks, preview, save)
            homeShelf(body, SHOWS_SHELF, "TV Shows", data.shows, callbacks, preview, save)
            // homeShelf appends; keep the rows above the anime row.
            val added = (before until body.childCount).map(body::getChildAt)
            added.forEachIndexed { index, view -> body.removeView(view); body.addView(view, at + index) }
        }
        body.addView(animeHost, LinearLayout.LayoutParams(px(960), px(320)))
        if (deferBelowFold && body.isAttachedToWindow) body.post { if (mountedHome?.body === body && body.findViewWithTag<View>("cameo-tv:curated:$MOVIES_SHELF") == null) ranked() }
        else ranked()
        mountedHome = MountedHome(body, canvas, animeHost, callbacks, preview)
        updateHomeAnime(body, data.anime)
    }

    private fun homeShelf(body: LinearLayout, key: String, title: String, items: List<MediaItemData>, callbacks: ConceptHomeCallbacks,
        preview: (HomePreview) -> Unit, save: (MediaItemData) -> Unit) {
        // As in the Apple TV app's Top Charts, the popular films and shows are a ranked ten with large numbers.
        val ranked = key == MOVIES_SHELF || key == SHOWS_SHELF
        val choices = items.distinctBy { it.type to it.imdbId.ifBlank { it.title } }.take(if (ranked) 10 else 20)
        if (choices.isEmpty()) return
        val shelf = FrameLayout(context).apply { tag = "cameo-tv:curated:$key"; clipChildren = false; clipToPadding = false }
        heading(shelf, if (ranked) "Top 10 $title" else title, CameoTvSafeArea.SIDE, 6, 960 - CameoTvSafeArea.SIDE * 2)
        val scope = key.substringAfterLast(':')
        horizontal(shelf, key, CameoTvSafeArea.SIDE, 44, 960 - CameoTvSafeArea.SIDE * 2, 252, if (ranked) 4 else 5, GUTTER, choices.mapIndexed { index, item ->
            detailCard(item, "curated:$scope", callbacks, rank = if (ranked) index + 1 else null) { art -> preview(HomePreview(item, { openArtwork(item, art, callbacks) }, { save(item) })) }.apply {
                tag = "cameo-tv:curated-poster:$scope:${item.type}:${item.imdbId.ifBlank { item.title }}"
            }
        } + seeAllTile(scope, title) { callbacks.browse(if (key == SHOWS_SHELF) "series" else "movie") })
        body.addView(shelf, LinearLayout.LayoutParams(px(960), px(320)))
    }

    /** Async anime discovery changes only its below-fold host; existing focus and Home nodes survive. */
    fun updateHomeAnime(body: LinearLayout, titles: List<AnimeTitle>) {
        val mount = mountedHome?.takeIf { it.body === body && it.canvas.parent === body && it.anime.parent === body } ?: return
        val choices = titles.distinctBy { it.kitsuId }.take(20)
        val keys = choices.map { it.kitsuId }
        if (mount.anime.hasFocus() || keys == mount.animeKeys) return
        mount.animeKeys = keys
        mount.anime.removeAllViews()
        mount.anime.visibility = if (choices.isEmpty()) View.GONE else View.VISIBLE
        if (choices.isEmpty()) return
        heading(mount.anime, "Anime", CameoTvSafeArea.SIDE, 6, 960 - CameoTvSafeArea.SIDE * 2)
        horizontal(mount.anime, ANIME_SHELF, CameoTvSafeArea.SIDE, 44, 960 - CameoTvSafeArea.SIDE * 2, 252, 5, GUTTER, listOf(seeAllTile("anime", "Anime") { mount.callbacks.browse("anime") }).let { end -> choices.map { title ->
            val media = animeMedia(title)
            card(media, true, null, mount.callbacks, "tv:home:anime:kitsu:${title.kitsuId}", onPreview = { art ->
                mount.preview(HomePreview(media, { mount.callbacks.openAnimeArtwork?.invoke(title, art) ?: mount.callbacks.browse("anime") }, null))
            }) { art -> mount.callbacks.openAnimeArtwork?.invoke(title, art) ?: mount.callbacks.browse("anime") }.apply {
                tag = "cameo-tv:anime:${title.kitsuId}"
                mount.callbacks.bindAnimeOptions?.invoke(this, title, findViewWithTag<ImageView>("cameo-tv:card-art"))
            }
        } + end })
    }

    private fun animeMedia(title: AnimeTitle) = MediaItemData("kitsu:${title.kitsuId}", title.type, title.title, title.year,
        title.poster, title.background, title.description, title.genres)

    private fun feature(canvas: FrameLayout, item: MediaItemData, backdrop: ImageView, data: ConceptHomeData, callbacks: ConceptHomeCallbacks,
        save: (MediaItemData) -> Unit, compactHero: Boolean, initial: HomePreview? = null): (HomePreview) -> Unit {
        val art = backdrop
        materialScene = CameoTvGlassScene.find(canvas) ?: materialScene
        materialScene?.setArtwork(art)
        var current = initial ?: HomePreview(item, { openArtwork(item, art, callbacks) }, { save(item) })
        art.setTag(R.id.cameo_artwork_origin, artworkKey("featured", item))
        // Over the picture, low on the left: the kit's title-area logo (550 x 165 points at x=90), a line of facts
        // (Medium 29, white at 50%) and its 384 x 84 buttons side by side, all clear of the Up Next row.
        val copyX = HERO_X
        val copyWidth = HERO_LOGO_WIDTH
        val titleY = HERO_LOGO_Y
        val titleSize = 28
        val titleView = text(item.title, titleSize, weight = 700).apply {
            setShadowLayer(6f * scale, 0f, scale, HERO_TEXT_SHADOW)
            tag = "cameo-tv:hero-title"
            gravity = Gravity.BOTTOM
            maxLines = 2
            setAutoSizeTextTypeUniformWithConfiguration(px(24).coerceAtLeast(1), px(titleSize).coerceAtLeast(2), px(1).coerceAtLeast(1), TypedValue.COMPLEX_UNIT_PX)
        }
        // tvOS shows the title's logo artwork; the name in type stands in when the catalog has none.
        val titleBox = CameoTvTitleLogo(context, titleView).apply { tag = "cameo-tv:hero-title-box" }
        place(canvas, titleBox, copyX, titleY, copyWidth, HERO_LOGO_HEIGHT)
        titleBox.show(item.title, item.imdbId, callbacks.loadImage)
        val metadataY = HERO_FACTS_Y
        fun metadata(value: MediaItemData) = listOf(value.genres.firstOrNull().orEmpty(), value.year, value.runtime).filter(String::isNotBlank).joinToString("  ·  ")
        // Over the picture the kit's half-white line disappears into bright artwork: it is drawn nearly white on a
        // soft shadow, as the Apple TV app sets the facts under a featured title.
        val metadataView = text(metadata(item), 14, HERO_FACTS).apply {
            tag = "cameo-tv:hero-metadata"
            setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(14.5f * scale))
            setShadowLayer(6f * scale, 0f, scale, HERO_TEXT_SHADOW)
            maxLines = 1
        }
        place(canvas, metadataView, copyX, metadataY, 600, 18)
        // The kit's Home carries no description over the picture.
        val descriptionView: TextView? = null
        val buttonY = HERO_BUTTON_Y
        val primaryWidth = HERO_BUTTON_WIDTH
        val explore = action(current.action, true) { current.open() }.apply {
            tag = "cameo-tv:hero:explore"
        }
        place(canvas, explore, copyX, buttonY, primaryWidth, HERO_BUTTON_HEIGHT)
        val library = action("+ Library", false) { current.save?.invoke() }.apply {
            tag = "cameo-tv:hero:save"
            visibility = if (current.save != null) View.VISIBLE else View.INVISIBLE
        }
        if (CameoSpatial.active) {
            // visionOS's Large buttons (the visionOS 26 kit): the hero's action as the Selected capsule (white, black
            // Semibold 19, 52 points tall, 25 either side) and saving as a round 52 point platter button with a plus,
            // 16 points apart. The capsule fits its words.
            val point = context.resources.displayMetrics.widthPixels / 1280f
            val unit = 960f / 1280f
            fun units(points: Float) = (points * unit).roundToInt()
            visionHeroButton(explore, primary = true)
            visionHeroButton(library, primary = false)
            library.text = "+"
            library.contentDescription = "Add to Library"
            val words = explore.paint.measureText(explore.text.toString()) / point
            canvas.removeView(explore)
            place(canvas, explore, copyX, buttonY, units(words + 50f), units(52f))
            place(canvas, library, copyX + units(words + 50f + 16f), buttonY, units(52f), units(52f))
        } else place(canvas, library, copyX + primaryWidth + HERO_BUTTON_GAP, buttonY, HERO_BUTTON_WIDTH, HERO_BUTTON_HEIGHT)
        // These are the kit's product buttons: a plain white plate under focus, with no glass lens laid over it.
        // Reaching the feature's buttons returns the page to its top, so the title and artwork above them show again.
        val drift = CameoTvHeroDrift(art)
        // The Apple TV app's hero trailer: muted, after a few still seconds on the hero, gone at the next move.
        var trailerPlaying = false
        val trailer = callbacks.heroTrailer?.let { find ->
            CameoTvHeroTrailer(art, find) { playing -> trailerPlaying = playing; if (playing) drift.stop() }
        }
        for (button in listOf(explore, library)) {
            val inner = button.onFocusChangeListener
            button.setOnFocusChangeListener { view, focused ->
                inner?.onFocusChange(view, focused)
                if (focused) view.post {
                    val page = generateSequence(view.parent) { it.parent }.filterIsInstance<ScrollView>().firstOrNull()
                    if (view.isFocused && page != null && page.scrollY != 0) page.smoothScrollTo(0, 0)
                }
                // The artwork drifts slowly while the hero holds focus, and settles when focus leaves it.
                if (focused) drift.start() else view.post { if (!explore.hasFocus() && !library.hasFocus()) drift.stop() }
                if (focused) trailer?.arm(current.item) else trailer?.cancel()
            }
        }
        val follow = heroFollower(canvas, art, callbacks, choose = { current = it }) { next ->
            current = next
            titleBox.show(next.item.title, next.item.imdbId, callbacks.loadImage)
            metadataView.text = metadata(next.item)
            descriptionView?.text = next.item.description
            descriptionView?.visibility = if (next.item.description.isBlank()) View.INVISIBLE else View.VISIBLE
            explore.text = next.action
            if (CameoSpatial.active) {
                val point = context.resources.displayMetrics.widthPixels / 1280f
                val wide = ((explore.paint.measureText(next.action) / point + 50f) * point).roundToInt()
                explore.layoutParams = explore.layoutParams.apply { width = wide }
            }
            library.visibility = if (next.save != null) View.VISIBLE else View.INVISIBLE
            // The title box fades its own logo or name.
            listOfNotNull(metadataView, descriptionView).forEach { label ->
                label.animate().cancel()
                label.alpha = if (CameoTvGlassPreferences.motionEnabled(context)) .65f else 1f
                if (label.alpha < 1f) label.animate().alpha(1f).setDuration(140L).start()
            }
        }
        // tvOS's featured carousel: the hero moves through the top titles every few seconds while it (or the tab
        // bar) holds focus, page dots mark the place, and Left or Right past the buttons turns the page by hand.
        val featured = (listOf(item) + data.movies.take(6) + data.shows.take(3))
            .filter { it.imdbId.matches(Regex("tt[0-9]+")) }.distinctBy { it.type to it.imdbId }.take(5)
        if (initial == null && featured.size > 1 && item.imdbId.isNotBlank()) {
            var index = 0
            val dots = CameoTvPageDots(context, featured.size).apply {
                tag = "cameo-tv:hero-dots"
                // visionOS's page control is the dots alone over the picture; tvOS sets them in a dark capsule.
                if (!CameoSpatial.active) background = CameoTvBlurMaterial(CameoTvKit.MATERIAL, px(CameoTvPageDots.HEIGHT / 2 + 1).toFloat())
            }
            // tvOS sets the dots at the foot of the featured picture, centred.
            val dotsWidth = CameoTvPageDots.width(featured.size)
            // Centred over the picture, just above the Up Next row.
            val (dotsX, dotsY) = (480 - dotsWidth / 2) to HERO_DOTS_Y
            place(canvas, dots, dotsX, dotsY, dotsWidth, CameoTvPageDots.HEIGHT)
            fun turn(to: Int) {
                index = (to + featured.size) % featured.size
                val chosen = featured[index]
                follow(HomePreview(chosen, { openArtwork(chosen, art, callbacks) }, { save(chosen) }))
                dots.select(index)
                trailer?.cancel()
                if (explore.hasFocus() || library.hasFocus()) trailer?.arm(chosen)
            }
            fun heroHoldsFocus(): Boolean {
                if (!canvas.isShown || !canvas.hasWindowFocus() || trailerPlaying) return false
                val page = generateSequence(canvas.parent) { it.parent }.filterIsInstance<ScrollView>().firstOrNull()
                if (page != null && page.scrollY > px(40)) return false
                val focused = canvas.rootView.findFocus() ?: return true
                val inPage = generateSequence(focused.parent) { it.parent }.any { it === canvas.parent }
                return !inPage || focused === explore || focused === library
            }
            val rotate = object : Runnable {
                override fun run() {
                    if (canvas.parent == null) return
                    if (heroHoldsFocus()) turn(index + 1)
                    canvas.postDelayed(this, HERO_TURN_MS)
                }
            }
            canvas.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) { canvas.removeCallbacks(rotate); canvas.postDelayed(rotate, HERO_TURN_MS) }
                override fun onViewDetachedFromWindow(view: View) { canvas.removeCallbacks(rotate) }
            })
            if (canvas.isAttachedToWindow) canvas.postDelayed(rotate, HERO_TURN_MS)
            fun byHand(button: View, key: Int, step: Int) = button.setOnKeyListener { view, code, event ->
                if (code != key || event.action != android.view.KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                // The press turns the page rather than bumping against the end of the row.
                view.setTag(R.id.cameo_edge_bounce, true)
                view.postDelayed({ view.setTag(R.id.cameo_edge_bounce, null) }, 400L)
                turn(index + step)
                canvas.removeCallbacks(rotate)
                canvas.postDelayed(rotate, HERO_TURN_MS)
                true
            }
            byHand(explore, android.view.KeyEvent.KEYCODE_DPAD_LEFT, -1)
            byHand(library, android.view.KeyEvent.KEYCODE_DPAD_RIGHT, 1)
            // Coming back up from a row shows the carousel's title again rather than the last poster looked at.
            for (button in listOf(explore, library)) {
                val inner = button.onFocusChangeListener
                button.setOnFocusChangeListener { view, focused ->
                    inner?.onFocusChange(view, focused)
                    if (focused && current.item.imdbId != featured[index].imdbId) turn(index)
                }
            }
        }
        return follow
    }

    /**
     * Moves the hero to [next]: [choose] at once (what Select acts on), the picture as soon as it has arrived, and
     * [updateCopy] (the words over the picture) together with the picture, as the Apple TV app changes them as one.
     * A picture slow to arrive holds the words back for [COPY_WAITS_MS] at most.
     */
    private fun heroFollower(canvas: FrameLayout, art: ImageView, callbacks: ConceptHomeCallbacks,
        choose: (HomePreview) -> Unit = {}, updateCopy: (HomePreview) -> Unit): (HomePreview) -> Unit {
        var task: Runnable? = null
        var incoming: ImageView? = null
        var readyListener: android.view.ViewTreeObserver.OnPreDrawListener? = null
        var displayed = art.getTag(R.id.cameo_artwork_origin)?.toString()
        var revision = 0
        // One picture above the backdrop takes each new artwork and stays in place between moves. Adding and
        // removing a view for every move laid out all of Home in the middle of the focus animation.
        val spare: ImageView? = (art.parent as? FrameLayout)?.let { frame ->
            frame.findViewWithTag<ImageView>("cameo-tv:hero-incoming") ?: CameoTvArtworkImage(context).apply {
                scaleType = art.scaleType
                alpha = 0f
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                tag = "cameo-tv:hero-incoming"
            }.also { frame.addView(it, frame.indexOfChild(art) + 1, FrameLayout.LayoutParams(-1, -1)) }
        }
        fun clearIncoming() {
            incoming?.let { image ->
                image.animate().cancel()
                readyListener?.let { if (image.viewTreeObserver.isAlive) image.viewTreeObserver.removeOnPreDrawListener(it) }
                image.alpha = 0f
                image.setTag(R.id.cameo_artwork_request, null)
                image.setImageDrawable(null)
            }
            incoming = null
            readyListener = null
        }
        canvas.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) {
                revision++
                task?.let(canvas::removeCallbacks)
                task = null
                clearIncoming()
            }
        })
        return { next ->
            task?.let(canvas::removeCallbacks)
            task = Runnable {
                if (canvas.parent == null) return@Runnable
                choose(next)
                val key = artworkKey("featured", next.item)
                revision++
                val expected = revision
                clearIncoming()
                var copied = false
                fun copy() { if (!copied && expected == revision) { copied = true; updateCopy(next) } }
                val address = next.item.background.ifBlank { next.item.poster }
                art.setTag(R.id.cameo_artwork_request, address)
                if (key != displayed || art.drawable == null) {
                    if (spare != null && address.isNotBlank()) {
                        val image = spare
                        incoming = image
                        // Reject a late completion from the previous artwork request.
                        art.setTag(R.id.cameo_artwork_request, address)
                        fun present() {
                            if (expected != revision || image.drawable == null) return
                            readyListener?.let { if (image.viewTreeObserver.isAlive) image.viewTreeObserver.removeOnPreDrawListener(it) }
                            readyListener = null
                            // The words change with the picture.
                            copy()
                            val finish = Runnable {
                                if (expected == revision && incoming === image) {
                                    val drawable = image.drawable
                                    image.setImageDrawable(null)
                                    art.setImageDrawable(drawable)
                                    art.setTag(R.id.cameo_artwork_origin, key)
                                    displayed = key
                                    clearIncoming()
                                }
                            }
                            if (CameoTvGlassPreferences.motionEnabled(context) && image.isAttachedToWindow)
                                image.animate().alpha(1f).setDuration(190L).withEndAction(finish).start()
                            else finish.run()
                        }
                        canvas.postDelayed({ copy() }, COPY_WAITS_MS)
                        callbacks.loadImage(image, address)
                        if (image.drawable != null) present()
                        else {
                            readyListener = android.view.ViewTreeObserver.OnPreDrawListener { present(); true }
                            image.viewTreeObserver.addOnPreDrawListener(readyListener)
                        }
                    } else copy()
                } else copy()
            // The backdrop and its text follow once the focused poster's light has crossed it: that update costs
            // 5-13 ms on the TV's main thread and made the sweep skip a frame. Tapping along a row fetches nothing.
            }.also { canvas.postDelayed(it, CameoTvPosterDepth.settledAfterFocusMillis(context)) }
        }
    }

    private fun sideShelf(canvas: FrameLayout, featured: MediaItemData, data: ConceptHomeData, callbacks: ConceptHomeCallbacks,
        compactHero: Boolean, preview: (HomePreview) -> Unit, save: (MediaItemData) -> Unit) {
        val latest = if (slate) data.recent.firstOrNull { it.duration > 0 && it.position in 0 until it.duration } else null
        val picks = (data.movies + data.shows).filter { it.type != featured.type || it.imdbId.ifBlank { it.title } != featured.imdbId.ifBlank { featured.title } }
            .distinctBy { it.type to it.imdbId.ifBlank { it.title } }.take(2)
        if (latest == null && picks.isEmpty()) return
        val left = if (slate) 604 else 684
        val width = if (slate) 308 else 228
        place(canvas, text(if (latest != null) "Ready when you are" else "Tonight", 20, weight = 550, serif = cinema), left, if (compactHero) 62 else 90, width, 30)
        if (latest != null) {
            val resume = action(latest.title, false) { callbacks.resume(latest) }.apply {
                tag = "cameo-tv:featured-resume"
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setPadding(px(16), 0, px(16), 0)
                maxLines = 2
            }
            val originalFocus = resume.onFocusChangeListener
            resume.setOnFocusChangeListener { view, focused ->
                originalFocus?.onFocusChange(view, focused)
                if (focused) {
                    val media = (data.movies + data.shows).firstOrNull { it.imdbId == latest.identity?.imdbId && it.type == latest.identity?.type }
                        ?: MediaItemData(latest.identity?.imdbId.orEmpty(), latest.identity?.type ?: "movie", latest.title)
                    preview(HomePreview(media, { callbacks.resume(latest) }, if (media.imdbId.startsWith("tt")) ({ save(media) }) else null, "Resume"))
                }
            }
            callbacks.bindContinue(resume, latest)
            place(canvas, resume, left, 136, width, 68)
            place(canvas, text(remaining(latest), 13, p.muted), left, 220, width, 24)
        } else picks.forEachIndexed { index, pick ->
            place(canvas, detailCard(pick, "lineup", callbacks) { art -> preview(HomePreview(pick, { openArtwork(pick, art, callbacks) }, { save(pick) })) }.apply { tag = "cameo-tv:lineup:${pick.type}:${pick.imdbId.ifBlank { pick.title }}" },
                left + index * ((width + 12) / 2), if (compactHero) 98 else 132, (width - 12) / 2, if (compactHero) 134 else 176)
        }
    }

    private fun action(value: String, primary: Boolean, run: () -> Unit): TextView {
        // The kit's product-page button: its material with 12 point corners and 31 point Bold type; under focus
        // white at 90% with black type, a little larger, on a shadow and with no ring.
        val radius = if (CameoSpatial.active) VISION_CARD_RADIUS else 6
        return text(value, 15, CameoTvKit.TEXT, 700).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(15.5f * scale))
            gravity = Gravity.CENTER
            maxLines = 1
            // At rest the kit's material, blurring the picture behind it; under focus white at 90% over the same blur.
            // In the Quest's visionOS window: visionOS's large button, a capsule on its platter, lighter under the pointer.
            val vision = CameoSpatial.active
            val corner = if (vision) 999f else px(radius).toFloat()
            val resting = CameoTvBlurMaterial(if (vision) CameoTvKit.VISION_PLATTER else CameoTvKit.MATERIAL, corner)
            val lit = CameoTvBlurMaterial(CameoTvKit.PLATE, corner)
            background = resting
            focus(this, radius)
            setOnFocusChangeListener { view, focused ->
                background = if (focused) lit else resting
                setTextColor(if (focused) CameoTvKit.INK else CameoTvKit.TEXT)
                foreground = null
                val zoom = if (focused) 405f / 384f else 1f
                view.animate().cancel()
                if (view.isLaidOut && CameoTvGlassPreferences.motionEnabled(context))
                    view.animate().scaleX(zoom).scaleY(zoom).translationZ(if (focused) px(5).toFloat() else 0f).setDuration(150L).start()
                else { view.scaleX = zoom; view.scaleY = zoom; view.translationZ = if (focused) px(5).toFloat() else 0f }
            }
            setOnClickListener { run() }
        }
    }

    /** A Home hero button in visionOS's look: Selected white capsule, or a round platter button; no growth. */
    private fun visionHeroButton(button: TextView, primary: Boolean) {
        val point = context.resources.displayMetrics.widthPixels / 1280f
        button.typeface = font(590)
        button.setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size((if (primary) 19f else 24f) * point))
        button.setShadowLayer(0f, 0f, 0f, 0)
        button.setTextColor(if (primary) 0xFF000000.toInt() else CameoTvKit.VISION_TEXT)
        button.foreground = null
        button.background = if (primary) android.graphics.drawable.StateListDrawable().apply {
            fun fill(color: Int) = GradientDrawable().apply { cornerRadius = 26f * point; setColor(color) }
            addState(intArrayOf(android.R.attr.state_pressed), fill(0xD9FFFFFF.toInt()))
            addState(intArrayOf(android.R.attr.state_hovered), fill(0xFFFFFFFF.toInt()))
            addState(intArrayOf(android.R.attr.state_focused), fill(0xFFFFFFFF.toInt()))
            addState(intArrayOf(), fill(0xF5FFFFFF.toInt()))
        } else CameoSpatial.hoverPlate(oval = true, rest = CameoTvKit.VISION_PLATTER)
        // No tvOS plate, ink or growth under focus: the drawable's own states light it (the hero adds its drift and
        // trailer to this listener afterwards).
        button.setOnFocusChangeListener { view, _ ->
            view.animate().cancel()
            view.scaleX = 1f; view.scaleY = 1f; view.translationZ = 0f
        }
    }

    /**
     * The kit's section header, whose row begins at [y]: a 76 point row with the title (38 point Bold on a 46 point
     * line, white) 14 points down. The lockups begin where the row ends, 38 units below [y].
     */
    private fun heading(canvas: FrameLayout, title: String, x: Int, y: Int, width: Int) {
        place(canvas, text(title, 19, if (CameoSpatial.active) CameoTvKit.VISION_TEXT else CameoTvKit.TEXT_SECONDARY, weight = 700).apply {
            tag = "cameo-tv:section:$title"
            maxLines = 1
            gravity = Gravity.CENTER_VERTICAL
        }, x, y + 7, width, 23)
    }

    private fun horizontal(canvas: FrameLayout, key: String, x: Int, y: Int, width: Int, height: Int, columns: Int, gap: Int, cards: List<View>) {
        val scroll = CameoTvRowScroll(context).apply {
            tag = key
            isHorizontalScrollBarEnabled = false
            isSmoothScrollingEnabled = true
            overScrollMode = View.OVER_SCROLL_NEVER
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            clipChildren = false
            clipToPadding = false
            clipToViewport()
        }
        // A tile's six-pixel focus inset belongs to its measured rectangle. The
        // parent can therefore reveal all painted artwork, even at a viewport edge.
        val focusInset = 6
        val targetGap = (gap - focusInset * 2).coerceAtLeast(0)
        val targetWidth = width + focusInset * 2
        val targetHeight = height + focusInset * 2
        val row = LinearLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(px(8), px(8), px(8), px(8))
        }
        scroll.addView(row)
        // Divide after converting to physical pixels. Independently rounding five
        // logical widths/gaps allowed a sliver of the next poster on 800px TVs.
        val gapPixels = px(targetGap)
        val cardPixels = (px(targetWidth) - gapPixels * (columns - 1)).coerceAtLeast(columns)
        val baseCardWidth = cardPixels / columns
        val remainder = cardPixels % columns
        cards.forEachIndexed { index, card ->
            row.addView(card, LinearLayout.LayoutParams(baseCardWidth + if (index % columns < remainder) 1 else 0, px(targetHeight)).apply {
                marginEnd = if (index == cards.lastIndex) 0 else gapPixels
            })
        }
        cards.forEachIndexed { index, card ->
            card.nextFocusLeftId = cards.getOrNull(index - 1)?.id ?: card.id
            card.nextFocusRightId = cards.getOrNull(index + 1)?.id ?: card.id
        }
        place(canvas, scroll, x - focusInset - 8, y - focusInset - 8, targetWidth + 16, targetHeight + 16)
    }

    /** tvOS ends a row with See All, which opens the whole collection. It fills one poster's place. */
    private fun seeAllTile(scope: String, title: String, open: () -> Unit): View = FrameLayout(context).apply {
        id = View.generateViewId()
        tag = "cameo-tv:see-all:$scope"
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        defaultFocusHighlightEnabled = false
        contentDescription = "See all, $title"
        clipChildren = false
        val ink = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(0xFF1C1C1E.toInt(), p.text))
        val plate = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isDuplicateParentStateEnabled = true
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), fade(intArrayOf(0xFFFFFFFF.toInt(), 0xFFEDEDF0.toInt()), radius = 14))
                addState(intArrayOf(), shape(0x1FFFFFFF, 14, 0x2EFFFFFF))
            }
        }
        val arrow = text("›", 30, p.text, 500).apply {
            gravity = Gravity.CENTER
            isDuplicateParentStateEnabled = true
            setTextColor(ink)
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), shape(0x141C1C1E, 28))
                addState(intArrayOf(), shape(0x24FFFFFF, 28))
            }
        }
        plate.addView(arrow, LinearLayout.LayoutParams(px(56), px(56)))
        plate.addView(text("See All", 16, p.text, 650).apply {
            gravity = Gravity.CENTER
            isDuplicateParentStateEnabled = true
            setTextColor(ink)
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(12) })
        addView(plate, FrameLayout.LayoutParams(-1, -1).apply { setMargins(px(6), px(6), px(6), px(6)) })
        setOnFocusChangeListener { view, focused ->
            val zoom = if (focused) 1.06f else 1f
            view.animate().cancel()
            if (CameoTvGlassPreferences.motionEnabled(context) && view.isLaidOut)
                view.animate().scaleX(zoom).scaleY(zoom).translationZ(if (focused) px(6).toFloat() else 0f).setDuration(150L).start()
            else { view.scaleX = zoom; view.scaleY = zoom }
        }
        setOnClickListener { open() }
    }

    private fun detailCard(item: MediaItemData, shelf: String, callbacks: ConceptHomeCallbacks, rank: Int? = null,
        onPreview: ((ImageView) -> Unit)? = null): View =
        card(item, true, null, callbacks, artworkKey(shelf, item), onPreview, rank) { art -> openArtwork(item, art, callbacks) }

    private fun artworkKey(surface: String, item: MediaItemData) =
        "tv:home:$surface:${item.type}:${item.imdbId.ifBlank { item.title }}"

    private fun openArtwork(item: MediaItemData, art: ImageView, callbacks: ConceptHomeCallbacks) {
        val open = callbacks.openArtwork
        if (open != null) open(item, art) else callbacks.details(item)
    }

    private fun card(
        item: MediaItemData,
        poster: Boolean,
        saved: PlaybackStore.Recent?,
        callbacks: ConceptHomeCallbacks,
        artworkOrigin: String? = null,
        onPreview: ((ImageView) -> Unit)? = null,
        rank: Int? = null,
        /** A quiet line under a landscape card's title, for Up Next tiles that are not in progress. */
        caption: String? = null,
        run: (ImageView) -> Unit,
    ): View {
        // A lockup's picture has 12 point corners in the kit.
        val radius = if (CameoSpatial.active) VISION_CARD_RADIUS else 6
        val art = CameoTvArtworkImage(context).apply {
            tag = "cameo-tv:card-art"
            setTag(R.id.cameo_artwork_origin, artworkOrigin ?: saved?.let { "tv:home:continue:${it.key.hashCode()}" })
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val tile = FrameLayout(context).apply {
            tag = if (poster) "cameo-tv:poster:${item.type}:${item.imdbId.ifBlank { item.title }}" else "cameo-tv:resume:${saved?.key?.hashCode()}"
            contentDescription = if (saved == null) item.title else "${item.title}, ${remaining(saved)}"
            clipChildren = false
            clipToPadding = false
            setPadding(px(6), px(6), px(6), px(6))
            focus(this, radius)
            setOnClickListener { run(art) }
        }
        val artwork = FrameLayout(context).apply {
            background = shape(p.panel, radius)
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        // A real title remains available if artwork is absent. Loaded poster art covers this fallback.
        artwork.addView(text(item.title, if (poster) 17 else 15, p.text, 550, pearl).apply {
            gravity = Gravity.CENTER
            setPadding(px(12), px(12), px(12), px(12))
            maxLines = 3
        }, FrameLayout.LayoutParams(-1, -1))
        artwork.addView(art, FrameLayout.LayoutParams(-1, -1))
        // A ranked poster stands just in front of its number, which the poster partly covers ("10" tucks under).
        val rankInset = if (rank != null) px(RANK_INSET) else 0
        if (rank != null) {
            tile.addView(text(rank.toString(), 104, 0xD9E5E5EA.toInt(), 800).apply {
                tag = "cameo-tv:rank:$rank"
                maxLines = 1
                ellipsize = null
                letterSpacing = -.06f
                gravity = Gravity.BOTTOM or Gravity.START
                includeFontPadding = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setShadowLayer(px(6).toFloat(), 0f, px(2).toFloat(), 0x66000000)
            }, FrameLayout.LayoutParams(px(RANK_INSET + 80), -1).apply { bottomMargin = px(18) })
            tile.contentDescription = "Number $rank, ${item.title}"
        }
        tile.addView(artwork, FrameLayout.LayoutParams(-1, -1).apply {
            bottomMargin = px(if (poster) 26 else UP_NEXT_CAPTION)
            leftMargin = rankInset
        })
        // visionOS's pictures do not grow when pointed at: they catch the light where they stand.
        val depth = CameoTvPosterDepth(artwork, radius, focusSurface, growth = if (CameoSpatial.active) 0 else FOCUS_GROWTH)
        // Animate the image inside the stable remote target. Scaling the outer tile
        // made its outline extend beyond the rectangle revealed by the scroller.
        tile.setOnFocusChangeListener { _, focused ->
            tile.foreground = null
            tile.elevation = 0f
            depth.focus(focused)
            if (focused) onPreview?.invoke(art)
        }
        callbacks.loadImage(art, (if (poster) item.poster else item.background).ifBlank { item.poster })
        if (poster) {
            val caption = text(item.title, 13, p.text, 550).apply {
                maxLines = 1
                alpha = 0f
            }
            tile.addView(caption, FrameLayout.LayoutParams(-1, px(20), Gravity.BOTTOM).apply {
                leftMargin = px(2) + rankInset
                rightMargin = px(2)
            })
            // The name appears under the poster where the grown picture ends.
            depth.follower = caption
            val original = tile.onFocusChangeListener
            tile.setOnFocusChangeListener { view, focused ->
                original?.onFocusChange(view, focused)
                // (Not cancelled first: the caption is also stepping down with the picture.)
                if (CameoTvGlassPreferences.motionEnabled(context) && caption.isLaidOut) {
                    caption.animate().alpha(if (focused) 1f else 0f).setDuration(120L).start()
                } else caption.alpha = if (focused) 1f else 0f
            }
        } else {
            // tvOS's Up Next lockup, to the measure of Apple's kit: the picture carries only the progress bar
            // (a 10 point track 16 points in from its sides and foot), and under it stand the title (25 point
            // Medium on a 32 point line, 10 points below the picture) and one quiet 23 point line.
            if (saved != null) {
                artwork.addView(View(context).apply {
                    background = fade(intArrayOf(Color.TRANSPARENT, 0x80000000.toInt()))
                }, FrameLayout.LayoutParams(-1, px(30), Gravity.BOTTOM))
                artwork.addView(CameoTvProgress(context, saved.position.toDouble() / saved.duration.coerceAtLeast(1), 0xFFFFFFFF.toInt(), kit = true).apply {
                    tag = "cameo-tv:card-progress"
                }, FrameLayout.LayoutParams(-1, px(5), Gravity.BOTTOM).apply {
                    leftMargin = px(8); rightMargin = px(8); bottomMargin = px(8)
                })
            }
            val episode = saved?.identity?.takeIf { it.type == "series" && it.season > 0 && it.episode > 0 }
            val quiet = when {
                saved != null -> listOfNotNull(episode?.let { "S${it.season}, E${it.episode}" }, remaining(saved)).joinToString("  \u00b7  ")
                else -> caption.orEmpty()
            }
            val name = text(item.title, 12, CameoTvKit.TEXT, 500).apply {
                tag = "cameo-tv:card-title"
                maxLines = 1
                setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(12.5f * scale))
                androidx.core.widget.TextViewCompat.setLineHeight(this, CameoTvTextStyle.size(16f * scale).toInt())
            }
            val line = text(quiet, 12, CameoTvKit.TEXT_SECONDARY, 500).apply {
                tag = "cameo-tv:card-subtitle"
                maxLines = 1
                setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(11.5f * scale))
                androidx.core.widget.TextViewCompat.setLineHeight(this, CameoTvTextStyle.size(15f * scale).toInt())
            }
            val under = LinearLayout(context).apply {
                tag = "cameo-tv:card-caption"
                orientation = LinearLayout.VERTICAL
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                addView(name, LinearLayout.LayoutParams(-1, -2))
                addView(line, LinearLayout.LayoutParams(-1, -2))
            }
            tile.addView(under, FrameLayout.LayoutParams(-1, px(UP_NEXT_CAPTION - 5), Gravity.BOTTOM))
            val original = tile.onFocusChangeListener
            tile.setOnFocusChangeListener { view, focused ->
                original?.onFocusChange(view, focused)
                // Its quiet line lights up with the picture.
                line.setTextColor(if (focused) CameoTvKit.TEXT else CameoTvKit.TEXT_SECONDARY)
            }
            // The caption steps down as the picture grows over its place.
            depth.follower = under
        }
        if (poster && !item.imdbId.startsWith("kitsu:")) callbacks.bindMediaOptions?.invoke(tile, item, art)
        return tile
    }
    private fun remaining(saved: PlaybackStore.Recent): String { val minutes = ((saved.duration - saved.position).coerceAtLeast(0) / 60_000).toInt(); return if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m left" else "${minutes}m left" }
    companion object {
        const val TITLE_STAGE = "cameo-tv:title-stage"
        /**
         * The tab bar as Apple's tvOS kit draws it: a 68-point pill whose top is 46 points down the screen
         * (23 and 34 in Cameo's 960-wide units), inside a glass capsule a little larger than the pill.
         */
        const val BAR_TOP = 23
        const val BAR_HEIGHT = 34
        /** The capsule's own padding around the tabs: 6 points. */
        const val BAR_RIM = 3
        /** How long the featured carousel rests on each title. */
        const val HERO_TURN_MS = 8_000L
        /**
         * Where a title page's action area begins (logical pixels): the logo stands above this line, and the
         * buttons, description and facts fill the rest of the first screen below it.
         */
        const val TITLE_FOLD = 356
        const val TITLE_AREA = "cameo-tv:title-area"
        /** The buttons' holder: a column in the action area, or a row where no stage has laid one out. */
        const val TITLE_ACTIONS_HOST = "cameo-tv:title-actions"
        /** The kit's product page buttons (kit points / 2): 384 wide; 60 tall and 20 apart when three or more stack. */
        const val TITLE_BUTTON_WIDTH = 192
        /** The kit begins a product page's logo and action area 90 points from the side: 10 inside the margin. */
        const val TITLE_INSET = 5
        const val TITLE_BUTTON = 33
        const val TITLE_BUTTON_GAP = 8
        const val TITLE_BUTTON_RADIUS = 6
        /** Logical pixels a ranked poster sits to the right of its tile's edge, over its number. */
        const val RANK_INSET = 62
        /** Apple's tvOS kit in Cameo's 960-wide units (kit points / 2): the gutter between lockups in a row. */
        const val GUTTER = 20
        /** How much wider a focused picture grows (50 points in the kit). */
        const val FOCUS_GROWTH = 25
        /** A picture's corners on the Quest: visionOS rounds its lockups far more than tvOS (24 points in a 1920 screen). */
        const val VISION_CARD_RADIUS = 12
        /** The Up Next lockup: its 16:9 picture (five to a row), the caption under it, and one whole row with its header. */
        const val UP_NEXT_PICTURE = 90
        const val UP_NEXT_CAPTION = 36
        const val UP_NEXT_ROW = 185
        /**
         * The Apple TV Home in Cameo's units (kit points / 2): the first row's header row at 724 points (its lockups at
         * 801); over the picture the logo (550 x 165) at x=90, 350 down; the facts line at 540; the buttons (384 x 84,
         * 18 apart) at 600; the page dots at 692, centred.
         */
        const val HOME_ROW = 368
        /** The longest the hero's words wait for their picture before changing on their own. */
        const val COPY_WAITS_MS = 600L
        /** The kit's tab bar band on plain pages: #2C2C2E, 157 points (79 units) tall. */
        const val TAB_BAND = 0xFF2C2C2E.toInt()
        const val TAB_BAND_HEIGHT = 79
        /** The page may settle this far (8 points) before the tab bar tucks away, as tvOS hides it once you browse down. */
        const val TUCK_AFTER = 4
        /** How far Home's picture runs past the screen's foot (80 points). */
        const val HOME_BLEED = 40
        const val HERO_X = 45
        const val HERO_LOGO_WIDTH = 275
        const val HERO_LOGO_HEIGHT = 83
        const val HERO_LOGO_Y = 175
        const val HERO_FACTS_Y = 270
        const val HERO_BUTTON_Y = 300
        const val HERO_BUTTON_WIDTH = 192
        const val HERO_BUTTON_HEIGHT = 42
        const val HERO_BUTTON_GAP = 9
        const val HERO_DOTS_Y = 346
        /** The facts line over the picture: white at 85% on a soft black shadow (50%, 12 points, 2 down). */
        const val HERO_FACTS = 0xD9FFFFFF.toInt()
        const val HERO_TEXT_SHADOW = 0x80000000.toInt()
        const val CONTINUE_SHELF = "cameo-tv:shelf:continue"
        const val DISCOVER_SHELF = "cameo-tv:shelf:discover"
        const val MOVIES_SHELF = "cameo-tv:shelf:movies"
        const val SHOWS_SHELF = "cameo-tv:shelf:shows"
        const val ANIME_SHELF = "cameo-tv:shelf:anime"
        const val ARTWORK_TRANSITION_BACK = "cameo-tv:artwork-transition-back"
        const val ARTWORK_TRANSITION_FRONT = "cameo-tv:artwork-transition-front"
        private val fonts = mutableMapOf<String, Typeface>()
    }
}

/** One painted capsule moves without requesting layout or scaling the navigation targets. */
internal class CameoTvNavigationFocus(context: Context, private val scale: Float) : View(context) {
    val frame = RectF()
    val destination = RectF()
    var onFrameChanged: (() -> Unit)? = null
    private val capsule = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)

    /**
     * True while a tab has focus: the kit's light grey pill (#D0D1D3) on a soft shadow 22 points below it. False
     * for the selected tab while focus is elsewhere: the same grey at half strength, with no shadow.
     */
    var focused = true
        set(value) { if (field != value) { field = value; dress(); invalidate() } }

    private fun dress() {
        capsule.color = if (focused) CameoTvKit.PLATE_TAB else CameoTvKit.PLATE_TAB_SELECTED
        if (focused) capsule.setShadowLayer(14f * scale, 0f, 11f * scale, 0x80000000.toInt()) else capsule.clearShadowLayer()
    }

    init { dress() }
    private val easing = PathInterpolator(.19f, .70f, .25f, 1f)
    private var motion: ValueAnimator? = null
    private var requestedAlpha = 0f

    init { alpha = 0f; visibility = INVISIBLE }

    fun moveTo(bounds: RectF) {
        if (motion?.isRunning == true && destination == bounds && requestedAlpha == 1f) return
        if (destination == bounds && requestedAlpha == 1f && frame == bounds && alpha == 1f) return
        if (frame.isEmpty || alpha <= .01f) frame.set(bounds)
        transition(bounds, 1f, 180L)
    }

    fun hide() { if (requestedAlpha != 0f) transition(RectF(frame), 0f, 130L) }

    private fun transition(bounds: RectF, opacity: Float, duration: Long) {
        motion?.cancel()
        destination.set(bounds)
        requestedAlpha = opacity
        if (!CameoTvGlassPreferences.motionEnabled(context) || !isLaidOut || !isAttachedToWindow) {
            frame.set(bounds)
            alpha = opacity
            visibility = if (opacity > 0f) VISIBLE else INVISIBLE
            invalidate()
            onFrameChanged?.invoke()
            return
        }
        val origin = RectF(frame)
        val originAlpha = alpha
        visibility = VISIBLE
        motion = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            interpolator = easing
            addUpdateListener {
                val fraction = it.animatedValue as Float
                frame.set(origin.left + (bounds.left - origin.left) * fraction,
                    origin.top + (bounds.top - origin.top) * fraction,
                    origin.right + (bounds.right - origin.right) * fraction,
                    origin.bottom + (bounds.bottom - origin.bottom) * fraction)
                alpha = originAlpha + (opacity - originAlpha) * fraction
                invalidate()
                onFrameChanged?.invoke()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (motion !== animation) return
                    motion = null
                    if (!cancelled) {
                        frame.set(bounds)
                        alpha = opacity
                        if (opacity == 0f) visibility = INVISIBLE
                        onFrameChanged?.invoke()
                    }
                }
            })
        }.also { it.start() }
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        if (frame.isEmpty) return
        canvas.drawRoundRect(frame, frame.height() / 2f, frame.height() / 2f, capsule)
    }

    override fun onDetachedFromWindow() {
        motion?.cancel()
        motion = null
        frame.set(destination)
        alpha = requestedAlpha
        visibility = if (requestedAlpha > 0f) VISIBLE else INVISIBLE
        super.onDetachedFromWindow()
    }
}

internal class CameoTvEpisodeRow(
    context: Context,
    theme: ThemeSpec,
    key: String,
    number: String,
    title: String,
    detail: String,
    thumbnail: String,
    showThumbnail: Boolean,
    progress: Double?,
    queueArtwork: (ImageView, String) -> Unit,
    play: () -> Unit,
    more: (() -> Unit)?,
) : LinearLayout(context) {
    private val ui = ConceptUi(context, theme)
    private val palette = theme.palette
    val revealInset: Int get() = ui.px(12)

    init {
        tag = key
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true
        isFocusableInTouchMode = true
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        minimumHeight = ui.px(80)
        setPaddingRelative(ui.px(14), ui.px(9), ui.px(18), ui.px(9))
        contentDescription = listOfNotNull(number, title, detail.takeIf(String::isNotBlank),
            progress?.let { "${(it * 100).roundToInt()} percent played" },
            more?.let { "Hold OK for episode options" }).joinToString(". ")
        if (showThumbnail) {
            val artwork = FrameLayout(context).apply {
                background = outline(palette.background, 8)
                clipToOutline = true
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            artwork.addView(NavigationIconView(context, "series", Color.argb(144,
                Color.red(palette.muted), Color.green(palette.muted), Color.blue(palette.muted))),
                FrameLayout.LayoutParams(ui.px(24), ui.px(24), Gravity.CENTER))
            val still = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            artwork.addView(still, FrameLayout.LayoutParams(-1, -1))
            addView(artwork, LayoutParams(ui.px(110), ui.px(62)).apply { marginEnd = ui.px(16) })
            if (thumbnail.startsWith("https://")) queueArtwork(still, thumbnail)
        }
        val copy = LinearLayout(context).apply {
            orientation = VERTICAL
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(label(number, 11, palette.accent, true).apply { maxLines = 1 })
            addView(label(title, 16, palette.text, true).apply { tag = "tv:episode-title" },
                LayoutParams(-1, -2).apply { topMargin = ui.px(3) })
            if (detail.isNotBlank()) addView(label(detail, 11, palette.muted).apply {
                tag = "tv:episode-detail"
                maxLines = 1
            }, LayoutParams(-1, -2).apply { topMargin = ui.px(4) })
            if (progress != null) addView(CameoTvProgress(context, progress, palette.accent).apply {
                tag = "tv:episode-progress"
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LayoutParams(ui.px(124), ui.px(3)).apply { topMargin = ui.px(5) })
        }
        addView(copy, LayoutParams(0, -2, 1f))
        val hint = if (more == null) null else label("Hold OK for options", 11, palette.text).apply {
            maxLines = 1
            visibility = INVISIBLE
            addView(this, LayoutParams(-2, -2).apply { marginStart = ui.px(16) })
        }

        val copyColors = (0 until copy.childCount).mapNotNull { index ->
            (copy.getChildAt(index) as? TextView)?.let { it to it.currentTextColor }
        }
        fun updateFocus(focused: Boolean) {
            val ivory = 0xFFF5F5F7.toInt()
            val ink = 0xFF1C1C1E.toInt()
            val surface = outline(if (focused) ivory else palette.panel, 12)
            val pressedColor = (palette.text and 0x00FFFFFF) or 0x24000000
            background = RippleDrawable(ColorStateList.valueOf(pressedColor), surface, null)
            foreground = if (focused) outline(Color.TRANSPARENT, 12).apply {
                setStroke(ui.px(2).coerceAtLeast(1), ivory)
            } else null
            copyColors.forEach { (label, normalColor) -> label.setTextColor(if (focused) ink else normalColor) }
            hint?.setTextColor(if (focused) ink else palette.text)
            hint?.visibility = if (focused) VISIBLE else INVISIBLE
            elevation = if (focused) ui.px(3).toFloat() else 0f
        }
        updateFocus(false)
        setOnFocusChangeListener { _, focused -> updateFocus(focused) }
        setOnClickListener { play() }
        if (more != null) setOnLongClickListener { more(); true }
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    private fun label(value: String, size: Int, color: Int, bold: Boolean = false) = ui.text(value, size, color, bold).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun outline(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = ui.px(radius).toFloat()
    }
}

/** The small filled triangle that marks a title as resumable. */
private class PlayMark(color: Int) : android.graphics.drawable.Drawable() {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private val path = android.graphics.Path()
    override fun onBoundsChange(bounds: Rect) {
        path.rewind()
        path.moveTo(bounds.left.toFloat(), bounds.top.toFloat())
        path.lineTo(bounds.right.toFloat(), bounds.exactCenterY())
        path.lineTo(bounds.left.toFloat(), bounds.bottom.toFloat())
        path.close()
    }
    override fun draw(canvas: android.graphics.Canvas) = canvas.drawPath(path, paint)
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) = Unit
    @Suppress("DEPRECATION") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/**
 * A picture's progress bar. With [kit] it is the bar of Apple's tvOS kit: a 10 point grey track with the white
 * progress 2 points inside it.
 */
private class CameoTvProgress(context: Context, private val progress: Double, private val accent: Int, private val kit: Boolean = false) : View(context) {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: android.graphics.Canvas) {
        val part = (progress.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0).toFloat()
        paint.color = if (kit) CameoTvKit.PROGRESS_TRACK else 0x997F8E9D.toInt()
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), height / 2f, height / 2f, paint)
        val inset = if (kit) height / 5f else 0f
        val reach = inset + (width - inset * 2f) * part
        paint.color = if (kit) CameoTvKit.PROGRESS else accent
        if (reach > inset) canvas.drawRoundRect(inset, inset, maxOf(reach, inset + height - inset * 2f), height - inset, height / 2f, height / 2f, paint)
    }
}

internal fun cameoTvLayout(id: String) = ThemeLayout(NavigationPlacement.TOP_BAR,
    when (id) {
        "pearl" -> HeroComposition.SPLIT
        "slate" -> HeroComposition.RESUME_GRID
        "glass" -> HeroComposition.FULL_BLEED
        else -> HeroComposition.FRAMED
    },
    CardFormat.POSTER, 48, 0, 54, 320, 160, 252, 16, 10, 42,
    if (CameoDesign.forPreference(id).serifTitle) "serif" else "sans-serif", 0f, 18, 1.018f)

/**
 * tvOS's episode card: a 16:9 still that lifts and catches the light when focused, with the episode number,
 * its title and a short line under it, and a progress bar on the still for an episode part watched. Same
 * actions as the list row it replaces: OK plays, holding OK opens the episode's options.
 */
internal class CameoTvEpisodeCard(
    context: Context,
    theme: ThemeSpec,
    key: String,
    number: String,
    title: String,
    detail: String,
    thumbnail: String,
    progress: Double?,
    queueArtwork: (ImageView, String) -> Unit,
    play: () -> Unit,
    more: (() -> Unit)?,
    /** Height of the 16:9 still, from the width the shelf gives each card. */
    stillHeight: Int,
    /** Played to the end: tvOS marks it with a check in the corner. */
    watched: Boolean = false,
) : LinearLayout(context) {
    private val ui = ConceptUi(context, theme)
    private val palette = theme.palette

    init {
        tag = key
        orientation = VERTICAL
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        defaultFocusHighlightEnabled = false
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        clipChildren = false
        clipToPadding = false
        setPadding(ui.px(6), ui.px(6), ui.px(6), ui.px(6))
        contentDescription = listOfNotNull(number, title, detail.takeIf(String::isNotBlank),
            progress?.let { "${(it * 100).roundToInt()} percent played" }, "Watched".takeIf { watched },
            more?.let { "Hold OK for episode options" }).joinToString(". ")
        val radius = 10
        val artwork = FrameLayout(context).apply {
            background = GradientDrawable().apply { setColor(palette.panel); cornerRadius = ui.px(radius).toFloat() }
            clipToOutline = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        artwork.addView(NavigationIconView(context, "series", Color.argb(144,
            Color.red(palette.muted), Color.green(palette.muted), Color.blue(palette.muted))),
            FrameLayout.LayoutParams(ui.px(26), ui.px(26), Gravity.CENTER))
        val still = CameoTvArtworkImage(context).apply { tag = "tv:episode-still" }
        artwork.addView(still, FrameLayout.LayoutParams(-1, -1))
        if (progress != null) {
            artwork.addView(View(context).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.TRANSPARENT, 0xB3000000.toInt()))
            }, FrameLayout.LayoutParams(-1, ui.px(30), Gravity.BOTTOM))
            artwork.addView(CameoTvProgress(context, progress, 0xFFFFFFFF.toInt(), kit = true).apply {
                tag = "tv:episode-progress"
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(-1, ui.px(5), Gravity.BOTTOM).apply {
                leftMargin = ui.px(8); rightMargin = ui.px(8); bottomMargin = ui.px(8)
            })
        }
        if (watched) artwork.addView(CameoTvWatchedMark(context), FrameLayout.LayoutParams(ui.px(20), ui.px(20), Gravity.TOP or Gravity.END).apply {
            topMargin = ui.px(8); marginEnd = ui.px(8)
        })
        addView(artwork, LayoutParams(-1, stillHeight))
        if (thumbnail.startsWith("https://")) queueArtwork(still, thumbnail)
        val numberLabel = label(number.uppercase(), 10, palette.muted, 700).apply { letterSpacing = .05f; maxLines = 1 }
        val titleLabel = label(title, 14, palette.text, 600).apply { tag = "tv:episode-title"; maxLines = 1 }
        val detailLabel = label(detail, 11, palette.muted, 500).apply { tag = "tv:episode-detail"; maxLines = 2 }
        addView(numberLabel, LayoutParams(-1, -2).apply { topMargin = ui.px(10) })
        addView(titleLabel, LayoutParams(-1, -2).apply { topMargin = ui.px(3) })
        if (detail.isNotBlank()) addView(detailLabel, LayoutParams(-1, -2).apply { topMargin = ui.px(3) })
        val depth = CameoTvPosterDepth(artwork, radius, 0xFFF5F5F7.toInt())
        setOnFocusChangeListener { _, focused ->
            depth.focus(focused)
            titleLabel.setTextColor(if (focused) 0xFFFFFFFF.toInt() else palette.text)
        }
        setOnClickListener { play() }
        if (more != null) setOnLongClickListener { more(); true }
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    private fun label(value: String, size: Int, color: Int, weight: Int) = TextView(context).apply {
        text = value
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(ui.px(size).toFloat()))
        typeface = ui.font(weight)
        includeFontPadding = false
        ellipsize = TextUtils.TruncateAt.END
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
}
