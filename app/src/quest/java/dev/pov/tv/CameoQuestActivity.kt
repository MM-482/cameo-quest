package dev.pov.tv

import android.animation.ValueAnimator
import com.meta.spatial.core.Entity
import com.meta.spatial.core.Lut
import com.meta.spatial.core.Pose
import com.meta.spatial.isdk.IsdkCurvedPanel
import com.meta.spatial.isdk.IsdkGrabbable
import com.meta.spatial.isdk.IsdkGrabMovementType
import com.meta.spatial.isdk.IsdkPanelGrabHandle
import com.meta.spatial.core.SpatialFeature
import com.meta.spatial.core.Vector3
import com.meta.spatial.core.Vector4
import com.meta.spatial.runtime.AlphaMode
import com.meta.spatial.runtime.PanelSceneObject
import com.meta.spatial.runtime.PanelShapeLayerBlendType
import com.meta.spatial.runtime.PanelShapeType
import com.meta.spatial.runtime.ReferenceSpace
import com.meta.spatial.toolkit.ActivityPanelRegistration
import com.meta.spatial.toolkit.AppSystemActivity
import com.meta.spatial.toolkit.DpDisplayOptions
import com.meta.spatial.toolkit.PanelRegistration
import com.meta.spatial.toolkit.PanelRenderMode
import com.meta.spatial.toolkit.PanelSettings
import com.meta.spatial.toolkit.PanelStyleOptions
import com.meta.spatial.toolkit.Scale
import com.meta.spatial.toolkit.QuadShapeOptions
import com.meta.spatial.toolkit.Transform
import com.meta.spatial.toolkit.TransformParent
import com.meta.spatial.toolkit.UIPanelRenderOptions
import com.meta.spatial.toolkit.UIPanelSettings
import com.meta.spatial.toolkit.ViewPanelRegistration
import com.meta.spatial.toolkit.Visible
import com.meta.spatial.toolkit.createPanelEntity
import com.meta.spatial.vr.VRFeature
import kotlin.math.roundToInt

/**
 * Cameo on the Meta Quest 3, set in the room as visionOS sets an app (Apple's visionOS 26 kit):
 * - the room itself (passthrough);
 * - Cameo's window, 1280 x 720 points of glass with visionOS's corners, at eye height a comfortable distance away;
 * - visionOS's tab bar as an ornament beside the window's leading edge, opening out when pointed at;
 * - the window bar under it: holding it moves the window (and everything with it), its button closes Cameo;
 * - while a film plays, the room dims around the window and the tab bar steps aside, as visionOS does for a video;
 * - visionOS's space controls beside the trailing edge: the room dark (from the start, as the viewer asked) or open,
 *   and the screen curved or flat. Both choices are kept.
 * Sizes are the kit's points: the window's 1280 points are 1.6 metres here, so a point is 1.25 millimetres.
 */
class CameoQuestActivity : AppSystemActivity() {

    override fun registerFeatures(): List<SpatialFeature> = listOf(VRFeature(this))

    private var tabBar: Entity? = null
    private var spaceControls: Entity? = null
    private var windowPanel: PanelSceneObject? = null
    private val space by lazy { getSharedPreferences("cameo_quest_space", MODE_PRIVATE) }
    /** The room dark around Cameo, as in a cinema: on from the first start. */
    private var darkRoom: Boolean
        get() = space.getBoolean("dark_room", true)
        set(value) { space.edit().putBoolean("dark_room", value).apply() }
    /** The window bent around the viewer, as a curved cinema screen. */
    private var curved: Boolean
        get() = space.getBoolean("curved", false)
        set(value) { space.edit().putBoolean("curved", value).apply() }
    /** How bright the room is through passthrough, 1 being as it is. */
    private var room = 1f
    private var roomFade: ValueAnimator? = null
    private var windowEntity: Entity? = null
    private var windowBar: Entity? = null
    private var closeButton: Entity? = null
    private var windowDrop = 0f
    /** Watches Cameo's places too; only the player coming or going, or Theater, changes the room. */
    private var followed: Boolean? = null
    private var theaterShown = false
    private val followPlayer: () -> Unit = {
        if (CameoSpatial.playerShown != followed) follow(CameoSpatial.playerShown, animate = true)
        if (CameoSpatial.theater != theaterShown) theater(CameoSpatial.theater)
    }

    /**
     * Theater: the room goes completely dark and the window grows where it stands into a cinema screen, 1.75 times as
     * large (2.8 metres across), its centre where it was. (Pushing it back moved it out of sight: the bar can turn the
     * window to face the viewer, so "back" is not a fixed direction.) The bar and close button step aside until Theater
     * ends; the player's own bar stays on the screen.
     */
    private fun theater(on: Boolean) {
        theaterShown = on
        android.util.Log.i("CameoQuest", if (on) "theater on: room dark, cinema screen" else "theater off")
        if (windowEntity == null) return
        size(if (on) maxOf(windowScale, THEATER_SCALE) else windowScale, placeHandles = true)
        windowBar?.let { bar -> bar.setComponent(IsdkGrabbable(enabled = !on, movementType = IsdkGrabMovementType.AxialBillboard)) }
        closeButton?.setComponent(Visible(!on))
        resizeHandles.forEach { it.setComponent(Visible(!on)) }
        fadeRoom(roomTarget())
    }

    /** How bright the room should be now: dark when the viewer chose it, or in Theater; dimmed under a film. */
    private fun roomTarget() = when {
        darkRoom || theaterShown -> 0f
        CameoSpatial.playerShown -> ROOM_WHILE_PLAYING
        else -> 1f
    }

    private fun chooseDarkRoom(on: Boolean) {
        darkRoom = on
        android.util.Log.i("CameoQuest", "room ${if (on) "dark" else "open"}")
        fadeRoom(roomTarget())
    }

    /** Whether the window is bent now (the switch's choice once the window exists). */
    private var bentNow = false

    /**
     * Bends the window into part of a cylinder around the viewer, or back to flat. The SDK reshapes the panel in place
     * (its picture, and Cameo running in it, stay as they are); the pointer is told the panel is curved, so presses still
     * land where they are aimed. The SDK's cylinder is centred where the panel stands, which put the screen a whole radius
     * further back (the viewer's report, 2026-12-06): the window comes forward by that radius, so the middle of the curved
     * screen is where the flat one was, and the ornaments come forward to meet its bent edges.
     */
    private fun shapeWindow(bent: Boolean) {
        val panel = windowPanel ?: return
        runCatching {
            val shape = checkNotNull(panel.panelShapeConfig) { "the window has no shape yet" }
            shape.panelShapeType = if (bent) PanelShapeType.CYLINDER else PanelShapeType.QUAD
            if (bent) shape.radiusForCylinderOrSphere = CURVE_RADIUS
            panel.reshape(shape)
            layerOrder(panel, 0)
            bentNow = bent
        }.onFailure { android.util.Log.w("CameoQuest", "window not reshaped", it) }
        size(shownScale(), placeHandles = true)
        windowEntity?.let { window ->
            if (bent) window.setComponent(IsdkCurvedPanel(Math.toDegrees((WINDOW_POINTS_WIDE * METRES / CURVE_RADIUS).toDouble()).toFloat()))
            else window.tryRemoveComponent<IsdkCurvedPanel>()
        }
        android.util.Log.i("CameoQuest", "screen ${if (bent) "curved (radius $CURVE_RADIUS m)" else "flat"}")
    }

    private fun chooseCurved(on: Boolean) {
        curved = on
        shapeWindow(on)
    }

    override fun onSceneReady() {
        super.onSceneReady()
        // The room stays: Cameo's window floats in it.
        scene.setReferenceSpace(ReferenceSpace.LOCAL_FLOOR)
        scene.enablePassthrough(true)
        // The Quest 3's highest display rate: 120 Hz (it offers 72, 90 and 120). Asked for exactly; if the headset will
        // not fix it, preferred. What it settled on is written to the log a moment later.
        val exact = runCatching { scene.requestExactDisplayRate(DISPLAY_HZ) }.getOrDefault(false)
        if (!exact) runCatching { scene.setPreferredDisplayRate(DISPLAY_HZ) }
        window.decorView.postDelayed({
            android.util.Log.i("CameoQuest", "display rate asked ${DISPLAY_HZ.toInt()} Hz (exact=$exact), confirmed ${runCatching { scene.getConfirmedFrameRate() }.getOrDefault(-1f)} Hz")
        }, 3_000L)
        // The viewer looks along +z; panels face back towards them. Only visionOS's grab bar under the window is held:
        // pinching it and moving carries the window, which stays upright and turns to face the viewer (a pinch and drag on
        // the window itself scrolls it). The window, its tab bar and the close button go wherever the bar goes.
        val barDrop = windowCentre(1f)
        val bar = Entity.createPanelEntity(
            R.id.cameo_window_bar,
            Transform(Pose(Vector3(0f, WINDOW_HEIGHT - barDrop, WINDOW_DISTANCE))),
            IsdkGrabbable(movementType = IsdkGrabMovementType.AxialBillboard),
            // ISDK takes hold of a panel through its grab handle: without it the band could not be grabbed at all. The
            // handle's own resize corners are switched off here (the window has visionOS's resize arcs).
            IsdkPanelGrabHandle(resizeCornerCollisionSizes = Vector4(0f, 0f, 0f, 0f)),
        )
        val window = Entity.createPanelEntity(
            R.id.cameo_window,
            Transform(Pose(Vector3(0f, barDrop, 0f))),
            TransformParent(bar),
        )
        windowEntity = window
        windowBar = bar
        windowDrop = barDrop
        closeButton = Entity.createPanelEntity(
            R.id.cameo_window_close,
            Transform(Pose(Vector3(-CameoQuestCloseButton.OFFSET * METRES, capsuleHeight(), -.003f))),
            TransformParent(bar),
        )
        // The tab bar and the resize handles hang from the bar too, so they keep their own size when the window grows.
        tabBar = Entity.createPanelEntity(
            R.id.cameo_tab_bar,
            Transform(Pose(tabBarPlace(1f))),
            TransformParent(bar),
        )
        resizeHandles = listOf(R.id.cameo_window_resize_leading, R.id.cameo_window_resize_trailing).map { id ->
            Entity.createPanelEntity(id, Transform(Pose(handlePlace(id == R.id.cameo_window_resize_leading, 1f))), TransformParent(bar))
        }
        spaceControls = Entity.createPanelEntity(
            R.id.cameo_space_controls,
            Transform(Pose(spacePlace(1f))),
            TransformParent(bar),
        )
        // Dark from the very start when the viewer chose it (the room is not shown first and then dimmed).
        lightRoom(roomTarget())
        CameoSpatial.watch(followPlayer)
        follow(CameoSpatial.playerShown, animate = false)
    }

    /** The window's size the viewer chose with the resize handles (1 = visionOS's 1280 x 720 point window). */
    private var windowScale = 1f
    private var resizeHandles: List<Entity> = emptyList()
    private var resizeFrom: Float? = null

    /** The window's size as shown: Theater's cinema screen, or the size the viewer chose. */
    private fun shownScale() = if (theaterShown) maxOf(windowScale, THEATER_SCALE) else windowScale

    /** How far the window stands in front of the bar: a curved one by its whole radius (the cylinder's centre). */
    private fun windowDepth(scale: Float) = if (bentNow) -CURVE_RADIUS * scale else 0f

    /** How much nearer the curved window's side edges are than its middle (nothing when flat). */
    private fun edgeDepth(scale: Float): Float {
        if (!bentNow) return 0f
        val half = WINDOW_POINTS_WIDE * METRES / 2f / CURVE_RADIUS
        return CURVE_RADIUS * scale * (1f - kotlin.math.cos(half))
    }

    /** The window's centre above the grab band's centre at [scale]: the window's bottom edge is the band's top edge. */
    private fun windowCentre(scale: Float) = (WINDOW_POINTS_HIGH * scale / 2f + CameoQuestWindowBar.PANEL_HEIGHT / 2f) * METRES

    /** The grab capsule's middle, above the band's centre, where the close button stands level with it. */
    private fun capsuleHeight() = (CameoQuestWindowBar.PANEL_HEIGHT / 2f - CameoQuestWindowBar.CAPSULE_TOP -
        CameoQuestWindowBar.BAR_HEIGHT / 2f) * METRES

    /** The tab bar's closed capsule stands 20 points out from the window's leading edge, a little nearer the viewer. */
    private fun tabBarPlace(scale: Float): Vector3 {
        val capsuleLeft = -WINDOW_POINTS_WIDE * scale / 2f * METRES - (ORNAMENT_GAP + CameoQuestTabBar.COLLAPSED) * METRES
        return Vector3(capsuleLeft + CameoQuestTabBar.PANEL_WIDTH * METRES / 2f, windowCentre(scale), -ORNAMENT_LIFT - edgeDepth(scale))
    }

    /** The space controls' capsule stands 20 points out from the window's trailing edge, a little nearer the viewer. */
    private fun spacePlace(scale: Float): Vector3 {
        val capsuleLeft = WINDOW_POINTS_WIDE * scale / 2f * METRES + ORNAMENT_GAP * METRES
        return Vector3(capsuleLeft + CameoQuestSpaceControls.PANEL_WIDTH * METRES / 2f, windowCentre(scale), -ORNAMENT_LIFT - edgeDepth(scale))
    }

    /** A resize handle's panel, placed so the window's bottom corner sits at the handle's inner top corner. */
    private fun handlePlace(leading: Boolean, scale: Float): Vector3 {
        val side = if (leading) -1f else 1f
        val cornerX = side * WINDOW_POINTS_WIDE * scale / 2f * METRES
        val cornerY = CameoQuestWindowBar.PANEL_HEIGHT / 2f * METRES
        val off = (CameoQuestResizeHandle.PANEL / 2f - CameoQuestResizeHandle.INSET) * METRES
        return Vector3(cornerX + side * off, cornerY - off, -.004f - edgeDepth(scale))
    }

    /** Sizes the window, keeping its bottom over the bar, and moves the tab bar (and, unless dragging, the handles). */
    private fun size(scale: Float, placeHandles: Boolean) {
        val window = windowEntity ?: return
        window.setComponent(Scale(Vector3(scale, scale, scale)))
        window.setComponent(Transform(Pose(Vector3(0f, windowCentre(scale), windowDepth(scale)))))
        tabBar?.setComponent(Transform(Pose(tabBarPlace(scale))))
        spaceControls?.setComponent(Transform(Pose(spacePlace(scale))))
        if (placeHandles) resizeHandles.forEachIndexed { index, handle -> handle.setComponent(Transform(Pose(handlePlace(index == 0, scale)))) }
    }

    /** A drag on a resize handle: outward grows the window by twice the travel (it grows on both sides). */
    private fun resize(outwardPoints: Float, done: Boolean) {
        val from = resizeFrom ?: windowScale.also { resizeFrom = it }
        val scale = (from + 2f * outwardPoints / WINDOW_POINTS_WIDE).coerceIn(MIN_SCALE, MAX_SCALE)
        size(scale, placeHandles = done)
        if (done) { windowScale = scale; resizeFrom = null; android.util.Log.i("CameoQuest", "window resized to ${"%.2f".format(scale)}") }
    }

    override fun onDestroy() {
        CameoSpatial.unwatch(followPlayer)
        roomFade?.cancel()
        super.onDestroy()
    }

    /** A playing video dims the room and sets the tab bar aside; leaving the player brings both back. */
    private fun follow(playerShown: Boolean, animate: Boolean) {
        followed = playerShown
        tabBar?.setComponent(Visible(!playerShown))
        if (!playerShown && theaterShown) theater(false)
        val target = roomTarget()
        android.util.Log.i("CameoQuest", "player ${if (playerShown) "on screen" else "gone"}: room at $target")
        if (!animate) { roomFade?.cancel(); roomFade = null; lightRoom(target); return }
        fadeRoom(target)
    }

    private fun fadeRoom(target: Float) {
        roomFade?.cancel()
        roomFade = null
        if (room == target) { lightRoom(target); return }
        roomFade = ValueAnimator.ofFloat(room, target).apply {
            duration = ROOM_FADE_MS
            addUpdateListener { lightRoom(it.animatedValue as Float) }
            start()
        }
    }

    /** Passthrough through a colour table that scales every colour of the room to [level] of its brightness. */
    private fun lightRoom(level: Float) {
        room = level
        if (level >= 1f) { runCatching { scene.setPassthroughLUT(null) }.onFailure { android.util.Log.w("CameoQuest", "room light not restored", it) }; return }
        val table = Lut()
        val steps = table.dimension
        fun scaled(step: Int) = (step * 255f / (steps - 1) * level).roundToInt().coerceIn(0, 255)
        for (r in 0 until steps) for (g in 0 until steps) for (b in 0 until steps) table.setMapping(r, g, b, scaled(r), scaled(g), scaled(b))
        runCatching { scene.setPassthroughLUT(table) }.onFailure { android.util.Log.w("CameoQuest", "room not dimmed", it) }
    }

    /**
     * Panels are drawn as compositor layers in the order of their index, not by depth: the ornaments must come after
     * the window, or the tab bar opening out over the window is drawn behind it.
     */
    private fun layerOrder(panel: com.meta.spatial.runtime.PanelSceneObject, index: Int) {
        runCatching { panel.layer?.setZIndex(index) }.onFailure { android.util.Log.w("CameoQuest", "layer order not set", it) }
    }

    /** Every panel draws its own glass and corners: what it leaves clear shows the room. */
    private fun see(): UIPanelRenderOptions =
        UIPanelRenderOptions(PanelRenderMode.Layer(PanelShapeLayerBlendType.ALPHA_BLEND))

    override fun registerPanels(): List<PanelRegistration> = listOf(
        // Cameo's window: an in-app panel showing Cameo's screens through CameoQuestWindowHost, so its corners can be
        // see-through (Meta's activity panels cannot be: their corners showed black wedges).
        ViewPanelRegistration(
            R.id.cameo_window,
            panelSetupWithRootView = { _, panel, _ ->
                windowPanel = panel
                layerOrder(panel, 0)
                // A curve the viewer chose before comes back once the window is in the scene.
                if (curved) window.decorView.post { shapeWindow(true) }
            },
            dynamicViewCreator = { _, _ ->
                CameoQuestWindowHost(this, scene, WINDOW_PIXELS_WIDE, WINDOW_PIXELS_HIGH, WINDOW_DPI,
                    CameoSpatial.WINDOW_CORNER_POINTS * WINDOW_PIXELS_WIDE / WINDOW_POINTS_WIDE)
            },
            settingsCreator =
            {
                val window = UIPanelSettings(
                    shape = QuadShapeOptions(width = WINDOW_POINTS_WIDE * METRES, height = WINDOW_POINTS_HIGH * METRES),
                    // 960 x 540 dp at 320 dpi: the 1920 x 1080 pixels Cameo draws its ten-foot design for (1.5 per point).
                    display = DpDisplayOptions(width = 960f, height = 540f, dpi = WINDOW_DPI),
                    rendering = see(),
                    style = PanelStyleOptions(themeResourceId = R.style.CameoQuestPanel),
                )
                object : PanelSettings {
                    override fun toPanelConfigOptions() = window.toPanelConfigOptions().apply {
                        enableTransparent = true
                        alphaMode = AlphaMode.TRANSLUCENT
                    }
                }
            },
        ),
        ViewPanelRegistration(
            R.id.cameo_tab_bar,
            panelSetupWithRootView = { _, panel, _ -> layerOrder(panel, 2) },
            dynamicViewCreator = { _, context -> CameoQuestTabBar(context) },
            settingsCreator =
            {
                UIPanelSettings(
                    shape = QuadShapeOptions(width = CameoQuestTabBar.PANEL_WIDTH * METRES, height = CameoQuestTabBar.PANEL_HEIGHT * METRES),
                    // One dp is one of the kit's points, 1.5 pixels, as in the window.
                    display = DpDisplayOptions(width = CameoQuestTabBar.PANEL_WIDTH, height = CameoQuestTabBar.PANEL_HEIGHT, dpi = 240),
                    rendering = see(),
                    style = PanelStyleOptions(themeResourceId = R.style.CameoQuestPanel),
                )
            },
        ),
        ViewPanelRegistration(
            R.id.cameo_window_bar,
            panelSetupWithRootView = { _, panel, _ -> layerOrder(panel, 1) },
            dynamicViewCreator = { _, context -> CameoQuestWindowBar(context) },
            settingsCreator =
            {
                UIPanelSettings(
                    shape = QuadShapeOptions(width = CameoQuestWindowBar.PANEL_WIDTH * METRES, height = CameoQuestWindowBar.PANEL_HEIGHT * METRES),
                    display = DpDisplayOptions(width = CameoQuestWindowBar.PANEL_WIDTH, height = CameoQuestWindowBar.PANEL_HEIGHT, dpi = 240),
                    rendering = see(),
                    style = PanelStyleOptions(themeResourceId = R.style.CameoQuestPanel),
                )
            },
        ),
        ViewPanelRegistration(
            R.id.cameo_window_resize_leading,
            panelSetupWithRootView = { _, panel, _ -> layerOrder(panel, 1) },
            dynamicViewCreator = { _, context -> CameoQuestResizeHandle(context, leading = true) { outward, _, done -> runOnUiThread { resize(outward, done) } } },
            settingsCreator =
            {
                UIPanelSettings(
                    shape = QuadShapeOptions(width = CameoQuestResizeHandle.PANEL * METRES, height = CameoQuestResizeHandle.PANEL * METRES),
                    display = DpDisplayOptions(width = CameoQuestResizeHandle.PANEL, height = CameoQuestResizeHandle.PANEL, dpi = 240),
                    rendering = see(),
                    style = PanelStyleOptions(themeResourceId = R.style.CameoQuestPanel),
                )
            },
        ),
        ViewPanelRegistration(
            R.id.cameo_window_resize_trailing,
            panelSetupWithRootView = { _, panel, _ -> layerOrder(panel, 1) },
            dynamicViewCreator = { _, context -> CameoQuestResizeHandle(context, leading = false) { outward, _, done -> runOnUiThread { resize(outward, done) } } },
            settingsCreator =
            {
                UIPanelSettings(
                    shape = QuadShapeOptions(width = CameoQuestResizeHandle.PANEL * METRES, height = CameoQuestResizeHandle.PANEL * METRES),
                    display = DpDisplayOptions(width = CameoQuestResizeHandle.PANEL, height = CameoQuestResizeHandle.PANEL, dpi = 240),
                    rendering = see(),
                    style = PanelStyleOptions(themeResourceId = R.style.CameoQuestPanel),
                )
            },
        ),
        ViewPanelRegistration(
            R.id.cameo_space_controls,
            panelSetupWithRootView = { _, panel, _ -> layerOrder(panel, 2) },
            dynamicViewCreator = { _, context ->
                CameoQuestSpaceControls(context, listOf(
                    CameoQuestSpaceControls.Choice("Dark Room", "room", { darkRoom }) { runOnUiThread { chooseDarkRoom(!darkRoom) } },
                    CameoQuestSpaceControls.Choice("Curved Screen", "curve", { curved }) { runOnUiThread { chooseCurved(!curved) } },
                ))
            },
            settingsCreator =
            {
                UIPanelSettings(
                    shape = QuadShapeOptions(width = CameoQuestSpaceControls.PANEL_WIDTH * METRES, height = CameoQuestSpaceControls.PANEL_HEIGHT * METRES),
                    display = DpDisplayOptions(width = CameoQuestSpaceControls.PANEL_WIDTH, height = CameoQuestSpaceControls.PANEL_HEIGHT, dpi = 240),
                    rendering = see(),
                    style = PanelStyleOptions(themeResourceId = R.style.CameoQuestPanel),
                )
            },
        ),
        ViewPanelRegistration(
            R.id.cameo_window_close,
            panelSetupWithRootView = { _, panel, _ -> layerOrder(panel, 1) },
            dynamicViewCreator = { _, context -> CameoQuestCloseButton(context) { runOnUiThread { finish() } } },
            settingsCreator =
            {
                UIPanelSettings(
                    shape = QuadShapeOptions(width = CameoQuestCloseButton.PANEL * METRES, height = CameoQuestCloseButton.PANEL * METRES),
                    display = DpDisplayOptions(width = CameoQuestCloseButton.PANEL, height = CameoQuestCloseButton.PANEL, dpi = 240),
                    rendering = see(),
                    style = PanelStyleOptions(themeResourceId = R.style.CameoQuestPanel),
                )
            },
        ),
    )

    private companion object {
        /** A point of the kit in metres: visionOS's 1280 point window is 1.6 m wide here. */
        const val METRES = 1.6f / 1280f
        const val WINDOW_POINTS_WIDE = 1280f
        const val WINDOW_POINTS_HIGH = 720f
        /** Cameo's screens are drawn 1920 x 1080 at 320 dpi (its ten-foot design, 1.5 pixels to a point). */
        const val WINDOW_PIXELS_WIDE = 1920
        const val WINDOW_PIXELS_HIGH = 1080
        const val WINDOW_DPI = 320
        /** The window's centre: 1.3 m above the floor, 1.6 m away. */
        const val WINDOW_HEIGHT = 1.3f
        const val WINDOW_DISTANCE = 1.6f
        /** visionOS's ornament stands a little out from the window, and a little nearer. */
        const val ORNAMENT_GAP = 20f
        const val ORNAMENT_LIFT = .02f
        /** The Quest 3's top display rate. */
        const val DISPLAY_HZ = 120f
        /** The room while a film plays: a third of its brightness, reached over 0.6 s. */
        const val ROOM_WHILE_PLAYING = .3f
        const val ROOM_FADE_MS = 600L
        const val THEATER_SCALE = 1.75f
        /**
         * The curved screen's radius at the window's own size: 2 metres, so the 1.6 metre window wraps 46 degrees of it.
         * It grows with the window (Theater's screen is bent around a 3.5 metre circle).
         */
        const val CURVE_RADIUS = 2f
        /** How small and how large the viewer can make the window (0.96 to 4 metres across). */
        const val MIN_SCALE = .6f
        const val MAX_SCALE = 2.5f
    }
}
