package dev.pov.tv

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import androidx.media3.ui.PlayerView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import dev.pov.tv.data.*
import dev.pov.tv.subtitles.SubtitleSettings
import dev.pov.tv.subtitles.SubtitleProvider
import java.net.URL
import kotlin.math.roundToInt
import java.util.Calendar
import java.util.concurrent.Executors
import java.util.concurrent.Future
import javax.net.ssl.HttpsURLConnection

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class MainActivity : Activity() {
    private val mobileMode get() = !CameoDevice.isTelevision(this)
    private lateinit var library: CameoLibraryStore
    private lateinit var desktopServices: DesktopServiceHub
    private lateinit var addons: AddonCatalogApi
    private var pendingSave: ((Uri) -> Unit)? = null
    private var pendingPlaylistImport: String? = null
    private var importCancellation:android.os.CancellationSignal?=null
    private lateinit var store: SecureStore
    private lateinit var torbox: TorBoxApi
    private lateinit var trakt: TraktApi
    private lateinit var simkl: SimklApi
    private lateinit var mdblist: MdbListApi
    private lateinit var resolver: SourceResolver
    private lateinit var providers: ProviderHub
    private lateinit var catalog: CatalogApi
    private lateinit var history: PlaybackStore
    private lateinit var playbackPreferences: PlaybackPreferences
    private lateinit var profiles: CameoProfiles
    private var profile = CameoProfile(CameoProfiles.DEFAULT_ID, "Default")
    private val originalViewingProfile get() = profile.id == CameoProfiles.DEFAULT_ID
    private val continueOptions = java.util.WeakHashMap<View, () -> Unit>()
    /** How long a poster taken off Continue Watching takes to fade, and the row to close up after it. */
    private val CONTINUE_LEAVE_MS = 200L
    private val CONTINUE_CLOSE_MS = 300L
    private val torboxFolderRevisions = java.util.IdentityHashMap<CloudFolder, String>()
    private lateinit var body: LinearLayout
    private lateinit var badge: TextView
    private lateinit var themePreferences: ThemePreferences
    private var theme = ThemeSpec.CINEMATIC
    private lateinit var shellRoot: FrameLayout
    private lateinit var heroBackdrop: FrameLayout
    private lateinit var backdropArt: ImageView
    private lateinit var scroller: ScrollView
    private val navigationViews = mutableMapOf<String, View>()
    private var destination = "home"
    private var isHome = false
    private var mobileCategoryVisible = false
    // Debug capture uses public discovery only; no account state or viewing history is shown.
    private var publicPreview = false
    private var playbackAuditPreview = false
    /** Debug builds only: the versions the source list last showed, for the TV check to read. */
    internal var auditListedSources: List<SourceItem>? = null
    private lateinit var anime: AnimeCatalogApi
    private lateinit var kids: CameoKidsMode
    private val kidsActive get() = ::kids.isInitialized && kids.isChild(profile.id)
    private fun canPlayForProfile(profileId: String, identity: PlaybackIdentity?) =
        !::kids.isInitialized || kids.permits(profileId, identity)
    private val discoveryIndex = LruCache<Pair<String, String>, MediaItemData>(1600)
    private val discoveryQueries = LruCache<Pair<String, String>, List<MediaItemData>>(20)
    private data class LibraryAvailabilityCache(val profileId: String, val checked: Long, val page: CameoTvLibraryPage)
    @Volatile private var libraryAvailabilityCache: LibraryAvailabilityCache? = null
    private val worker: java.util.concurrent.ExecutorService = cameoQuietPool(CameoDevicePower.workThreads())
    // Artwork decodes below the UI and render threads' priority, so a decode never delays a frame.
    private val images: java.util.concurrent.ExecutorService = cameoQuietPool(CameoDevicePower.pictureThreads()) { task ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); task.run() }, "cameo-artwork")
    }
    private val imageWork = java.util.WeakHashMap<ImageView, java.util.concurrent.Future<*>>()
    private val gpuCopies = Any()
    private val missingArtwork = HashSet<String>()
    private var clicks: CameoTvClicks? = null
    private var lastDirectionKeyAt = 0L
    // onCreate sizes this for the device (CameoDevicePower): 40 MB on a TV, where artwork lives in graphics memory
    // (see gpuReady), and up to a fifth of the app's memory on a strong phone.
    private val bitmapCache = object : LruCache<String, Bitmap>(18 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private var authorization: DeviceAuthorizationDialog? = null
    @Volatile private var generation = 0
    private lateinit var focusController: TvFocusController
    private val contentFocusChanged = android.view.ViewTreeObserver.OnGlobalFocusChangeListener { previous, next ->
        // A tick only for moves the remote made, not for focus a page places by itself.
        if (cameoTv && previous != null && next != null && previous !== next &&
            android.os.SystemClock.uptimeMillis() - lastDirectionKeyAt < 300L) clicks?.move()
        if (cameoTv && previous !== next) schedulePrefetch(next)
        if (cameoTv && ::body.isInitialized && previous != next && next != null) {
            if (previous != null && navigationViews.values.any { it === next }) {
                var parent = previous.parent as? View
                while (parent != null && parent !== body) parent = parent.parent as? View
                if (parent === body) {
                    val key = (previous.tag as? String) ?: previous.contentDescription?.toString()
                    if (key != null) tvCategoryEntryFocus = TvFocusSnapshot(key, scroller.scrollY)
                }
            } else if (body.findFocus() === next) {
                tvCategoryEntryFocus = null
            }
        }
        if (previous != next && pendingTitleOpen != null && !mobileMode) clearTitleOpen()
        if (::focusController.isInitialized) focusController.revealCurrent()
        scheduleTvCatalogViewport()
        scheduleTvLocationSave()
    }
    private data class NavigationSnapshot(
        val screen: () -> Unit,
        val focus: TvFocusSnapshot,
        val destination: String,
        val shelves: Map<String, Int>,
        val titleOrigin: String? = null,
        val restoreTvBrowse: (() -> Unit)? = null,
    )
    private data class CatalogBrowseData(
        val items: List<MediaItemData>,
        val notice: String?,
        val previousOffsets: List<Int>,
        val nextOffset: Int? = null,
    )
    private var restoreTvBrowse: (() -> Unit)? = null
    private var updateTvCatalogViewport: (() -> Unit)? = null
    private var mountedTvGrid: CameoTvCatalogGrid? = null
    private var pendingChannelTune: CameoChannelTune? = null
    private var scheduledCatalogGeneration = -1

    private fun scheduleTvCatalogViewport() {
        val update = updateTvCatalogViewport ?: return
        val currentGeneration = generation
        if (scheduledCatalogGeneration == currentGeneration) return
        val owner = scroller
        scheduledCatalogGeneration = currentGeneration
        owner.postOnAnimation {
            if (scheduledCatalogGeneration != currentGeneration) return@postOnAnimation
            scheduledCatalogGeneration = -1
            if (generation == currentGeneration && owner === scroller && updateTvCatalogViewport === update) update()
        }
    }
    private var activeTvSearch: CameoTvSearch? = null
    private var tvSearchOverlay: CameoTvSearchOverlay? = null
    private val mobileCategorySnapshots = mutableMapOf<String, NavigationSnapshot>()
    /** On the phone, the place Settings was opened from, where Back from Settings returns. */
    private var placeBeforeSettings: String? = null
    private val tvCategorySnapshots = mutableMapOf<String, NavigationSnapshot>()
    private var tvCategoryEntryFocus: TvFocusSnapshot? = null
    private var tvHomeAnime: List<AnimeTitle>? = null
    private var tvHomeAnimeLoading = false
    private var updateMountedHomeAnime: ((List<AnimeTitle>) -> Unit)? = null
    private var pendingFocus: TvFocusSnapshot? = null
    private var pendingShelfOffsets = emptyMap<String, Int>()
    private var tvLocationRoute: CameoTvLocation? = null
    private var tvLocationGeneration = -1
    private var tvLocationLastKnown: CameoTvLocation? = null
    private var tvLocationProfile: String? = null
    private var tvLocationTitles: (() -> List<MediaItemData>)? = null
    private var tvLocationAnimeTitles: (() -> List<AnimeTitle>)? = null
    private var tvLocationNextOffset: (() -> Int?)? = null
    private var tvLocationSearch: TvSearchState? = null
    private var tvRelaunchResumeIdentity: PlaybackIdentity? = null
    private val tvLocationSave = Runnable {
        if (!isDestroyed && !isFinishing) captureTvLocation()?.let { runCatching { CameoTvLocationStore(this).save(it) } }
    }
    private var pendingMobileReads = 0
    private var scheduledPhonePresentation = -1
    private var pendingPhoneDirection: Int? = null
    private class TvPagePresentation {
        var primaryReadStarted = false
        var waitingForContent = false
        var waitingForRelatedFocus = false
        var direction: Int? = null
        var scheduled = false
    }
    private var tvPagePresentation: TvPagePresentation? = null
    private var titleHandoff: CameoTitleHandoff? = null
    private data class TvOpeningArtwork(val identity: PlaybackIdentity, val seed: CameoPlaybackArtwork.Seed, val capturedAt: Long)
    private var tvOpeningArtwork: TvOpeningArtwork? = null
    private var presentTitleHandoff: (() -> Unit)? = null
    private class PendingTitleOpen(
        val source: ImageView, val host: FrameLayout, val status: TextView, val reveal: Runnable,
        val attachment: View.OnAttachStateChangeListener,
    ) {
        var work: Future<*>? = null
    }
    private var pendingTitleOpen: PendingTitleOpen? = null
    private var wantsContentFocus = false
    private var resumed = false
    private var miniPlayer: PlayerView? = null
    private var miniFrame: FrameLayout? = null
    private var miniGlassChrome: CameoGlassMiniPlayerChrome? = null
    private var miniLabel: TextView? = null
    private var miniFocus: MiniPlayerFocusRouter? = null
    internal var currentPlaybackOptionsDialog: Dialog? = null
        private set
    internal var currentContinueOptionsDialog: Dialog? = null
        private set
    private val playbackChanged: () -> Unit = { runOnUiThread { if (resumed && !isDestroyed) updateMiniPlayer() } }
    private val authWorker: java.util.concurrent.ExecutorService = cameoQuietPool(1)
    private val selectedSeasons = mutableMapOf<String, Int>()
    private val catalogOffsets = mutableMapOf<String, ArrayDeque<Int>>()
    private var resolvingGeneration: Int? = null
    private var launchingPlayer = false
    private val backStack = ArrayDeque<NavigationSnapshot>()
    private var current: () -> Unit = { home() }
    private val remoteProgress = mutableMapOf<String, Double>()
    private var studioNextRevision = ""
    private var studioNextEpisodes = emptyList<PlaybackIdentity>()
    private var studioNextLoadedAt = 0L
    private val cameoTv get() = !mobileMode && theme.isCameoTv
    private val activePalette get() = if (mobileMode) MobileCameoTheme.from(theme).palette else theme.palette
    private val bg get() = activePalette.background
    private val panel get() = activePalette.panel
    private val muted get() = activePalette.muted
    private val accent get() = activePalette.accent
    private val ink get() = activePalette.text

    override fun onCreate(savedInstanceState: Bundle?) {
        CameoStartTrace.mark("onCreate")
        super.onCreate(savedInstanceState)
        // On the Quest Cameo only runs inside its window in the room. Android can bring this screen back on its own
        // (after a crash it reopened it as a flat window, and a film's sound went on with nothing to stop it): send it
        // back to the room, which opens Cameo's window again.
        if (CameoSpatial.active && outsideTheRoom()) {
            runCatching { startActivity(Intent(this, Class.forName("dev.pov.tv.CameoQuestActivity")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            finish()
            return
        }
        // On a phone, Android's own parts (a text field's cursor and selection) take the kit's blue too.
        if (mobileMode) getTheme().applyStyle(R.style.CameoPhoneKit, true)
        CameoTvTextStyle.load(this)
        window.decorView.viewTreeObserver.addOnDrawListener {
            CameoStartTrace.mark("first draw")
            firstFrameShown.countDown()
        }
        val debug = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        playbackAuditPreview = debug && intent.getBooleanExtra("playback_audit_preview", false)
        val sourcePreview = debug && intent.getBooleanExtra("source_choice_preview", false)
        publicPreview = debug && (intent.getBooleanExtra("public_preview", false) || sourcePreview || playbackAuditPreview)
        if (!mobileMode) {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
        // A TV keeps 40 MB of pictures; a phone 18 MB, or a fifth of its own memory when it is a strong one.
        bitmapCache.resize(CameoDevicePower.pictureCacheBytes(this))
        if (!mobileMode) clicks = CameoTvClicks(this)
        CameoStartTrace.mark("services")
        store = SecureStore(this); torbox = TorBoxApi(store); trakt = TraktApi(store)
        catalog = CatalogApi(this)
        simkl = SimklApi(store); mdblist = MdbListApi(store)
        resolver = SourceResolver(store, torbox)
        profiles = CameoProfiles(this)
        kids = CameoKidsMode(this, store)
        bindProfile(profiles.active())
        providers = ProviderHub(store)
        desktopServices = DesktopServiceHub(store); addons = AddonCatalogApi(store)
        CameoDownloads.initialize(this)
        themePreferences = ThemePreferences(this)
        // A phone has one look; whatever an older version saved as its theme is no longer read.
        theme = if (mobileMode) MobileCameoTheme.only.foundation
            else if (publicPreview) ThemeSpec.conceptFromId(themePreferences.selected().id) else themePreferences.selectedCameoTv()
        anime = AnimeCatalogApi(this,trakt)
        CameoStartTrace.mark("stores ready")
        InAppPlaybackSession.initialize(this)
        InAppPlaybackSession.addListener(playbackChanged)
        CameoStartTrace.mark("playback ready")
        CameoPlaybackQueue.rebind { entry->Handler(Looper.getMainLooper()).post{if(!isDestroyed)playLibraryEntry(entry)} }
        val showLaunch = savedInstanceState == null && !publicPreview && !InAppPlaybackSession.hasActive() &&
            !intent.hasExtra("open_identity") && !intent.hasExtra("open_title") && intent.action in setOf(null, Intent.ACTION_MAIN)
        shell()
        CameoStartTrace.mark("shell")
        val restoredLocation = !kidsActive && !sourcePreview && restoreTvLocation()
        if (sourcePreview && !kidsActive) sourceChoiceAudit() else if (!restoredLocation) home()
        CameoStartTrace.mark("first page asked")
        if (!publicPreview) {
            if (originalViewingProfile) { retrySync(); AdditionalTracking.retry(this) }
            openRequestedIdentity()
            openIncomingVideos()
        }
        if (showLaunch) CameoLaunch.show(this, shellRoot)
        // After the opening animation, a household with several profiles chooses who is watching.
        if (showLaunch) shellRoot.postDelayed({ if (!isDestroyed && !isFinishing) askWhoIsWatching() },
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) 1_650L else 0L)
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener(contentFocusChanged)
        CameoStartTrace.mark("onCreate done")
    }

    override fun onNewIntent(intent:Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val activeProfile = profiles.active()
        if (activeProfile.id != profile.id) presentProfile(activeProfile, openSettings = false)
        // The player hands a title back to start (another episode from its Episodes tab, Up Next, a lighter version)
        // before this screen resumes, while the player it opened still counts as starting. That start is over: left
        // standing, Play would quietly do nothing here and leave the old video playing in the mini player.
        if (!resumed && intent.hasExtra("open_identity")) launchingPlayer = false
        openRequestedIdentity()
        if (!publicPreview) openIncomingVideos()
    }
    override fun onConfigurationChanged(newConfig:android.content.res.Configuration) {
        val drafts=if(::body.isInitialized)CameoFormDrafts.capture(body)else null
        val restore=if(::focusController.isInitialized)focusController.capture()else null
        val shelves = if (::body.isInitialized) browseShelfOffsets() else emptyMap()
        super.onConfigurationChanged(newConfig)
        shell();pendingFocus=restore;pendingShelfOffsets=shelves;current();refreshNavigation()
        if (resumed) updateMiniPlayer()
        if(drafts!=null&&drafts.fields.isNotEmpty()) {
            // An input owns its caret across a rebuild, including hardware-keyboard mode.
            // A TV row snapshot may have no key for an EditText and would select the first field.
            if(!mobileMode||drafts.fields.any{it.focused}) {pendingFocus=null;wantsContentFocus=false}
            val rebuiltBody=body;val rebuiltGeneration=generation
            CameoFormDrafts.restore(rebuiltBody,drafts)
            rebuiltBody.post{if(body===rebuiltBody&&generation==rebuiltGeneration)CameoFormDrafts.restore(rebuiltBody,drafts)}
        }
        focusAfterRender(generation)
    }
    private var launcherResume: PlaybackStore.Recent? = null

    private fun tvLocationEnabled(): Boolean = cameoTv && !kidsActive && !publicPreview && !playbackAuditPreview &&
        !android.os.Build.FINGERPRINT.contains("robolectric", ignoreCase = true)

    private fun scheduleTvLocationSave() {
        if (!tvLocationEnabled()) return
        window.decorView.removeCallbacks(tvLocationSave)
        window.decorView.postDelayed(tvLocationSave, 700)
    }

    private fun rememberTvLocation(location: CameoTvLocation) {
        if (!tvLocationEnabled()) return
        if (tvLocationProfile != profile.id) {
            tvLocationLastKnown = null
            tvRelaunchResumeIdentity = null
        }
        tvLocationProfile = profile.id
        val previous = tvLocationLastKnown?.title
        if (location.route != "title" || previous?.imdbId != location.title?.imdbId || previous?.catalogNamespace != location.title?.catalogNamespace)
            tvRelaunchResumeIdentity = null
        tvLocationRoute = location
        tvLocationGeneration = generation
        tvLocationLastKnown = location
        scheduleTvLocationSave()
    }

    private fun captureTvLocation(): CameoTvLocation? {
        if (!tvLocationEnabled() || tvLocationProfile != profile.id) return null
        val route = tvLocationRoute?.takeIf { tvLocationGeneration == generation } ?: return tvLocationLastKnown
        val search = tvLocationSearch
        val seasonKey = route.title?.let { if (it.catalogNamespace == "kitsu") "anime:${it.imdbId}" else it.imdbId }
        return route.copy(query = search?.query ?: route.query, searchFilter = search?.filter?.key ?: route.searchFilter,
            animeType = search?.animeType ?: route.animeType, animeOnly = search?.animeOnly ?: route.animeOnly,
            offset = search?.animeOffset ?: route.offset,
            season = seasonKey?.let { selectedSeasons[it] } ?: route.season,
            resume = if (route.route == "title") tvRelaunchResumeIdentity ?: route.resume else null,
            focus = if (::focusController.isInitialized) pendingFocus ?: tvCategoryEntryFocus ?: focusController.capture() else route.focus,
            shelves = if (::body.isInitialized) browseShelfOffsets() else route.shelves,
            titles = tvLocationTitles?.invoke() ?: route.titles,
            animeTitles = tvLocationAnimeTitles?.invoke() ?: route.animeTitles,
            nextOffset = tvLocationNextOffset?.let { it() } ?: route.nextOffset.takeIf { tvLocationNextOffset == null }
        ).also { tvLocationLastKnown = it }
    }

    private fun rememberTvPlaybackLocation(identity: PlaybackIdentity) {
        if (!tvLocationEnabled()) return
        val previous = tvLocationLastKnown?.takeIf { it.route == "title" }
        val title = previous?.title ?: identity.copy(season = 0, episode = 0)
        tvRelaunchResumeIdentity = identity
        tvLocationProfile = profile.id
        tvLocationLastKnown = (previous ?: CameoTvLocation("title", title = title)).copy(resume = identity,
            season = identity.season.takeIf { it > 0 } ?: previous?.season, focus = TvFocusSnapshot(null, 0))
        tvLocationGeneration = -1
    }

    private fun restoreTvLocation(): Boolean {
        if (!tvLocationEnabled() || intent.action !in setOf(null, Intent.ACTION_MAIN) || intent.data != null ||
            intent.hasExtra("open_identity") || intent.hasExtra("open_title") || CameoTvWatchNext.requested(intent)) return false
        val saved = CameoTvLocationStore(this).read() ?: return false
        return runCatching {
            tvLocationLastKnown = saved
            tvLocationProfile = profile.id
            tvRelaunchResumeIdentity = saved.resume
            pendingFocus = saved.focus
            pendingShelfOffsets = saved.shelves
            when (saved.route) {
                "home" -> home()
                "library" -> libraryPage()
                "movie", "series" -> {
                    val genre = saved.genre.takeIf { it in catalog.genres(saved.route) }.orEmpty()
                    val snapshot = saved.titles.takeIf { it.isNotEmpty() }?.let { CatalogBrowseData(it, null, emptyList(), saved.nextOffset) }
                    showCatalogPage(saved.route, saved.query, saved.offset, genre, snapshot)
                }
                "anime" -> showAnimePage(saved.type, saved.query, saved.offset, saved.animeTitles.takeIf { it.isNotEmpty() }?.let {
                    AnimePage(it, saved.nextOffset != null, saved.nextOffset ?: 0)
                })
                "search" -> tvSearch(TvSearchState(TvSearchFilter.entries.firstOrNull { it.key == saved.searchFilter } ?: TvSearchFilter.ALL,
                    saved.query, saved.animeType, saved.animeOnly).apply { animeOffset = saved.offset })
                "title" -> {
                    val identity = saved.title ?: return@runCatching false
                    val key = if (identity.catalogNamespace == "kitsu") "anime:${identity.imdbId}" else identity.imdbId
                    saved.season?.let { selectedSeasons[key] = it }
                    backStack.addLast(NavigationSnapshot({ home() }, TvFocusSnapshot(null, 0), "home", emptyMap()))
                    if (identity.catalogNamespace == "kitsu") animeDetails(AnimeTitle(identity.imdbId, identity.title, identity.type))
                    else details(MediaItemData(identity.imdbId, identity.type, identity.title))
                }
                else -> return@runCatching false
            }
            true
        }.getOrDefault(false)
    }

    private fun jumpToTvEntry(key: String) {
        (body.findViewWithTag<View>(key) ?: mountedTvGrid?.materializeKey(key))?.let { focusController.moveTo(it) }
    }

    private fun openRequestedIdentity() {
        if (kidsActive) return
        if (!publicPreview && CameoTvWatchNext.requested(intent)) {
            val saved = CameoTvWatchNext.resolve(this, intent)
            intent = Intent(intent).apply { data = null }
            val selected = saved?.identity
            val active = InAppPlaybackSession.currentIdentity
            if (selected != null && active?.copy(title = "") == selected.copy(title = "") &&
                (saved?.key?.startsWith("edition:") != true || saved.key == InAppPlaybackSession.currentPlaybackKey) &&
                InAppPlaybackSession.hasActive()) {
                if (resumed) returnToVideo() else shellRoot.post { if (resumed) returnToVideo() }
            } else if (saved != null) {
                launcherResume = saved
                resumeSaved(saved)
            } else toast("This title is no longer in your current profile’s Continue Watching.")
            return
        }
        // The player's InSight tab asks for the page of a title someone is also in.
        intent.getStringExtra("open_title")?.let { raw ->
            intent.removeExtra("open_title")
            val wanted = runCatching { org.json.JSONObject(raw) }.getOrNull() ?: return
            val item = MediaItemData(wanted.optString("imdbId"), wanted.optString("type"), wanted.optString("title").take(200))
            if (item.imdbId.matches(Regex("tt[0-9]{5,12}")) && item.type in setOf("movie", "series")) navigate { details(item) }
            return
        }
        val value=intent.getStringExtra("open_identity")?:return;intent.removeExtra("open_identity")
        val chooseSource = intent.getBooleanExtra("choose_source", false); intent.removeExtra("choose_source")
        val fromPlayer = intent.getBooleanExtra("from_player", false); intent.removeExtra("from_player")
        val identity=runCatching{PlaybackIdentity.fromJson(org.json.JSONObject(value))}.getOrNull()?:return
        if(identity.catalogNamespace.isBlank()&&identity.imdbId.matches(Regex("tt[0-9]+"))&&identity.type in setOf("movie","series")) {
            startCoverOpaque = fromPlayer
            try { navigate{showSources(identity, state = SourcePickerState(manual = chooseSource))} } finally { startCoverOpaque = false }
        }
    }
    override fun onResume() {
        CameoStartTrace.mark("onResume")
        super.onResume()
        val returningFromPlayer = launchingPlayer
        resumed = true; launchingPlayer = false
        val activeProfile = profiles.active()
        if (activeProfile.id != profile.id) presentProfile(activeProfile, openSettings = false)
        else profile = activeProfile
        if (::badge.isInitialized) updateBadge()
        if (::shellRoot.isInitialized) updateMiniPlayer(revealCaption = returningFromPlayer)
        CameoTvTextStyle.load(this)
        nudgeIdle()
        // Debug builds only: start the screensaver on request, so it can be captured without a long wait.
        if (BuildConfig.DEBUG && intent?.action == "dev.pov.tv.action.SCREENSAVER") {
            intent = Intent(intent).apply { action = null }
            window.decorView.postDelayed({ startScreensaver(fromIdle = false) }, 3_000L)
        }
        // Debug builds only: the "Who's watching?" choice with sample people, so it can be seen on a TV that has
        // one profile. Nothing is created or switched: every choice only closes it.
        if (BuildConfig.DEBUG && cameoTv && intent?.action == "dev.pov.tv.action.WHO_IS_WATCHING") {
            intent = Intent(intent).apply { action = null }
            window.decorView.postDelayed({
                if (isFinishing || isDestroyed) return@postDelayed
                val people = listOf(
                    CameoTvWhoIsWatching.Person("preview-1", profile.name.ifBlank { "You" }, kids = false, current = true),
                    CameoTvWhoIsWatching.Person("preview-2", "Alex", kids = false, current = false),
                    CameoTvWhoIsWatching.Person("preview-3", "Kids", kids = true, current = false))
                var preview: android.app.Dialog? = null
                preview = whoIsWatching().showAtLaunch(this, people, { preview?.dismiss() }, { preview?.dismiss() })
            }, 2_500L)
        }
    }

    /**
     * Light on the TV's memory, as tvOS apps are: when none of Cameo is on screen its pictures are let go (they come
     * back from the disk caches when needed), and when Android says memory is low the picture cache is halved.
     */
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!cameoTv) return
        when {
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && !InAppPlaybackSession.hasActive() -> {
                bitmapCache.evictAll()
                prefetchArt?.setImageDrawable(null)
                synchronized(prefetched) { prefetched.clear() }
            }
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> bitmapCache.trimToSize(bitmapCache.maxSize() / 2)
        }
    }

    private var screensaver: CameoTvScreensaver? = null
    private val idleCheck = Runnable { startScreensaver(fromIdle = true) }

    /** Restarts the wait before the library screensaver, after any use of the remote. */
    private fun nudgeIdle() {
        if (!cameoTv || publicPreview) return
        window.decorView.removeCallbacks(idleCheck)
        val minutes = CameoTvGlassPreferences(this).screensaverMinutes
        if (minutes > 0 && resumed) window.decorView.postDelayed(idleCheck, minutes * 60_000L)
    }

    /** tvOS's screensaver from the viewer's own titles. It never starts over a video or an open menu. */
    private fun startScreensaver(fromIdle: Boolean) {
        if (!cameoTv || !resumed || isFinishing || isDestroyed || !::history.isInitialized) return
        if (fromIdle && (InAppPlaybackSession.hasActive() || !hasWindowFocus())) { nudgeIdle(); return }
        fun backdrop(imdbId: String) = "https://images.metahub.space/background/medium/$imdbId/img"
        val recent = history.recent().mapNotNull { saved ->
            saved.identity?.takeIf { it.catalogNamespace.isBlank() && it.imdbId.matches(Regex("tt[0-9]{5,12}")) }
                ?.let { MediaItemData(it.imdbId, it.type, saved.title.ifBlank { it.title }, background = backdrop(it.imdbId)) }
        }
        val saved = library.watchlist().mapNotNull { it.media }.filter { it.imdbId.matches(Regex("tt[0-9]{5,12}")) }
            .map { it.copy(background = it.background.ifBlank { backdrop(it.imdbId) }) }
        val slides = (recent + saved).distinctBy { it.type to it.imdbId }.shuffled()
        if (slides.isEmpty()) return
        val saver = screensaver ?: CameoTvScreensaver(this, { weight -> ConceptUi(this, theme).font(weight) }, ::image).also { screensaver = it }
        saver.show(slides) { item, art ->
            nudgeIdle()
            openMediaTitle(item, art)
        }
    }

    override fun onPause() {
        window.decorView.removeCallbacks(idleCheck)
        window.decorView.removeCallbacks(tvLocationSave)
        if (tvLocationEnabled()) captureTvLocation()?.let { runCatching { CameoTvLocationStore(this).save(it) } }
        // Keep the outgoing target until the incoming fullscreen view can attach first.
        resumed = false
        miniPlayer?.let(InAppPlaybackSession::cancelPreparingVideoHandoff)
        super.onPause()
    }
    override fun onStop() {
        activeTvSearch?.closePhoneKeyboard()
        clearTitleOpen()
        miniPlayer?.let(InAppPlaybackSession::detachPlayerView)
        super.onStop()
    }
    override fun onDestroy() {
        tvSearchOverlay?.dismiss()
        tvSearchOverlay = null
        window.decorView.removeCallbacks(tvLocationSave)
        clearTitleOpen()
        importCancellation?.cancel();importCancellation=null
        window.decorView.viewTreeObserver.takeIf { it.isAlive }?.removeOnGlobalFocusChangeListener(contentFocusChanged)
        currentPlaybackOptionsDialog?.dismiss(); currentPlaybackOptionsDialog = null
        currentContinueOptionsDialog?.dismiss(); currentContinueOptionsDialog = null
        titleHandoff?.cancel(); titleHandoff = null
        authorization?.dismiss(); miniPlayer?.let(InAppPlaybackSession::detachPlayerView)
        InAppPlaybackSession.removeListener(playbackChanged)
        worker.shutdownNow(); images.shutdownNow(); authWorker.shutdownNow(); prefetchWork.shutdownNow(); bitmapCache.evictAll()
        clicks?.close(); clicks = null
        super.onDestroy()
    }
    /**
     * tvOS's Back inside a top-level page: from deep in a row it first returns to the row's first title, then
     * to the top of the page and its tab, and only a Back on the tab bar leaves. True when Back was used here.
     */
    private fun climbTowardTabs(): Boolean {
        if (!::shellRoot.isInitialized || !::scroller.isInitialized) return false
        val focused = currentFocus ?: return false
        if (focused.rootView !== shellRoot.rootView) return false
        val bar = navigationViews.values + listOfNotNull(shellRoot.findViewWithTag<View>("nav:quick"))
        if (bar.any { it === focused || it.hasFocus() }) return false
        // In the Library, Back from a collection returns to its place in the list on the left first.
        if (body.hasFocus() && tvLibrarySidebar?.focusSelected() == true) return true
        val row = generateSequence(focused.parent as? View) { it.parent as? View }
            .takeWhile { it !== scroller }.filterIsInstance<android.widget.HorizontalScrollView>().firstOrNull()
        if (row != null) {
            val first = ArrayList<View>().also { row.addFocusables(it, View.FOCUS_RIGHT) }
                .minByOrNull { candidate -> IntArray(2).also(candidate::getLocationInWindow)[0] + row.scrollX }
            if (first != null && first !== focused && !first.hasFocus()) {
                row.smoothScrollTo(0, 0)
                first.requestFocus()
                return true
            }
        }
        val tab = navigationViews[destination] ?: navigationViews.values.firstOrNull() ?: return false
        scroller.smoothScrollTo(0, 0)
        tab.requestFocus()
        return true
    }

    @Deprecated("Android TV Back handling") override fun onBackPressed() {
        if (automaticStart != null) { cancelAutomaticStart(); return }
        if (CameoLaunch.dismiss(this)) return
        if (clearTitleOpen()) return
        if (activeTvSearch?.hideKeyboard() == true) return
        if (backStack.isNotEmpty()) {
            val saved = backStack.removeLast()
            val origin = saved.titleOrigin
            val returnHandoff = if (origin != null) {
                shellRoot.findViewById<ImageView>(R.id.cameo_detail_artwork)?.let { captureTitleHandoff(it, returning = true) }
            } else null
            current = saved.screen; destination = saved.destination
            pendingFocus = saved.focus; pendingShelfOffsets = saved.shelves
            val restoreBrowse = saved.restoreTvBrowse?.takeIf { mobileMode || theme.isCameoTv }
            (restoreBrowse ?: current)()
            refreshNavigation()
            if (returnHandoff != null && origin != null) {
                pendingPhoneDirection = null
                titleHandoff = returnHandoff
                returnHandoff.startReturning { findTitleArtwork(shellRoot, origin) }
                if (mobileMode) {
                    presentTitleHandoff = { returnHandoff.presentDestination() }
                    focusAfterRender(generation)
                } else animatePage(returning = true)
            } else animatePage(returning = true)
        } else if (cameoTv && climbTowardTabs()) {
            return
        } else if (cameoTv && destination != "home") {
            val home = destinations().first()
            pendingFocus = pendingFocus ?: tvCategoryEntryFocus ?: focusController.capture()
            navigationViews[home.key]?.requestFocus()
            selectDestination(home)
        } else if (mobileMode && destination != "home" && destinations().any { it.key == "home" }) {
            // On the phone Back steps back instead of leaving: Settings to the place it was opened from, any other
            // place to Home. Only Home asks whether to leave.
            val opener = placeBeforeSettings.takeIf { destination == "settings" }
            placeBeforeSettings = null
            val back = destinations().firstOrNull { it.key == opener && opener != "settings" } ?: destinations().first { it.key == "home" }
            selectDestination(back)
        } else CameoPanels.builder(this, theme).setTitle("Leave Cameo?")
            .setPositiveButton(if (InAppPlaybackSession.hasActive()) "Stop and leave" else "Leave") { _, _ -> InAppPlaybackSession.stop(); finish() }
            .setNegativeButton("Stay", null).show()
    }
    // On the Quest a pinch acts on what it starts on at once: the control takes focus first (without moving the page),
    // so a control that takes focus on a press does not need a second one.
    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (CameoSpatial.active && ::shellRoot.isInitialized && event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            CameoSpatial.focusUnder(window.decorView, event.x, event.y)
        }
        return super.dispatchTouchEvent(event)
    }

    // On the Quest what the pointer rests on takes focus, as visionOS lights what you look at.
    override fun dispatchGenericMotionEvent(event: android.view.MotionEvent): Boolean {
        if (CameoSpatial.active && ::shellRoot.isInitialized &&
            (event.actionMasked == android.view.MotionEvent.ACTION_HOVER_MOVE || event.actionMasked == android.view.MotionEvent.ACTION_HOVER_ENTER)) {
            CameoSpatial.focusUnder(window.decorView, event.x, event.y)
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) { nudgeIdle(); remoteKeyCount++ }
        if (automaticStart != null) {
            if (event.action == KeyEvent.ACTION_UP) when (event.keyCode) {
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> cancelAutomaticStart()
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> chooseSourceInstead()
            }
            return true
        }
        if (activeTvSearch?.handleHardwareKey(event) == true) return true
        if (cameoTv && ::focusController.isInitialized && focusController.paceRemoteKey(event)) return true
        if (event.keyCode == KeyEvent.KEYCODE_MENU) {
            var focused: View? = currentFocus
            while (focused != null) {
                val options = continueOptions[focused]
                if (options != null) {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) options()
                    return true
                }
                focused = focused.parent as? View
            }
        }
        if (event.keyCode == KeyEvent.KEYCODE_MENU && InAppPlaybackSession.hasActive()) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) playbackOptions()
            return true
        }
        // tvOS: Play on the remote plays the selected title (or resumes it) without opening its page first.
        // While a video is already playing in the corner, Play stays with that video.
        if (cameoTv && !InAppPlaybackSession.hasActive() && event.keyCode in
            setOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)) {
            val play = generateSequence(currentFocus) { it.parent as? View }
                .firstNotNullOfOrNull { it.getTag(R.id.cameo_play_action) as? CameoPlayAction }
            if (play != null) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) { clicks?.select(); play.run() }
                return true
            }
        }
        if (cameoTv && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && event.keyCode in
            setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)) clicks?.select()
        if (event.action == KeyEvent.ACTION_DOWN && ::focusController.isInitialized) {
            val direction = when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
                KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
                KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
                KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
                else -> null
            }
            if (direction != null) lastDirectionKeyAt = android.os.SystemClock.uptimeMillis()
            if (direction == View.FOCUS_DOWN && currentFocus is CameoTvNowPlaying &&
                miniFrame?.takeIf { it.isShown }?.requestFocus() == true) return true
            // On the picture in picture, Left and Right first move between its three controls.
            if ((direction == View.FOCUS_LEFT || direction == View.FOCUS_RIGHT) && miniFrame?.isFocused == true &&
                tvPictureInPicture?.move(if (direction == View.FOCUS_RIGHT) 1 else -1) == true) return true
            if (direction != null && miniFocus?.route(direction, currentFocus) == true) return true
            if (body.hasFocus() && direction != null) {
                val next = focusController.next(direction)
                if (direction == View.FOCUS_LEFT && (next == null || next === currentFocus) &&
                    tvLibrarySidebar?.focusSelected() == true) return true
                if (next == null) {
                    val leaving = (theme.layout.navigation == NavigationPlacement.TOP_BAR && direction == View.FOCUS_UP) ||
                        (theme.layout.navigation == NavigationPlacement.LEFT_RAIL && direction == View.FOCUS_LEFT)
                    if (leaving && navigationViews[destination]?.requestFocus() == true) return true
                }
                val vertical = direction == View.FOCUS_UP || direction == View.FOCUS_DOWN
                if (vertical || body.findFocus()?.parent is CameoTvCatalogGrid) {
                    val moved = focusController.moveTo(next)
                    if (next == null && cameoTv && event.repeatCount == 0) currentFocus?.let { bounceAtEdge(it, direction) }
                    return moved
                }
                if (cameoTv) {
                    // Along a row Android's own search moves focus; a row's last poster points at itself.
                    val before = currentFocus
                    val handled = super.dispatchKeyEvent(event)
                    if (event.repeatCount == 0 && before != null && currentFocus === before && body.hasFocus()) bounceAtEdge(before, direction)
                    return handled
                }
            }
            val entering = (theme.layout.navigation == NavigationPlacement.LEFT_RAIL && event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) ||
                (theme.layout.navigation == NavigationPlacement.TOP_BAR && event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN)
            if (entering && navigationViews.values.any { it.hasFocus() }) {
                val restore = tvCategoryEntryFocus?.takeIf { navigationViews[destination]?.hasFocus() == true }
                restore?.key?.let { mountedTvGrid?.materializeKey(it) }
                if (restore != null && focusController.restore(restore)) {
                    tvCategoryEntryFocus = null
                    return true
                }
                if (tvLibrarySidebar?.focusSelected() == true) {
                    tvCategoryEntryFocus = null
                    return true
                }
                if (tvPagePresentation?.waitingForContent != true && focusController.first()) {
                    tvCategoryEntryFocus = null
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** tvOS's edge bounce: pressing past the end nudges the focused item that way and lets it spring back. */
    private fun bounceAtEdge(view: View, direction: Int) {
        if (!CameoTvGlassPreferences.motionEnabled(this) || !view.isLaidOut || view.getTag(R.id.cameo_edge_bounce) != null) return
        // Controls that use left and right themselves (sliders, text fields) keep still.
        if (view is android.widget.AbsSeekBar || view is android.widget.EditText) return
        val reach = dp(9).toFloat()
        val property = if (direction == View.FOCUS_LEFT || direction == View.FOCUS_RIGHT) View.TRANSLATION_X else View.TRANSLATION_Y
        val sign = if (direction == View.FOCUS_LEFT || direction == View.FOCUS_UP) -1f else 1f
        val out = android.view.animation.PathInterpolator(.2f, .9f, .3f, 1f)
        val back = android.view.animation.PathInterpolator(.3f, 0f, .25f, 1f)
        val nudge = android.animation.PropertyValuesHolder.ofKeyframe(property,
            android.animation.Keyframe.ofFloat(0f, 0f),
            android.animation.Keyframe.ofFloat(.3f, sign * reach).apply { interpolator = out },
            android.animation.Keyframe.ofFloat(1f, 0f).apply { interpolator = back })
        clicks?.move(edge = true)
        android.animation.ObjectAnimator.ofPropertyValuesHolder(view, nudge).apply {
            duration = 340L
            view.setTag(R.id.cameo_edge_bounce, this)
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    view.setTag(R.id.cameo_edge_bounce, null)
                    property.set(view, 0f)
                }
            })
            start()
        }
    }

    private data class Destination(val key: String, val label: String, val screen: () -> Unit)
    private fun destinations() = if (kidsActive) listOf(
        Destination("home", "Kids Home") { kidsHome() },
        Destination("family", "Exit Kids mode") { exitKidsMode() },
    ) else listOf(
        Destination("home", "Home") { home() }, Destination("movie", "Movies") { catalogPage("movie") },
        Destination("series", "Shows") { catalogPage("series") }, Destination("anime", "Anime") { animePage() },
        Destination("library", "Library") { libraryPage() }, Destination("search", "Search") { search() },
        Destination("trakt", "My Trakt") { traktPage() }, Destination("settings", "Settings") { settings() }) +
        if ((!publicPreview || playbackAuditPreview) && InAppPlaybackSession.hasActive()) listOf(Destination("nowplaying", "Now playing") { returnToVideo() }) else emptyList()

    private fun shell() {
        tvSearchOverlay?.also { tvSearchOverlay = null; it.dismiss() }
        clearTitleOpen()
        titleHandoff?.cancel(); titleHandoff = null
        presentTitleHandoff = null
        miniPlayer?.let(InAppPlaybackSession::detachPlayerView)
        miniPlayer = null; miniFrame = null; miniLabel = null; miniFocus = null; miniGlassChrome = null; tvPictureInPicture = null
        navigationViews.clear()
        if (mobileMode || theme.conceptProfile != null) {
            val targets = destinations().filter { it.key !in setOf("trakt", "nowplaying") }.map { target ->
                ConceptDestination(target.key, if (target.key == "series") "TV Shows" else target.label) {
                    selectDestination(target)
                }
            } + (if (!mobileMode && theme.isCameoTv && !kidsActive && !publicPreview)
                listOf(ConceptDestination("quick", profile.name) { showQuickPanel() }) else emptyList()) +
                if (mobileMode) listOf(ConceptDestination("back", "Back") { @Suppress("DEPRECATION") onBackPressed() }) else emptyList()
            val phoneShell = if (mobileMode) MobileCameoRenderer(this, MobileCameoTheme.from(theme)) else null
            // A finger sliding between two places needs the next place's page beside the one that is showing.
            phoneShell?.pageSlide = object : MobilePageSlide {
                override fun show(key: String, host: MobilePageHost, keepPicture: Boolean) = slideTo(key, host, keepPicture)
                override fun settled() = pendingMobileReads == 0
            }
            val rendered = if (phoneShell != null) phoneShell.shell(targets) { destination }
                else if(theme.isCameoTv) CameoTvRenderer(this,theme).shell(targets){destination}
                else ConceptShellRenderer(this, theme).render(targets) { destination }
            shellRoot = rendered.root; body = rendered.body; scroller = rendered.scroller
            heroBackdrop = rendered.heroBackdrop; backdropArt = rendered.backdropArt; badge = rendered.badge
            navigationViews.putAll(rendered.navigationViews)
            // On the Quest the places are opened from visionOS's tab bar beside the window.
            if (CameoSpatial.active) CameoSpatial.offer(rendered.navigationViews.map { (key, view) ->
                CameoSpatial.Place(key, view.contentDescription?.toString()?.takeIf(String::isNotBlank) ?: key.replaceFirstChar(Char::uppercase))
            }) { key -> navigationViews[key]?.performClick() }
            if (CameoSpatial.active) visionBackButton()
            if (cameoTv && !publicPreview && !kidsActive) navigationViews["home"]?.setOnLongClickListener {
                navigate { profilePage() }
                true
            }
            watchPage()
            setContentView(shellRoot); updateBadge(); refreshNavigation()
            if(mobileMode)applyMobileSystemBars()
            return
        }
        shellRoot = FrameLayout(this).apply { setBackgroundColor(bg); clipChildren = false }
        heroBackdrop = FrameLayout(this).apply { visibility = View.GONE }
        backdropArt = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        heroBackdrop.addView(backdropArt, FrameLayout.LayoutParams(-1, -1))
        heroBackdrop.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(bg, withAlpha(bg, 180), Color.TRANSPARENT)) }, FrameLayout.LayoutParams(-1, -1))
        heroBackdrop.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(bg, Color.TRANSPARENT, Color.TRANSPARENT)) }, FrameLayout.LayoutParams(-1, -1))
        shellRoot.addView(heroBackdrop, FrameLayout.LayoutParams(-1, dp(325)))
        scroller = ScrollView(this).apply { isFillViewport = true; isVerticalScrollBarEnabled = false; clipChildren = false; clipToPadding = false }
        body = column().apply { clipChildren = false; clipToPadding = false }
        scroller.addView(body)
        focusController = TvFocusController(body, scroller) {
            val rect = android.graphics.Rect()
            miniFrame?.takeIf { it.isShown && it.getGlobalVisibleRect(rect) }?.let { rect }
        }
        scroller.setOnScrollChangeListener { _, _, y, _, _ -> heroBackdrop.translationY = -y.toFloat() }
        val layout = theme.layout
        shellRoot.addView(scroller, FrameLayout.LayoutParams(-1, -1).apply {
            leftMargin = dp(layout.railWidthDp + layout.contentInsetDp)
            rightMargin = dp(layout.contentInsetDp)
            topMargin = dp(layout.headerHeightDp)
        })
        if (layout.navigation == NavigationPlacement.LEFT_RAIL) {
            val rail = column().apply {
                setPadding(dp(12), dp(22), dp(1), dp(13))
                background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(bg, withAlpha(bg, 235)))
            }
            shellRoot.addView(rail, FrameLayout.LayoutParams(dp(layout.railWidthDp), -1))
            rail.addView(logo(), margin(61, 58, bottom = 24).apply { leftMargin = dp(10) })
            destinations().forEach { target -> rail.addView(navigation(target, false), margin(-1, 35, bottom = 4)) }
            rail.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
            rail.addView(text("Made by\nMark Mateo", 9, muted), margin(-1, -2, top = 8))
        } else {
            val header = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(dp(layout.contentInsetDp), dp(5), dp(16), dp(5))
            }
            shellRoot.addView(header, FrameLayout.LayoutParams(-1, dp(layout.headerHeightDp)))
            header.addView(logo(), margin(45, 45, right = 22))
            destinations().forEach { target -> header.addView(navigation(target, true), LinearLayout.LayoutParams(0, dp(38), 1f)) }
            header.addView(View(this), margin(145, 1))
        }
        badge = text("", 12, ink).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(6), dp(12), dp(6)) }
        if (theme == ThemeSpec.EDITORIAL || theme == ThemeSpec.DASHBOARD) badge.background = rounded(panel, 22)
        shellRoot.addView(badge, FrameLayout.LayoutParams(-2, dp(31), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(if (layout.navigation == NavigationPlacement.LEFT_RAIL) 15 else (layout.headerHeightDp - 31) / 2)
            rightMargin = dp(layout.contentInsetDp.coerceAtLeast(19))
        })
        setContentView(shellRoot)
        updateBadge(); refreshNavigation()
    }

    /** Ties the page now in [scroller] and [body] to focus handling and to what follows its scrolling. */
    private fun watchPage() {
        focusController = TvFocusController(body, scroller, ::shellObstruction)
        val page = scroller
        page.setOnScrollChangeListener { _, _, y, _, _ ->
            // Only the page that is showing moves Home's picture: while a finger slides between two places on a
            // phone, the other page may scroll to where it was left.
            if (page === scroller && heroBackdrop.isShown && (!mobileMode || isHome)) heroBackdrop.translationY = -y.toFloat()
            scheduleTvCatalogViewport()
        }
    }

    /** The page host a slide is being shown in, while its place is being drawn. */
    private var slidingHost: MobilePageHost? = null
    /** Home's picture is still in view during this slide and must be left as it is. */
    private var slidingKeepsPicture = false

    /**
     * Shows the place [key] in [host] for a finger that is sliding to it: the page that was showing stays whole
     * in its own host, and nothing moves by itself.
     */
    private fun slideTo(key: String, host: MobilePageHost, keepPicture: Boolean) {
        val target = destinations().firstOrNull { it.key == key } ?: return
        slidingHost = host
        slidingKeepsPicture = keepPicture
        try { selectDestination(target) } finally {
            slidingHost = null
            slidingKeepsPicture = false
        }
    }

    private fun selectDestination(target: Destination) {
        if (mobileMode && target.key == "settings" && destination != "settings") placeBeforeSettings = destination
        if (target.key == "search") {
            target.screen()
            if (!cameoTv) animatePage()
            return
        }
        val categories = if (mobileMode && phoneKitScreen() != null) MobileCameoRenderer.homeCategoryKeys + "library"
            else MobileCameoRenderer.homeCategoryKeys
        val from = categories.indexOf(destination)
        val to = categories.indexOf(target.key)
        val withinCategories = from >= 0 && to >= 0 && (mobileCategoryVisible || !mobileMode && backStack.isEmpty())
        val keepTvTabFocus = !mobileMode && theme.isCameoTv && navigationViews[target.key]?.hasFocus() == true
        if (mobileCategoryVisible) {
            if (target.key == destination) return
            mobileCategorySnapshots[destination] = NavigationSnapshot(
                current, pendingFocus ?: focusController.capture(), destination,
                pendingShelfOffsets.ifEmpty { browseShelfOffsets() }, restoreTvBrowse = restoreTvBrowse,
            )
        }
        if (cameoTv && target.key != destination) {
            val captured = mutableSetOf<String>()
            for (entry in backStack) {
                if (entry.destination in categories && captured.add(entry.destination)) tvCategorySnapshots[entry.destination] = entry
            }
            if (from >= 0 && destination !in captured) {
                tvCategorySnapshots[destination] = NavigationSnapshot(
                    current, pendingFocus ?: tvCategoryEntryFocus ?: focusController.capture(),
                    destination, pendingShelfOffsets.ifEmpty { browseShelfOffsets() }, restoreTvBrowse = restoreTvBrowse,
                )
            }
        }
        val saved = when {
            mobileMode -> mobileCategorySnapshots[target.key]
            cameoTv && target.key != destination -> tvCategorySnapshots[target.key]
            else -> null
        }
        destination = target.key
        backStack.clear()
        current = saved?.screen ?: target.screen
        pendingFocus = saved?.focus?.takeUnless { keepTvTabFocus }
        pendingShelfOffsets = saved?.shelves.orEmpty()
        slidingHost?.let { host ->
            // The place is drawn in the host the slide brought; the page that was showing keeps its own.
            scroller = host.scroller
            body = host.body
            watchPage()
        }
        if (cameoTv || mobileMode) (saved?.restoreTvBrowse ?: current)() else current()
        // Keep the remote in the navigation row until the viewer presses Down.
        if (keepTvTabFocus) {
            wantsContentFocus = false
            tvCategoryEntryFocus = saved?.focus
        }
        refreshNavigation()
        if (slidingHost != null) {
            // The finger moves the page itself: it gets no motion of its own.
            pendingPhoneDirection = null
            focusAfterRender(generation)
        } else if (withinCategories && from != to && !publicPreview) {
            pendingPhoneDirection = null
            val direction = if ((to > from) != (body.layoutDirection == View.LAYOUT_DIRECTION_RTL)) 1 else -1
            if (cameoTv) tvPagePresentation?.direction = direction else CameoMotion.switchCategory(body, direction)
            focusAfterRender(generation)
        } else animatePage()
    }

    private fun logo() = ImageView(this).apply {
        setImageResource(R.drawable.cameo_arc); scaleType = ImageView.ScaleType.FIT_CENTER; contentDescription = "Cameo"
    }

    private fun navigation(target: Destination, top: Boolean): View {
        val frame = FrameLayout(this).apply {
            isFocusable = true; isFocusableInTouchMode = !mobileMode; isClickable = true; contentDescription = target.label
            tag = "nav:${target.key}"
        }
        val line = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        if (!top) {
            line.addView(NavigationIconView(this, target.key, muted), margin(19, 19, right = 12))
            line.setPadding(dp(11), 0, 0, 0)
        } else line.gravity = Gravity.CENTER
        val label = text(target.label, if (top) 12 else 12, muted)
        line.addView(label, LinearLayout.LayoutParams(-2, -2))
        frame.addView(line, FrameLayout.LayoutParams(-1, -1))
        val indicator = View(this).apply { tag = "indicator"; background = rounded(accent, 2) }
        frame.addView(indicator, if (top) FrameLayout.LayoutParams(dp(31), dp(2), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            else FrameLayout.LayoutParams(dp(3), dp(29), Gravity.START or Gravity.CENTER_VERTICAL))
        fun paint(focused: Boolean) {
            val selected = destination == target.key
            val color = if (selected || focused) ink else muted
            label.setTextColor(color); label.typeface = Typeface.create("sans-serif", if (selected) Typeface.BOLD else Typeface.NORMAL)
            for (index in 0 until line.childCount) (line.getChildAt(index) as? NavigationIconView)?.tint = color
            indicator.visibility = if (selected) View.VISIBLE else View.INVISIBLE
            if (selected && theme == ThemeSpec.EDITORIAL) indicator.background = rounded(activePalette.secondaryAccent, 2)
            frame.background = rounded(if (focused || (!top && selected) || (theme == ThemeSpec.DASHBOARD && selected)) activePalette.navSelected else Color.TRANSPARENT, if (theme == ThemeSpec.DASHBOARD) 24 else 7)
            frame.foreground = if (focused) FocusRingDrawable(accent, dp(if (theme == ThemeSpec.DASHBOARD) 24 else 7).toFloat(), true, dp(1).toFloat()) else null
        }
        frame.setOnFocusChangeListener { _, focused -> paint(focused) }
        frame.setOnClickListener {
            if (target.key == "search" || target.key == "nowplaying") target.screen()
            else { destination = target.key; backStack.clear(); current = target.screen; current(); refreshNavigation() }
        }
        navigationViews[target.key] = frame
        paint(false)
        return frame
    }

    /** True when this screen is on the headset's own display instead of the panel display of Cameo's window. */
    private fun outsideTheRoom(): Boolean {
        val shown = if (android.os.Build.VERSION.SDK_INT >= 30) display?.displayId else @Suppress("DEPRECATION") windowManager.defaultDisplay.displayId
        return shown == null || shown == android.view.Display.DEFAULT_DISPLAY
    }

    /** visionOS's back button at the window's top leading corner, shown whenever there is a page to go back to. */
    private fun visionBackButton() {
        val point = resources.displayMetrics.widthPixels / 1280f
        val side = (44f * point).roundToInt()
        val back = CameoSpatial.backButton(this, point) { @Suppress("DEPRECATION") onBackPressed() }
        shellRoot.addView(back, FrameLayout.LayoutParams(side, side, Gravity.TOP or Gravity.START).apply {
            leftMargin = (24f * point).roundToInt(); topMargin = (24f * point).roundToInt()
        })
        fun follow() {
            val wanted = if (backStack.isNotEmpty() || automaticStart != null) View.VISIBLE else View.GONE
            if (back.visibility != wanted) back.visibility = wanted
            if (wanted == View.VISIBLE && shellRoot.getChildAt(shellRoot.childCount - 1) !== back) back.bringToFront()
        }
        shellRoot.viewTreeObserver.addOnGlobalLayoutListener { follow() }
        follow()
    }

    private fun refreshNavigation() {
        // Rebuilding a nav cell's state does not steal focus from remote navigation.
        navigationViews.values.forEach { view -> view.onFocusChangeListener?.onFocusChange(view, view.hasFocus()) }
    }

    private fun shellObstruction(): android.graphics.Rect? {
        val area = android.graphics.Rect()
        val mini = miniFrame
        if (mini?.isShown == true) mini.getGlobalVisibleRect(area)
        if (mobileMode && MobileCameoTheme.from(theme).design.isGlass) {
            val bar = shellRoot.findViewWithTag<View>("mobile:bottom-nav")
            val navArea = android.graphics.Rect()
            if (bar?.isShown == true && bar.getGlobalVisibleRect(navArea)) area.union(navArea)
        }
        return area.takeUnless { it.isEmpty }
    }

    private fun updateBadge() {
        val provider = ProviderHub.SPECS.first { it.id == playbackPreferences.providerId }
        val box = !publicPreview && try { providers.connected(provider.id) } catch (_: Exception) { false }
        val tracked = !publicPreview && try { trakt.connected() } catch (_: Exception) { false }
        val value = android.text.SpannableString("●  ${provider.label}    ●  Trakt")
        value.setSpan(android.text.style.ForegroundColorSpan(if (box) activePalette.success else muted), 0, 1, 0)
        val secondDot = value.toString().indexOf('●', 1)
        value.setSpan(android.text.style.ForegroundColorSpan(if (tracked) activePalette.success else muted), secondDot, secondDot + 1, 0)
        badge.text = value
        badge.contentDescription = "${provider.label} ${if (box) "linked" else "not linked"}. Trakt ${if (tracked) "linked" else "not linked"}."
    }
    private fun navigate(screen: () -> Unit) = navigate(null, screen)

    private fun navigate(titleOrigin: String?, screen: () -> Unit) {
        val focus = if (cameoTv) pendingFocus ?: tvCategoryEntryFocus ?: focusController.capture() else focusController.capture()
        val snapshot = NavigationSnapshot(current, focus, destination, browseShelfOffsets(),
            restoreTvBrowse = restoreTvBrowse)
        backStack.addLast(if (titleOrigin == null) snapshot else snapshot.copy(titleOrigin = titleOrigin))
        if (mobileCategoryVisible) mobileCategorySnapshots[destination] = snapshot
        pendingFocus = null; pendingShelfOffsets = emptyMap(); current = screen; screen()
        animatePage()
    }

    private fun openPreparedTitle(source: ImageView, screen: () -> Unit) {
        val origin = source.getTag(R.id.cameo_artwork_origin) as? String
        val handoff = if (origin == null) null else captureTitleHandoff(source)
        val poster = if (handoff != null) (source.drawable as? BitmapDrawable)?.bitmap else null
        navigate(origin?.takeIf { handoff != null }, screen)
        if (handoff != null) {
            val hero = shellRoot.findViewById<ImageView>(R.id.cameo_detail_artwork)
            if (hero == null) {
                handoff.cancel()
                return
            }
            if (hero.drawable == null) poster?.let(hero::setImageBitmap)
            titleHandoff = handoff
            if (mobileMode) {
                pendingPhoneDirection = null
                presentTitleHandoff = { handoff.presentDestination() }
            }
            handoff.startTowards { hero }
            focusAfterRender(generation)
        }
    }

    private fun openMediaTitle(item: MediaItemData, source: ImageView) =
        openCatalogTitle(source, item.title, { catalog.details(item) }) { details(item, prepared = it) }

    private fun openAnimeTitle(title: AnimeTitle, source: ImageView, state: CameoGlassDetailState = CameoGlassDetailState()) =
        openCatalogTitle(source, title.title, { anime.details(title) }) { animeDetails(title, state, prepared = it) }

    /** On the phone, the first page of each Anime choice as last read, by choice and search words, with its time. */
    private val phoneAnimeFirst = HashMap<String, Pair<Long, AnimePage>>()

    /** A page of the Anime catalog; on the phone a show stands once for its seasons, and a first page is kept. */
    private fun readAnimePage(type: String, query: String, offset: Int, phone: Boolean): AnimePage {
        val page = (if (query.isBlank()) anime.popular(type, offset) else anime.search(query, type, offset))
            .let { if (phone && type != "movie") groupAnime(type, it) else it }
        if (phone && offset == 0) synchronized(phoneAnimeFirst) {
            phoneAnimeFirst["$type|$query"] = android.os.SystemClock.elapsedRealtime() to page
        }
        return page
    }

    /** The first page of an Anime choice, if it was read in the last ten minutes. */
    private fun readyAnimePage(type: String, query: String): AnimePage? = synchronized(phoneAnimeFirst) {
        phoneAnimeFirst["$type|$query"]?.takeIf { android.os.SystemClock.elapsedRealtime() - it.first in 0..animePageKeepMillis }?.second
    }

    /** While one Anime choice is looked at, the other two are read, so either opens at once. */
    private fun readAnimeAhead(shown: String) {
        listOf("series", "movie", "special").filter { it != shown && readyAnimePage(it, "") == null }.forEach { other ->
            worker.execute { runCatching { readAnimePage(other, "", 0, phone = true) } }
        }
    }

    /**
     * On the phone a show is one poster: the titles of a page of Series or Specials stand as the show they belong
     * to, each show once, where its first title stood. Films keep their own posters.
     */
    private fun groupAnime(type: String, page: AnimePage): AnimePage {
        if (type == "movie" || page.items.isEmpty()) return page
        val shows = anime.shows(page.items)
        val grouped = LinkedHashMap<String, AnimeTitle>()
        for (item in page.items) {
            val show = shows[item.kitsuId] ?: item
            grouped.putIfAbsent(show.kitsuId, show)
        }
        return page.copy(items = grouped.values.toList())
    }

    /** What the phone's Anime grid says under a poster: a show is a series; on Specials it stands for its extras. */
    private fun animeShowCaption(title: AnimeTitle, tab: String): String = when {
        tab == "special" && title.category == "series" -> "Specials & OVAs"
        title.category == "series" -> listOf(if (title.subtype.equals("ONA", true)) "Online series" else "Series", title.year)
            .filter(String::isNotBlank).joinToString(" · ")
        else -> listOf(animeFormat(title), title.year).filter(String::isNotBlank).joinToString(" · ")
    }

    /**
     * What a season is called on its show's page: the first is "Season 1"; a later one is its own title without
     * the show's name, as "Season 2" or "The Final Season"; one named otherwise keeps its whole title.
     */
    private fun animeSeasonName(seasons: List<AnimeTitle>, entry: AnimeTitle): String {
        val first = seasons.firstOrNull() ?: return entry.title
        if (seasons.size < 2) return entry.title
        if (entry.kitsuId == first.kitsuId) return "Season 1"
        val stem = first.title.trim()
        val name = entry.title.trim()
        if (!name.startsWith(stem, ignoreCase = true) || name.length == stem.length) return name
        if (name[stem.length].isLetterOrDigit() && stem.last().isLetterOrDigit()) return name
        return name.substring(stem.length).trimStart(' ', ':', '-', '\u2013', '\u2014', '\u00B7', ',').ifBlank { name }
    }

    private fun <T : Any> openCatalogTitle(
        source: ImageView,
        title: String,
        readDetails: () -> T,
        showDetails: (Result<T>?) -> Unit,
    ) {
        if (publicPreview) {
            navigate { showDetails(null) }
            return
        }
        if (pendingTitleOpen?.source === source) return
        clearTitleOpen()
        val host = shellRoot
        val id = generation
        val phone = if (mobileMode) MobileCameoTheme.from(theme) else null
        val status = text("Opening $title…", 13, ink).apply {
            tag = if (phone == null) "cameo-tv:title-opening" else "mobile:title-opening"
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(14), 0)
            background = if (phone?.design?.isGlass == true) CameoGlassChrome(this@MainActivity, phone.design).frostedSurface(18)
                else rounded(panel, 18)
            maxWidth = dp(360)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val reveal = Runnable {
            host.addView(status, FrameLayout.LayoutParams(-2, dp(38), Gravity.START or Gravity.BOTTOM).apply {
                marginStart = dp(if (phone == null) theme.layout.contentInsetDp else 16)
                marginEnd = marginStart
                val clearance = if (phone == null) dp(24) else dp(phone.bottomClearanceDp(this@MainActivity) + 10)
                val miniClearance = if (phone == null) 0 else miniFrame?.takeIf { it.isShown }?.let {
                    ((it.layoutParams as? FrameLayout.LayoutParams)?.bottomMargin ?: 0) + it.height + dp(8)
                } ?: 0
                bottomMargin = maxOf(clearance, miniClearance)
            })
        }
        val attachment = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) {
                if (pendingTitleOpen?.source === view) clearTitleOpen()
            }
        }
        val request = PendingTitleOpen(source, host, status, reveal, attachment)
        pendingTitleOpen = request
        source.addOnAttachStateChangeListener(attachment)
        host.postDelayed(reveal, 180L)
        request.work = worker.submit {
            val result = try { Result.success(readDetails()) } catch (error: Exception) { Result.failure(error) }
            runOnUiThread {
                if (pendingTitleOpen !== request) return@runOnUiThread
                clearTitleOpen(interrupt = false)
                if (id != generation || !source.isAttachedToWindow || isFinishing || isDestroyed) return@runOnUiThread
                if (phone != null && !source.getGlobalVisibleRect(android.graphics.Rect())) return@runOnUiThread
                if (result.isSuccess) openPreparedTitle(source) { showDetails(result) }
                else navigate { showDetails(result) }
            }
        }
    }

    private fun clearTitleOpen(interrupt: Boolean = true): Boolean {
        val request = pendingTitleOpen ?: return false
        pendingTitleOpen = null
        request.source.removeOnAttachStateChangeListener(request.attachment)
        request.host.removeCallbacks(request.reveal)
        request.host.removeView(request.status)
        if (interrupt) request.work?.cancel(true)
        return true
    }

    private fun captureTitleHandoff(source: ImageView, returning: Boolean = false): CameoTitleHandoff? {
        if (publicPreview) return null
        if (mobileMode) {
            if (glassPlaybackTheme() == null) return null
            val tag = if (returning) MobileCameoRenderer.ARTWORK_TRANSITION_FRONT else MobileCameoRenderer.ARTWORK_TRANSITION_BACK
            val plane = shellRoot.findViewWithTag<View>(tag) ?: return null
            return CameoTitleHandoff.capture(shellRoot, source, artworkPlane = plane)
        }
        if (!theme.isCameoTv) return null
        val header = (scroller.layoutParams as? FrameLayout.LayoutParams)?.topMargin ?: 0
        val plane = shellRoot.findViewWithTag<View>(CameoTvRenderer.ARTWORK_TRANSITION_FRONT) ?: return null
        return CameoTitleHandoff.capture(shellRoot, source, topInset = header, artworkPlane = plane)
    }

    private fun findTitleArtwork(view: View, origin: String): ImageView? {
        if (view.visibility != View.VISIBLE) return null
        if (view is ImageView && view.getTag(R.id.cameo_artwork_origin) == origin) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            findTitleArtwork(view.getChildAt(index), origin)?.let { return it }
        }
        return null
    }

    private fun animatePage(returning: Boolean = false) {
        if (mobileMode) {
            if (!publicPreview) pendingPhoneDirection = if (returning) -1 else 1
            focusAfterRender(generation)
        } else if (!publicPreview) {
            val presentation = tvPagePresentation
            if (presentation == null) CameoMotion.navigate(body)
            else {
                presentation.direction = if (returning) -1 else 1
                focusAfterRender(generation)
            }
        }
    }

    private fun browseShelfOffsets(): Map<String, Int> = buildMap {
        forEachBrowseShelf { key, view -> if (view.scrollX != 0) put(key, view.scrollX) }
    }

    private fun forEachBrowseShelf(action: (String, HorizontalScrollView) -> Unit) {
        if (!mobileMode) {
            if (isHome && theme.isCameoTv) {
                fun visit(view: View) {
                    val key = view.tag as? String
                    if (view is HorizontalScrollView && key?.startsWith("cameo-tv:shelf:") == true) action(key, view)
                    if (view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index))
                }
                visit(body)
            }
            return
        }
        var section: String? = null
        for (i in 0 until body.childCount) {
            val view = body.getChildAt(i)
            val tag = (view.tag as? String)?.takeIf { it.startsWith("mobile:section:") }
            if (tag != null) section = tag
            else {
                if (view is HorizontalScrollView) section?.let { action(it, view) }
                section = null
            }
        }
    }

    private fun restoreBrowseShelves() {
        val offsets = pendingShelfOffsets
        if (offsets.isEmpty()) return
        pendingShelfOffsets = emptyMap()
        forEachBrowseShelf { key, shelf -> offsets[key]?.let { shelf.scrollTo(it, 0) } }
    }

    private fun queueMobileRead(id: Int) {
        if (mobileMode && id == generation) pendingMobileReads++
    }

    private fun finishMobileRead(id: Int) {
        if (mobileMode && id == generation) {
            pendingMobileReads = (pendingMobileReads - 1).coerceAtLeast(0)
            focusAfterRender(id)
        }
    }

    private fun focusAfterRender(id: Int) {
        if (mobileMode) {
            schedulePhonePresentation(id)
            return
        }
        if (presentTvPageWhenReady(id)) return
        body.post {
            if (id == generation && !isDestroyed && !presentTvPageWhenReady(id)) restoreTvPageFocus()
        }
    }

    private fun restoreTvPageFocus() {
        val presentation = tvPagePresentation
        val waitingForTarget = presentation?.let { it.waitingForContent || it.waitingForRelatedFocus } == true
        if (waitingForTarget && (presentation?.direction != null || pendingShelfOffsets.isNotEmpty())) return
        restoreBrowseShelves()
        val tabFocus = tvCategoryEntryFocus
        if (tabFocus != null && navigationViews[destination]?.hasFocus() == true) {
            if (!waitingForTarget && scroller.scrollY != tabFocus.scrollY) scroller.scrollTo(0, tabFocus.scrollY)
            return
        }
        val restore = pendingFocus
        if (restore != null) {
            restore.key?.let { mountedTvGrid?.materializeKey(it) }
            if (focusController.restore(restore) || (!waitingForTarget && focusController.restore(null))) {
                pendingFocus = null
                wantsContentFocus = false
            }
        } else if (!waitingForTarget && wantsContentFocus && !focusController.hasVisibleLeafFocus()) {
            if (focusController.restore(null)) wantsContentFocus = false
        }
    }

    private fun presentTvPageWhenReady(id: Int): Boolean {
        val presentation = tvPagePresentation ?: return false
        if (id != generation || presentation.waitingForContent ||
            (presentation.direction == null && pendingShelfOffsets.isEmpty())) return false
        if (presentation.scheduled) return true
        val target = body
        if (!target.isAttachedToWindow || !target.isShown) return false
        presentation.scheduled = true
        // Read completion and layout may occur in the same frame. Start on that
        // frame so the final content never flashes at full opacity before moving.
        androidx.core.view.OneShotPreDrawListener.add(target) {
            presentation.scheduled = false
            if (id == generation && presentation === tvPagePresentation && target === body && !isFinishing && !isDestroyed) {
                restoreTvPageFocus()
                val direction = presentation.direction
                presentation.direction = null
                if (direction != null && titleHandoff?.presentDestination() != true) {
                    if (tvSettingsStage) CameoMotion.slideTvList(target, direction) else CameoMotion.navigateTv(target, direction)
                    if (heroBackdrop.isShown) CameoMotion.revealPane(heroBackdrop)
                }
            }
        }
        target.invalidate()
        return true
    }

    private fun schedulePhonePresentation(id: Int) {
        if (id != generation || isDestroyed || pendingMobileReads != 0 || scheduledPhonePresentation == id) return
        val renderedBody = body
        scheduledPhonePresentation = id
        fun present() {
            if (scheduledPhonePresentation == id) scheduledPhonePresentation = -1
            if (id != generation || body !== renderedBody || isDestroyed || pendingMobileReads != 0) return
            val restore = pendingFocus
            pendingFocus = null
            restoreBrowseShelves()
            if (body.findFocus() is EditText) wantsContentFocus = false
            else if (body.isInTouchMode) {
                restore?.let { scroller.scrollTo(0, it.scrollY) }
                wantsContentFocus = false
            } else if (restore != null) {
                if (!focusController.restore(restore)) scroller.scrollTo(0, restore.scrollY)
                wantsContentFocus = false
            } else if (wantsContentFocus && !focusController.hasVisibleLeafFocus()) {
                if (focusController.restore(null)) wantsContentFocus = false
            }
            val presentArtwork = presentTitleHandoff
            presentTitleHandoff = null
            presentArtwork?.invoke()
            pendingPhoneDirection?.let { CameoMotion.navigate(body, it) }
            pendingPhoneDirection = null
        }
        renderedBody.post {
            if (id != generation || body !== renderedBody || isDestroyed || !renderedBody.isLayoutRequested || !renderedBody.isShown) {
                present()
            } else {
                renderedBody.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        renderedBody.viewTreeObserver.removeOnPreDrawListener(this)
                        present()
                        return true
                    }
                })
            }
        }
    }
    private fun page(title: String, subtitle: String = "", homeCategory: Boolean = false): Int {
        captureTvLocation()
        tvLocationGeneration = -1
        tvLocationTitles = null; tvLocationAnimeTitles = null; tvLocationNextOffset = null; tvLocationSearch = null
        clearTitleOpen()
        generation++; resolvingGeneration = null; isHome = false; wantsContentFocus = true
        restoreTvBrowse = null
        tvSettingsStage = false
        tvLibrarySidebar = null
        updateTvCatalogViewport = null
        mountedTvGrid = null
        activeTvSearch = null
        tvSearchOverlay?.also { tvSearchOverlay = null; it.dismiss() }
        tvCategoryEntryFocus = null
        updateMountedHomeAnime = null
        mobileCategoryVisible = mobileMode && homeCategory
        pendingMobileReads = 0; scheduledPhonePresentation = -1
        pendingPhoneDirection = if (mobileMode && generation > 1 && !publicPreview) 1 else null
        tvPagePresentation = if (!mobileMode && theme.isCameoTv && !publicPreview) TvPagePresentation() else null
        titleHandoff?.cancel(); titleHandoff = null; presentTitleHandoff = null
        if (mobileMode || tvPagePresentation != null) {
            body.animate().cancel()
            body.alpha = 1f
            body.translationX = 0f
            body.translationY = 0f
        }
        if (tvPagePresentation != null) {
            heroBackdrop.animate().cancel()
            heroBackdrop.alpha = 1f
        }
        mobilePageInsets(mobileCategoryVisible)
        // A pinned "working" chip belongs to the page that was left.
        if (mobileMode && ::shellRoot.isInitialized) {
            for (index in shellRoot.childCount - 1 downTo 0) if (shellRoot.getChildAt(index).tag == "mobile:busy") shellRoot.removeViewAt(index)
        }
        continueOptions.clear()
        if (!mobileMode && theme.conceptProfile != null) ConceptShellRenderer.applyContentInsets(scroller, theme, home = false)
        focusController.reset(); body.removeAllViews(); if (!slidingKeepsPicture) heroBackdrop.visibility = View.GONE
        // Home hides the shade under the tab bar (its picture runs under the bar); every other page has it.
        if (!slidingKeepsPicture && ::shellRoot.isInitialized && !CameoSpatial.active) shellRoot.findViewWithTag<View>("cameo-tv:header-shade")?.visibility = View.VISIBLE
        if (CameoSpatial.active) CameoSpatial.select(destination)
        heroBackdrop.findViewById<View>(R.id.cameo_detail_artwork)?.id = View.NO_ID
        val top = when {
            mobileMode -> 16
            // Under the kit's 157 point tab bar band a page's title stands 14 points down, as the kit's rows set
            // their titles; an untitled page (the Library) starts level with its list.
            CameoSpatial.active -> 0
            cameoTv -> if (title.isBlank()) 28 else 35
            theme.layout.navigation == NavigationPlacement.LEFT_RAIL -> 63
            else -> 15
        }
        // The glass phone designs follow Apple's iOS 27 kit: its page margin, and its large title under the toolbar.
        val phoneKit = phoneKitScreen()
        val side = if (phoneKit != null) dp(phoneKit.margin) else if (mobileMode) dp(16) else 0
        val kitHeader = phoneKit != null && CameoPremiereLayout.forScreen(this, MobileCameoTheme.from(theme)) == null
        body.setPadding(side, if (kitHeader) 0 else dp(top), side + if (phoneKit != null) dp(phoneKit.endClearance) else 0,
            contentBottomPadding())
        scroller.scrollTo(0, 0); if (!slidingKeepsPicture) heroBackdrop.translationY = 0f
        if (kitHeader && ::shellRoot.isInitialized) shellRoot.findViewWithTag<TextView>("mobile:toolbar-title")?.let { it.text = title; it.alpha = 0f }
        if (title.isNotBlank()) body.addView(
            if (phoneKit != null) CameoPhoneKit.text(this, title, phoneKit.titleStyle, ink, emphasized = true).apply {
                if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
                if (kitHeader) tag = MobileCameoRenderer.LARGE_TITLE
            } else if (CameoSpatial.active) visionPageTitle(title) else text(title, if (cameoTv) 36 else 29, ink, true),
            margin(-1, -2, bottom = if (cameoTv) 12 else if (phoneKit != null && subtitle.isBlank()) 10 else if (phoneKit != null) 0 else 5).apply {
                // On the Quest the title stands beside the back button when there is a page to go back to.
                if (CameoSpatial.active && backStack.isNotEmpty()) marginStart = (60f * resources.displayMetrics.widthPixels / 1280f).roundToInt()
            })
        if (subtitle.isNotBlank()) body.addView(
            if (phoneKit != null) CameoPhoneKit.text(this, subtitle, CameoPhoneKit.SUBHEADLINE, CameoPhoneKit.LABEL_SECONDARY, weight = 500)
            else text(subtitle, if (cameoTv) 14 else 12, muted),
            margin(-1, -2, bottom = 18))
        val id = generation
        if (mobileMode) body.post { focusAfterRender(id) }
        return id
    }

    /** A page's title in Cameo's Quest window: the visionOS kit's window header, Bold 29 on a 44 point line. */
    private fun visionPageTitle(title: String) = TextView(this).apply {
        val point = resources.displayMetrics.widthPixels / 1280f
        text = title
        setTextColor(CameoTvKit.VISION_TEXT)
        typeface = CameoTvPlayerChrome.typeface(this@MainActivity, 700)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(29f * point))
        minHeight = (44f * point).roundToInt()
        gravity = Gravity.CENTER_VERTICAL
        includeFontPadding = false
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

    /** The iOS 27 kit's measures for this screen, when the phone design in use is laid out to them. */
    private fun phoneKitScreen(): CameoPhoneKit.Screen? {
        if (!mobileMode) return null
        val phone = MobileCameoTheme.from(theme)
        return if (phone.design.isGlass) CameoPhoneKit.screen(this) else null
    }

    private fun home() = if (kidsActive) kidsHome() else showHome(null)

    private fun showHome(restored: Pair<List<MediaItemData>, List<MediaItemData>>?) {
        current = { home() }
        destination = "home"; refreshNavigation()
        val id = page("", homeCategory = true); isHome = true; body.setPadding(0, 0, 0, contentBottomPadding())
        rememberTvLocation(CameoTvLocation("home"))
        val recent = if (publicPreview) emptyList() else history.continueWatching()
        // tvOS reopens straight onto Home: the last lists are drawn at once and the catalog is asked again behind them.
        val snapshot = if (restored == null && cameoTv && !publicPreview && !homeSnapshotUsed) CameoHomeSnapshot.read(this) else null
        homeSnapshotUsed = true
        if (snapshot != null) refreshHomeSnapshot(id, snapshot)
        // The snapshot is handed over once Cameo's first frame (the shell) is on screen, so that frame is not held up.
        val snapshotLists = snapshot?.let { it.movies to it.series }
        readBrowsePage(id, restored, if (snapshotLists != null) ({ firstFrameShown.await(2, java.util.concurrent.TimeUnit.SECONDS); snapshotLists }) else ({
            (catalog.popular("movie") to catalog.popular("series")).also { (movies, series) ->
                if (cameoTv && !publicPreview) CameoHomeSnapshot.save(this, movies, series)
            }
        }), ::showHome) { (movies, series) ->
            if (theme.conceptProfile != null) {
                val revision = if ((theme == ThemeSpec.STUDIO || mobileMode || theme.isCameoTv) && !publicPreview && originalViewingProfile)
                    runCatching { if (trakt.connected()) trakt.accountRevision() else "" }.getOrDefault("") else ""
                if (studioNextRevision != revision) {
                    studioNextRevision = revision; studioNextEpisodes = emptyList(); studioNextLoadedAt = 0
                }
                renderConceptHome(movies, series, recent, studioNextEpisodes)
                if (restored == null && revision.isNotBlank() && System.currentTimeMillis() - studioNextLoadedAt > 300_000) {
                    loadStudioNext(id, revision, movies, series, recent)
                }
                return@readBrowsePage
            }
            if (theme == ThemeSpec.DASHBOARD) {
                dashboard(recent, movies, series)
            } else {
                val featured = movies.firstOrNull() ?: series.firstOrNull()
                featured?.let { hero(it) }
                if (recent.isNotEmpty()) {
                    resumeRow(recent)
                } else {
                    mediaRow(if (theme == ThemeSpec.EDITORIAL || theme == ThemeSpec.CINEMA) "Discover" else "Popular movies", movies)
                }
                mediaRow(if (recent.isNotEmpty()) "Discover" else "Popular TV shows", if (recent.isNotEmpty()) movies else series)
                if (recent.isNotEmpty()) mediaRow("Popular TV shows", series)
            }
            homeCredit()
        }
    }

    private val prefetchWork: java.util.concurrent.ExecutorService = cameoQuietPool(1) { task ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); task.run() }, "cameo-prefetch")
            .apply { isDaemon = true }
    }
    private val prefetched = object : LinkedHashMap<String, Long>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 120
    }
    private var prefetchArt: ImageView? = null
    private var pendingPrefetch: Runnable? = null

    /**
     * tvOS title pages open already filled: once a poster has held focus for a moment, its details and backdrop
     * are fetched quietly (details land in the catalog's disk cache, the picture in the artwork cache), so opening
     * it skips the wait. Nothing is fetched while the remote is still moving.
     */
    private fun schedulePrefetch(focused: View?) {
        pendingPrefetch?.let(window.decorView::removeCallbacks)
        pendingPrefetch = null
        if (publicPreview || focused == null || !::shellRoot.isInitialized) return
        val origin = generateSequence(focused) { it.parent as? View }.take(4).firstNotNullOfOrNull { view ->
            (view.getTag(R.id.cameo_artwork_origin) as? String) ?: (view.findViewWithTag<View>("cameo-tv:card-art")
                ?.getTag(R.id.cameo_artwork_origin) as? String)
        } ?: return
        val parts = origin.split(':')
        val at = parts.indexOfFirst { it.matches(Regex("tt[0-9]{5,12}")) }
        if (at <= 0) return
        val imdbId = parts[at]
        val type = parts[at - 1].takeIf { it == "movie" || it == "series" } ?: return
        val key = "$type:$imdbId"
        if (synchronized(prefetched) { prefetched[key]?.let { System.currentTimeMillis() - it < 30 * 60_000L } } == true) return
        val task = Runnable {
            pendingPrefetch = null
            if (!focused.hasFocus() && !focused.isFocused || isDestroyed || !resumed) return@Runnable
            synchronized(prefetched) { prefetched[key] = System.currentTimeMillis() }
            val page = generation
            prefetchWork.execute {
                val details = runCatching { catalog.details(MediaItemData(imdbId, type, "")) }.getOrNull() ?: return@execute
                val address = details.background.ifBlank { details.poster }
                if (!address.startsWith("https://")) return@execute
                runOnUiThread {
                    if (isDestroyed || page != generation) return@runOnUiThread
                    // The title page asks for its backdrop at screen width under this id, so the cache key matches.
                    val holder = prefetchArt ?: ImageView(this).apply { id = R.id.cameo_detail_artwork }.also { prefetchArt = it }
                    image(holder, address)
                }
            }
        }
        pendingPrefetch = task
        window.decorView.postDelayed(task, 650L)
    }

    private val heroTrailers = object : LinkedHashMap<String, CameoTrailerPreview.Clip?>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CameoTrailerPreview.Clip?>?) = size > 40
    }

    /** The official trailer for the Home hero, looked up once per title. */
    private fun findHeroTrailer(item: MediaItemData, reply: (String?) -> Unit) {
        val key = "${item.type}:${item.imdbId}"
        if (synchronized(heroTrailers) { heroTrailers.containsKey(key) }) { reply(synchronized(heroTrailers) { heroTrailers[key] }?.id); return }
        prefetchWork.execute {
            val clip = runCatching { CameoTrailerPreview.find(catalog.trailerIds(item)) }.getOrNull()
            synchronized(heroTrailers) { heroTrailers[key] = clip }
            runOnUiThread { if (!isDestroyed) reply(clip?.id) }
        }
    }

    private var homeShownOnce = false

    /** Opens once Cameo has drawn its first frame. */
    private val firstFrameShown = java.util.concurrent.CountDownLatch(1)

    /** The snapshot only serves the first Home after Cameo opens; later visits read the catalog as before. */
    private var homeSnapshotUsed = false

    /** Remote presses so far; a background refresh only redraws Home while the viewer has not started moving. */
    private var remoteKeyCount = 0L

    /** Asks the catalog for fresh Home lists behind a Home drawn from the snapshot, and keeps them for next time. */
    private fun refreshHomeSnapshot(id: Int, snapshot: CameoHomeSnapshot.Lists) {
        val keysAtStart = remoteKeyCount
        worker.execute {
            val fresh = runCatching { catalog.popular("movie") to catalog.popular("series") }.getOrNull() ?: return@execute
            CameoHomeSnapshot.save(this, fresh.first, fresh.second)
            if (CameoHomeSnapshot.same(fresh.first, snapshot.movies) && CameoHomeSnapshot.same(fresh.second, snapshot.series)) return@execute
            runOnUiThread {
                if (id == generation && isHome && remoteKeyCount == keysAtStart && resumed && !isDestroyed && !isFinishing) {
                    pendingFocus = focusController.capture()
                    showHome(fresh)
                }
            }
        }
    }

    private fun renderConceptHome(movies: List<MediaItemData>, series: List<MediaItemData>, recent: List<PlaybackStore.Recent>, upNext: List<PlaybackIdentity>) {
        CameoStartTrace.mark("home rows")
        if (mobileMode) {
            MobileCameoRenderer(this, MobileCameoTheme.from(theme)).home(body, ConceptHomeData(movies, series, recent, upNext),
                ConceptHomeCallbacks({ view,address -> image(view,address) }, { item -> navigate { details(item) } },
                    { item ->
                        if (item.type == "movie" && item.imdbId.isNotBlank()) navigate { showSources(PlaybackIdentity(item.imdbId, item.type, item.title)) }
                        else navigate { details(item) }
                    }, ::resumeSaved,
                    { target -> navigate { catalogPage(if(target=="series") "series" else "movie") } },
                    { view,saved -> bindContinueOptions(view,saved.key,saved.identity,saved.title){resumeSaved(saved)} },
                    { identity -> navigate { showSources(identity) } },
                    openArtwork = ::openMediaTitle)) { item ->
                    library.setWatchlist(item, true); toast("Added to your library")
                }
            body.setPadding(body.paddingLeft, body.paddingTop, body.paddingRight, contentBottomPadding())
            return
        }
        if (theme.isCameoTv) {
            val renderer = CameoTvRenderer(this, theme)
            // Only Home's first showing after launch builds its lower rows a frame late, and never when focus returns into them.
            renderer.deferBelowFold = !homeShownOnce && pendingFocus?.key?.startsWith("cameo-tv:curated-poster:") != true
            homeShownOnce = true
            renderer.home(body, heroBackdrop, backdropArt,
                ConceptHomeData(movies, series, recent, upNext, anime = tvHomeAnime.orEmpty(),
                    watchlist = if (publicPreview || kidsActive) emptyList() else runCatching {
                        library.watchlist().filter { it.identity?.catalogNamespace.isNullOrBlank() }.mapNotNull { it.media }
                            .filter { it.imdbId.matches(Regex("tt[0-9]{5,12}")) && it.type in setOf("movie", "series") }
                    }.getOrDefault(emptyList())),
                ConceptHomeCallbacks(::image, { item -> navigate { details(item) } },
                    { item ->
                        if (item.type == "movie") navigate { showSources(PlaybackIdentity(item.imdbId, item.type, item.title)) }
                        else navigate { details(item) }
                    }, ::resumeSaved,
                    { target -> navigate { when (target) {
                        "anime" -> animePage()
                        "series", "shows" -> catalogPage("series")
                        else -> catalogPage("movie")
                    } } },
                    { view, saved -> bindContinueOptions(view, saved.key, saved.identity, saved.title) { resumeSaved(saved) } },
                    { identity -> navigate { showSources(identity) } },
                    openArtwork = ::openMediaTitle,
                    openAnimeArtwork = ::openAnimeTitle,
                    bindMediaOptions = ::bindMediaCardOptions,
                    bindAnimeOptions = ::bindAnimeCardOptions,
                    heroTrailer = ::findHeroTrailer.takeUnless { publicPreview || kidsActive },
                )) { item -> library.setWatchlist(item, true); toast("Added to your library") }
            updateMountedHomeAnime = { titles -> renderer.updateHomeAnime(body, titles) }
            if (tvHomeAnime == null && pendingFocus?.key?.startsWith("cameo-tv:anime:") == true)
                tvPagePresentation?.waitingForRelatedFocus = true
            loadTvHomeAnime()
            focusAfterRender(generation)
            return
        }
        ConceptHomeRenderer(this, theme).render(body, heroBackdrop, backdropArt,
            ConceptHomeData(movies, series, recent, upNext), ConceptHomeCallbacks(
                loadImage = { view, address -> image(view, address) },
                details = { item -> navigate { details(item) } },
                play = { item ->
                    if (item.type == "movie") navigate { showSources(PlaybackIdentity(item.imdbId, item.type, item.title)) }
                    else navigate { details(item) }
                },
                resume = { saved -> resumeSaved(saved) },
                episode = { identity -> navigate { showSources(identity) } },
                browse = { target -> navigate {
                    when (target) {
                        "movie", "movies" -> catalogPage("movie")
                        "series", "shows" -> catalogPage("series")
                        "anime" -> animePage()
                        else -> cloud("torrents")
                    }
                } },
                bindContinue = { view, saved -> bindContinueOptions(view, saved.key, saved.identity, saved.title) { resumeSaved(saved) } }
            ))
        focusAfterRender(generation)
    }

    private fun loadStudioNext(id: Int, revision: String, movies: List<MediaItemData>, series: List<MediaItemData>, recent: List<PlaybackStore.Recent>) {
        worker.execute {
            try {
                if (!trakt.connected() || trakt.accountRevision() != revision) return@execute
                val episodes = trakt.nextEpisodes(expectedRevision = revision)
                if (!trakt.connected() || trakt.accountRevision() != revision) return@execute
                runOnUiThread {
                    if (id != generation || !isHome || !(theme == ThemeSpec.STUDIO || mobileMode || theme.isCameoTv) || isFinishing || isDestroyed ||
                        !trakt.connected() || trakt.accountRevision() != revision) return@runOnUiThread
                    studioNextEpisodes = episodes; studioNextLoadedAt = System.currentTimeMillis()
                    if (episodes.isEmpty()) return@runOnUiThread
                    val focused = body.findFocus()
                    if (focused != null) {
                        val rect = android.graphics.Rect(0, 0, focused.width, focused.height)
                        body.offsetDescendantRectToMyCoords(focused, rect)
                        // Do not replace the episode column while someone is navigating within it.
                        if (theme == ThemeSpec.STUDIO && rect.left >= dp(680) && rect.top < dp(345)) return@runOnUiThread
                        pendingFocus = focusController.capture()
                    }
                    if (mobileMode) {
                        pendingFocus = focusController.capture()
                    }
                    if (mobileMode || theme.isCameoTv) {
                        pendingShelfOffsets = pendingShelfOffsets.ifEmpty { browseShelfOffsets() }
                    }
                    continueOptions.clear()
                    renderConceptHome(movies, series, recent, episodes)
                    focusAfterRender(id)
                }
            } catch (_: Exception) {
                // Optional Up Next never blocks catalog, local resume, or playback.
                runOnUiThread { if (studioNextRevision == revision) studioNextLoadedAt = System.currentTimeMillis() }
            }
        }
    }

    private fun loadTvHomeAnime() {
        if (!::anime.isInitialized || tvHomeAnime != null || tvHomeAnimeLoading) return
        tvHomeAnimeLoading = true
        worker.execute {
            val titles = runCatching { anime.popular("series").items.take(15) }.getOrNull()
            runOnUiThread {
                tvHomeAnimeLoading = false
                if (titles != null && !isDestroyed && !isFinishing) {
                    tvHomeAnime = titles
                    updateMountedHomeAnime?.invoke(titles)
                }
                if (cameoTv && isHome && !isDestroyed && !isFinishing) {
                    tvPagePresentation?.waitingForRelatedFocus = false
                    focusAfterRender(generation)
                }
            }
        }
    }

    private fun hero(item: MediaItemData, showAction: Boolean = true) {
        if (mobileMode) {
            val art = ImageView(this).apply { scaleType=ImageView.ScaleType.CENTER_CROP; contentDescription=item.title }
            image(art,item.background.ifBlank { item.poster }); body.addView(art,margin(-1,195,bottom=12))
            body.addView(text(item.title,27,ink,true),margin(-1,-2,bottom=8))
            body.addView(text(listOf(item.year,item.runtime,item.genres.firstOrNull().orEmpty()).filter(String::isNotBlank).joinToString(" · "),14,muted),margin(-1,-2,bottom=10))
            return
        }
        if (!showAction && cameoTv) {
            CameoTvRenderer(this, theme).titleHero(body, item, ::image)
            return
        }
        val layout = theme.layout
        val split = layout.hero == HeroComposition.SPLIT
        val framed = layout.hero == HeroComposition.FRAMED
        val full = layout.hero == HeroComposition.FULL_BLEED || layout.hero == HeroComposition.RESUME_GRID
        val height = if (!showAction) 262 else layout.heroHeightDp
        val frame = FrameLayout(this).apply { clipChildren = false; tag = "featured-hero" }
        val art = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val address = item.background.ifBlank { item.poster }
        if (full) {
            heroBackdrop.layoutParams.height = dp(height + layout.headerHeightDp + 22) + body.paddingTop
            heroBackdrop.requestLayout()
            heroBackdrop.visibility = View.VISIBLE
            image(backdropArt, address)
        } else {
            val artFrame = FrameLayout(this).apply { background = rounded(panel, layout.cornerRadiusDp); clipToOutline = true }
            artFrame.addView(art, FrameLayout.LayoutParams(-1, -1)); image(art, address)
            if (!split) artFrame.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.BLACK, withAlpha(Color.BLACK, 130), Color.TRANSPARENT)) }, FrameLayout.LayoutParams(-1, -1))
            frame.addView(artFrame, FrameLayout.LayoutParams(if (split) dp(577) else -1, -1, Gravity.END))
            if (framed) frame.foreground = rounded(Color.TRANSPARENT, 8, accent)
        }
        val copy = column()
        val copyWidth = when {
            split -> 311
            theme == ThemeSpec.CINEMA -> 330
            else -> 410
        }
        val title = text(item.title.uppercase(), layout.titleSizeSp, ink, theme == ThemeSpec.NEON).apply {
            typeface = if (theme.isConcept) ConceptUi(this@MainActivity, theme).font(400,
                serif = theme == ThemeSpec.PREMIERE)
                else Typeface.create(layout.titleTypeface, if (theme == ThemeSpec.NEON) Typeface.BOLD else Typeface.NORMAL)
            letterSpacing = layout.titleLetterSpacing
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            if (theme != ThemeSpec.CINEMA) {
                val measured = paint.measureText(text.toString()) + (text.length - 1).coerceAtLeast(0) * letterSpacing * textSize
                val ratio = (dp(copyWidth).toFloat() / measured.coerceAtLeast(1f)).coerceIn(0.58f, 1f)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, textSize * ratio)
            } else if (item.title.length > 22) setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(36).toFloat())
        }
        if (split && showAction) copy.addView(text(greeting(), 16, ink), margin(-1, -2, bottom = 6))
        copy.addView(title, margin(-1, -2))
        copy.addView(text(listOf(item.year, item.genres.firstOrNull().orEmpty(), item.runtime).filter(String::isNotBlank).joinToString("  ·  "), 13, muted), margin(-1, -2, top = 5))
        val description = text(item.description, 13, muted).apply {
            maxLines = if (theme == ThemeSpec.CINEMA || theme == ThemeSpec.NEON) 2 else 3
            ellipsize = TextUtils.TruncateAt.END; setLineSpacing(dp(2).toFloat(), 1f)
        }
        if (item.description.isNotBlank()) copy.addView(description,
            margin(if (split) -1 else 345, -2, top = 10))
        val left = if (theme == ThemeSpec.CINEMATIC) 20 else if (framed) 25 else 0
        val copyTop = if (!showAction) 15 else when (theme) { ThemeSpec.CINEMATIC -> 90; ThemeSpec.EDITORIAL -> 15; ThemeSpec.NEON -> 21; else -> 8 }
        val actionBottom = if (theme == ThemeSpec.CINEMATIC) 20 else if (split) 10 else 16
        val availableCopy = dp(if (showAction) height - actionBottom - 38 - copyTop - 8 else height - copyTop - 10)
        repeat(10) {
            copy.measure(View.MeasureSpec.makeMeasureSpec(dp(copyWidth), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            if (copy.measuredHeight > availableCopy) {
                if (description.maxLines > 1) description.maxLines--
                else title.setTextSize(TypedValue.COMPLEX_UNIT_PX, (title.textSize * 0.9f).coerceAtLeast(dp(18).toFloat()))
            }
        }
        frame.addView(copy, FrameLayout.LayoutParams(dp(copyWidth), -2).apply {
            leftMargin = dp(left)
            topMargin = dp(copyTop)
        })
        if (showAction) {
            val actions = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            val saved = if (publicPreview) null else history.recent().firstOrNull { it.identity?.imdbId == item.imdbId && it.position < it.duration * 0.95 }
            actions.addView(primaryButton(if (saved != null) "▶  Resume" else "▶  Explore") {
                if (saved?.identity != null) navigate { showSources(saved.identity) } else navigate { details(item) }
            }, margin(160, 38, right = 17))
            if (!split && theme != ThemeSpec.CINEMA && theme != ThemeSpec.NEON) actions.addView(button("＋  Add to Library") {
                if (!originalViewingProfile) {
                    library.setWatchlist(item, true)
                    toast("Added to your watchlist")
                } else if (trakt.connected()) load(generation, { trakt.setWatchlist(PlaybackIdentity(item.imdbId, item.type, item.title), true) }) { toast("Added to your Trakt watchlist") }
                else { toast("Connect Trakt to save titles to your library"); navigate { traktPage() } }
            }.apply { background = rounded(withAlpha(panel, 90), 24) }, margin(159, 38))
            frame.addView(actions, FrameLayout.LayoutParams(dp(copyWidth), dp(38), Gravity.BOTTOM or Gravity.START).apply {
                leftMargin = dp(left); bottomMargin = dp(actionBottom)
            })
        }
        body.addView(frame, margin(-1, height, bottom = if (split) 10 else 0))
    }

    private fun greeting(): String = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
        in 5..11 -> "Good morning."; in 12..17 -> "Good afternoon."; else -> "Good evening."
    }

    private fun resumeRow(recent: List<PlaybackStore.Recent>) {
        section("Continue Watching")
        body.addView(text(if (mobileMode) "Touch and hold for title options" else "Hold Select or press Menu for title options", 10, muted),
            margin(-1, -2, bottom = 7))
        val row = horizontalRow()
        recent.take(12).forEach { saved ->
            val identity = saved.identity
            val item = MediaItemData(identity?.imdbId.orEmpty(), identity?.type ?: "movie", saved.title,
                background = identity?.imdbId?.let { "https://images.metahub.space/background/medium/$it/img" }.orEmpty())
            val remaining = "${((saved.duration - saved.position).coerceAtLeast(0) / 60000)}m left"
            val action: () -> Unit = {
                resumeSaved(saved)
            }
            if (theme == ThemeSpec.CINEMATIC) {
                val group = column()
                group.addView(tile(item, saved.position.toDouble() / saved.duration.coerceAtLeast(1)) { action() }.apply {
                    tag = "resume:${saved.key}"
                    bindContinueOptions(this, saved.key, saved.identity, saved.title, action)
                }, margin(-1, theme.layout.cardHeightDp))
                group.addView(text(remaining, 10, muted), margin(-1, -2, top = 4))
                row.addView(group, margin(cardWidth(), theme.layout.cardHeightDp + 20, right = theme.layout.cardGapDp))
            } else row.addView(tile(item, saved.position.toDouble() / saved.duration.coerceAtLeast(1), remaining) { action() }.apply {
                tag = "resume:${saved.key}"
                bindContinueOptions(this, saved.key, saved.identity, saved.title, action)
            }, margin(cardWidth(), if(mobileMode)215 else theme.layout.cardHeightDp, right = theme.layout.cardGapDp))
        }
    }

    /** Owned synthetic row only; no real history, service calls, or account values enter this fixture. */
    internal fun showContinueAuditFixture() {
        check(applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 && playbackAuditPreview)
        current = { showContinueAuditFixture() }
        page("Continue Watching audit", "Public synthetic title · hold Select or press Menu for options.")
        val key = "pov-public-continue-audit"
        if (!history.isHidden(key)) resumeRow(listOf(PlaybackStore.Recent(key, "Public Continue Watching audit", null, 60_000, 600_000)))
        else body.addView(text("Removed from Continue Watching", 18, ink), margin(-1, -2, top = 20))
    }

    private val newEpisodeChecks = HashMap<String, Pair<Long, List<dev.pov.tv.data.EpisodeData>>>()

    /** The Apple TV app's "New Episode" mark on a Continue Watching show, checked once per show every few hours. */
    private fun markNewEpisode(view: View, identity: PlaybackIdentity?) {
        val show = identity?.takeIf {
            it.type == "series" && it.catalogNamespace.isBlank() && it.imdbId.matches(Regex("tt[0-9]{5,12}")) && it.season > 0
        } ?: return
        val artwork = view.findViewWithTag<View>("cameo-tv:card-art")?.parent as? FrameLayout ?: return
        fun apply(episodes: List<dev.pov.tv.data.EpisodeData>) {
            if (!CameoNewEpisodes.hasNew(show.season, show.episode, episodes)) return
            if (artwork.findViewWithTag<View>("cameo-tv:new-episode") != null) return
            artwork.addView(TextView(this).apply {
                tag = "cameo-tv:new-episode"
                text = "NEW EPISODE"
                setTextColor(0xFF1C1C1E.toInt())
                // Sized for the Up Next lockup's picture (about 314 by 176).
                setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(dp(8).toFloat()))
                typeface = ConceptUi(this@MainActivity, theme).font(700)
                letterSpacing = .06f
                includeFontPadding = false
                setPadding(dp(6), dp(3), dp(6), dp(3))
                background = rounded(0xF2F5F5F7.toInt(), 6)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { topMargin = dp(7); leftMargin = dp(7) })
            view.contentDescription = "${view.contentDescription ?: show.title}, new episode"
        }
        val cached = synchronized(newEpisodeChecks) { newEpisodeChecks[show.imdbId] }
        if (cached != null && System.currentTimeMillis() - cached.first < 6 * 3_600_000L) { apply(cached.second); return }
        worker.execute {
            val episodes = runCatching { catalog.details(MediaItemData(show.imdbId, "series", show.title)).episodes }.getOrNull()
                ?: return@execute
            synchronized(newEpisodeChecks) { newEpisodeChecks[show.imdbId] = System.currentTimeMillis() to episodes }
            runOnUiThread { if (!isDestroyed && view.isAttachedToWindow) apply(episodes) }
        }
    }

    private fun continueChoice(choice: Int, key: String, identity: PlaybackIdentity?, resume: () -> Unit,
        artwork: ImageView?, titleItem: MediaItemData?, tile: View? = null) {
        when (choice) {
            0 -> resume()
            1 -> {
                val focus = focusController.capture()
                history.hideFromContinueWatching(key, identity)
                identity?.let { remoteProgress.remove(identityKey(it)) }
                // On the phone the poster leaves its row by itself; drawing the whole page again made it flash.
                if (mobileMode && tile != null && takeOffContinueRow(tile)) return
                pendingFocus = focus
                current()
                toast("Removed from Continue Watching on this device")
            }
            2 -> if (artwork != null && titleItem != null) openMediaTitle(titleItem, artwork)
        }
    }

    /**
     * On the phone a title taken off Continue Watching leaves its row as iOS does: it fades and shrinks, the posters
     * after it slide into its place, and the row and its heading fold away with the last poster. Nothing else on the
     * page is drawn again, so the screen does not flash. False when the poster is not on a row that is showing.
     */
    private fun takeOffContinueRow(tile: View): Boolean {
        val row = tile.parent as? LinearLayout ?: return false
        if (!tile.isAttachedToWindow || row.orientation != LinearLayout.HORIZONTAL) return false
        continueOptions.remove(tile)
        tile.setOnLongClickListener(null)
        tile.isClickable = false
        tile.isEnabled = false
        val ease = android.view.animation.DecelerateInterpolator(1.6f)
        tile.animate().alpha(0f).scaleX(.86f).scaleY(.86f).setDuration(CONTINUE_LEAVE_MS).setInterpolator(ease).withEndAction {
            val index = row.indexOfChild(tile)
            if (index < 0) return@withEndAction
            val margins = (tile.layoutParams as? ViewGroup.MarginLayoutParams)?.let { it.marginStart + it.marginEnd } ?: 0
            val gap = (tile.width + margins).toFloat() * if (row.layoutDirection == View.LAYOUT_DIRECTION_RTL) -1 else 1
            val after = (index + 1 until row.childCount).map(row::getChildAt)
            row.removeView(tile)
            after.forEach { poster ->
                poster.translationX = gap
                poster.animate().translationX(0f).setDuration(CONTINUE_CLOSE_MS).setInterpolator(ease).start()
            }
            if (row.childCount > 0) return@withEndAction
            // The last one went: the row and its heading fold away and what is below moves up.
            val shelf = row.parent as? View ?: return@withEndAction
            val page = shelf.parent as? ViewGroup ?: return@withEndAction
            val heading = page.getChildAt(page.indexOfChild(shelf) - 1)
                ?.takeIf { (it.tag as? String)?.startsWith("mobile:section:") == true }
            val parts = listOfNotNull(heading, shelf)
            val heights = parts.map { it.height }
            val margins0 = parts.map { (it.layoutParams as? ViewGroup.MarginLayoutParams)?.let { m -> m.topMargin to m.bottomMargin } ?: (0 to 0) }
            android.animation.ValueAnimator.ofFloat(1f, 0f).apply {
                duration = CONTINUE_CLOSE_MS
                interpolator = ease
                addUpdateListener { step ->
                    val left = step.animatedValue as Float
                    parts.forEachIndexed { at, part ->
                        part.alpha = left
                        part.layoutParams = part.layoutParams.apply {
                            height = (heights[at] * left).roundToInt()
                            (this as? ViewGroup.MarginLayoutParams)?.let { m ->
                                m.topMargin = (margins0[at].first * left).roundToInt()
                                m.bottomMargin = (margins0[at].second * left).roundToInt()
                            }
                        }
                    }
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) { parts.forEach(page::removeView) }
                })
                start()
            }
        }.start()
        return true
    }

    private fun bindContinueOptions(view: View, key: String, identity: PlaybackIdentity?, title: String, resume: () -> Unit) {
        val artwork = if (cameoTv) view.findViewWithTag<ImageView>("cameo-tv:card-art") else null
        val titleItem = identity?.takeIf {
            artwork != null && it.catalogNamespace.isBlank() && it.imdbId.matches(Regex("tt[0-9]+")) &&
                it.type in setOf("movie", "series")
        }?.let { MediaItemData(it.imdbId, it.type, it.title) }
        val labels = listOf("Resume", "Remove from Continue Watching") +
            listOfNotNull("Title details".takeIf { titleItem != null })
        val open = {
            currentContinueOptionsDialog?.dismiss()
            // tvOS opens a title's menu as a glass card beside the poster, like the other posters here.
            val anchor = if (cameoTv) android.graphics.Rect().takeIf { view.isAttachedToWindow && view.getGlobalVisibleRect(it) } else null
            val dialog = if (anchor != null) PlayerOptionSheet.create(this, title, "", labels.mapIndexed { index, label ->
                PlayerSheetChoice(label) { continueChoice(index, key, identity, resume, artwork, titleItem, view) }
            }, accent, theme.cameoDesign, cardAnchor = anchor).also { menu ->
                val page = generation
                menu.setOnDismissListener {
                    if (currentContinueOptionsDialog === menu) currentContinueOptionsDialog = null
                    view.post { if (generation == page && resumed && view.isAttachedToWindow && view.isShown && !launchingPlayer) view.requestFocus() }
                }
            } else choiceDialog(title, labels) { choice -> continueChoice(choice, key, identity, resume, artwork, titleItem, view) }.also { plain ->
                plain.setOnDismissListener { if (currentContinueOptionsDialog === plain) currentContinueOptionsDialog = null }
            }
            currentContinueOptionsDialog = dialog
            dialog.show()
        }
        continueOptions[view] = open
        view.setTag(R.id.cameo_play_action, CameoPlayAction(resume))
        if (cameoTv) markNewEpisode(view, identity)
        view.setOnLongClickListener { open(); true }
        val instruction = if (mobileMode) "Touch and hold for Resume or Remove from Continue Watching."
            else "Hold Select for Resume or Remove from Continue Watching."
        view.contentDescription = "${view.contentDescription?.toString().orEmpty()}. $instruction"
    }

    private fun dashboard(recent: List<PlaybackStore.Recent>, movies: List<MediaItemData>, series: List<MediaItemData>) {
        section(if (recent.isNotEmpty()) "Continue Watching" else "Discover")
        val rowTop = horizontalRow()
        val entries = if (recent.isNotEmpty()) recent.take(3).map { saved ->
            MediaItemData(saved.identity?.imdbId.orEmpty(), saved.identity?.type ?: "movie", saved.title,
                background = saved.identity?.imdbId?.let { "https://images.metahub.space/background/medium/$it/img" }.orEmpty()) to saved
        } else movies.take(3).map { it to null }
        val available = 960 - theme.layout.contentInsetDp * 2 - 13
        val firstWidth = (available * 0.37).toInt()
        val otherWidth = (available - firstWidth - 2 * theme.layout.cardGapDp) / 2
        entries.forEachIndexed { index, (item, saved) ->
            val action: () -> Unit = {
                if (saved != null) resumeSaved(saved) else navigate { details(item) }
            }
            val progress = saved?.let { it.position.toDouble() / it.duration.coerceAtLeast(1) }
            val caption = saved?.let { "${((it.duration - it.position).coerceAtLeast(0) / 60000)}m left" } ?: listOf(item.year, item.genres.firstOrNull().orEmpty()).filter(String::isNotBlank).joinToString(" · ")
            val frame = tile(item, progress, caption) { action() } as FrameLayout
            frame.tag = "dashboard:${saved?.key ?: item.imdbId}"
            saved?.let { bindContinueOptions(frame, it.key, it.identity, it.title, action) }
            if (index == 0) frame.addView(primaryButton(if (saved != null) "▶ Resume" else "▶ Explore", action).apply {
                saved?.let { bindContinueOptions(this, it.key, it.identity, it.title, action) }
            },
                FrameLayout.LayoutParams(dp(104), dp(31), Gravity.BOTTOM or Gravity.END).apply { rightMargin = dp(12); bottomMargin = dp(33) })
            rowTop.addView(frame, margin(if (index == 0) firstWidth else otherWidth, 185, right = theme.layout.cardGapDp))
        }
        val lower = LinearLayout(this)
        val next = column()
        val nextHeading = text("Discover Shows", 22, ink, true)
        next.addView(nextHeading, margin(-1, -2, top = 12, bottom = 9))
        val row = LinearLayout(this)
        series.take(3).forEach { item -> row.addView(tile(item, caption = "TV show") { navigate { details(item) } }, margin(204, 139, right = 8)) }
        next.addView(row)
        val request = generation
        if (!publicPreview && originalViewingProfile && trakt.connected()) worker.execute {
            val upcoming = try { trakt.nextEpisodes() } catch (_: Exception) { emptyList() }
            runOnUiThread {
                if (request == generation && upcoming.isNotEmpty() && !isDestroyed) {
                    nextHeading.text = "Up Next"; row.removeAllViews()
                    upcoming.take(3).forEach { identity ->
                        val item = MediaItemData(identity.imdbId, identity.type, identity.title)
                        row.addView(tile(item, caption = "S${identity.season} E${identity.episode}") { navigate { showSources(identity) } }, margin(204, 139, right = 8))
                    }
                }
            }
        }
        lower.addView(next, LinearLayout.LayoutParams(0, -2, 1f))
        val library = column().apply { setPadding(dp(17), 0, 0, 0) }
        library.addView(text("My Library", 22, ink, true), margin(-1, -2, top = 12, bottom = 9))
        library.addView(button("▤   Movies    ›") { navigate { catalogPage("movie") } }, margin(-1, 44, bottom = 6))
        library.addView(button("▣   Shows     ›") { navigate { catalogPage("series") } }, margin(-1, 44, bottom = 6))
        library.addView(button("☁   ${ProviderHub.SPECS.first { it.id == playbackPreferences.providerId }.label} Cloud  ›") { navigate { cloud("torrents") } }, margin(-1, 44))
        lower.addView(library, margin(247, -2)); body.addView(lower)
        body.addView(text("TorBox ${if (!publicPreview && store.has("torbox.token")) "connected" else "not linked"}     ·     Trakt ${if (!publicPreview && trakt.connected()) "connected" else "not linked"}", 12, muted).apply {
            background = rounded(panel, 9); setPadding(dp(20), dp(12), dp(20), dp(12))
        }, margin(-1, -2, top = 14))
    }

    private fun resumeSaved(saved: PlaybackStore.Recent) {
        if (saved.key.startsWith("edition:")) {
            val edition = CameoEditions(store).findByPlaybackKey(saved.key)
            if (edition == null) toast("This edition was removed. The original file is still in your library.")
            else playLibraryEntry(edition.file.copy(name = saved.title,
                identity = saved.identity.takeIf { edition.kind.isMainCut }), edition.playbackKey)
            return
        }
        if (saved.key.startsWith("provider:")) {
            val provider = saved.key.split(':').getOrNull(1)
            if (ProviderHub.SPECS.any { it.id == provider }) {
                navigate { providerCloud(provider!!) }
                toast("Choose the saved file in this library. Its resume position is retained.")
                return
            }
        }
        if (saved.key.startsWith("cloud:")) {
            val parts = saved.key.split(':')
            val folder = parts.getOrNull(2)?.toLongOrNull(); val file = parts.getOrNull(3)?.toLongOrNull()
            val kind = parts.getOrNull(1)
            if (parts.size == 5 && kind in setOf("torrents", "usenet", "webdl") && folder != null && file != null) {
                val revision = java.net.URLDecoder.decode(parts[4], "UTF-8")
                read(generation, { torbox.streamUrl(kind!!, folder, file, expectedRevision = revision) }) { url ->
                    if (torbox.accountRevision() == revision) play(url, saved.title, saved.identity, saved.key)
                }
                return
            }
            navigate { cloud("torrents") }
            toast("Choose this saved file from your current cloud account to continue.")
            return
        }
        saved.identity?.let { identity -> navigate { showSources(identity) } } ?: navigate { cloud("torrents") }
    }

    private fun returnToVideo() {
        if (launchingPlayer || !InAppPlaybackSession.hasActive()) return
        val player = InAppPlaybackSession.currentPlayer
        launchingPlayer = true
        InAppPlaybackSession.rememberPausedVideoForHandoff()
        InAppPlaybackSession.prepareVideoHandoff(miniPlayer, toFullscreen = true, onCancelled = { launchingPlayer = false }) {
            try {
                if (!resumed || isFinishing || isDestroyed || InAppPlaybackSession.currentPlayer !== player ||
                    !PlayerActivity.openCurrent(this)) launchingPlayer = false
            } catch (error: Exception) {
                launchingPlayer = false
                toast(uiErrorMessage(error))
            }
        }
    }

    private var tvPictureInPicture: CameoTvPictureInPicture? = null

    private fun pictureInPictureHeader() = (scroller.layoutParams as? FrameLayout.LayoutParams)?.topMargin ?: dp(CameoTvSafeArea.HEADER)

    private fun playbackOptions() {
        if (!InAppPlaybackSession.hasActive() || currentPlaybackOptionsDialog?.isShowing == true) return
        val opener = currentFocus
        val openedFromMini = miniFrame?.hasFocus() == true
        val design = glassPlaybackTheme()?.design ?: theme.cameoDesign.takeIf { !mobileMode && theme.isCameoTv }
        val title = InAppPlaybackSession.title
        val pip = tvPictureInPicture?.takeIf { openedFromMini }
        val dialog = if (design != null) {
            PlayerOptionSheet.create(this, "Now playing", title, listOfNotNull(
                PlayerSheetChoice("Return to video") { returnToVideo() },
                pip?.let { picture -> PlayerSheetChoice("Move Picture") { picture.moveToNextCorner(pictureInPictureHeader()) } },
                PlayerSheetChoice("Stop playback") { InAppPlaybackSession.stop() },
            ), accent, design)
        } else choiceDialog("Now playing · $title", listOf("Return to video", "Stop playback"),
            cancelLabel = "Keep browsing") { choice ->
            if (choice == 0) returnToVideo() else InAppPlaybackSession.stop()
        }
        currentPlaybackOptionsDialog = dialog
        dialog.setOnDismissListener {
            if (currentPlaybackOptionsDialog !== dialog) return@setOnDismissListener
            currentPlaybackOptionsDialog = null
            if (opener != null && (!mobileMode || !opener.isInTouchMode)) shellRoot.post {
                if (!resumed || isFinishing || launchingPlayer || currentPlaybackOptionsDialog != null) return@post
                if (opener.isAttachedToWindow && opener.isShown && opener.isEnabled && opener.requestFocus()) return@post
                if (openedFromMini) restoreFocusAfterMini()
            }
        }
        dialog.show()
        dialog.window?.decorView?.tag = "pov_mini_playback_options"
    }

    private fun updateMiniPlayer(revealCaption: Boolean = false) {
        val active = (!publicPreview || playbackAuditPreview) && InAppPlaybackSession.hasActive()
        updatePlaybackNavigation(active)
        if (!active) {
            if (miniFrame?.hasFocus() == true && !mobileMode) restoreFocusAfterMini()
            miniPlayer?.let(InAppPlaybackSession::detachPlayerView); miniFrame?.visibility = View.GONE
            currentPlaybackOptionsDialog?.dismiss()
            updateMiniContentPadding()
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            return
        }
        val exo = InAppPlaybackSession.currentPlayer
        if (exo?.playWhenReady == true && exo.playerError == null && exo.playbackState != androidx.media3.common.Player.STATE_ENDED)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val showCaption = revealCaption || miniFrame?.visibility != View.VISIBLE
        if (miniFrame == null && cameoTv) {
            // tvOS's picture in picture: the video in a rounded glass window in a corner, with a small caption.
            val pip = CameoTvPictureInPicture(this, theme)
            tvPictureInPicture = pip
            val frame = pip.frame.apply { tag = "return-to-video" }
            frame.setOnFocusChangeListener { _, focused ->
                if (focused) { pendingFocus = null; wantsContentFocus = false }
                pip.focus(focused)
            }
            // Select acts on the chosen control: back to the video, to another corner, or closed.
            frame.setOnClickListener {
                when (pip.chosen) {
                    CameoTvPictureInPicture.MOVE -> pip.moveToNextCorner(pictureInPictureHeader())
                    CameoTvPictureInPicture.CLOSE -> InAppPlaybackSession.stop()
                    else -> returnToVideo()
                }
            }
            frame.setOnLongClickListener { playbackOptions(); true }
            shellRoot.addView(frame, pip.layout(pictureInPictureHeader()))
            miniFrame = frame; miniPlayer = pip.video; miniLabel = pip.title
            miniFocus = MiniPlayerFocusRouter(body, frame, null)
            frame.post { focusController.revealCurrent() }
        }
        if (miniFrame == null) {
            val chrome = if (mobileMode) CameoGlassMiniPlayerChrome(this, MobileCameoTheme.from(theme))
                else CameoGlassMiniPlayerChrome(this, theme.cameoDesign)
            miniGlassChrome = chrome
            val frame = chrome.frame().apply {
                isFocusable = true; isFocusableInTouchMode = !mobileMode; isClickable = true
                tag = "return-to-video"
            }
            val video = PlayerView(this).apply {
                useController = false; setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                isFocusable = false; isFocusableInTouchMode = false
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            }
            val label = chrome.populate(frame, video, ::playbackOptions)
            frame.setOnFocusChangeListener { view, focused ->
                if (focused) { pendingFocus = null; wantsContentFocus = false }
                view.foreground = if (focused) chrome.focusOutline() else null
            }
            frame.setOnClickListener { returnToVideo() }
            frame.setOnLongClickListener { playbackOptions(); true }
            shellRoot.addView(frame, chrome.layout(miniNavigationVisible()))
            miniFrame = frame; miniPlayer = video; miniLabel = label
            if (!mobileMode) {
                miniFocus = MiniPlayerFocusRouter(body, frame, frame.findViewWithTag("cameo-tv:mini-player-options"))
                frame.post { focusController.revealCurrent() }
            }
            frame.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if (bottom - top != oldBottom - oldTop) frame.post {
                    if (miniFrame === frame) updateMiniContentPadding()
                }
            }
        }
        miniFrame?.visibility = View.VISIBLE
        val status = when {
            exo?.playerError != null -> "Playback stopped"
            exo?.playbackState == androidx.media3.common.Player.STATE_ENDED -> "Finished"
            exo?.isPlaying == true -> "Playing"
            exo?.playWhenReady == true && exo.playbackState == androidx.media3.common.Player.STATE_BUFFERING -> "Loading"
            else -> "Paused"
        }
        val title = InAppPlaybackSession.title.ifBlank { "Now playing" }
        (navigationViews["nowplaying"] as? CameoTvNowPlaying)?.update(title, status)
        miniLabel?.let { if (it.text != title) it.text = title }
        val description = "Return to video. $title. $status."
        miniFrame?.let { if (it.contentDescription != description) it.contentDescription = description }
        miniGlassChrome?.updateStatus(status)
        tvPictureInPicture?.update(title, status)
        if (showCaption) miniGlassChrome?.revealCaption()
        updateMiniContentPadding()
        miniPlayer?.let {
            InAppPlaybackSession.presentVideoHandoff(it, fullscreen = false)
            InAppPlaybackSession.attachPlayerView(it)
        }
    }

    private fun restoreFocusAfterMini() {
        if (miniFocus?.restoreContentFocus() != true) navigationViews[destination]?.requestFocus()
    }

    private fun updatePlaybackNavigation(active: Boolean) {
        val existing = navigationViews["nowplaying"]
        if(mobileMode) {
            (existing?.parent as? ViewGroup)?.removeView(existing)
            navigationViews.remove("nowplaying")
            return
        }
        if (active == (existing != null)) return
        if (!active) {
            val restoreFocus = existing?.hasFocus() == true
            (existing?.parent as? ViewGroup)?.removeView(existing)
            navigationViews.remove("nowplaying")
            if (existing is CameoTvNowPlaying) navigationViews["home"]?.let { it.nextFocusLeftId = it.id }
            if (restoreFocus) navigationViews[destination]?.requestFocus()
            return
        }
        // On the Quest the mini player at the window's corner is the way back to the video; tvOS's chip in the top
        // corner would sit on the back button.
        if (cameoTv && CameoSpatial.active) return
        if (cameoTv) {
            val first = navigationViews["home"] ?: return
            val card = CameoTvNowPlaying(this, theme, ::returnToVideo)
            navigationViews["nowplaying"] = card
            card.attachTo(shellRoot, first)
            return
        }
        val host = navigationViews["home"]?.parent as? LinearLayout ?: return
        val lastNavigation = (0 until host.childCount).lastOrNull {
            (host.getChildAt(it).tag as? String)?.startsWith("nav:") == true
        } ?: return
        val top = theme.layout.navigation == NavigationPlacement.TOP_BAR
        val cell = navigation(Destination("nowplaying", "Now playing") { returnToVideo() }, top)
        val params = if (top) LinearLayout.LayoutParams(0, dp(38), 1f) else margin(-1, 35, bottom = 4)
        host.addView(cell, lastNavigation + 1, params)
    }

    private fun miniNavigationVisible(): Boolean =
        mobileMode && shellRoot.findViewWithTag<View>("mobile:bottom-nav")?.visibility == View.VISIBLE

    private fun updateMiniPlayerPlacement() {
        val chrome = miniGlassChrome ?: return
        val frame = miniFrame ?: return
        val params = frame.layoutParams as FrameLayout.LayoutParams
        val wanted = chrome.layout(miniNavigationVisible())
        if (params.bottomMargin != wanted.bottomMargin || params.marginEnd != wanted.marginEnd) {
            params.bottomMargin = wanted.bottomMargin
            params.marginEnd = wanted.marginEnd
            frame.layoutParams = params
        }
        updateMiniContentPadding()
    }

    private fun updateMiniContentPadding() {
        val bottomPadding = contentBottomPadding()
        if (body.paddingBottom != bottomPadding) {
            body.setPadding(body.paddingLeft, body.paddingTop, body.paddingRight, bottomPadding)
        }
    }

    private fun contentBottomPadding(): Int {
        if ((publicPreview && !playbackAuditPreview) || !InAppPlaybackSession.hasActive()) return dp(24)
        val chrome = miniGlassChrome ?: return dp(24)
        val navPadding = if (miniNavigationVisible()) dp(MobileCameoTheme.from(theme).bottomClearanceDp(this)) else 0
        val scrollerMargin = (scroller.layoutParams as? FrameLayout.LayoutParams)?.bottomMargin ?: 0
        return dp(24) + (chrome.contentClearancePx(miniFrame) + navPadding -
            scroller.paddingBottom - scrollerMargin).coerceAtLeast(0)
    }

    private fun homeCredit() {
        body.addView(text("Standalone app made by Mark Mateo  ·  Based on POV by kodifitzwell", 10, muted), margin(-1, -2, top = 20, bottom = 6))
    }

    private fun animePage(type: String = "series", query: String = "", skip: Int = 0) = showAnimePage(type, query, skip, null)

    /** How long a read Anime page is shown again as it was: as long as the catalog itself keeps it. */
    private val animePageKeepMillis = 10 * 60 * 1000L

    private fun showAnimePage(type: String, query: String, skip: Int, restored: AnimePage?) {
        current = { animePage(type, query, skip) }
        destination = "anime"; refreshNavigation()
        val glass = glassCatalogRenderer()
        val id = page(if (query.isBlank()) "Anime" else "Anime · $query",
            if (glass == null && !cameoTv) "Discover anime series, films, and new worlds." else "", homeCategory = query.isBlank())
        rememberTvLocation(CameoTvLocation("anime", query = query, type = type, offset = skip))
        val types = listOf(
            Triple("series", "Series", "Series & seasons"),
            Triple("movie", "Movies", "Anime movies"),
            Triple("special", "Specials", "Specials & OVAs"),
        )
        if (glass != null) {
            glass.controls(body, types.map { (key, label, description) ->
                CameoGlassCatalogRenderer.Control(label, description, selected = type == key) { animePage(key) }
            })
            glass.controls(body, listOf(CameoGlassCatalogRenderer.Control("Search anime", icon = R.drawable.pov_ic_search) {
                searchAnime(type, query)
            }))
        } else {
            val search = button("Search anime") { searchAnime(type, query) }
            if (mobileMode) {
                val icon = getDrawable(R.drawable.pov_ic_search)?.mutate()?.apply {
                    setTintList(android.content.res.ColorStateList(
                        arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
                        intArrayOf(activePalette.buttonText, ink),
                    ))
                }
                search.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null)
                search.compoundDrawablePadding = dp(10)
                body.addView(search, margin(-1, -2, bottom = 8))
            }
            val tabs = if (mobileMode) LinearLayout(this).also { body.addView(it, margin(-1, -2)) } else horizontalRow()
            types.forEachIndexed { index, (key, label, description) ->
                val focusKey = "catalog:anime-type:$key"
                val selected = type == key
                val title = if (mobileMode || cameoTv) label else if (selected) "●  $description" else description
                val tab = button(title) {
                    if (!mobileMode) pendingFocus = TvFocusSnapshot(focusKey, 0)
                    animePage(key)
                }.apply {
                    tag = focusKey
                    isSelected = selected
                    contentDescription = description
                    if (mobileMode) {
                        gravity = Gravity.CENTER
                        setPaddingRelative(dp(6), dp(6), dp(6), dp(6))
                        maxLines = 2
                        background = rounded(if (selected) activePalette.navSelected else panel, 16,
                            if (selected) accent else Color.TRANSPARENT)
                        setOnFocusChangeListener { view, focused ->
                            view.foreground = if (focused) FocusRingDrawable(ink, dp(16).toFloat(), true, dp(1).toFloat()) else null
                        }
                    }
                }
                if (mobileMode) {
                    tabs.addView(tab, LinearLayout.LayoutParams(0, -2, 1f).apply {
                        if (index < types.lastIndex) marginEnd = dp(8)
                    })
                } else tabs.addView(tab, margin(if (cameoTv) 112 else 153, if (cameoTv) 44 else 40, right = 8))
            }
            if (!mobileMode) tabs.addView(search, margin(140, if (cameoTv) 44 else 38, right = 8))
            if (!mobileMode && pendingFocus?.key == "catalog:anime-type:$type") focusAfterRender(id)
        }
        val phoneAnime = glass != null && !cameoTv
        // A show stands once for all its seasons on the TV too, as on the phone; films keep their own posters.
        val grouping = (phoneAnime || cameoTv) && type != "movie"
        fun read(offset: Int): AnimePage = readAnimePage(type, query, offset, phoneAnime || cameoTv)
        // A choice already read opens with its posters in the same moment.
        val ready = if (restored == null && phoneAnime && skip == 0) readyAnimePage(type, query) else null
        readBrowsePage(id, restored ?: ready, { read(skip) },
            { showAnimePage(type, query, skip, it) }) { result ->
            if (cameoTv) {
                showContinuousTvAnime(id, type, query, skip, result)
                return@readBrowsePage
            }
            if (phoneAnime && query.isBlank() && skip == 0) readAnimeAhead(type)
            if (result.items.isEmpty()) body.addView(text("No anime found. Try a different title or category.", 14, muted), margin(-1, -2, top = 20))
            if (glass != null && result.items.isNotEmpty()) {
                fun adapt(page: AnimePage) = TvFeedPage(page.items, page.nextOffset.takeIf { page.hasMore })
                mountEndlessPhoneGrid(
                    id, glass, adapt(result),
                    key = { "anime:${it.kitsuId}" },
                    tile = { title ->
                        val media = MediaItemData("", title.type, title.title, title.year, title.poster, title.background, title.description, title.genres)
                        val caption = if (grouping) animeShowCaption(title, type)
                            else listOfNotNull(animeFormat(title), title.matchedAlias(query)).joinToString(" · ")
                        // On Specials a show stands for its extras: its page opens on them.
                        val extras = grouping && type == "special" && title.category == "series"
                        CameoGlassCatalogRenderer.Tile(media, "anime:${title.kitsuId}", caption) { poster ->
                            openAnimeTitle(title, poster, CameoGlassDetailState().apply {
                                if (extras) { section = CameoGlassDetailSection.RELATED; lead = "specials" }
                            })
                        }
                    },
                    fetch = { offset -> adapt(read(offset)) },
                    changed = { page ->
                        val saved = AnimePage(page.items, page.nextOffset != null, page.nextOffset ?: 0, result.previousOffset)
                        restoreTvBrowse = { showAnimePage(type, query, skip, saved) }
                    },
                )
            } else if (glass != null) {
                glass.grid(body, result.items.map { title ->
                    val media = MediaItemData("", title.type, title.title, title.year, title.poster, title.background, title.description, title.genres)
                    val caption = listOfNotNull(animeFormat(title), title.matchedAlias(query)).joinToString(" · ")
                    CameoGlassCatalogRenderer.Tile(media, "anime:${title.kitsuId}", caption) { poster ->
                        openAnimeTitle(title, poster)
                    }
                })
                val paging = buildList {
                    result.previousOffset?.let { previous -> add(CameoGlassCatalogRenderer.Control("Previous page") {
                        animePage(type, query, previous)
                    }) }
                    if (result.hasMore) add(CameoGlassCatalogRenderer.Control("More anime  ›") {
                        animePage(type, query, result.nextOffset)
                    })
                }
                if (paging.isNotEmpty()) glass.controls(body, paging)
            } else {
                run {
                    val count = if (mobileMode) mobileColumns() else (catalogContentWidth() / (cardWidth() + theme.layout.cardGapDp)).coerceAtLeast(1)
                    result.items.chunked(count).forEach { group ->
                        val row = LinearLayout(this); body.addView(row, margin(-1, -2, top = 14))
                        group.forEach { title ->
                            val media = MediaItemData("", title.type, title.title, title.year, title.poster, title.background, title.description, title.genres)
                            val key = "anime:${title.kitsuId}"
                            row.addView(detailTile(media, key, animeSearchCaption(title, query), { anime.details(title) }) {
                                animeDetails(title, prepared = it)
                            }.apply { tag = key },
                                margin(cardWidth(), if(mobileMode)215 else theme.layout.cardHeightDp, right = theme.layout.cardGapDp))
                        }
                    }
                }
                val paging = horizontalRow()
                result.previousOffset?.let { previous ->
                    paging.addView(button("Previous page") { animePage(type, query, previous) }, margin(150, 40, top = 16, right = 10))
                }
                if (result.hasMore) paging.addView(button("More anime  ›") { animePage(type, query, result.nextOffset) }, margin(150, 40, top = 16))
            }
            body.addView(text("Anime catalog: Kitsu. Episode lists and titles are confirmed before playback.", 10, muted), margin(-1, -2, top = 20))
        }
    }

    private fun searchAnime(type: String = "series", initialQuery: String = "") {
        if (mobileMode) {
            val filter = MobileSearchScope.ANIME.filters.firstOrNull { it.catalogType == type }
                ?: MobileSearchFilter.ALL
            val state = MobileSearchState(filter, initialQuery)
            navigate { mobileSearch(state, openKeyboard = true, scope = MobileSearchScope.ANIME) }
            return
        }
        if (theme.isCameoTv) {
            val format = if (type == "series") "all" else type
            val state = TvSearchState(TvSearchFilter.ANIME, initialQuery, format, animeOnly = true)
            showTvSearchOverlay(state, openKeyboard = false)
            return
        }
        val input = EditText(this).apply { hint = "Anime title"; setSingleLine() }
        CameoPanels.builder(this, theme).setTitle("Search anime").setView(input)
            .setPositiveButton("Search") { _, _ -> input.text.toString().trim().takeIf(String::isNotBlank)?.let { query -> navigate { animePage(type, query) } } }
            .setNegativeButton("Cancel", null).show()
    }

    private fun animeFormat(title: AnimeTitle): String = when (title.category) {
        "movie" -> "Anime movie"
        "special" -> if (title.subtype.equals("OVA", true)) "OVA / extra" else "Special / story chapter"
        else -> if (title.subtype.equals("ONA", true)) "Online series" else "Series / season"
    }

    private fun animeDetails(
        title: AnimeTitle,
        state: CameoGlassDetailState = CameoGlassDetailState(),
        prepared: Result<AnimeEpisodeCatalog>? = null,
    ) {
        current = { animeDetails(title, state) }
        val glass = glassPlaybackTheme()
        val id = page(title.title, animeFormat(title))
        rememberTvLocation(CameoTvLocation("title", title = PlaybackIdentity(title.kitsuId, title.type, title.title, catalogNamespace = "kitsu")))
        if (glass != null) prepareGlassDetailPage()
        val matchManually = { matchAnime(title) }
        body.addView(
            if (glass == null) button("Choose a matching title manually", matchManually)
            else playbackChoiceControl("Choose a matching title manually", matchManually),
            margin(if (glass == null) 280 else -1, if (glass == null) 40 else -2, bottom = 10),
        )
        readTitle(id, prepared, { anime.details(title) }) { result ->
            body.removeAllViews()
            if (glass != null) {
                glassAnimeDetails(result, glass, id, state)
                return@readTitle
            }
            val tvActions = cameoTv
            var episodes: LinearLayout? = null
            if (tvActions) {
                CameoTvRenderer(this, theme).titleHero(body, result.media, ::image, animeFormat(title))
                mediaActions(result.media, animeCatalog = result)
                if (title.type == "series" && result.groups.isNotEmpty()) episodes = column().also { section ->
                    body.addView(section)
                    animeEpisodePicker(result, section)
                } else if (title.type == "series") animeEpisodePicker(result)
                if (result.notice.isNotBlank()) body.addView(text(result.notice, 12, muted), margin(-1, -2, top = 8, bottom = 12))
            } else {
                hero(result.media, false)
                body.addView(text(animeFormat(title) + " · " + result.notice, 12, muted), margin(-1, -2, top = 9, bottom = 12))
            }
            val relatedHost = column(); body.addView(relatedHost, margin(-1, -2, bottom = 12))
            relatedHost.addView(text("Finding related seasons and films…", 12, muted))
            loadRelatedAnime(title, relatedHost, id, onRelated = { found ->
                // The show's other seasons join this one's as tabs, as a TV show's seasons are, in story order.
                val section = episodes ?: return@loadRelatedAnime
                val seasons = CameoTvAnimeFranchise.sections(found).firstOrNull { it.key == "seasons" }?.entries.orEmpty()
                if (seasons.size < 2 || seasons.none { it.kitsuId == title.kitsuId }) return@loadRelatedAnime
                val focused = section.findFocus()?.tag
                section.removeAllViews()
                tvAnimeShelf(result, section, seasons, settle = false)
                focused?.let { tag -> section.findViewWithTag<View>(tag)?.requestFocus() }
            })
            if (!tvActions) {
                mediaActions(result.media)
                if (title.type == "series") animeEpisodePicker(result)
                body.addView(button("Choose a matching title manually") { matchAnime(title) }, margin(280, 40, top = 15))
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun glassAnimeDetails(
        result: AnimeEpisodeCatalog, mobileTheme: MobileCameoTheme, id: Int, state: CameoGlassDetailState,
    ) {
        val title = result.anime
        val item = result.media
        body.setPadding(0, 0, 0, contentBottomPadding())

        val refresh = {
            pendingFocus = focusController.capture()
            animeDetails(title, state)
        }
        val renderer = CameoGlassDetailRenderer(this, mobileTheme)
        val options = column()
        mediaActions(item, options, glass = renderer)
        renderer.addOption(options, "Choose a matching title manually") { matchAnime(title) }

        var seasonMenu: ((AnimeSeasons) -> Unit)? = null
        val episodes = if (title.type == "series") column().also { section ->
            seasonMenu = animeEpisodeMenu(result, section, glass = true)
        } else null
        if (result.notice.isNotBlank() && (episodes == null || result.groups.isNotEmpty())) {
            (episodes ?: options).addView(text(result.notice, 12, muted), 0, margin(-1, -2, top = 8, bottom = 12))
        }
        val related = column()
        related.addView(text("Loading related anime…", 13, muted), margin(-1, -2, top = 8))
        val relatedInitiallyVisible = state.section == CameoGlassDetailSection.RELATED ||
            (episodes == null && state.section != CameoGlassDetailSection.OPTIONS)
        val postponeRestore = relatedInitiallyVisible && pendingFocus != null
        if (postponeRestore) queueMobileRead(id)
        loadRelatedAnime(title, related, id, glass = true, lead = state.lead, onReady = {
            if (postponeRestore) finishMobileRead(id)
        }, onRelated = { found ->
            // The show's seasons, in story order, join the episode menu; another season's episodes take this one's
            // place on the page.
            val list = CameoTvAnimeFranchise.sections(found).firstOrNull { it.key == "seasons" }?.entries.orEmpty()
            val section = episodes
            if (section != null && list.size > 1 && list.any { it.kitsuId == title.kitsuId }) {
                lateinit var seasons: AnimeSeasons
                seasons = AnimeSeasons(list) { season -> showAnimeSeason(season, seasons, section, id) }
                seasonMenu?.invoke(seasons)
            }
        })

        fun playableIdentity(): PlaybackIdentity? {
            if (item.type == "movie") return PlaybackIdentity(item.imdbId, item.type, item.title)
            val preferredSeason = selectedSeasons["anime:${title.kitsuId}"]
            return result.groups.sortedBy { it.season != preferredSeason }.asSequence()
                .flatMap { it.episodes.asSequence() }
                .firstOrNull { !EpisodePresentation.future(it.released) }?.identity
        }
        renderer.render(
            body, item, library.isWatchlisted(item), ::image, ::onBackPressed,
            { library.setWatchlist(item, !library.isWatchlisted(item)) },
            if (playableIdentity() == null) null else {
                { playableIdentity()?.let { identity -> navigate { showSources(identity) } }; Unit }
            },
            episodes, options,
            relatedSection = related,
            metadataItems = listOf(animeFormat(title), item.runtime.takeIf { item.type == "movie" }.orEmpty(), item.year),
            state = state,
            isSaved = { library.isWatchlisted(item) },
        )
    }

    private fun loadRelatedAnime(
        title: AnimeTitle, host: LinearLayout, id: Int, glass: Boolean = false, onReady: (() -> Unit)? = null,
        lead: String? = null, onRelated: ((AnimeRelated) -> Unit)? = null,
    ) {
        val restore = tvPagePresentation?.takeIf { id == generation && pendingFocus?.key?.startsWith("related:") == true }
        if (restore != null) restore.waitingForRelatedFocus = true
        fun ready() {
            if (restore != null) restore.waitingForRelatedFocus = false
            onReady?.invoke()
            focusAfterRender(id)
        }
        worker.execute {
            try {
                val related = anime.related(title)
                runOnUiThread {
                    if (id == generation && !isDestroyed) {
                        host.removeAllViews()
                        if (!glass && cameoTv) {
                            onRelated?.invoke(related)
                            renderTvAnimeRelations(title, related, host)
                            ready()
                            return@runOnUiThread
                        }
                        onRelated?.invoke(related)
                        if (glass && glassCatalogRenderer() != null) {
                            glassAnimeRelations(title, related, host, lead)
                            ready()
                            return@runOnUiThread
                        }
                        val row = if (glass) host else LinearLayout(this)
                        fun add(label: String, choices: List<AnimeTitle>, key: String) {
                            val caption = "$label (${choices.size})"
                            val open = {
                                if (choices.isEmpty()) toast("No catalog-linked $label are available")
                                else showRelatedAnimeChoices(label, choices, glass)
                            }
                            val control = if (glass) playbackChoiceControl(caption, open) else button(caption, open)
                            row.addView(control.apply { tag = "related:$key" },
                                if (glass) margin(-1, -2, bottom = 8) else margin(192, 40, right = 8))
                        }
                        add("Seasons & story parts", related.seasons, "seasons")
                        add("Anime movies", related.movies, "movies")
                        add("Specials & OVAs", related.specials, "specials")
                        if (!glass) host.addView(row)
                        if (related.otherSeries.isNotEmpty()) {
                            val caption = "Related spin-off series (${related.otherSeries.size})"
                            val open = { showRelatedAnimeChoices("Spin-off series", related.otherSeries, glass) }
                            val control = if (glass) playbackChoiceControl(caption, open) else button(caption, open)
                            host.addView(control, if (glass) margin(-1, -2, bottom = 8) else margin(280, 38, top = 7))
                        }
                        if (related.truncated) host.addView(text("More related entries may be available through Anime search.", 11, muted), margin(-1, -2, top = 6))
                        ready()
                    }
                }
            } catch (_: Exception) { runOnUiThread {
                if (id == generation && !isDestroyed) {
                    host.removeAllViews()
                    val retry = { loadRelatedAnime(title, host, id, glass, onReady, lead, onRelated) }
                    val caption = "Retry related seasons and movies"
                    val control = if (glass) playbackChoiceControl(caption, retry) else button(caption, retry)
                    host.addView(control, if (glass) margin(-1, -2) else margin(310, 40))
                    ready()
                }
            } }
        }
    }

    /**
     * The phone's Related tab: the show's titles as posters, grouped and in order — its seasons in story order, then
     * its specials and OVAs, films and spin-offs by release. [lead] puts one group first.
     */
    private fun glassAnimeRelations(title: AnimeTitle, related: AnimeRelated, host: LinearLayout, lead: String?) {
        val glass = requireNotNull(glassCatalogRenderer())
        val order = listOf("seasons", "specials", "movies", "spin-offs")
        val sections = CameoTvAnimeFranchise.sections(related)
            .sortedWith(compareBy({ it.key != lead }, { order.indexOf(it.key) }))
        val seasons = sections.firstOrNull { it.key == "seasons" }?.entries.orEmpty()
        if (sections.none { section -> section.entries.any { it.kitsuId != title.kitsuId } }) {
            host.addView(text("No other seasons, films or specials are listed for this anime.", 13, muted), margin(-1, -2, top = 8))
            return
        }
        val kit = phoneKitScreen() != null
        for (section in sections) {
            val label = when (section.key) {
                "seasons" -> "Seasons"
                "specials" -> "Specials & OVAs"
                "movies" -> "Movies"
                else -> "Spin-offs"
            }
            val heading = if (kit) CameoPhoneKit.text(this, label, CameoPhoneKit.TITLE3, activePalette.text, emphasized = true)
                else text(label, 18, ink, true)
            if (android.os.Build.VERSION.SDK_INT >= 28) heading.isAccessibilityHeading = true
            heading.tag = "related:${section.key}"
            host.addView(heading, margin(-1, -2, top = if (host.childCount == 0) 8 else 22))
            glass.grid(host, section.entries.map { choice ->
                val current = choice.kitsuId == title.kitsuId
                val name = if (section.key == "seasons") animeSeasonName(seasons, choice) else choice.title
                val caption = when {
                    current -> "You are here"
                    section.key == "seasons" -> choice.year
                    else -> listOf(animeFormat(choice), choice.year).filter(String::isNotBlank).joinToString(" · ")
                }
                val media = MediaItemData("", choice.type, name, choice.year, choice.poster, choice.background, choice.description, choice.genres)
                CameoGlassCatalogRenderer.Tile(media, "related:${section.key}:${choice.kitsuId}", caption) { poster ->
                    if (!current) openAnimeTitle(choice, poster)
                }
            })
        }
        if (related.truncated) host.addView(text("More related entries may be available through Anime search.", 11, muted), margin(-1, -2, top = 10))
    }

    /** Another season of the show takes the episode list's place on its page; the page itself stays. */
    private fun showAnimeSeason(season: AnimeTitle, seasons: AnimeSeasons, section: LinearLayout, id: Int) {
        section.removeAllViews()
        section.addView(text("Loading ${animeSeasonName(seasons.list, season)}…", 13, muted).apply { tag = "anime-season:loading" },
            margin(-1, -2, top = 12))
        worker.execute {
            val loaded = try { Result.success(anime.details(season)) } catch (error: Exception) { Result.failure(error) }
            runOnUiThread {
                if (id != generation || isDestroyed) return@runOnUiThread
                section.removeAllViews()
                loaded.fold(onSuccess = { animeEpisodeMenu(it, section, glass = true, seasons = seasons) }, onFailure = { error ->
                    section.addView(text(uiErrorMessage(error as? Exception ?: Exception(error)), 14, muted), margin(-1, -2, top = 12))
                    section.addView(playbackChoiceControl("Choose another season") {
                        choiceDialog("Seasons", seasons.list.map { listOf(animeSeasonName(seasons.list, it), it.year)
                            .filter(String::isNotBlank).joinToString(" · ") }) { index -> showAnimeSeason(seasons.list[index], seasons, section, id) }.show()
                    }.apply { tag = "anime-seasons:retry" }, margin(-1, -2, top = 12))
                })
            }
        }
    }

    private fun renderTvAnimeRelations(title: AnimeTitle, related: AnimeRelated, host: LinearLayout) {
        val sections = CameoTvAnimeFranchise.sections(related)
        if (sections.none { section -> section.entries.any { it.kitsuId != title.kitsuId } }) return
        // The kit's segmented control: each part of the franchise as its label with 40 points either side, so all
        // of them fit on the page; Select opens that part.
        val bar = CameoTvSegmentedBar(this, theme, activePalette)
        host.addView(bar.view, LinearLayout.LayoutParams(-2, dp(33)).apply { topMargin = dp(6); bottomMargin = dp(6) })
        bar.add("related:franchise", "Franchise", selected = false) { navigate { showTvAnimeFranchise(title, related) } }
        for ((key, label, choices) in sections) {
            if (choices.none { it.kitsuId != title.kitsuId }) continue
            val active = choices.indexOfFirst { it.kitsuId == title.kitsuId }.takeIf { it >= 0 }
            val entries = choices.map { choice ->
                val caption = listOf(animeFormat(choice), choice.year).filter(String::isNotBlank).joinToString(" · ")
                CameoTvAnimeChooser.Entry(choice.title, caption, choice.poster.ifBlank { choice.background })
            }
            bar.add("related:$key", label, selected = false) {}.apply {
                setOnClickListener { opener ->
                    CameoTvAnimeChooser(this@MainActivity, theme, ::image)
                        .show(label, entries, selected = active, returnFocus = opener) { index ->
                            if (choices[index].kitsuId != title.kitsuId) navigate { animeDetails(choices[index]) }
                        }
                }
            }
        }
    }

    private fun showTvAnimeFranchise(title: AnimeTitle, related: AnimeRelated) {
        current = { showTvAnimeFranchise(title, related) }
        val id = page("Franchise", title.title)
        playbackPickerBack()
        CameoTvAnimeFranchise(this, theme, ::image).render(body, title, related, ::animeFormat, ::bindAnimeCardOptions) { selected, artwork ->
            if (selected.kitsuId == title.kitsuId) onBackPressed() else openAnimeTitle(selected, artwork)
        }
        focusAfterRender(id)
    }

    private fun showRelatedAnimeChoices(label: String, choices: List<AnimeTitle>, glass: Boolean) {
        val select = { index: Int -> navigate { animeDetails(choices[index]) } }
        if (glass) {
            val names = choices.map { listOf(it.title, animeFormat(it), it.year).filter(String::isNotBlank).joinToString(" · ") }
            choiceDialog(label, names, onChoice = select).show()
        } else {
            CameoPanels.builder(this, theme).setTitle(label).setItems(choices.map { it.title }.toTypedArray()) { _, index ->
                select(index)
            }.setNegativeButton("Cancel", null).show()
        }
    }

    /** An anime entry's episodes as rows: its own numbers where they differ from the show's, and the date. */
    private fun animeEpisodeRows(result: AnimeEpisodeCatalog, group: AnimeEpisodeGroup): List<EpisodeRow> =
        group.episodes.map { choice ->
            val identity = choice.identity
            val entryNumber = if (choice.catalogEpisode != identity.episode) "Entry episode ${choice.catalogEpisode}" else ""
            val extra = buildList {
                if (entryNumber.isNotBlank()) add(entryNumber)
                choice.absoluteEpisode?.takeIf { result.anime.category == "series" && (it != identity.episode || entryNumber.isNotBlank()) }
                    ?.let { add("Overall episode $it") }
                if (choice.released.isNotBlank()) add(choice.released.take(10))
            }.joinToString(" · ")
            val label = if (entryNumber.isNotBlank() && EpisodePresentation.future(choice.released))
                "${choice.title} · $entryNumber" else choice.title
            EpisodeRow(identity, label, choice.released, extra, choice.thumbnail)
        }

    /** Another season's episodes, read once per visit; null when they could not be read. */
    private val animeSeasonCatalogs = object : LinkedHashMap<String, AnimeEpisodeCatalog>(8, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AnimeEpisodeCatalog>?) = size > 12
    }
    /** The season of its show an anime page last showed, when it was another entry's. */
    private val selectedAnimeEntries = mutableMapOf<String, String>()

    private fun loadAnimeSeasonRows(season: AnimeTitle, done: (List<EpisodeRow>?) -> Unit) {
        animeSeasonCatalogs[season.kitsuId]?.let { catalog -> done(catalog.groups.flatMap { animeEpisodeRows(catalog, it) }); return }
        val id = generation
        worker.execute {
            val loaded = try { anime.details(season) } catch (_: Exception) { null }
            runOnUiThread {
                if (id != generation || isDestroyed) return@runOnUiThread
                if (loaded != null) animeSeasonCatalogs[season.kitsuId] = loaded
                done(loaded?.groups?.flatMap { animeEpisodeRows(loaded, it) })
            }
        }
    }

    /**
     * An anime's episodes on the TV, as a TV show's are: every season of its show (in story order, once [seasons] are
     * known) as tabs over a sideways row of episode cards. This entry's own parts are tabs of their own; another
     * season's episodes are read when its tab is shown.
     */
    private fun tvAnimeShelf(result: AnimeEpisodeCatalog, container: LinearLayout, seasons: List<AnimeTitle>, settle: Boolean) {
        val key = "anime:${result.anime.kitsuId}"
        fun count(size: Int) = "$size ${if (size == 1) "episode" else "episodes"}"
        val story = seasons.takeIf { list -> list.size > 1 && list.any { it.kitsuId == result.anime.kitsuId } } ?: listOf(result.anime)
        val tabs = ArrayList<ShelfTab>()
        var initial = -1
        for (season in story) {
            val name = animeSeasonName(story, season)
            if (season.kitsuId == result.anime.kitsuId) {
                result.groups.forEach { group ->
                    val label = when {
                        story.size == 1 -> group.title
                        result.groups.size == 1 -> name
                        else -> "$name · ${group.title}"
                    }
                    if (selectedAnimeEntries[key] == null && selectedSeasons[key] == group.season) initial = tabs.size
                    tabs += ShelfTab(label, "$label, ${count(group.episodes.size)}", "anime-group:$key", "anime-season:$key:${group.season}",
                        shown = { selectedSeasons[key] = group.season; selectedAnimeEntries.remove(key) }) { done -> done(animeEpisodeRows(result, group)) }
                }
            } else {
                if (selectedAnimeEntries[key] == season.kitsuId) initial = tabs.size
                tabs += ShelfTab(name, listOf(name, season.year).filter(String::isNotBlank).joinToString(", "), "anime-group:$key",
                    "anime-entry:$key:${season.kitsuId}", shown = { selectedAnimeEntries[key] = season.kitsuId }) { done ->
                    loadAnimeSeasonRows(season, done)
                }
            }
        }
        if (initial < 0) initial = tabs.indexOfFirst { it.restTag.startsWith("anime-season:$key:") }.coerceAtLeast(0)
        tvEpisodeShelf(container, tabs, initial, settle)
    }

    private fun animeEpisodePicker(result: AnimeEpisodeCatalog, container: LinearLayout = body, glass: Boolean = false) {
        animeEpisodeMenu(result, container, glass)
    }

    /** The other seasons of the show an anime entry belongs to, in story order, and how one opens in its place. */
    private class AnimeSeasons(val list: List<AnimeTitle>, val open: (AnimeTitle) -> Unit)

    /**
     * An anime entry's episodes under a menu. On the phone the menu can also hold the show's other seasons, given
     * at once as [seasons] or later through the function this returns.
     */
    private fun animeEpisodeMenu(
        result: AnimeEpisodeCatalog, container: LinearLayout = body, glass: Boolean = false, seasons: AnimeSeasons? = null,
    ): ((AnimeSeasons) -> Unit)? {
        fun usable(found: AnimeSeasons?) = found?.takeIf { glass && it.list.size > 1 && it.list.any { season -> season.kitsuId == result.anime.kitsuId } }
        var show = usable(seasons)
        val key = "anime:${result.anime.kitsuId}"
        fun count(group: AnimeEpisodeGroup) = "${group.episodes.size} ${if (group.episodes.size == 1) "episode" else "episodes"}"
        fun selectedIndex(): Int = result.groups.indexOfFirst { it.season == selectedSeasons[key] }.coerceAtLeast(0)
        /** The phone's season menu: every season of the show, this one's own episode groups standing in its place. */
        fun seasonMenu(select: (Int) -> Unit) {
            val menu = show ?: return
            val labels = ArrayList<String>()
            val actions = ArrayList<() -> Unit>()
            var chosen: Int? = null
            for (season in menu.list) {
                val name = animeSeasonName(menu.list, season)
                if (season.kitsuId == result.anime.kitsuId && result.groups.isNotEmpty()) {
                    result.groups.forEachIndexed { index, group ->
                        if (index == selectedIndex()) chosen = labels.size
                        labels += listOfNotNull(name, group.title.takeIf { result.groups.size > 1 }, count(group)).joinToString(" · ")
                        actions += { select(index) }
                    }
                } else {
                    if (season.kitsuId == result.anime.kitsuId) chosen = labels.size
                    labels += listOf(name, season.year).filter(String::isNotBlank).joinToString(" · ")
                    actions += { if (season.kitsuId != result.anime.kitsuId) menu.open(season) }
                }
            }
            choiceDialog("Seasons", labels, selected = chosen) { actions[it]() }.show()
        }
        if (result.groups.isEmpty()) {
            val notice = if (glass) result.notice.ifBlank { "No verified episodes are available for this entry." }
                else "No verified episodes are available for this selected entry. A film has its own movie action; episode numbers are never substituted."
            if (!glass) {
                container.addView(text(notice, 14, muted), margin(-1, -2, top = 14))
                return null
            }
            // Without episodes of its own, this season still leads to the show's others.
            val other = playbackChoiceControl("") { seasonMenu {} }.apply { tag = "anime-seasons:$key" }
            container.addView(other, margin(-1, -2, top = 8, bottom = 4))
            container.addView(text(notice, 14, muted), margin(-1, -2, top = 10))
            container.addView(playbackChoiceControl("Choose a matching title manually") { matchAnime(result.anime) },
                margin(-1, -2, top = 12))
            fun paint() {
                val menu = show
                other.visibility = if (menu == null) View.GONE else View.VISIBLE
                if (menu != null) {
                    other.text = "${animeSeasonName(menu.list, result.anime)}  ▾"
                    other.contentDescription = "Choose a season. ${animeSeasonName(menu.list, result.anime)}"
                }
            }
            paint()
            return { found -> show = usable(found); paint() }
        }
        fun rows(group: AnimeEpisodeGroup): List<EpisodeRow> = animeEpisodeRows(result, group)
        fun renderRows(group: AnimeEpisodeGroup, destination: LinearLayout) = renderEpisodeRows(destination, rows(group), glass)
        if (!glass && cameoTv) {
            tvAnimeShelf(result, container, emptyList(), settle = true)
            return null
        }
        val selector = if (glass) playbackChoiceControl("") { } else button("") { }
        val host = column()
        fun groupLabel(group: AnimeEpisodeGroup): String = show?.let { menu ->
            listOfNotNull(animeSeasonName(menu.list, result.anime), group.title.takeIf { result.groups.size > 1 }, count(group)).joinToString(" · ")
        } ?: "${group.title} · ${count(group)}"
        fun paintSelector(group: AnimeEpisodeGroup) {
            selector.text = "${groupLabel(group)}  ▾"
            selector.contentDescription = if (glass) "Choose ${if (show != null) "a season" else "an episode group"}. ${groupLabel(group)}"
                else selector.text
            selector.tag = "anime-group:$key"
        }
        fun render(group: AnimeEpisodeGroup) {
            paintSelector(group)
            host.removeAllViews()
            if (!glass) host.addView(text("${result.anime.title} · ${group.title}", 17, ink, true),
                margin(-1, -2, top = 15, bottom = 9))
            renderRows(group, host)
            focusAfterRender(generation)
        }
        fun select(index: Int) {
            val group = result.groups[index]
            selectedSeasons[key] = group.season
            render(group)
            if (glass && !publicPreview) CameoMotion.revealPane(host)
        }
        selector.setOnClickListener {
            if (show != null) {
                seasonMenu(::select)
                return@setOnClickListener
            }
            val selected = selectedIndex()
            val labels = result.groups.map(::groupLabel)
            if (glass) {
                choiceDialog("Episodes in this entry", labels, selected = selected) { index ->
                    select(index)
                    if (!selector.isInTouchMode) selector.requestFocus()
                }.show()
            } else {
                CameoPanels.builder(this, theme).setTitle("Episodes in this entry").setSingleChoiceItems(labels.toTypedArray(), selected) { dialog, index ->
                    dialog.dismiss(); select(index); selector.requestFocus()
                }.setNegativeButton("Cancel", null).show()
            }
        }
        container.addView(selector, if (glass) margin(-1, -2, top = 8, bottom = 8) else margin(380, 42, top = 10))
        container.addView(host)
        render(result.groups[selectedIndex()])
        return if (glass) { found -> show = usable(found); paintSelector(result.groups[selectedIndex()]) } else null
    }

    private fun matchAnime(title: AnimeTitle) {
        val input = EditText(this).apply { setText(title.title); hint = "Title to search"; setSingleLine() }
        CameoPanels.builder(this, theme).setTitle("Find the correct ${if (title.type == "movie") "film" else "show"}")
            .setMessage("Choose the matching catalog title. For sequels and split seasons, check the show's season and episode list before playing.")
            .setView(input).setPositiveButton("Search") { _, _ ->
                val query = input.text.toString().trim()
                if (query.isNotBlank()) load(generation, { catalog.search(query, title.type) }) { matches ->
                    if (matches.isEmpty()) toast("No match found. Try the English or original title.")
                    else choiceDialog("Confirm the correct title", matches.map { "${it.title} · ${it.year}" }) { index ->
                        navigate { details(matches[index]) }
                    }.show()
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun appearance() {
        if (mobileMode) { mobileAppearance(); return }
        current = { appearance() }
        destination = "settings"; refreshNavigation()
        page("Appearance")
        CameoTvThemePickerRenderer(this, theme).render(body) { choice ->
            themePreferences.select(choice); theme = choice; destination = "home"; backStack.clear()
            current = { home() }; shell(); home()
            if (resumed) updateMiniPlayer()
            animatePage(); toast("${choice.displayName} theme applied")
        }
        focusAfterRender(generation)
    }

    private fun catalogPage(type: String, query: String = "", skip: Int = 0, genre: String = "") =
        showCatalogPage(type, query, skip, genre, null)

    private fun showCatalogPage(type: String, query: String, skip: Int, genre: String, restored: CatalogBrowseData?) {
        current = { catalogPage(type, query, skip, genre) }
        destination = type; refreshNavigation()
        val pagingKey = "$type:$genre"
        if (query.isBlank()) {
            if (restored != null) catalogOffsets[pagingKey] = ArrayDeque(restored.previousOffsets)
            else if (skip == 0) catalogOffsets[pagingKey]?.clear()
        }
        val previousOffsets = catalogOffsets[pagingKey]?.toList().orEmpty()
        val continuous = cameoTv && query.isBlank()
        val glass = glassCatalogRenderer()
        // On a phone the catalog goes on as it is scrolled; a search answers with one list.
        val endless = glass != null && query.isBlank()
        val subtitle = if (glass != null || cameoTv) "" else if (genre.isBlank() || query.isNotBlank())
            "Find something worth your evening." else "$genre · Find something worth your evening."
        val id = page(if (query.isBlank()) if (type == "movie") "Movies" else "TV shows" else "Results for “$query”",
            subtitle, homeCategory = query.isBlank())
        rememberTvLocation(CameoTvLocation(type, query = query, genre = genre, type = type, offset = skip))
        val searchLabel = "Search ${if (type == "movie") "movies" else "shows"}"
        val genreLabel = "Genre · ${genre.ifBlank { "All" }}"
        val genreFocusKey = "catalog:genre:$type"
        // tvOS's segmented bar shows the common genres; the rest sit behind its last segment.
        val barGenres = if (cameoTv && query.isBlank()) listOf("Action", "Comedy", "Drama", "Thriller", "Sci-Fi", "Animation") else emptyList()
        val chooseGenre = {
            val choices=listOf("All genres")+catalog.genres(type)
            choiceDialog("Choose a genre", choices, selected = if (genre.isBlank()) 0 else choices.indexOf(genre)) { index ->
                val chosen = if (index == 0) "" else choices[index]
                if (!mobileMode) pendingFocus = TvFocusSnapshot(when {
                    barGenres.isEmpty() -> genreFocusKey
                    chosen.isBlank() -> "$genreFocusKey:All"
                    chosen in barGenres -> "$genreFocusKey:$chosen"
                    else -> genreFocusKey
                }, 0)
                catalogPage(type, genre = chosen)
            }.show()
            Unit
        }
        val previousPage = { catalogPage(type, query, catalogOffsets[pagingKey]?.removeLastOrNull() ?: 0, genre) }
        if (glass != null) {
            glass.controls(body, buildList {
                add(CameoGlassCatalogRenderer.Control(searchLabel, icon = R.drawable.pov_ic_search) { search(type) })
                if (query.isBlank()) add(CameoGlassCatalogRenderer.Control(genreLabel, open = chooseGenre))
            })
            if (skip > 0 && !endless) glass.controls(body, listOf(CameoGlassCatalogRenderer.Control("Previous page", open = previousPage)))
        } else if (barGenres.isNotEmpty()) {
            val bar = CameoTvSegmentedBar(this, theme, activePalette)
            bar.add("catalog:search:$type", "Search", false, searchLabel, icon = R.drawable.pov_ic_search) { search(type) }
            fun choose(name: String) {
                pendingFocus = TvFocusSnapshot("$genreFocusKey:${name.ifBlank { "All" }}", 0)
                catalogPage(type, genre = name)
            }
            bar.add("$genreFocusKey:All", "All", genre.isBlank(), "All genres") { if (genre.isNotBlank()) choose("") }
            barGenres.forEach { name -> bar.add("$genreFocusKey:$name", name, genre == name) { if (genre != name) choose(name) } }
            val other = genre.takeIf { it.isNotBlank() && it !in barGenres }
            bar.add(genreFocusKey, other ?: "More Genres", other != null, "Choose another genre", action = chooseGenre)
            horizontalRow().addView(bar.view, margin(-2, 44))
            if (pendingFocus?.key?.startsWith(genreFocusKey) == true) focusAfterRender(id)
        } else {
            val actions = horizontalRow()
            actions.addView(button(searchLabel) { search(type) }, margin(170, 38, right = 8))
            if (query.isBlank()) {
                actions.addView(button(genreLabel, chooseGenre).apply {
                    if (!mobileMode) {
                        tag = genreFocusKey
                        isSelected = genre.isNotBlank()
                    }
                }, margin(180, 38, right = 8))
            }
            if (skip > 0 && !continuous) actions.addView(button("Previous page", previousPage), margin(140, 38))
            if (!mobileMode && pendingFocus?.key == genreFocusKey) focusAfterRender(id)
        }
        readBrowsePage(id, restored, {
            if (continuous || endless) {
                val result = catalog.popularPage(type, skip, genre)
                CatalogBrowseData(result.items, result.notice, previousOffsets, result.nextOffset)
            } else {
                val items = if (query.isBlank()) catalog.popular(type, skip, genre) else catalog.search(query, type)
                CatalogBrowseData(items, catalog.lastCacheRead?.notice, previousOffsets)
            }
        }, { showCatalogPage(type, query, skip, genre, it) }) { data ->
            if (cameoTv) {
                tvLocationTitles = { data.items }
                tvLocationNextOffset = { data.nextOffset }
            }
            if (continuous) {
                showContinuousTvCatalog(id, type, genre, data) { showCatalogPage(type, query, skip, genre, it) }
                return@readBrowsePage
            }
            if (endless && glass != null && data.items.isNotEmpty()) {
                mountEndlessPhoneGrid(
                    id, glass, TvFeedPage(data.items, data.nextOffset, data.notice),
                    key = { "media:${it.type}:${it.imdbId.ifBlank { it.title }}" },
                    tile = { item -> CameoGlassCatalogRenderer.Tile(item) { poster -> openMediaTitle(item, poster) } },
                    fetch = { offset -> catalog.popularPage(type, offset, genre).let { TvFeedPage(it.items, it.nextOffset, it.notice) } },
                    changed = { page ->
                        val saved = CatalogBrowseData(page.items, page.notice, emptyList(), page.nextOffset)
                        restoreTvBrowse = { showCatalogPage(type, query, skip, genre, saved) }
                    },
                )
                return@readBrowsePage
            }
            val (items, notice) = data
            if (glass == null || items.isEmpty()) mediaGrid(items)
            else glass.grid(body, items.map { item ->
                CameoGlassCatalogRenderer.Tile(item) { poster -> openMediaTitle(item, poster) }
            })
            notice?.takeIf { it.isNotBlank() }?.let { body.addView(text(it, 12, muted), margin(-1, -2, top = 10)) }
            if (query.isBlank() && items.isNotEmpty()) {
                val moreTitles = {
                    catalogOffsets.getOrPut(pagingKey) { ArrayDeque() }.addLast(skip)
                    catalogPage(type, skip = skip + items.size, genre = genre)
                }
                if (glass != null) glass.controls(body, listOf(CameoGlassCatalogRenderer.Control("More titles  ›", open = moreTitles)))
                else body.addView(button("More titles  ›", moreTitles), margin(180, 42, top = 20))
            }
        }
    }

    private fun showContinuousTvCatalog(
        id: Int,
        type: String,
        genre: String,
        initial: CatalogBrowseData,
        reopen: (CatalogBrowseData) -> Unit,
    ) = mountContinuousTvGrid(
        id = id, section = type, initial = TvFeedPage(initial.items, initial.nextOffset, initial.notice),
        key = { "media:${it.type}:${it.imdbId.ifBlank { it.title }}" },
        caption = { it.year },
        title = { it.title },
        year = { it.year },
        artwork = { catalogArtwork(it, CardFormat.POSTER) },
        open = ::openMediaTitle,
        bind = { slot, item -> bindMediaCardOptions(slot.view, item, slot::attachedArtwork) },
        fetch = { offset -> catalog.popularPage(type, offset, genre).let { TvFeedPage(it.items, it.nextOffset, it.notice) } },
        changed = { page ->
            val saved = CatalogBrowseData(page.items, page.notice, emptyList(), page.nextOffset)
            restoreTvBrowse = { reopen(saved) }
        },
        onMounted = { items, offset ->
            tvLocationTitles = items
            tvLocationNextOffset = offset
        },
    )

    private data class TvFeedPage<T>(val items: List<T>, val nextOffset: Int?, val notice: String? = null)

    private fun showContinuousTvAnime(id: Int, type: String, query: String, skip: Int, initial: AnimePage) {
        fun adapt(page: AnimePage) = TvFeedPage(page.items, page.nextOffset.takeIf { page.hasMore })
        mountContinuousTvGrid(
            id = id, section = "anime:$type", initial = adapt(initial),
            key = { "anime:${it.kitsuId}" }, caption = { animeSearchCaption(it, query) },
            title = { it.title }, year = { it.year }, artwork = { it.poster.ifBlank { it.background } },
            open = ::openAnimeTitle,
            bind = { slot, item -> bindAnimeCardOptions(slot.view, item, slot::attachedArtwork) },
            // Every further page is grouped as the first: each show once, standing for its seasons.
            fetch = { offset -> adapt(readAnimePage(type, query, offset, phone = true)) },
            changed = { page ->
                val saved = AnimePage(page.items, page.nextOffset != null, page.nextOffset ?: 0, initial.previousOffset)
                restoreTvBrowse = { showAnimePage(type, query, skip, saved) }
            },
            onMounted = { items, nextOffset ->
                tvLocationAnimeTitles = items
                tvLocationNextOffset = nextOffset
            },
        )
    }

    private fun <T> mountContinuousTvGrid(
        id: Int,
        section: String,
        initial: TvFeedPage<T>,
        key: (T) -> String,
        caption: (T) -> String,
        title: (T) -> String,
        year: (T) -> String,
        artwork: (T) -> String,
        open: (T, ImageView) -> Unit,
        bind: (CameoTvCatalogPosterPool.Slot, T) -> Unit,
        fetch: (Int) -> TvFeedPage<T>,
        changed: (TvFeedPage<T>) -> Unit,
        onMounted: (() -> List<T>, () -> Int?) -> Unit,
    ) {
        val grid = CameoTvCatalogGrid(this)
        mountedTvGrid = grid
        val pool = tvPosterPool()
        body.addView(grid, margin(-1, -2, top = 16))
        val status = text("", 13, muted).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        body.addView(status, margin(-1, -2, top = 14, bottom = 8))

        val loaded = LinkedHashMap<String, T>()
        var nextOffset = initial.nextOffset
        onMounted({ loaded.values.toList() }, { nextOffset })
        val jump = button("Jump in loaded titles") {
            val entries = loaded.values.map { CameoTvJumpEntry(key(it), title(it), year(it)) }
            CameoTvJumpTo.show(this, theme, "Jump in loaded titles", entries, loadedOnly = true) { key ->
                if (id == generation) jumpToTvEntry(key)
            }
        }.apply { tag = "catalog:jump:$section" }
        body.addView(jump, body.indexOfChild(grid), margin(208, 40, top = 10))
        var noGrowth = 0
        var loading = false
        var retry: View? = null
        var lastPoster: String? = null
        var notice = initial.notice

        fun statusLine(message: String?) {
            val wording = message.orEmpty()
            if (status.text.toString() == wording) return
            status.text = wording
            status.visibility = if (wording.isEmpty()) View.GONE else View.VISIBLE
        }

        fun append(items: List<T>): Int {
            var added = 0
            for (item in items) {
                val id = key(item)
                if (loaded.putIfAbsent(id, item) != null) continue
                if (item is MediaItemData && item.imdbId.isNotBlank()) discoveryIndex.put(item.type to item.imdbId, item)
                val detail = caption(item)
                grid.addEntry(id, if (detail.isBlank()) 31 else 43, createTile = {
                    pool.slot(id, title(item), detail, artwork(item), "tv:catalog:$id") { art -> open(item, art) }
                        .also { bind(it, item) }
                }, artwork = { view, active -> (view as CameoTvCatalogPosterPool.Slot).setInArtworkWindow(active) })
                added++
            }
            return added
        }

        fun refreshStatus() {
            statusLine(when {
                loaded.isEmpty() && nextOffset == null -> "No titles found in this catalog."
                else -> notice
            })
        }

        fun requestNext() {
            val offset = nextOffset ?: return
            if (loading || id != generation) return
            loading = true
            if (retry == null) statusLine("Loading more titles…")
            worker.execute {
                if (id != generation) return@execute
                val result = runCatching { fetch(offset) }
                runOnUiThread nextPage@{
                    if (id != generation || isDestroyed || isFinishing) return@nextPage
                    loading = false
                    result.fold(onSuccess = { page ->
                        val previousRetry = retry
                        val restorePoster = previousRetry?.hasFocus() == true
                        if (!restorePoster) (scroller as? CameoTvScrollView)?.preserveViewportOnNextLayout()
                        val added = append(page.items)
                        noGrowth = if (added == 0) noGrowth + 1 else 0
                        nextOffset = page.nextOffset?.takeIf { it > offset && noGrowth < 2 }
                        notice = page.notice
                        if (restorePoster) {
                            (lastPoster?.let(grid::materializeKey) ?: grid.getChildAt(0))?.requestFocus()
                        }
                        previousRetry?.let(body::removeView)
                        retry = null
                        refreshStatus()
                        changed(TvFeedPage(loaded.values.toList(), nextOffset, notice))
                        // Use the original viewport after layout, including an already-focused tail tile.
                        androidx.core.view.OneShotPreDrawListener.add(grid) { updateTvCatalogViewport?.invoke() }
                        grid.invalidate()
                    }, onFailure = {
                        statusLine("More titles couldn’t load.")
                        if (retry == null) {
                            retry = button("Try again", ::requestNext).apply {
                                tag = "catalog:retry:$section"
                                body.addView(this, margin(154, 42, top = 4, bottom = 12))
                            }
                        }
                    })
                }
            }
        }

        append(initial.items)
        refreshStatus()
        updateTvCatalogViewport = {
            if (id == generation && grid.isLaidOut && !grid.isLayoutRequested && scroller.height > 0) {
                val viewportTop = scroller.scrollY - grid.top
                grid.updateArtworkWindow(viewportTop, scroller.height)
                val focused = grid.findFocus()
                if (focused != null) lastPoster = focused.tag as? String
                val lead = maxOf(viewportTop + scroller.height, focused?.bottom ?: 0)
                val browsing = focused != null || scroller.scrollY > 0 || grid.itemCount == 0
                if (browsing && retry == null && grid.height - lead <= scroller.height) requestNext()
            }
        }
        androidx.core.view.OneShotPreDrawListener.add(grid) {
            pendingFocus?.let { grid.restoreViewport(it.scrollY - grid.top, scroller.height, it.key) }
            updateTvCatalogViewport?.invoke()
        }
    }

    private fun glassCatalogRenderer(): CameoGlassCatalogRenderer? {
        if (!mobileMode) return null
        val mobileTheme = MobileCameoTheme.from(theme)
        return if (mobileTheme.design.isGlass) CameoGlassCatalogRenderer(this, mobileTheme, ::image, ::cancelImageArtwork) else null
    }

    /**
     * A phone's catalog page that goes on as it is scrolled: the next titles are asked for before the end is
     * reached and join the grid, and what has been loaded is kept so Back returns to the same place.
     */
    private fun <T> mountEndlessPhoneGrid(
        id: Int,
        glass: CameoGlassCatalogRenderer,
        initial: TvFeedPage<T>,
        key: (T) -> String,
        tile: (T) -> CameoGlassCatalogRenderer.Tile,
        fetch: (Int) -> TvFeedPage<T>,
        changed: (TvFeedPage<T>) -> Unit,
    ) {
        val grid = glass.endless(body)
        val status = text("", 13, muted).apply {
            visibility = View.GONE
            gravity = Gravity.CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        body.addView(status, margin(-1, -2, top = 18, bottom = 8))
        val loaded = LinkedHashMap<String, T>()
        var nextOffset = initial.nextOffset
        var notice = initial.notice
        var loading = false
        var noGrowth = 0
        var retry: View? = null

        fun statusLine(message: String?) {
            val wording = message.orEmpty()
            if (status.text.toString() == wording) return
            status.text = wording
            status.visibility = if (wording.isEmpty()) View.GONE else View.VISIBLE
        }

        /** The titles of [items] the page does not hold yet, now counted as loaded. */
        fun admit(items: List<T>): List<T> {
            val fresh = items.filter { loaded.putIfAbsent(key(it), it) == null }
            fresh.forEach { if (it is MediaItemData && it.imdbId.isNotBlank()) discoveryIndex.put(it.type to it.imdbId, it) }
            return fresh
        }

        /** Once new rows have their places: light the ones near the screen and see whether more are wanted. */
        fun afterLayout() {
            androidx.core.view.OneShotPreDrawListener.add(grid.view) { if (id == generation) updateTvCatalogViewport?.invoke() }
        }

        fun remember() = changed(TvFeedPage(loaded.values.toList(), nextOffset, notice))

        fun requestNext() {
            val offset = nextOffset ?: return
            if (loading || id != generation) return
            loading = true
            if (retry == null) statusLine("Loading more")
            worker.execute {
                if (id != generation) return@execute
                val result = runCatching { fetch(offset) }
                runOnUiThread nextPage@{
                    if (id != generation || isDestroyed || isFinishing) return@nextPage
                    loading = false
                    result.fold(onSuccess = { page ->
                        val fresh = admit(page.items)
                        noGrowth = if (fresh.isEmpty()) noGrowth + 1 else 0
                        // Where the next read starts is settled before any row is added: adding rows looks again
                        // at how near the end is, and must not ask for these same titles a second time.
                        nextOffset = page.nextOffset?.takeIf { it > offset && noGrowth < 2 }
                        notice = page.notice
                        retry?.let(body::removeView)
                        retry = null
                        statusLine(notice)
                        remember()
                        // They join a few rows a frame, so a list being flung does not stop for them.
                        grid.appendGradually(fresh.map(tile), ::afterLayout)
                        afterLayout()
                    }, onFailure = {
                        statusLine("More titles could not load.")
                        if (retry == null) retry = button("Try again", ::requestNext).also {
                            body.addView(it, margin(154, 50, top = 4, bottom = 12))
                        }
                    })
                }
            }
        }

        // What is there when the page opens (or comes back) is drawn at once.
        grid.append(admit(initial.items).map(tile))
        statusLine(notice)
        remember()
        updateTvCatalogViewport = {
            if (id == generation && grid.view.isLaidOut && scroller.height > 0) {
                val top = scroller.scrollY - grid.view.top
                grid.window(top, top + scroller.height)
                // Ask for the next titles two screens before the end, so the list never seems to stop.
                if (retry == null && !grid.busy && grid.view.bottom - (scroller.scrollY + scroller.height) <= scroller.height * 2) requestNext()
            }
        }
        afterLayout()
    }

    private fun search(type: String? = null) {
        if (mobileMode) {
            val state = MobileSearchState(MobileSearchScope.CATALOG.filters.firstOrNull { it.catalogType == type }
                ?: MobileSearchFilter.ALL)
            val show = { mobileSearch(state, openKeyboard = true) }
            if (destination == "search") show() else navigate(show)
            return
        }
        if (theme.isCameoTv) {
            val existing = activeTvSearch.takeIf { destination == "search" }
            if (existing != null) {
                existing.showKeyboard()
            } else {
                val filter = TvSearchFilter.entries.firstOrNull { it.key == type } ?: TvSearchFilter.ALL
                val state = TvSearchState(filter)
                showTvSearchOverlay(state, openKeyboard = true)
            }
            return
        }
        val target = type ?: "movie"
        val input = EditText(this).apply { hint = "Movie or TV show"; setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT }
        CameoPanels.builder(this, theme).setTitle("Search ${if (target == "movie") "movies" else "TV shows"}").setView(input)
            .setPositiveButton("Search") { _, _ -> val query = input.text.toString().trim(); if (query.isNotEmpty()) navigate { catalogPage(target, query) } }
            .setNeutralButton(if (target == "movie") "TV shows instead" else "Movies instead") { _, _ -> search(if (target == "movie") "series" else "movie") }
            .setNegativeButton("Cancel", null).show()
    }

    private fun showTvSearchOverlay(state: TvSearchState, openKeyboard: Boolean) {
        tvSearchOverlay?.takeIf { it.isShowing }?.let {
            it.showKeyboard()
            return
        }
        val pageGeneration = generation
        val openingBody = body
        val opener = window.decorView.findFocus() ?: currentFocus
        (scroller as? CameoTvScrollView)?.stopFocusScroll()
        val underlyingFocus = focusController.capture()
        lateinit var overlay: CameoTvSearchOverlay
        overlay = CameoTvSearchOverlay(this, theme, state,
            fetch = { request, reply ->
                worker.submit {
                    val result = runCatching { tvSearchResults(request) }
                    runOnUiThread {
                        if (generation == pageGeneration && tvSearchOverlay === overlay && overlay.isShowing && !isDestroyed) reply(result)
                    }
                }
            },
            loadImage = ::image, releaseImage = ::cancelImageArtwork,
            dictate = if (voiceInputAvailable()) ({ startVoiceSearch() }) else null,
            findPeople = ::searchPeople.takeUnless { publicPreview || kidsActive },
            openPerson = { person -> navigate { filmographyPage(person) } },
            recentSearches = if (publicPreview || state.animeOnly) null else CameoTvRecentSearches(this, profile.id),
            topSearches = if (state.animeOnly) null else ({ topSearchTitles() }),
        ) closed@{ open ->
            if (tvSearchOverlay !== overlay) return@closed
            tvSearchOverlay = null
            if (isDestroyed || isFinishing || body !== openingBody || generation != pageGeneration) return@closed
            if (opener?.takeIf { it.isAttachedToWindow && it.isShown }?.requestFocus() != true) {
                focusController.restore(underlyingFocus)
            }
            scroller.scrollTo(scroller.scrollX, underlyingFocus.scrollY)
            if (open != null) {
                pendingFocus = underlyingFocus
                open()
            }
        }
        tvSearchOverlay = overlay
        overlay.show(openKeyboard)
    }

    private fun tvSearch(state: TvSearchState, openKeyboard: Boolean = false) {
        current = { tvSearch(state) }
        destination = if (state.animeOnly) "anime" else "search"
        val id = page("")
        rememberTvLocation(CameoTvLocation("search", query = state.query, searchFilter = state.filter.key, animeType = state.animeType, animeOnly = state.animeOnly))
        tvLocationSearch = state
        refreshNavigation()
        var restoringSearchReads = 0
        val restoreSearchFocus = pendingFocus != null
        activeTvSearch = CameoTvSearch(this, theme, state,
            fetch = { request, reply ->
                if (restoreSearchFocus) {
                    restoringSearchReads++
                    tvPagePresentation?.waitingForContent = true
                }
                worker.submit {
                    val result = runCatching { tvSearchResults(request) }
                    runOnUiThread {
                        if (id == generation && !isFinishing && !isDestroyed) {
                            reply(result)
                            if (restoreSearchFocus) {
                                restoringSearchReads = (restoringSearchReads - 1).coerceAtLeast(0)
                                tvPagePresentation?.waitingForContent = restoringSearchReads > 0
                                focusAfterRender(id)
                            }
                        }
                    }
                }
            }, loadImage = ::image, releaseImage = ::cancelImageArtwork,
            onGridMounted = { mountedTvGrid = it },
            dictate = if (voiceInputAvailable()) ({ startVoiceSearch() }) else null,
            findPeople = ::searchPeople.takeUnless { publicPreview || kidsActive },
            openPerson = { person -> navigate { filmographyPage(person) } },
            recentSearches = if (publicPreview || state.animeOnly) null else CameoTvRecentSearches(this, profile.id),
            topSearches = if (state.animeOnly) null else ({ topSearchTitles() }),
        ).also { it.mount(body, openKeyboard) }
        focusAfterRender(id)
    }

    /** Top Searches on an empty Search screen: the popular films and shows Home last showed (no network wait). */
    private fun topSearchTitles(): List<TvSearchTitle> {
        val lists = CameoHomeSnapshot.read(this) ?: return emptyList()
        return (lists.movies.take(3) + lists.series.take(3)).filter { it.imdbId.isNotBlank() }.map { item ->
            TvSearchTitle(
                "media:${item.type}:${item.imdbId}", item.title,
                listOf(if (item.type == "movie") "Movie" else "TV show", item.year).filter(String::isNotBlank).joinToString(" · "),
                item.background.ifBlank { item.poster },
                bindOptions = { view, art -> bindMediaCardOptions(view, item, art) },
                openInContext = { navigate { details(item) } },
            ) { art -> openMediaTitle(item, art) }
        }
    }

    /** Actors and directors whose names match a search, looked up off the main thread. */
    private fun searchPeople(term: String, reply: (List<CameoPersonCredit>) -> Unit) {
        worker.execute {
            val people = runCatching { CameoCreditsApi(this, catalog).searchPeople(term) }.getOrDefault(emptyList())
            runOnUiThread { if (!isDestroyed) reply(people) }
        }
    }

    private fun voiceIntent() = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
        .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Say a title, a person or a genre")
        .putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 1)

    /** The TV's own voice input (Google's on Google TV): it opens the remote's microphone itself. */
    private fun voiceInputAvailable(): Boolean = runCatching {
        packageManager.queryIntentActivities(voiceIntent(), 0).isNotEmpty()
    }.getOrDefault(false)

    private fun startVoiceSearch() {
        runCatching {
            @Suppress("DEPRECATION")
            startActivityForResult(voiceIntent(), VOICE_SEARCH_REQUEST)
        }.onFailure { toast("Voice search is not available on this TV.") }
    }

    private fun tvSearchResults(request: TvSearchRequest): TvSearchPage {
        if (request.filter == TvSearchFilter.ANIME) {
            val page = if (request.query.isBlank()) anime.popular(request.animeType, request.offset)
                else anime.search(request.query, request.animeType, request.offset)
            return TvSearchPage(page.items.map { title ->
                TvSearchTitle(
                    "anime:${title.kitsuId}", title.title,
                    animeSearchCaption(title, request.query),
                    if (request.suggestion) title.background.ifBlank { title.poster } else title.poster.ifBlank { title.background },
                    bindOptions = { view, art -> bindAnimeCardOptions(view, title, art) },
                    openInContext = { navigate { animeDetails(title) } },
                ) { art ->
                    openAnimeTitle(title, art)
                }
            }, page.previousOffset, page.nextOffset.takeIf { page.hasMore })
        }
        val kind = if (request.filter == TvSearchFilter.MOVIES) "Movie" else "TV show"
        val type = request.filter.key
        val ranked = if (request.suggestion) catalog.search(request.query, type)
            else discoverySearch(request.query, type)
        val offset = request.offset.coerceIn(0, ranked.size)
        val page = ranked.drop(offset).take(if (request.suggestion) 12 else 24)
        val next = if (request.suggestion && (page.isEmpty() || CameoDiscoverySearch.parse(request.query).structured))
            page.size.coerceAtLeast(1)
        else (offset + page.size).takeIf { it < ranked.size }
        return TvSearchPage(page.map { item ->
            TvSearchTitle(
                "media:${item.type}:${item.imdbId.ifBlank { item.title }}", item.title,
                listOf(kind, item.year).filter(String::isNotBlank).joinToString(" · "),
                if (request.suggestion) item.background.ifBlank { item.poster } else item.poster.ifBlank { item.background },
                bindOptions = { view, art -> bindMediaCardOptions(view, item, art) },
                openInContext = { navigate { details(item) } },
            ) { art ->
                openMediaTitle(item, art)
            }
        }, nextOffset = next)
    }

    private fun discoverySearch(text: String, type: String): List<MediaItemData> {
        val query = CameoDiscoverySearch.parse(text)
        val cacheKey = type to query.original.lowercase(java.util.Locale.ROOT)
        discoveryQueries.get(cacheKey)?.let { return it }
        val ordinary = runCatching { catalog.search(text, type) }
        if (Thread.currentThread().isInterrupted) return emptyList()
        val credits = CameoCreditsApi(this, catalog)
        val verified = query.person?.let { name ->
            credits.findPerson(name, query.role ?: "cast")?.let(credits::filmography).orEmpty().filter { it.type == type }
        }.orEmpty()
        val indexed = discoveryIndex.snapshot().values.filter { it.type == type }.toMutableList()
        if (query.person == null && (query.structured || ordinary.getOrDefault(emptyList()).isEmpty())) {
            val genre = query.genre?.takeIf { it in catalog.genres(type) }.orEmpty()
            var offset: Int? = 0
            repeat(if (query.structured) 3 else 1) {
                val page = offset?.let { runCatching { catalog.popularPage(type, it, genre) }.getOrNull() }
                if (page == null || Thread.currentThread().isInterrupted) return@repeat
                indexed += page.items
                offset = page.nextOffset
            }
        }
        val provider = ordinary.getOrElse { error ->
            if (indexed.isEmpty() && verified.isEmpty()) throw error
            emptyList()
        }
        val results = CameoDiscoverySearch.order(query, provider, verified + indexed, verified.map { it.type to it.imdbId }.toSet())
        if (!Thread.currentThread().isInterrupted) discoveryQueries.put(cacheKey, results)
        return results
    }

    private fun animeSearchCaption(title: AnimeTitle, query: String): String =
        listOfNotNull(animeFormat(title), title.year.takeIf(String::isNotBlank), title.matchedAlias(query)).joinToString(" · ")

    private fun mobileSearch(
        state: MobileSearchState,
        openKeyboard: Boolean = false,
        scope: MobileSearchScope = MobileSearchScope.CATALOG,
    ) {
        current = { mobileSearch(state, scope = scope) }
        destination = if (scope == MobileSearchScope.ANIME) "anime" else "search"
        val id = page("")
        refreshNavigation()
        queueMobileRead(id)
        val screen = MobileCameoSearch(this, MobileCameoTheme.from(theme), state,
            search = { request, reply ->
                worker.submit {
                    val result = runCatching { mobileSearchResults(request) }
                    runOnUiThread { if (id == generation && !isFinishing && !isDestroyed) reply(result) }
                }
            },
            loadImage = ::image,
            scope = scope,
            onInitialResultsReady = { finishMobileRead(id) },
        )
        screen.mount(body, openKeyboard)
        focusAfterRender(id)
    }

    private fun mobileSearchResults(request: MobileSearchRequest): MobileSearchPage {
        if (request.anime) {
            val page = anime.search(request.query, request.type, request.offset)
            return MobileSearchPage(
                page.items.map { title ->
                    val format = listOfNotNull(animeFormat(title), title.matchedAlias(request.query)).joinToString(" · ")
                    MobileSearchTitle(title.title, format, title.year,
                        title.poster.ifBlank { title.background }, "anime:${title.kitsuId}",
                        openArtwork = { poster -> openAnimeTitle(title, poster) },
                    ) { navigate { animeDetails(title) } }
                },
                previousOffset = page.previousOffset,
                nextOffset = page.nextOffset.takeIf { page.hasMore },
            )
        }
        return MobileSearchPage(catalog.search(request.query, request.type).map { item ->
            val kind = if (item.type == "movie") "Movie" else "TV show"
            MobileSearchTitle(item.title, kind, item.year, item.poster.ifBlank { item.background },
                tag = "media:${item.type}:${item.imdbId.ifBlank { item.title }}",
                openArtwork = { poster -> openMediaTitle(item, poster) },
            ) { navigate { details(item) } }
        })
    }

    @Suppress("DEPRECATION")
    private fun prepareGlassDetailPage() {
        shellRoot.findViewWithTag<View>("mobile:header")?.visibility = View.GONE
        shellRoot.findViewWithTag<View>("mobile:bottom-nav")?.visibility = View.GONE
        scroller.setPadding(0, 0, 0, 0)
        scroller.layoutParams = (scroller.layoutParams as FrameLayout.LayoutParams).apply {
            topMargin = 0
            bottomMargin = 0
        }
        updateMiniPlayerPlacement()
        val kit = phoneKitScreen()
        if (kit != null) body.addView(phoneBackButton(kit), 0, LinearLayout.LayoutParams(dp(kit.control), dp(kit.control)).apply { bottomMargin = dp(10) })
        else body.addView(playbackChoiceControl("‹  Back") { onBackPressed() }.apply { contentDescription = "Back" },
            0, margin(88, -2, bottom = 16))
    }

    /** The kit's Back button: a circle of glass holding its chevron. */
    @Suppress("DEPRECATION")
    private fun phoneBackButton(kit: CameoPhoneKit.Screen): View = FrameLayout(this).apply {
        tag = "mobile:page-back"
        contentDescription = "Back"
        isClickable = true
        isFocusable = true
        background = CameoGlassChrome(this@MainActivity, MobileCameoTheme.from(theme).design).frostedSurface(kit.control / 2)
        addView(ImageView(this@MainActivity).apply {
            setImageDrawable(CameoPhoneKit.Chevron(CameoPhoneKit.VIBRANT, back = true, density = resources.displayMetrics.density))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        setOnClickListener { onBackPressed() }
    }

    private fun details(
        item: MediaItemData,
        state: CameoGlassDetailState = CameoGlassDetailState(),
        prepared: Result<MediaItemData>? = null,
    ) {
        current = { details(item, state) }
        val glass = glassPlaybackTheme()
        val id = page(item.title, if (prepared == null) "Loading title…" else "")
        rememberTvLocation(CameoTvLocation("title", title = PlaybackIdentity(item.imdbId, item.type, item.title)))
        if (glass != null) prepareGlassDetailPage()
        readTitle(id, prepared, { catalog.details(item) }) { result ->
            CameoDeliverySpeed.noteRuntime(result)
            body.removeAllViews()
            if (glass != null) {
                glassDetails(result, glass, state)
            } else {
                hero(result, false)
                mediaActions(result)
                if (result.type == "series") seasonPicker(result)
                if (cameoTv && !mobileMode) tvTitleExtras(result, id)
            }
        }
    }

    /** tvOS's rows under a title: Trailers, Cast & Crew, More Like This and About, each filled as it arrives. */
    private fun tvTitleExtras(result: MediaItemData, id: Int) {
        val extras = CameoTvTitleExtras(this, theme, ::image)
        val sections = extras.mount(body)
        extras.about(sections.about, result, emptyList())
        if (publicPreview || kidsActive || !result.imdbId.matches(Regex("tt[0-9]{5,12}"))) return
        // The rows are secondary: they load a moment after the page, on their own low-priority worker.
        window.decorView.postDelayed({ if (id == generation && !isDestroyed) loadTvTitleExtras(result, id, extras, sections) }, 900L)
    }

    private fun loadTvTitleExtras(result: MediaItemData, id: Int, extras: CameoTvTitleExtras, sections: CameoTvTitleExtras.Sections) {
        prefetchWork.execute {
            val clip = runCatching { CameoTrailerPreview.find(catalog.trailerIds(result)) }.getOrNull() ?: return@execute
            runOnUiThread {
                if (id != generation || isDestroyed) return@runOnUiThread
                extras.trailers(sections.trailers, result.title, result.background.ifBlank { result.poster }) { view ->
                    CameoTrailerPreview.show(this, theme, result.title, clip, view)
                }
            }
        }
        prefetchWork.execute {
            val people = runCatching { CameoCreditsApi(this, catalog).credits(result) }.getOrDefault(emptyList())
            runOnUiThread {
                if (id != generation || isDestroyed) return@runOnUiThread
                extras.cast(sections.cast, people) { person -> navigate { filmographyPage(person, work = result.imdbId) } }
                extras.about(sections.about, result, people)
            }
        }
        val genre = result.genres.firstOrNull()?.takeIf(String::isNotBlank) ?: return
        prefetchWork.execute {
            val similar = runCatching { catalog.popular(result.type, genre = genre) }
                .getOrDefault(emptyList()).filter { it.imdbId != result.imdbId && it.imdbId.isNotBlank() }
                .distinctBy { it.imdbId }.take(15)
            runOnUiThread {
                if (id != generation || isDestroyed) return@runOnUiThread
                extras.similar(sections.similar, similar) { item, art -> openMediaTitle(item, art) }
            }
        }
    }

    private fun <T : Any> readTitle(id: Int, prepared: Result<T>?, fetch: () -> T, draw: (T) -> Unit) {
        if (prepared == null) read(id, fetch, draw)
        else {
            prepared.fold(draw) { showError(it as Exception) }
            focusAfterRender(id)
        }
    }

    @Suppress("DEPRECATION")
    private fun glassDetails(result: MediaItemData, mobileTheme: MobileCameoTheme, state: CameoGlassDetailState) {
        body.setPadding(0, 0, 0, contentBottomPadding())
        val refresh = {
            pendingFocus = focusController.capture()
            details(result, state)
        }
        val renderer = CameoGlassDetailRenderer(this, mobileTheme)
        val options = column()
        mediaActions(result, options, glass = renderer)
        val episodes = if (result.type == "series") column().also { seasonPicker(result, it, illustrated = true) } else null
        fun playableIdentity(): PlaybackIdentity? = if (result.type == "movie") {
            PlaybackIdentity(result.imdbId, result.type, result.title)
        } else if (result.type == "series") {
            val preferredSeason = EpisodePresentation.selectedSeason(result.episodes, selectedSeasons[result.imdbId])
            result.episodes.filterNot { EpisodePresentation.future(it.released) }
                .minWithOrNull(compareBy({ it.season != preferredSeason }, { it.season == 0 }, { it.season }, { it.episode }))
                ?.let { PlaybackIdentity(result.imdbId, result.type, result.title, it.season, it.episode) }
        } else null
        renderer.render(
            body, result, library.isWatchlisted(result), ::image, ::onBackPressed,
            { library.setWatchlist(result, !library.isWatchlisted(result)) },
            if (playableIdentity() == null) null else {
                { playableIdentity()?.let { playable -> navigate { showSources(playable) } }; Unit }
            },
            episodes, options, state = state,
            isSaved = { library.isWatchlisted(result) },
        )
    }

    private fun mediaActions(
        result: MediaItemData,
        container: LinearLayout = body,
        glass: CameoGlassDetailRenderer? = null,
        animeCatalog: AnimeEpisodeCatalog? = null,
        refresh: () -> Unit = { details(result) },
    ) {
        val identity = PlaybackIdentity(result.imdbId, result.type, result.title)
        val tv = glass == null && !mobileMode && theme.isCameoTv
        if (tv) {
            val poster = result.poster.ifBlank { result.background }
            if (result.type == "movie") cachePlaybackArtwork(identity, poster)
            else if (animeCatalog != null) animeCatalog.groups.flatMap { it.episodes }.forEach { episode ->
                cachePlaybackArtwork(episode.identity, episode.thumbnail.ifBlank { poster })
            } else result.episodes.forEach { episode ->
                val key = identity.copy(season = episode.season, episode = episode.episode)
                cachePlaybackArtwork(key, episode.thumbnail.ifBlank { poster })
            }
        }
        val tvOptions = mutableListOf<PlayerSheetChoice>()
        val actions = if (glass == null && !tv) horizontalRow(container) else container
        fun add(label: String, width: Int, height: Int = 48, gap: Int = 8, action: () -> Unit) {
            when {
                tv -> tvOptions += PlayerSheetChoice(label) { runTitleAction(action) }
                glass != null -> glass.addOption(actions, label, action)
                else -> actions.addView(button(label, action), margin(width, height, right = gap))
            }
        }
        if (glass == null && !tv) add(if (library.isWatchlisted(result)) "Remove from local watchlist" else "+ My watchlist", 210) {
            library.setWatchlist(result, !library.isWatchlisted(result))
            refresh()
        }
        add("Add to playlist", 160) { playlistPicker(CameoLibraryEntry.catalog(result)) }
        val releaseIdentity = animeCatalog?.anime?.let { anime ->
            PlaybackIdentity(anime.kitsuId, anime.type, anime.title, catalogNamespace = "kitsu")
        } ?: identity
        if (CameoReleaseFollows.isSupported(releaseIdentity)) {
            val following = !publicPreview && CameoReleaseFollows(this, profile.id).contains(releaseIdentity)
            add(if (following) "Unfollow releases" else "Follow releases", 203) {
                if (!publicPreview) {
                    CameoReleaseFollows(this, profile.id).set(releaseIdentity, !following)
                    toast(if (following) "Removed from your release calendar" else "Added to your release calendar")
                    refresh()
                }
            }
        }
        if (result.imdbId.matches(Regex("tt[0-9]{7,12}"))) {
            add("Cast and crew", 180) { navigate { creditsPage(result) } }
        }
        if (result.type == "movie" && result.imdbId.matches(Regex("tt[0-9]{7,12}"))) {
            add("Editions and extras", 215) { navigate { editionsPage(result) } }
        }
        if (::profiles.isInitialized && ::kids.isInitialized &&
            result.imdbId.matches(Regex("tt[0-9]{7,12}")) && profiles.list().any { kids.isChild(it.id) }
        ) {
            add("Approve for Kids profile", 230) { approveForKids(result) }
        }
        if (result.type == "movie") {
            add("Download", 140) { navigate { showSources(identity, download = true) } }
            if (originalViewingProfile && (trakt.connected() || mdblist.connected() || simkl.connected())) {
                add("Watched status", 155) { watchedActions(identity) }
            }
            if (glass == null && !tv) add("Find movie sources  ▶", 200, 44, gap = 10) { navigate { showSources(identity) } }
        }
        if (glass == null && result.description.isNotBlank()) add("Synopsis", 110, 44) {
            CameoPanels.builder(this, theme).setTitle(result.title).setMessage(result.description).setPositiveButton("Close", null).show()
        }
        if (originalViewingProfile && trakt.connected()) {
            add(if (glass == null && !tv) "Add to watchlist" else "Add to Trakt watchlist", 155, 44) {
                load(generation, { trakt.setWatchlist(identity, true) }) { toast("Added to your Trakt watchlist") }
            }
            add(if (glass == null && !tv) "Remove from watchlist" else "Remove from Trakt watchlist", 190, 44) {
                confirm("Remove ${result.title} from your Trakt watchlist?") {
                    load(generation, { trakt.setWatchlist(identity, false) }) { toast("Removed from your Trakt watchlist") }
                }
            }
            if (result.type == "movie" && !tv) add(if (glass == null) "Mark watched" else "Mark watched on Trakt", 150, 44, gap = 0) {
                confirm("Mark ${result.title} as watched?") {
                    load(generation, { trakt.markWatched(identity) }) { toast("Trakt history updated") }
                }
            }
        }
        if (originalViewingProfile && (mdblist.connected() || simkl.connected())) {
            val moreLists = { additionalListActions(result) }
            if (tv || glass != null) add("More list services", 220, action = moreLists)
            else container.addView(button("More list services  ›", moreLists), margin(220, 42, top = 9))
        }
        if (tv) {
            animeCatalog?.let { catalog -> add("Choose a matching title manually", 280) { matchAnime(catalog.anime) } }
            val episodeSelector = when {
                animeCatalog != null -> "anime-group:anime:${animeCatalog.anime.kitsuId}".takeIf { animeCatalog.groups.isNotEmpty() }
                result.type == "series" && result.episodes.isNotEmpty() -> "season:${result.imdbId}"
                else -> null
            }
            val browseEpisodes: Pair<String, () -> Unit>? = episodeSelector?.let { key ->
                "Browse episodes" to {
                    body.findViewWithTag<View>(key)?.let { focusController.moveTo(it) }
                }
            }
            val progress = if (!publicPreview && ::history.isInitialized) history.recent() else emptyList()
            val next = if (result.type == "series") tvEpisodeAction(result, animeCatalog, progress) else null
            val relaunch = tvRelaunchResumeIdentity?.takeIf { saved ->
                saved.type == result.type && (saved.imdbId == result.imdbId ||
                    animeCatalog?.groups?.any { group -> group.episodes.any { it.identity.copy(title = "") == saved.copy(title = "") } } == true)
            }
            val relaunchLabel = relaunch?.let { saved ->
                val hasProgress = progress.any { it.identity?.copy(title = "") == saved.copy(title = "") && it.position > 30_000 }
                (if (hasProgress) "Resume" else "Play") + if (saved.type == "series") " · S${saved.season} E${saved.episode}" else ""
            }
            val movieResume = progress.any {
                !it.key.startsWith("edition:") && it.identity?.copy(title = "") == identity.copy(title = "") &&
                    it.position > 30_000 && it.duration > 0L && it.position < it.duration * .95
            }
            val primary: Pair<String, () -> Unit>? = when {
                relaunch != null -> requireNotNull(relaunchLabel) to { runTitleAction { navigate { showSources(relaunch) } } }
                result.type == "movie" -> (if (movieResume) "Resume" else "Play") to { runTitleAction { navigate { showSources(identity) } } }
                next != null -> next.label to { runTitleAction { navigate { showSources(next.identity) } } }
                else -> browseEpisodes
            }
            val manualTarget = relaunch ?: if (result.type == "movie") identity else next?.identity
            if (playbackPreferences.startAutomatically && manualTarget != null) {
                tvOptions.add(0, PlayerSheetChoice("Choose a source") {
                    runTitleAction { navigate { showSources(manualTarget, state = SourcePickerState(manual = true)) } }
                })
            }
            var saved = library.isWatchlisted(result)
            CameoTvRenderer(this, theme).titleActions(container, primary, saved, toggleWatchlist = {
                runTitleAction { library.setWatchlist(result, !saved); saved = !saved }
                saved
            }, browseEpisodes = browseEpisodes.takeIf { next != null || relaunch != null }) {
                runTitleAction {
                    val launcher = container.findViewWithTag<View>("cameo-tv:title-options")
                    showTvActionSheet("More options", tvOptions, launcher)
                }
            }
        }
    }

    private fun runTitleAction(action: () -> Unit) {
        try { action() } catch (error: Exception) { showActionFailure(error) }
    }

    private fun showTvActionSheet(title: String, options: List<PlayerSheetChoice>, launcher: View?) {
        val id = generation
        val dialog = PlayerOptionSheet.create(this, title, "", options, accent, theme.cameoDesign)
        dialog.setOnDismissListener {
            launcher?.post {
                if (generation == id && !isDestroyed && launcher.isShown) launcher.requestFocus()
            }
        }
        dialog.show()
    }

    private fun additionalListActions(item: MediaItemData) {
        if (!originalViewingProfile) return
        val identity = PlaybackIdentity(item.imdbId, item.type, item.title)
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (mdblist.connected()) {
            actions += "Add to MDBList watchlist" to { load(generation, { mdblist.setWatchlist(identity, true) }) { toast("Added to MDBList watchlist") }; Unit }
            actions += "Remove from MDBList watchlist" to { confirm("Remove ${item.title} from your MDBList watchlist?") {
                load(generation, { mdblist.setWatchlist(identity, false) }) { toast("Removed from MDBList watchlist") }
            }; Unit }
            if (item.type == "movie") actions += "Mark watched on MDBList" to { confirm("Mark ${item.title} watched on MDBList?") {
                load(generation, { mdblist.markWatched(identity) }) { toast("MDBList history updated") }
            }; Unit }
        }
        if (simkl.connected()) {
            actions += "Add to Simkl Plan to Watch" to { load(generation, { simkl.addToWatchlist(item) }) { toast("Added to Simkl Plan to Watch") }; Unit }
            if (item.type == "movie") actions += "Mark watched on Simkl" to { confirm("Mark ${item.title} watched on Simkl?") {
                load(generation, { simkl.markWatched(identity) }) { toast("Simkl history updated") }
            }; Unit }
        }
        CameoPanels.builder(this, theme).setTitle(item.title).setItems(actions.map { it.first }.toTypedArray()) { _, index -> actions[index].second() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun seasonPicker(result: MediaItemData, container: LinearLayout = body, illustrated: Boolean = false) {
        if (cameoTv && !mobileMode && !illustrated) { tvSeasonShelf(result, container); return }
        val seasons = EpisodePresentation.seasons(result.episodes)
        if (seasons.isEmpty()) { container.addView(text("Episode information is currently unavailable.", 14, muted), margin(-1, -2, top = 18)); return }
        val selector = if (illustrated) playbackChoiceControl("") {} else button("") {}
        val host = column()
        fun render(season: Int) {
            selectedSeasons[result.imdbId] = season
            val label = if (season == 0) "Specials & extras" else "Season $season"
            val episodes = result.episodes.filter { it.season == season }.sortedBy { it.episode }
            val count = if (illustrated && episodes.size == 1) "1 episode" else "${episodes.size} episodes"
            selector.text = "$label · $count  ▾"
            selector.contentDescription = if (illustrated) "$label, $count" else selector.text
            selector.tag = "season:${result.imdbId}"
            host.removeAllViews()
            if (!illustrated) host.addView(text(label, 18, ink, true), margin(-1, -2, top = 16, bottom = 10))
            val items = episodes.map { episode ->
                val identity = PlaybackIdentity(result.imdbId, "series", result.title, episode.season, episode.episode)
                EpisodeRow(identity, episode.title, episode.released, episode.released.take(10), episode.thumbnail)
            }
            renderEpisodeRows(host, items, illustrated)
            focusAfterRender(generation)
        }
        selector.setOnClickListener {
            val selected = selectedSeasons[result.imdbId]
            choiceDialog("Choose a season", seasons.map { season ->
                if (season == 0) "Specials & extras" else "Season $season"
            }, selected = seasons.indexOf(selected).coerceAtLeast(0)) { index ->
                render(seasons[index]); selector.requestFocus()
                if (illustrated && !publicPreview) CameoMotion.revealPane(host)
            }.show()
        }
        container.addView(selector, if (illustrated) margin(-1, -2, top = 5, bottom = 10) else margin(370, 44, top = 15))
        container.addView(host)
        render(EpisodePresentation.selectedSeason(result.episodes, selectedSeasons[result.imdbId])!!)
    }

    private data class EpisodeRow(val identity: PlaybackIdentity, val title: String, val released: String,
        val detail: String, val thumbnail: String)

    /**
     * tvOS's episodes: the seasons as tabs in one line, and the chosen season as a sideways row of episode cards
     * under them. Moving onto a season tab shows that season at once, as tvOS does.
     */
    private fun tvSeasonShelf(result: MediaItemData, container: LinearLayout) {
        val seasons = EpisodePresentation.seasons(result.episodes)
        if (seasons.isEmpty()) { container.addView(text("Episode information is currently unavailable.", 14, muted), margin(-1, -2, top = 18)); return }
        val tabs = seasons.map { season ->
            val label = if (season == 0) "Specials" else "Season $season"
            // "Browse episodes" and saved focus look for the chosen season by its tag.
            ShelfTab(label, "$label, ${result.episodes.count { it.season == season }} episodes", "season:${result.imdbId}",
                "season-tab:${result.imdbId}:$season", shown = { selectedSeasons[result.imdbId] = season }) { done ->
                done(result.episodes.filter { it.season == season }.sortedBy { it.episode }.map { episode ->
                    val identity = PlaybackIdentity(result.imdbId, "series", result.title, episode.season, episode.episode)
                    EpisodeRow(identity, episode.title, episode.released, episode.released.take(10), episode.thumbnail)
                })
            }
        }
        tvEpisodeShelf(container, tabs, seasons.indexOf(EpisodePresentation.selectedSeason(result.episodes, selectedSeasons[result.imdbId])))
    }

    /**
     * One tab over tvOS's episode row: its label, how it reads aloud, its tags (chosen or not), and how its episodes
     * arrive (at once, or later for another season of an anime; null when they could not be read).
     */
    private class ShelfTab(val label: String, val description: String, val chosenTag: String, val restTag: String,
        val shown: () -> Unit, val load: ((List<EpisodeRow>?) -> Unit) -> Unit)

    /**
     * The tabs in one line, and the chosen tab's episodes as a sideways row of cards under them. Moving onto a tab shows
     * its episodes at once, as tvOS does; OK on it moves to its first episode. TV shows and anime both use it.
     */
    private fun tvEpisodeShelf(container: LinearLayout, entries: List<ShelfTab>, initial: Int, settle: Boolean = true) {
        val ui = ConceptUi(this, theme)
        val tabs = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
        val tabRow = CameoTvRowScroll(this).apply {
            clipChildren = false; clipToPadding = false; isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            addView(tabs)
        }
        val host = column()
        val tabViews = ArrayList<TextView>()
        var shown = -1
        var renders = 0
        fun paint(index: Int, view: TextView) {
            val chosen = index == shown
            val focused = view.isFocused
            view.setTextColor(when { focused -> 0xFF1C1C1E.toInt(); chosen -> 0xFFFFFFFF.toInt(); else -> muted })
            view.background = when {
                focused -> ui.rounded(0xFFF5F5F7.toInt(), 16)
                chosen -> ui.rounded(0x2EFFFFFF, 16)
                else -> null
            }
        }
        fun render(index: Int, initial: Boolean, again: Boolean = false) {
            if (shown == index && !again) return
            shown = index
            val entry = entries[index]
            entry.shown()
            tabViews.forEachIndexed { number, view ->
                view.tag = if (number == index) entries[number].chosenTag else entries[number].restTag
                paint(number, view)
            }
            val token = ++renders
            host.removeAllViews()
            host.addView(text("Loading ${entry.label}…", 14, muted).apply { tag = "tv:episode-shelf-loading" },
                margin(-1, dp(120), top = 4))
            entry.load { items ->
                if (token != renders) return@load
                host.removeAllViews()
                when {
                    items == null -> host.addView(text("${entry.label} could not be loaded. Select its tab to try again.", 14, muted),
                        margin(-1, -2, top = 12, bottom = 12))
                    items.isEmpty() -> host.addView(text("No verified episodes are listed for ${entry.label}.", 14, muted),
                        margin(-1, -2, top = 12, bottom = 12))
                    else -> {
                        renderEpisodeRows(host, items, illustrated = false, shelf = true)
                        // Up from any episode returns to the tab being shown, as tvOS does.
                        val chosenTab = tabViews[index].id
                        (host.findViewWithTag<ViewGroup>("tv:episode-shelf")?.getChildAt(0) as? ViewGroup)?.let { line ->
                            for (card in 0 until line.childCount) line.getChildAt(card).nextFocusUpId = chosenTab
                        }
                    }
                }
                if (initial && settle) focusAfterRender(generation)
            }
        }
        entries.forEachIndexed { index, entry ->
            val tab = text(entry.label, 15, muted, true).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(dp(16), 0, dp(16), 0)
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                defaultFocusHighlightEnabled = false
                contentDescription = entry.description
                id = View.generateViewId()
                setOnFocusChangeListener { view, focused ->
                    if (focused) render(index, initial = false)
                    paint(index, view as TextView)
                }
                // OK on a tab moves to its first episode; a pointer's press shows that tab's episodes.
                setOnClickListener {
                    val shelf = host.findViewWithTag<View>("tv:episode-shelf")
                    if (shown != index || shelf == null) render(index, initial = false, again = shelf == null && host.findViewWithTag<View>("tv:episode-shelf-loading") == null)
                    else ArrayList<View>().also { shelf.addFocusables(it, View.FOCUS_DOWN) }.firstOrNull()?.requestFocus()
                }
            }
            tabViews += tab
            tabs.addView(tab, LinearLayout.LayoutParams(-2, dp(34)).apply { marginEnd = dp(6) })
        }
        tabViews.forEachIndexed { index, view ->
            view.nextFocusLeftId = tabViews.getOrNull(index - 1)?.id ?: view.id
            view.nextFocusRightId = tabViews.getOrNull(index + 1)?.id ?: view.id
        }
        container.addView(tabRow, margin(-1, -2, top = 14, bottom = 4))
        container.addView(host)
        render(initial.coerceIn(0, entries.lastIndex), initial = true)
    }

    private fun renderEpisodeRows(host: LinearLayout, items: List<EpisodeRow>, illustrated: Boolean, shelf: Boolean = false) {
        val tv = !mobileMode && theme.isCameoTv
        val card = tv && shelf
        val rows: ViewGroup = when {
            mobileMode -> host
            card -> LinearLayout(this).apply { clipChildren = false; clipToPadding = false }.also { line ->
                host.addView(CameoTvRowScroll(this).apply {
                    tag = "tv:episode-shelf"
                    clipChildren = false; clipToPadding = false; isFocusable = false
                    descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                    addView(line)
                }, margin(-1, -2, bottom = 6))
            }
            else -> TvChoiceList(this).also { host.addView(it, margin(-1, -2)) }
        }
        val showThumbnails = tv && items.any { it.thumbnail.startsWith("https://") }
        val pendingArtwork = linkedMapOf<ImageView, String>()
        val progress = if (tv && !publicPreview) {
            history.recent().mapNotNull { recent -> recent.identity?.copy(title = "")?.let { it to recent } }
                .distinctBy { it.first }.mapNotNull { (key, recent) ->
                    (recent.position.toDouble() / recent.duration).takeIf {
                        recent.position > 30_000 && recent.duration > 0 && it < .95
                    }?.let { key to it }
                }.toMap()
        } else emptyMap()
        for (item in items) {
            val watched = item.identity.let { "series:${it.imdbId}:${it.season}:${it.episode}" in finishedTitles() }
            val row = episodeButton(item, tv, showThumbnails, progress[item.identity.copy(title = "")], card, watched) { view, address ->
                pendingArtwork[view] = address
            }
            if (card) rows.addView(row, LinearLayout.LayoutParams(dp(EPISODE_CARD_WIDTH), -2).apply { marginEnd = dp(10) })
            else rows.addView(row, margin(-1, if (tv || illustrated) -2 else 62, bottom = if (tv) 8 else 7))
        }
        if (card) {
            val cards = (0 until rows.childCount).map(rows::getChildAt)
            cards.forEachIndexed { index, view ->
                view.id = View.generateViewId()
                view.nextFocusLeftId = cards.getOrNull(index - 1)?.id ?: view.id
                view.nextFocusRightId = cards.getOrNull(index + 1)?.id ?: view.id
            }
        }
        if (pendingArtwork.isNotEmpty()) loadVisibleEpisodeArtwork(rows, pendingArtwork)
    }

    private fun loadVisibleEpisodeArtwork(rows: View, pending: MutableMap<ImageView, String>) {
        val viewport = android.graphics.Rect()
        val still = android.graphics.Rect()
        val scrollView = scroller
        val observer = object : View.OnAttachStateChangeListener {
            private var tree: android.view.ViewTreeObserver? = null
            private val draw = android.view.ViewTreeObserver.OnPreDrawListener {
                if (rows.isShown && scrollView.getGlobalVisibleRect(viewport)) {
                    val iterator = pending.iterator()
                    while (iterator.hasNext()) {
                        val (target, address) = iterator.next()
                        if (target.getGlobalVisibleRect(still) && android.graphics.Rect.intersects(viewport, still)) {
                            iterator.remove()
                            image(target, address)
                        }
                    }
                }
                if (pending.isEmpty()) {
                    onViewDetachedFromWindow(rows)
                    rows.removeOnAttachStateChangeListener(this)
                }
                true
            }
            override fun onViewAttachedToWindow(view: View) {
                tree = view.viewTreeObserver.also { it.addOnPreDrawListener(draw) }
            }
            override fun onViewDetachedFromWindow(view: View) {
                tree?.takeIf { it.isAlive }?.removeOnPreDrawListener(draw)
                tree = null
            }
        }
        rows.addOnAttachStateChangeListener(observer)
        if (rows.isAttachedToWindow) observer.onViewAttachedToWindow(rows)
    }

    private fun episodeButton(item: EpisodeRow, tv: Boolean, showThumbnail: Boolean, progress: Double?,
        card: Boolean = false, watched: Boolean = false, loadArtwork: (ImageView, String) -> Unit): View {
        val (identity, title, released, detail, thumbnail) = item
        val future = EpisodePresentation.future(released)
        val number = if (identity.season == 0) "Special ${identity.episode}" else "S${identity.season} · E${identity.episode}"
        val description = if (future) "Not yet released" else detail
        val tagKey = "episode:${identity.imdbId}:${identity.season}:${identity.episode}"
        val play: () -> Unit = {
            if (future) toast("This episode has not been released yet") else navigate { showSources(identity) }
        }
        val more: (() -> Unit)? = if (future) null else {
            {
                val labels = listOf("Play", "Download", "Add to playlist", "Watched status") +
                    listOfNotNull("Play Next".takeIf { tv && CameoMovieNight.accepts(identity) })
                val select: (Int) -> Unit = { choice ->
                    when (choice) {
                        0 -> navigate { showSources(identity) }
                        1 -> navigate { showSources(identity, download = true) }
                        2 -> playlistPicker(CameoLibraryEntry.catalog(MediaItemData(identity.imdbId, identity.type, identity.title), identity))
                        3 -> watchedActions(identity)
                        4 -> queueMovieNight(identity)
                    }
                }
                if (tv) showTvActionSheet("$number · $title", labels.mapIndexed { index, label ->
                    PlayerSheetChoice(label) { runTitleAction { select(index) } }
                }, body.findViewWithTag(tagKey))
                else choiceDialog("$number · $title", labels, onChoice = select).show()
            }
        }
        val glass = glassPlaybackTheme()
        if (glass != null) {
            return cameoGlassEpisodeRow(this, glass, number, title, description, thumbnail, tagKey, ::image, play, more)
        }
        if (tv && card) {
            val status = if (future && detail.isNotBlank()) "$description · $detail" else description
            return CameoTvEpisodeCard(this, theme, tagKey, number, title, status, thumbnail,
                progress.takeUnless { future }, loadArtwork, { runTitleAction(play) }, more?.let { { runTitleAction(it) } },
                stillHeight = dp(EPISODE_CARD_WIDTH - 12) * 9 / 16, watched = watched && !future)
        }
        if (tv) {
            val status = if (future && detail.isNotBlank()) "$description · $detail" else description
            return CameoTvEpisodeRow(this, theme, tagKey, number, title, status, thumbnail,
                showThumbnail, progress.takeUnless { future }, loadArtwork,
                { runTitleAction(play) }, more?.let { { runTitleAction(it) } })
        }
        return button("$number   $title\n$description", play).apply {
            tag = tagKey
            contentDescription = "$number. $title. $description"
            if (more != null) setOnLongClickListener {
                more()
                true
            }
        }
    }

    private fun glassPlaybackTheme(): MobileCameoTheme? =
        if (mobileMode) MobileCameoTheme.from(theme).takeIf { it.design.isGlass } else null

    private val playbackArtwork = object : LinkedHashMap<PlaybackIdentity, String>(60, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PlaybackIdentity, String>?): Boolean = size > 160
    }

    private fun cachePlaybackArtwork(identity: PlaybackIdentity, address: String) {
        if (address.startsWith("https://")) playbackArtwork[identity.copy(title = "")] = address
    }

    private fun bindMediaCardOptions(view: View, item: MediaItemData, artwork: ImageView) =
        bindMediaCardOptions(view, item) { artwork }

    private fun bindMediaCardOptions(view: View, item: MediaItemData, artwork: () -> ImageView) {
        if (!cameoTv || item.imdbId.isBlank() || item.imdbId.startsWith("kitsu:")) return
        val details = { openMediaTitle(item, artwork()) }
        bindTvCardOptions(view, item.title, { library.isWatchlisted(item) }, play = {
            if (item.type == "movie") playTvQuickTitle(item, null, details)
            else read(generation, { catalog.details(item) }) { result -> playTvQuickTitle(result, null, details) }
        }, watchlist = {
            val add = !library.isWatchlisted(item)
            library.setWatchlist(item, add)
            toast(if (add) "Added to Watchlist" else "Removed from Watchlist")
        }, details, preview = { previewTrailer(view, item) }, queue = {
            if (item.type == "movie") queueMovieNight(PlaybackIdentity(item.imdbId, item.type, item.title))
            else read(generation, { catalog.details(item) }) { queueTvQuickTitle(it, null) }
        })
    }

    private fun bindAnimeCardOptions(view: View, title: AnimeTitle, artwork: ImageView) =
        bindAnimeCardOptions(view, title) { artwork }

    private fun bindAnimeCardOptions(view: View, title: AnimeTitle, artwork: () -> ImageView) {
        val details = { openAnimeTitle(title, artwork()) }
        bindTvCardOptions(view, title.title, { null }, play = {
            read(generation, { anime.details(title) }) { result -> playTvQuickTitle(result.media, result, details) }
        }, watchlist = {
            read(generation, { anime.details(title).media }) { item ->
                val add = !library.isWatchlisted(item)
                library.setWatchlist(item, add)
                toast(if (add) "Added to Watchlist" else "Removed from Watchlist")
            }
        }, details, preview = {
            read(generation, { anime.details(title).media }) { previewTrailer(view, it) }
        }, queue = {
            read(generation, { anime.details(title) }) { result -> queueTvQuickTitle(result.media, result) }
        })
    }

    private fun previewTrailer(view: View, item: MediaItemData) {
        if (!item.imdbId.matches(Regex("tt[0-9]{5,12}"))) {
            toast("No official trailer is available for this title.")
            return
        }
        read(generation, { CameoTrailerPreview.find(catalog.trailerIds(item)) }) { clip ->
            if (clip == null) toast("No official trailer is available for this title.")
            else CameoTrailerPreview.show(this, theme, item.title, clip, view)
        }
    }

    private fun queueTvQuickTitle(item: MediaItemData, animeCatalog: AnimeEpisodeCatalog?) {
        val next = if (item.type == "movie") PlaybackIdentity(item.imdbId, item.type, item.title)
            else tvEpisodeAction(item, animeCatalog, history.recent())?.identity
        if (next == null) toast("Open the show and pick a released episode to add.")
        else queueMovieNight(next)
    }

    private fun queueMovieNight(identity: PlaybackIdentity) {
        if (publicPreview) return
        if (!CameoMovieNight.accepts(identity)) {
            toast("Choose a matching catalog title or released episode first.")
            return
        }
        if (CameoMovieNight(this).playNext(identity)) toast("Added to the front of Movie-night queue")
    }

    private fun playTvQuickTitle(item: MediaItemData, animeCatalog: AnimeEpisodeCatalog?, showDetails: () -> Unit) {
        val identity = if (item.type == "movie") PlaybackIdentity(item.imdbId, item.type, item.title)
            else tvEpisodeAction(item, animeCatalog, history.recent())?.identity
        CameoDeliverySpeed.noteRuntime(item)
        if (identity == null) showDetails() else {
            cachePlaybackArtwork(identity, item.poster.ifBlank { item.background })
            navigate { showSources(identity) }
        }
    }

    private fun bindTvCardOptions(
        view: View, title: String, inWatchlist: () -> Boolean?, play: () -> Unit,
        watchlist: () -> Unit, details: () -> Unit, preview: () -> Unit, queue: () -> Unit,
    ) {
        val open: () -> Unit = open@{
            if (!view.isAttachedToWindow || currentContinueOptionsDialog?.isShowing == true) return@open
            val anchor = android.graphics.Rect().takeIf { view.getGlobalVisibleRect(it) }
            val save = when (inWatchlist()) {
                true -> "Remove from Watchlist"
                false -> "Add to Watchlist"
                null -> "Toggle Watchlist"
            }
            val menu = PlayerOptionSheet.create(this, title, "", listOf(
                PlayerSheetChoice("Play") { runTitleAction(play) },
                PlayerSheetChoice("Play Next") { runTitleAction(queue) },
                PlayerSheetChoice("Preview") { runTitleAction(preview) },
                PlayerSheetChoice(save) { runTitleAction(watchlist) },
                PlayerSheetChoice("View details") { runTitleAction(details) },
            ), accent, theme.cameoDesign, cardAnchor = anchor)
            val pageGeneration = generation
            currentContinueOptionsDialog = menu
            menu.setOnDismissListener {
                if (currentContinueOptionsDialog === menu) currentContinueOptionsDialog = null
                view.post {
                    if (generation == pageGeneration && currentContinueOptionsDialog == null && resumed &&
                        view.isAttachedToWindow && view.isShown && !launchingPlayer) view.requestFocus()
                }
            }
            menu.show()
        }
        continueOptions[view] = open
        view.setTag(R.id.cameo_play_action, CameoPlayAction { runTitleAction(play) })
        view.isLongClickable = true
        view.setOnLongClickListener { open(); true }
    }

    private fun choiceDialog(title: String, labels: List<String>, selected: Int? = null, cancelLabel: String = "Cancel",
        onChoice: (Int) -> Unit): Dialog {
        val design = glassPlaybackTheme()?.design
        if (design != null) return PlayerOptionSheet.create(this, title, "", labels.mapIndexed { index, label ->
            PlayerSheetChoice(label, checked = index == selected) { onChoice(index) }
        }, accent, design)
        val dialog = CameoPanels.builder(this, theme).setTitle(title).setNegativeButton(cancelLabel, null)
        if (selected == null) dialog.setItems(labels.toTypedArray()) { _, index -> onChoice(index) }
        else dialog.setSingleChoiceItems(labels.toTypedArray(), selected) { window, index -> window.dismiss(); onChoice(index) }
        return dialog.create()
    }

    private fun playbackChoiceList() = CameoPlaybackChoiceList(this, activePalette, glassPlaybackTheme()).also {
        body.addView(it.view, margin(-1, -2))
    }

    private fun playbackChoiceControl(label: String, action: () -> Unit): TextView {
        val control = button(label, action)
        val glass = glassPlaybackTheme() ?: return control
        // A glass capsule, as the kit's glass buttons.
        val radius = if (glass == MobileCameoTheme.VELVET_HOUSE) 7 else CameoPhoneKit.BUTTON_LARGE / 2
        control.background = CameoGlassChrome(this, glass.design).surface(radius)
        control.setTextColor(CameoPhoneKit.VIBRANT)
        // The kit's large glass button: 50 points tall, its label 20 points in from its ends.
        control.setPaddingRelative(dp(20), dp(10), dp(20), dp(10))
        control.minHeight = dp(CameoPhoneKit.BUTTON_LARGE)
        control.setOnFocusChangeListener { view, focused ->
            view.foreground = if (focused) FocusRingDrawable(glass.palette.accent, dp(radius).toFloat(), true,
                resources.displayMetrics.density) else null
        }
        return control
    }

    private fun playbackChoiceHeight(legacyHeight: Int) = if (glassPlaybackTheme() == null) legacyHeight else -2

    @Suppress("DEPRECATION")
    private fun playbackPickerBack() {
        if (glassPlaybackTheme() == null || backStack.isEmpty()) return
        body.addView(playbackChoiceControl("Back") { onBackPressed() }.apply {
            tag = "playback:back"
            minWidth = dp(64)
            gravity = Gravity.CENTER
        }, 0, margin(-2, -2, bottom = 12))
    }

    /** [manual] marks the source list itself, so redrawing it never starts a video on its own. */
    private class SourcePickerState(var quality: String? = null, val manual: Boolean = false)

    private fun showSources(identity: PlaybackIdentity, download: Boolean = false, state: SourcePickerState = SourcePickerState()) {
        if (!canPlayForProfile(profile.id, identity) || (download && kidsActive)) {
            toast("Choose an approved title in Kids Home.")
            return
        }
        if (cameoTv && !download && ::shellRoot.isInitialized) {
            shellRoot.findViewById<ImageView>(R.id.cameo_detail_artwork)?.let { art ->
                tvOpeningArtwork = CameoPlaybackArtwork.capture(shellRoot, art)?.let {
                    TvOpeningArtwork(identity.copy(title = ""), it, SystemClock.uptimeMillis())
                }
            }
        }
        val providerId = playbackPreferences.providerId
        if (!download && !state.manual && playbackPreferences.startAutomatically && automaticStartAvailable(providerId)) {
            startBestSource(identity, providerId)
            return
        }
        val listing = if (state.manual) state else SourcePickerState(state.quality, manual = true)
        if (providerId != "torbox") { providerSources(providerId, identity, download, listing); rememberTvPlaybackLocation(identity); return }
        current = { showSources(identity, download, listing) }
        val suffix = if (identity.type == "series") "  ·  S${identity.season} E${identity.episode}" else ""
        val sheet = if (cameoTv && ::shellRoot.isInitialized) CameoTvSheetBackdrop.begin(window, shellRoot) else null
        val id = page(identity.title + suffix, "Choose a source to ${if (download) "download" else "play"} through TorBox.")
        sheet?.install(shellRoot, scroller, body.getChildAt(0) ?: body)
        rememberTvPlaybackLocation(identity)
        playbackPickerBack()
        val service = sourceServiceControl("TorBox", identity, download, listing)
        if (!store.has("torbox.token")) {
            body.addView(playbackChoiceControl("Connect TorBox") { startTorBox() }, margin(200, playbackChoiceHeight(44))); return
        }
        val accountRevision = torbox.accountRevision()
        read(id, { resolver.sources(identity, expectedRevision = accountRevision) }) { sources ->
            if (accountRevision != torbox.accountRevision()) return@read
            if (BuildConfig.DEBUG) auditListedSources = sources
            if (sources.isEmpty()) body.addView(text("No sources were returned. Try again later or browse My TorBox.", 15, muted))
            val delivery = CameoDeliverySpeed.limit(this, identity.type, identity.imdbId)
            val entries = sources.distinctBy(TvChoiceKeys::source).map { source ->
                val availability = when {
                    source.directUrl.isNotBlank() -> CameoTvSourceComparison.Availability.DIRECT
                    source.cached -> CameoTvSourceComparison.Availability.READY
                    else -> CameoTvSourceComparison.Availability.MAY_TRANSFER
                }
                CameoTvSourceComparison.Entry(TvChoiceKeys.source(source), source, availability,
                    mayPause = CameoDeliverySpeed.tooHeavy(source, delivery) || CameoVideoHardware.device?.plays(source) == false) {
                    if (!source.cached && source.directUrl.isBlank()) {
                        confirm("Add this source to your TorBox account? A transfer may need time to finish.") {
                            resolve(source, identity, accountRevision, download)
                        }
                    } else resolve(source, identity, accountRevision, download)
                }
            }
            val anchor = sourceComparisonOption(identity, entries, service) ?: service
            val choices = playbackChoiceList()
            val versions = entries.take(70)
            versions.forEach { entry ->
                val source = entry.source
                val direct = source.directUrl.isNotBlank()
                val status = when {
                    direct -> if (download) "DIRECT DOWNLOAD" else "DIRECT STREAM"
                    source.cached -> "READY IN TORBOX"
                    else -> "TRANSFER MAY BE NEEDED"
                }
                // A version heavier than the connection carried when a video last kept pausing says so.
                val pausing = if (entry.mayPause && !download) "   ·   MAY KEEP PAUSING" else ""
                choices.addSource(entry.key, source, "$status$pausing   ·   ${source.provider}",
                    confirmed = source.cached || direct, action = entry.select)
            }
            addQualityFilter(choices.view, versions.map { it.source }, listing, anchor)
        }
    }

    private fun sourceComparisonOption(
        identity: PlaybackIdentity,
        entries: List<CameoTvSourceComparison.Entry>,
        previous: View? = null,
        label: String = "Compare sources",
    ): View? {
        if (!cameoTv || entries.isEmpty()) return null
        return playbackChoiceControl(label) { navigate { showTvSourceComparison(identity, entries, label) } }.apply {
            id = View.generateViewId()
            tag = "playback:source-compare"
            if (previous != null) {
                previous.nextFocusDownId = id
                nextFocusUpId = previous.id
            }
            body.addView(this, margin(225, playbackChoiceHeight(40), bottom = 10))
        }
    }

    private fun showTvSourceComparison(identity: PlaybackIdentity, entries: List<CameoTvSourceComparison.Entry>, label: String) {
        current = { showTvSourceComparison(identity, entries, label) }
        val title = identity.title + if (identity.type == "series") " · S${identity.season} E${identity.episode}" else ""
        val id = page(label, title)
        playbackPickerBack()
        CameoTvSourceComparison(this, theme).render(body, entries)
        focusAfterRender(id)
    }

    private fun sourceServiceControl(label: String, identity: PlaybackIdentity, download: Boolean, state: SourcePickerState) =
        playbackChoiceControl("${if (download) "Download service" else "Playback service"} · $label  ›") {
            chooseProvider { showSources(identity, download, state) }
        }.apply {
            id = View.generateViewId()
            tag = "playback:source-service"
            body.addView(this, margin(-1, playbackChoiceHeight(40), bottom = 10))
        }

    private fun providerSources(providerId: String, identity: PlaybackIdentity, download: Boolean, state: SourcePickerState) {
        current = { providerSources(providerId, identity, download, state) }
        val spec = ProviderHub.SPECS.first { it.id == providerId }
        val sheet = if (cameoTv && ::shellRoot.isInitialized) CameoTvSheetBackdrop.begin(window, shellRoot) else null
        val id = page(identity.title + if (identity.type == "series") " · S${identity.season} E${identity.episode}" else "",
            "Choose a source to ${if (download) "download" else "play"} through ${spec.label}.")
        sheet?.install(shellRoot, scroller, body.getChildAt(0) ?: body)
        playbackPickerBack()
        val service = sourceServiceControl(spec.label, identity, download, state)
        if (!providers.connected(providerId)) {
            body.addView(playbackChoiceControl("Connect ${spec.label}") { navigate { providerSettings(providerId) } },
                margin(240, playbackChoiceHeight(44))); return
        }
        val revision = providers.accountRevision(providerId)
        if (providerId == "easynews") {
            read(id, { providers.searchEasynews(identity, expectedRevision = revision) }) { files ->
                if (revision != providers.accountRevision(providerId)) return@read
                val entries = files.map { file ->
                    val availability = if (file.direct) CameoTvSourceComparison.Availability.DIRECT
                        else CameoTvSourceComparison.Availability.UNKNOWN
                    CameoTvSourceComparison.Entry("provider-file:$providerId:${file.id}", SourceItem(file.name, ""),
                        availability, file.size) {
                        if (revision == providers.accountRevision(providerId)) playProviderFile(providerId, file, identity, revision, download)
                        else toast("The provider account changed. Reopen this source.")
                    }
                }
                val anchor = sourceComparisonOption(identity, entries, service) ?: service
                val choices = providerFileRows(providerId, files, identity, accountRevision = revision, download = download)
                addQualityFilter(choices.view, files.map { SourceItem(it.name, "") }, state, anchor)
            }
        } else read(id, { resolver.sourcesUncached(identity) }) { sources ->
            if (revision != providers.accountRevision(providerId)) return@read
            if (sources.isEmpty()) body.addView(text("No sources are available. Try another service or source provider.", 14, muted))
            val entries = sources.distinctBy(TvChoiceKeys::source).map { source ->
                val availability = if (source.directUrl.isNotBlank()) CameoTvSourceComparison.Availability.DIRECT
                    else CameoTvSourceComparison.Availability.UNKNOWN
                CameoTvSourceComparison.Entry("$providerId:${TvChoiceKeys.source(source)}", source, availability) {
                    val prepare = { prepareProviderSource(providerId, source, identity, revision, download) }
                    if (source.directUrl.isNotBlank()) prepare()
                    else confirm("Prepare this source in your ${spec.label} account? A transfer may be created.", prepare)
                }
            }
            val anchor = sourceComparisonOption(identity, entries, service) ?: service
            val choices = playbackChoiceList()
            val versions = entries.take(70)
            versions.forEach { entry ->
                val source = entry.source
                val direct = source.directUrl.isNotBlank()
                choices.addSource(entry.key, source,
                    if (direct) (if (download) "DIRECT DOWNLOAD" else "DIRECT STREAM")
                    else "${spec.label} · availability checked after selection", direct, entry.select)
            }
            addQualityFilter(choices.view, versions.map { it.source }, state, anchor)
        }
    }

    private fun prepareProviderSource(providerId: String, source: SourceItem, identity: PlaybackIdentity, revision: String,
                                      download: Boolean = false, automatic: Boolean = false) {
        if (resolvingGeneration == generation || launchingPlayer) return
        val request = generation; resolvingGeneration = request
        load(request, {
            try { providers.prepare(providerId, source, identity, expectedRevision = revision) }
            catch (error: Exception) { runOnUiThread { if (resolvingGeneration == request) resolvingGeneration = null }; throw error }
        }) { prepared ->
            resolvingGeneration = null
            if (revision != providers.accountRevision(providerId)) { toast("The provider account changed. Choose a source again."); return@load }
            when {
                prepared.playback != null -> playProvider(prepared.playback, identity.title, identity, mediaKey(identity), download)
                prepared.automaticFile != null -> playProviderFile(providerId, prepared.automaticFile!!, identity, revision, download)
                automatic && automaticChoice(prepared) != null ->
                    playProviderFile(providerId, automaticChoice(prepared)!!, identity, revision, download)
                else -> navigate {
                    current = { providerVersions(providerId, prepared.files, identity, prepared.preferredFileId, revision, download) }
                    providerVersions(providerId, prepared.files, identity, prepared.preferredFileId, revision, download)
                }
            }
        }
    }

    private fun mediaKey(identity: PlaybackIdentity) = "media:${if(identity.catalogNamespace.isBlank())"" else identity.catalogNamespace+":"}${identity.imdbId}:${identity.season}:${identity.episode}"

    private fun providerVersions(providerId: String, files: List<ProviderFile>, identity: PlaybackIdentity, preferred: String?, accountRevision: String, download: Boolean = false) {
        current = { providerVersions(providerId, files, identity, preferred, accountRevision, download) }
        val id = page(if (download) "Choose a file to download" else "Choose a video version",
            "Each row ${if (download) "downloads" else "plays"} that exact file through ${ProviderHub.SPECS.first { it.id == providerId }.label}.")
        playbackPickerBack()
        if (accountRevision != providers.accountRevision(providerId)) {
            body.addView(text("The provider account changed. Go back and choose a new source.", 14, muted)); return
        }
        if (cameoTv) sourceComparisonOption(identity, files.map { file ->
            CameoTvSourceComparison.Entry("provider-file:$providerId:${file.id}", SourceItem(file.name, ""),
                CameoTvSourceComparison.Availability.EXACT_FILE, file.size) {
                if (accountRevision == providers.accountRevision(providerId))
                    playProviderFile(providerId, file, identity, accountRevision, download)
                else toast("The provider account changed. Reopen this source.")
            }
        }, label = "Compare files")
        providerFileRows(providerId, files, identity, accountRevision, download)
        if (pendingFocus == null && preferred != null) pendingFocus = TvFocusSnapshot("provider-file:$providerId:$preferred", 0)
        focusAfterRender(id)
    }

    private fun providerFileRows(providerId: String, files: List<ProviderFile>, identity: PlaybackIdentity? = null,
        accountRevision: String = providers.accountRevision(providerId), download: Boolean = false): CameoPlaybackChoiceList {
        val choices = playbackChoiceList()
        if (files.isEmpty()) body.addView(text("No playable video files are available yet.", 14, muted))
        files.forEach { file ->
            choices.addFile("provider-file:$providerId:${file.id}", file.name,
                if (file.size > 0) String.format(java.util.Locale.getDefault(), "%.2f GB", file.size / 1_000_000_000.0) else "Video file") {
                if (accountRevision == providers.accountRevision(providerId)) playProviderFile(providerId, file, identity, accountRevision, download)
                else toast("The provider account changed. Reopen this folder or source.")
            }
        }
        return choices
    }

    private fun playProviderFile(providerId: String, file: ProviderFile, identity: PlaybackIdentity?, revision: String, download: Boolean = false) {
        if (launchingPlayer || resolvingGeneration == generation) { toast("Preparing your selected file…"); return }
        val request = generation; resolvingGeneration = request
        read(request, {
            try { providers.playback(providerId, file, expectedRevision = revision) }
            catch (error: Exception) { runOnUiThread { if (resolvingGeneration == request) resolvingGeneration = null }; throw error }
        }) { playback ->
            resolvingGeneration = null
            if (revision == providers.accountRevision(providerId)) playProvider(playback, identity?.title ?: file.name, identity,
                identity?.let(::mediaKey) ?: providerFileKey(providerId, file), download, videoName = file.name)
        }
    }

    private fun playProvider(playback: ProviderPlayback, title: String, identity: PlaybackIdentity?, key: String, download: Boolean = false,
        videoName: String? = null) {
        play(playback.url, title, identity, key, playback.headers, download, videoName)
    }

    /** Provider IDs can themselves be protected links; persist only an opaque local lookup key. */
    private fun providerFileKey(providerId: String, file: ProviderFile): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest("${file.id}\u0000${file.name}\u0000${file.link}".toByteArray(Charsets.UTF_8))
        return "provider:$providerId:" + digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun providerCloud(providerId: String, folderId: String = "", expectedRevision: String? = null) {
        current = { providerCloud(providerId, folderId, expectedRevision) }; destination = "library"; refreshNavigation()
        val spec = ProviderHub.SPECS.first { it.id == providerId }
        val id = page("My ${spec.label}", "Your cloud library.")
        listConnectionsRow()
        body.addView(button("Playback service · ${spec.label}  ›") { chooseProvider { cloud("torrents") } }, margin(-1, 42, bottom = 10))
        if (!providers.connected(providerId)) { body.addView(button("Connect ${spec.label}") { navigate { providerSettings(providerId) } }, margin(-1, 44)); return }
        if (!spec.cloud) { body.addView(text("Search a movie or episode to browse Easynews results.", 14, muted)); return }
        val revision = expectedRevision ?: providers.accountRevision(providerId)
        if (revision != providers.accountRevision(providerId)) {
            body.addView(text("The provider account changed. Go back and reopen its library.", 14, muted)); return
        }
        read(id, { providers.cloud(providerId, folderId, expectedRevision = revision) }) { folders ->
            if (revision != providers.accountRevision(providerId)) return@read
            val choices = TvChoiceList(this); body.addView(choices, margin(-1, -2))
            if (folders.isEmpty()) body.addView(text("Your ${spec.label} library is empty.", 14, muted))
            folders.forEach { folder -> choices.addChoice(TvChoiceRow(this, "provider-folder:$providerId:${folder.id}", folder.name,
                if (folder.directory) "Folder" else if (folder.ready) "Ready to browse" else "Processing · open to check files", palette = activePalette) {
                navigate {
                    if (folder.directory) providerCloud(providerId, folder.id, revision) else {
                        current = { providerCloudFiles(providerId, folder, revision) }; providerCloudFiles(providerId, folder, revision)
                    }
                }
            }) }
        }
    }

    private fun providerCloudFiles(providerId: String, folder: ProviderFolder, accountRevision: String) {
        current = { providerCloudFiles(providerId, folder, accountRevision) }
        val id = page(folder.name, "Choose a video file. Unidentified cloud videos do not send tracking updates.")
        playbackPickerBack()
        val revision = accountRevision
        if (revision != providers.accountRevision(providerId)) {
            body.addView(text("The provider account changed. Go back and reopen its library.", 14, muted)); return
        }
        read(id, { providers.files(providerId, folder.id, expectedRevision = revision) }) { files ->
            if (revision == providers.accountRevision(providerId)) providerFileRows(providerId, files.filter {
                Regex("(?i)\\.(mkv|mp4|m4v|avi|mov|webm|ts|m2ts|mpg|mpeg)$").containsMatchIn(it.name)
            }, accountRevision = revision)
        }
    }

    private fun chooseProvider(done: () -> Unit) {
        val specs = ProviderHub.SPECS
        val labels = specs.map { "${it.label}${if (providers.connected(it.id)) " · connected" else ""}${if (it.experimental) " · experimental" else ""}" }
        choiceDialog("Playback service", labels, selected = specs.indexOfFirst { it.id == playbackPreferences.providerId }) { index ->
            playbackPreferences.providerId = specs[index].id; updateBadge(); done()
        }.show()
    }

    private fun resolve(source: SourceItem, identity: PlaybackIdentity, accountRevision: String, download: Boolean = false) {
        if (accountRevision != torbox.accountRevision()) { toast("The TorBox account changed. Reopen the source list."); return }
        if (resolvingGeneration == generation || launchingPlayer) { toast("Preparing the selected source…"); return }
        val request = generation; resolvingGeneration = request
        val progress = busyLine(if (download) "Preparing your download…" else "Preparing your video…")
        worker.execute {
            try {
                val prepared = resolver.prepare(source, identity, expectedRevision = accountRevision)
                runOnUiThread {
                    if (request == generation && !isFinishing && !isDestroyed) {
                        resolvingGeneration = null; endBusy(progress)
                        if (accountRevision != torbox.accountRevision()) { toast("The TorBox account changed. Choose a source again."); return@runOnUiThread }
                        playPrepared(prepared, source, accountRevision, download)
                    }
                }
            } catch (error: Exception) { runOnUiThread {
                if (request == generation && !isFinishing && !isDestroyed) { resolvingGeneration = null; endBusy(progress); showError(error); focusAfterRender(request) }
            } }
        }
    }

    private fun playPrepared(prepared: PreparedSource, source: SourceItem, accountRevision: String, download: Boolean) {
        when (prepared) {
            is PreparedSource.Direct -> play(prepared.url, prepared.identity.title, prepared.identity,
                "media:${prepared.identity.imdbId}:${prepared.identity.season}:${prepared.identity.episode}", source.requestHeaders, download,
                videoName = "${source.title} ${source.detail}")
            is PreparedSource.Files -> {
                torboxFolderRevisions[prepared.folder] = accountRevision
                val only = prepared.automaticFile
                if (only != null) playPreparedFile(prepared, only, download)
                else navigate { preparedFiles(prepared, download) }
            }
        }
    }

    private class AutomaticStart(val identity: PlaybackIdentity, val cover: View, val returnFocus: View?) {
        @Volatile var cancelled = false
    }
    private var automaticStart: AutomaticStart? = null
    /**
     * While the player hands over a title to start (another episode, Up Next), the cover is solid black and shows at
     * once: the screen behind it is not where the viewer was, and the player is only changing what it plays.
     */
    private var startCoverOpaque = false

    private fun automaticStartAvailable(providerId: String) = when (providerId) {
        "torbox" -> store.has("torbox.token")
        "easynews" -> false
        else -> providers.connected(providerId)
    }

    /**
     * Starts the best version that can play right now, behind a short cover on the screen the viewer pressed
     * Play on. When nothing suitable is ready, or no version opens, the source list appears as before.
     */
    private fun startBestSource(identity: PlaybackIdentity, providerId: String) {
        // The caller navigated toward the source list. Stay on the screen Play was pressed on instead.
        backStack.removeLastOrNull()?.let { previous -> current = previous.screen }
        if (launchingPlayer || automaticStart != null) return
        val preferences = CameoAutoSource.preferences(playbackPreferences.qualityLimit, playbackPreferences.audioLanguage)
        val start = AutomaticStart(identity, automaticStartCover(identity, preferences), currentFocus)
        automaticStart = start
        val torBox = providerId == "torbox"
        val revision = if (torBox) torbox.accountRevision() else providers.accountRevision(providerId)
        worker.execute {
            val chosen: Pair<SourceItem, PreparedSource?>? = try {
                val sources = if (torBox) resolver.sources(identity, expectedRevision = revision) else resolver.sourcesUncached(identity)
                val ranked = CameoAutoSource.rank(sources, preferences, CameoDeliverySpeed.limit(this, identity.type, identity.imdbId))
                    .let { candidates -> if (torBox) candidates else candidates.filter { it.directUrl.isNotBlank() } }
                var opened: Pair<SourceItem, PreparedSource?>? = null
                // A version that will not open is skipped for the next one, up to three in all.
                for (source in ranked.take(3)) {
                    if (start.cancelled) break
                    opened = if (!torBox) source to null
                        else runCatching { source to resolver.prepare(source, identity, expectedRevision = revision) }.getOrNull()
                    if (opened != null) break
                }
                opened
            } catch (_: Exception) { null }
            runOnUiThread {
                if (automaticStart !== start) return@runOnUiThread
                finishAutomaticStart(restoreFocus = false)
                if (start.cancelled || isFinishing || isDestroyed) return@runOnUiThread
                val stillCurrent = revision == (if (torBox) torbox.accountRevision() else providers.accountRevision(providerId))
                val prepared = chosen?.second
                when {
                    chosen == null || !stillCurrent -> {
                        toast("No version that can start right away was found. Choose a source.")
                        navigate { showSources(identity, state = SourcePickerState(manual = true)) }
                    }
                    prepared == null -> prepareProviderSource(providerId, chosen.first, identity, revision, automatic = true)
                    prepared is PreparedSource.Files && prepared.automaticFile == null && automaticChoice(prepared) != null -> {
                        torboxFolderRevisions[prepared.folder] = revision
                        playPreparedFile(prepared, automaticChoice(prepared)!!)
                    }
                    else -> playPrepared(prepared, chosen.first, revision, download = false)
                }
            }
        }
    }

    /**
     * Play's own pick inside a source holding several eligible videos (already narrowed to this movie or episode):
     * the file named like the source, else the largest, which is the fullest version.
     */
    private fun automaticChoice(prepared: PreparedSource.Files): CloudFile? = prepared.automaticFile
        ?: prepared.files.firstOrNull { it.id == prepared.preferredFileId } ?: prepared.files.maxByOrNull { it.size }

    private fun automaticChoice(prepared: ProviderPreparedSource): ProviderFile? = prepared.automaticFile
        ?: prepared.files.firstOrNull { it.id == prepared.preferredFileId } ?: prepared.files.maxByOrNull { it.size }

    private fun automaticStartCover(identity: PlaybackIdentity, preferences: CameoAutoSource.Preferences): View {
        val episode = if (identity.type == "series" && identity.episode > 0) "  ·  S${identity.season} E${identity.episode}" else ""
        if (mobileMode && phoneKitScreen() != null) return phoneStartCover("${identity.title}$episode",
            "Best version up to ${preferences.limit.label}" + if (preferences.englishAudio) "  ·  English audio" else "")
        val cover = FrameLayout(this).apply {
            tag = "cameo:automatic-start"
            setBackgroundColor(if (startCoverOpaque) Color.BLACK else 0xE0000000.toInt())
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
            contentDescription = "Starting ${identity.title}$episode. Select chooses a source instead. Back cancels."
            // On the Quest a pinch anywhere would cancel the start: there it takes the cover's own buttons.
            if (!CameoSpatial.active) setOnClickListener { chooseSourceInstead() }
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        column.addView(ProgressBar(this).apply {
            isIndeterminate = true
            if (cameoTv) useCameoTvProgress(Color.WHITE)
        }, LinearLayout.LayoutParams(dp(34), dp(34)))
        column.addView(text("Starting ${identity.title}$episode", 22, Color.WHITE, true).apply {
            gravity = Gravity.CENTER; maxLines = 2
        }, margin(-2, -2, top = 18))
        val audio = if (preferences.englishAudio) "  ·  English audio" else ""
        column.addView(text("Best version up to ${preferences.limit.label}$audio", 14, 0xD1FFFFFF.toInt()).apply {
            gravity = Gravity.CENTER
        }, margin(-2, -2, top = 6))
        if (CameoSpatial.active) {
            val point = resources.displayMetrics.widthPixels / 1280f
            val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            buttons.addView(CameoSpatial.capsuleButton(this, "Choose a Source", point) { chooseSourceInstead() })
            buttons.addView(CameoSpatial.capsuleButton(this, "Cancel", point) { cancelAutomaticStart() },
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = (12f * point).roundToInt() })
            column.addView(buttons, margin(-2, -2, top = 26))
        } else column.addView(text("Select to choose a source  ·  Back to cancel", 13, 0x8CFFFFFF.toInt()).apply {
            gravity = Gravity.CENTER
        }, margin(-2, -2, top = 26))
        cover.addView(column, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        shellRoot.addView(cover, FrameLayout.LayoutParams(-1, -1))
        cover.requestFocus()
        if (CameoTvGlassPreferences.motionEnabled(this) && !startCoverOpaque) {
            cover.alpha = 0f
            cover.animate().alpha(1f).setDuration(160L).start()
        }
        return cover
    }

    /**
     * The phone's cover while Play finds a version: the kit's alert card on its overlay, with iOS's activity
     * indicator and buttons a finger can press. A touch beside the card does nothing, so a hurried tap cannot
     * send the viewer off to the source list by accident.
     */
    private fun phoneStartCover(title: String, detail: String): View {
        val cover = FrameLayout(this).apply {
            tag = "cameo:automatic-start"
            // Black while the player changes episode: the page behind is not where the viewer was.
            setBackgroundColor(if (startCoverOpaque) Color.BLACK else CameoPhoneKit.OVERLAY)
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
            contentDescription = "Starting $title."
        }
        val card = LinearLayout(this).apply {
            tag = "cameo:automatic-start:card"
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = CameoPhoneKit.glassCard(this@MainActivity, CameoPhoneKit.ALERT_RADIUS)
            clipToOutline = true
            val padding = dp(CameoPhoneKit.ALERT_PADDING)
            setPadding(padding, padding, padding, padding)
        }
        card.addView(CameoPhoneKit.Spinner(this), LinearLayout.LayoutParams(dp(CameoPhoneKit.SPINNER_LARGE), dp(CameoPhoneKit.SPINNER_LARGE)).apply { topMargin = dp(10) })
        card.addView(CameoPhoneKit.text(this, "Starting $title", CameoPhoneKit.HEADLINE, CameoPhoneKit.LABEL).apply {
            gravity = Gravity.CENTER; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(8), 0, dp(8), 0)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        card.addView(CameoPhoneKit.text(this, detail, CameoPhoneKit.SUBHEADLINE, CameoPhoneKit.LABEL_SECONDARY).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(8), 0)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        fun action(label: String, top: Int, run: () -> Unit) = card.addView(
            CameoPhoneKit.text(this, label, CameoPhoneKit.HEADLINE, CameoPhoneKit.LABEL).apply {
                tag = "cameo:automatic-start:$label"
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                background = CameoPhoneKit.pressable(CameoPhoneKit.capsule(CameoPhoneKit.FILL_SECONDARY), CameoPhoneKit.capsule(Color.WHITE))
                setOnClickListener { run() }
            }, LinearLayout.LayoutParams(-1, dp(CameoPhoneKit.ALERT_BUTTON)).apply { topMargin = dp(top) })
        action("Choose a Source", 24) { chooseSourceInstead() }
        action("Cancel", CameoPhoneKit.ALERT_GAP) { cancelAutomaticStart() }
        cover.addView(card, FrameLayout.LayoutParams(dp(CameoPhoneKit.ALERT_WIDTH), -2, Gravity.CENTER))
        // Over the whole screen, the strips of the status bar and the gesture bar included.
        cover.setPadding(shellRoot.paddingLeft, shellRoot.paddingTop, shellRoot.paddingRight, shellRoot.paddingBottom)
        shellRoot.addView(cover, FrameLayout.LayoutParams(-1, -1).apply {
            setMargins(-shellRoot.paddingLeft, -shellRoot.paddingTop, -shellRoot.paddingRight, -shellRoot.paddingBottom)
        })
        cover.requestFocus()
        if (!startCoverOpaque) {
            cover.alpha = 0f
            cover.animate().alpha(1f).setDuration(160L).start()
        }
        return cover
    }

    private fun finishAutomaticStart(restoreFocus: Boolean) {
        val start = automaticStart ?: return
        automaticStart = null
        start.cover.animate().cancel()
        (start.cover.parent as? ViewGroup)?.removeView(start.cover)
        if (restoreFocus) start.returnFocus?.takeIf { it.isAttachedToWindow && it.isShown }?.requestFocus()
    }

    private fun cancelAutomaticStart() {
        automaticStart?.cancelled = true
        finishAutomaticStart(restoreFocus = true)
    }

    private fun chooseSourceInstead() {
        val identity = automaticStart?.identity ?: return
        cancelAutomaticStart()
        navigate { showSources(identity, state = SourcePickerState(manual = true)) }
    }

    private fun preparedFiles(prepared: PreparedSource.Files, download: Boolean = false) {
        current = { preparedFiles(prepared, download) }
        val identity = prepared.identity
        val suffix = if (identity.type == "series") " · S${identity.season} E${identity.episode}" else ""
        val id = page(if (download) "Choose a file to download" else "Choose a video version",
            "Choose the file for ${identity.title}$suffix. Each row ${if (download) "downloads" else "plays"} that exact file.")
        playbackPickerBack()
        if (!publicPreview && torboxFolderRevisions[prepared.folder] != torbox.accountRevision()) {
            body.addView(text("The TorBox account changed. Go back and choose a source again.", 14, muted)); return
        }
        if (cameoTv) sourceComparisonOption(identity, prepared.files.map { file ->
            CameoTvSourceComparison.Entry(TvChoiceKeys.file(prepared.folder.kind, prepared.folder.id, file.id),
                SourceItem(file.name, ""), CameoTvSourceComparison.Availability.EXACT_FILE, file.size) {
                playPreparedFile(prepared, file, download)
            }
        }, label = "Compare files")
        val choices = playbackChoiceList()
        prepared.files.forEach { file ->
            choices.addFile(TvChoiceKeys.file(prepared.folder.kind, prepared.folder.id, file.id),
                file.name, fileSize(file)) { playPreparedFile(prepared, file, download) }
        }
        if (prepared.files.isEmpty()) body.addView(text("No eligible video files are available. Go back and choose another source.", 15, muted))
        if (pendingFocus == null) prepared.preferredFileId?.let { fileId ->
            pendingFocus = TvFocusSnapshot(TvChoiceKeys.file(prepared.folder.kind, prepared.folder.id, fileId), 0)
        }
        focusAfterRender(id)
    }

    private fun playPreparedFile(prepared: PreparedSource.Files, file: CloudFile, download: Boolean = false) {
        val identity = prepared.identity
        streamFile(prepared.folder, file, identity.title, identity,
            "media:${identity.imdbId}:${identity.season}:${identity.episode}", download)
    }

    private fun cloud(kind: String) {
        if (playbackPreferences.providerId != "torbox") { providerCloud(playbackPreferences.providerId); return }
        current = { cloud(kind) }
        destination = "library"; refreshNavigation()
        val id = page("My TorBox", "Your library, ready for the big screen.")
        listConnectionsRow()
        body.addView(button("Playback service · TorBox  ›") { chooseProvider { cloud("torrents") } }, margin(-1, 42, bottom = 10))
        if (!store.has("torbox.token")) { body.addView(button("Connect TorBox") { startTorBox() }, margin(190, 44)); return }
        val tabs = horizontalRow()
        listOf("torrents" to "Torrents", "usenet" to "Usenet", "webdl" to "Web downloads").forEach { (key, title) -> tabs.addView(button(title) { cloud(key) }, margin(150, 39, right = 8)) }
        val accountRevision = torbox.accountRevision()
        read(id, { torbox.cloud(kind, expectedRevision = accountRevision) }) { folders ->
            if (accountRevision != torbox.accountRevision()) return@read
            if (folders.isEmpty()) body.addView(text("Nothing here yet. Your TorBox downloads will appear in this library.", 15, muted))
            val choices = TvChoiceList(this); body.addView(choices, margin(-1, -2))
            folders.forEach { folder ->
                torboxFolderRevisions[folder] = accountRevision
                choices.addChoice(TvChoiceRow(this, TvChoiceKeys.folder(folder.kind, folder.id),
                folder.name, if (folder.ready) "Ready to browse" else "Not ready yet", palette = activePalette) {
                navigate { cloudFolder(folder) }
            }) }
        }
    }

    private fun cloudFolder(folder: CloudFolder) {
        current = { cloudFolder(folder) }
        val id = page(folder.name, "Choose a video file.")
        playbackPickerBack()
        val accountRevision = torboxFolderRevisions[folder]
        if (accountRevision == null || accountRevision != torbox.accountRevision()) {
            body.addView(text("The TorBox account changed. Go back and reopen its library.", 14, muted)); return
        }
        read(id, { torbox.folder(folder.kind, folder.id, expectedRevision = accountRevision) }) { result ->
            if (accountRevision != torbox.accountRevision()) return@read
            torboxFolderRevisions[result] = accountRevision
            val files = result.files.filter { Regex("\\.(mkv|mp4|m4v|avi|mov|webm|ts|m2ts|mpg|mpeg)$", RegexOption.IGNORE_CASE).containsMatchIn(it.name) }
            if (files.isEmpty()) body.addView(text("No playable video files are available yet.", 15, muted))
            val choices = playbackChoiceList()
            files.forEach { file -> choices.addFile(TvChoiceKeys.file(result.kind, result.id, file.id),
                file.name, fileSize(file)) { cloudChoice(result, file) } }
        }
    }

    private fun fileSize(file: CloudFile) = String.format(java.util.Locale.getDefault(), "%.2f GB", file.size.toDouble() / 1_000_000_000)

    /** Debug-only, offline fixture uses the same cards/navigation without loading any account or library. */
    private fun sourceChoiceAudit() = renderSourceChoiceAudit(SourcePickerState())

    private fun renderSourceChoiceAudit(state: SourcePickerState) {
        current = { renderSourceChoiceAudit(state) }
        val id = page("Source navigation check", "Seventy synthetic source versions. No account or playback request is made.")
        val service = playbackChoiceControl("Playback service · Public fixture  ›") { toast("Offline navigation fixture") }
            .apply {
                this.id = View.generateViewId()
                tag = "fixture:source-service"
            }
        body.addView(service, margin(-1, playbackChoiceHeight(40), bottom = 10))
        // Match production: an already-focusable top action precedes asynchronously arriving rows.
        if (mobileMode) queueMobileRead(id)
        body.postDelayed({
            if (id != generation || isDestroyed) return@postDelayed
            val choices = playbackChoiceList()
            val sources = List(70) { index ->
                val resolution = when { index < 24 -> "2160p"; index < 48 -> "1080p"; else -> "720p" }
                SourceItem("Version ${index + 1} · Example Movie 2026 extended edition with a deliberately long title to verify every row remains independently selectable",
                    "Public fixture", infoHash = String.format(java.util.Locale.ROOT, "%040x", index + 1), fileIndex = index, cached = true,
                    detail = "$resolution · synthetic file · no network")
            }
            sources.forEachIndexed { index, source ->
                choices.addSource(TvChoiceKeys.source(source), source, "READY IN TORBOX · Public fixture", confirmed = true) {
                    navigate { sourceChoiceAuditFiles(index + 1) }
                }
            }
            addQualityFilter(choices.view, sources, state, service, offerFilter = choices.usesGlass)
            if (mobileMode) finishMobileRead(id) else focusAfterRender(id)
        }, 120)
    }

    private fun sourceChoiceAuditFiles(sourceVersion: Int) {
        current = { sourceChoiceAuditFiles(sourceVersion) }
        val id = page("Choose a video version", "Selected source version $sourceVersion. All filenames below are synthetic.")
        playbackPickerBack()
        val selection = text("Choose a file version", 13, accent).apply { tag = "fixture:selection" }
        body.addView(selection, margin(-1, -2, bottom = 12))
        val choices = playbackChoiceList()
        repeat(7) { index ->
            choices.addFile(TvChoiceKeys.file("torrents", 1234, 101L + index),
                "File version ${index + 1} · Example Movie with a long synthetic filename.1080p.mkv", "${index + 1}.00 GB") {
                selection.text = "Selected file version ${index + 1}"
            }
        }
        focusAfterRender(id)
    }

    private fun cloudChoice(folder: CloudFolder, file: CloudFile) {
        val choices = arrayOf("Play file", "Identify movie", "Identify episode")
        CameoPanels.builder(this, theme).setTitle(file.name).setItems(choices) { _, choice ->
            if (choice == 0) playCloud(folder, file, null)
            else identifyCloud(folder, file, if (choice == 1) "movie" else "series")
        }.setNegativeButton("Cancel", null).show()
    }

    private fun identifyCloud(folder: CloudFolder, file: CloudFile, type: String) {
        val input = EditText(this).apply { hint = "Search title"; setSingleLine() }
        CameoPanels.builder(this, theme).setTitle("Identify ${if (type == "movie") "movie" else "show"}").setView(input).setPositiveButton("Search") { _, _ ->
            val query = input.text.toString().trim()
            if (query.isBlank()) return@setPositiveButton
            load(generation, { catalog.search(query, type) }) { items ->
                if (items.isEmpty()) { toast("No titles found"); return@load }
                CameoPanels.builder(this, theme).setTitle("Choose the correct title").setItems(items.map { "${it.title} (${it.year})" }.toTypedArray()) { _, index ->
                    val item = items[index]; val identity = PlaybackIdentity(item.imdbId, type, item.title)
                    if (type == "movie") playCloud(folder, file, identity)
                    else load(generation, { catalog.details(item) }) { detail ->
                        chooseCloudEpisode(folder, file, detail)
                    }
                }.setNegativeButton("Cancel", null).show()
            }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun chooseCloudEpisode(folder: CloudFolder, file: CloudFile, detail: MediaItemData) {
        val seasons = EpisodePresentation.seasons(detail.episodes)
        if (seasons.isEmpty()) { toast("Episode information unavailable"); return }
        CameoPanels.builder(this, theme).setTitle("Choose a season for ${detail.title}")
            .setItems(seasons.map { if (it == 0) "Specials & extras" else "Season $it" }.toTypedArray()) { _, index ->
                val season = seasons[index]
                val episodes = detail.episodes.filter { it.season == season }.sortedBy { it.episode }
                CameoPanels.builder(this, theme).setTitle(if (season == 0) "Choose a special" else "Choose a Season $season episode")
                    .setItems(episodes.map { "${if (season == 0) "Special" else "Episode"} ${it.episode}  ${it.title}" }.toTypedArray()) { _, e ->
                        val episode = episodes[e]
                        if (EpisodePresentation.future(episode.released)) toast("This episode has not been released yet")
                        else playCloud(folder, file, PlaybackIdentity(detail.imdbId, "series", detail.title, season, episode.episode))
                    }.setNeutralButton("Seasons") { _, _ -> chooseCloudEpisode(folder, file, detail) }
                    .setNegativeButton("Cancel", null).show()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun playCloud(folder: CloudFolder, file: CloudFile, identity: PlaybackIdentity?) {
        val revision = torboxFolderRevisions[folder]
        if (revision == null || revision != torbox.accountRevision()) { toast("Reopen this file from your current TorBox library."); return }
        streamFile(folder, file, file.name, identity, "cloud:${folder.kind}:${folder.id}:${file.id}:${Net.encode(revision)}")
    }

    private fun streamFile(folder: CloudFolder, file: CloudFile, title: String, identity: PlaybackIdentity?, key: String, download: Boolean = false) {
        if (resolvingGeneration == generation || launchingPlayer) { toast("Preparing the selected file…"); return }
        val request = generation; resolvingGeneration = request
        val accountRevision = torboxFolderRevisions[folder]
        if (accountRevision == null || accountRevision != torbox.accountRevision()) {
            resolvingGeneration = null; toast("Reopen this file from your current TorBox account."); return
        }
        val progress = busyLine("Preparing your video…")
        worker.execute {
            try {
                val url = torbox.streamUrl(folder.kind, folder.id, file.id, expectedRevision = accountRevision)
                runOnUiThread {
                    if (request == generation && !isFinishing && !isDestroyed) {
                        resolvingGeneration = null; endBusy(progress)
                        if (accountRevision == torbox.accountRevision()) play(url, title, identity, key, download = download, videoName = file.name)
                    }
                }
            } catch (error: Exception) { runOnUiThread {
                if (request == generation && !isFinishing && !isDestroyed) {
                    resolvingGeneration = null; endBusy(progress); showError(error); focusAfterRender(request)
                }
            } }
        }
    }

    /**
     * A line saying work is under way. On a phone it is a chip of glass pinned above the tab bar with iOS's
     * activity indicator, because the end of a long page, where the line used to go, is out of sight.
     */
    private fun busyLine(message: String): View {
        if (!mobileMode || phoneKitScreen() == null || !::shellRoot.isInitialized) {
            return text(message, 14, accent).also { body.addView(it, margin(-1, -2, top = 14)) }
        }
        val phone = MobileCameoTheme.from(theme)
        val chip = LinearLayout(this).apply {
            tag = "mobile:busy"
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(18), 0)
            background = CameoGlassChrome(this@MainActivity, phone.design).frostedSurface(22)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            contentDescription = message
            addView(CameoPhoneKit.Spinner(this@MainActivity), LinearLayout.LayoutParams(dp(CameoPhoneKit.SPINNER), dp(CameoPhoneKit.SPINNER)))
            addView(CameoPhoneKit.text(this@MainActivity, message, CameoPhoneKit.SUBHEADLINE, CameoPhoneKit.LABEL, weight = 500),
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
        }
        shellRoot.addView(chip, FrameLayout.LayoutParams(-2, dp(44), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = maxOf(dp(phone.bottomClearanceDp(this@MainActivity) + 10), dp(24))
        })
        return chip
    }

    private fun endBusy(line: View) { (line.parent as? ViewGroup)?.removeView(line) }

    private fun play(url: String, title: String, identity: PlaybackIdentity?, key: String, headers: Map<String, String> = emptyMap(), download: Boolean = false,
        videoName: String? = null) {
        if (launchingPlayer) return
        if (!canPlayForProfile(profile.id, identity) || (download && kidsActive)) {
            toast("Choose an approved title in Kids Home.")
            return
        }
        if (!MediaAddressPolicy.accepts(url)) { toast("This source did not return a supported secure or local playback address."); return }
        if(download) { requestDownload(url,title,headers); return }
        val tune = pendingChannelTune
        pendingChannelTune = null
        libraryAvailabilityCache = null
        val channelPosition = try {
            tune?.takeIf { it.matches(key, identity) }?.let { schedule ->
                schedule.positionForPlayback(key, identity, profile.id, library.playlists().firstOrNull { it.id == schedule.playlistId })
            }
        } catch (error: Exception) {
            toast(uiErrorMessage(error))
            return
        }
        identity?.let { rememberTvPlaybackLocation(it) }
        if(!CameoPlaybackQueue.acceptsPlay(key,identity))CameoPlaybackQueue.clear()
        launchingPlayer = true
        val playProfileId = profile.id
        val playHistory = history
        val resumeFromLauncher = launcherResume?.takeIf { saved ->
            identity != null && saved.identity?.copy(title = "") == identity.copy(title = "") &&
                (!(saved.key.startsWith("edition:") || key.startsWith("edition:")) || saved.key == key)
        }
        val syncedResume = identity?.takeIf { !key.startsWith("edition:") && CameoSharedCatalog.identity(it, progress = true) != null }
            ?.let { playHistory.resume(mediaKey(it)) }?.takeIf { it > 0 }
        val savedResume = playHistory.resume(key).takeIf { it > 0 } ?: syncedResume ?: (resumeFromLauncher?.position ?: 0L)
        val remotePercent = identity?.let { remoteProgress[identityKey(it)] } ?: 0.0
        fun launch(resume: Boolean) {
            try {
                check(CameoProfiles.activeId(this) == playProfileId) { "Select the video again in the current profile." }
                check(canPlayForProfile(playProfileId, identity)) { "This title is no longer approved in Kids mode." }
                playHistory.beginPlayback(key, identity)
                val intent = Intent(this, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("url", url).putExtra("title", title)
                    .putExtra("playback_request", if (headers.isEmpty()) "" else InAppPlaybackSession.prepareRequest(url, headers))
                    .putExtra(CameoProfiles.PLAYBACK_EXTRA, playProfileId)
                    .putExtra("identity", identity?.toJson()?.toString()).putExtra("key", key)
                    .putExtra("playback_artwork", identity?.let { playbackArtwork[it.copy(title = "")] })
                    // The release or file name lets the player choose the engine that decodes it in hardware (AV1).
                    .putExtra("video_name", videoName?.take(400))
                val artwork = tvOpeningArtwork
                tvOpeningArtwork = null
                if (cameoTv && artwork != null && artwork.identity == identity?.copy(title = "") &&
                    SystemClock.uptimeMillis() - artwork.capturedAt < 90_000L) {
                    intent.putExtra(CameoPlaybackArtwork.EXTRA, CameoPlaybackArtwork.offer(artwork.seed))
                }
                if (channelPosition != null) intent.putExtra("resume", channelPosition)
                else if (resume) intent.putExtra("resume", savedResume).putExtra("resume_percent", remotePercent)
                startActivity(intent)
                if (resumeFromLauncher != null || launcherResume != null) launcherResume = null
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            } catch (error: Exception) {
                launchingPlayer = false
                toast(uiErrorMessage(error))
            }
        }
        try {
            if (channelPosition != null) launch(false)
            else if (resumeFromLauncher != null) launch(true)
            else if (savedResume > 0 || remotePercent > 0) CameoPanels.builder(this, theme).setTitle("Resume watching?")
                .setMessage(if (savedResume > 0) "Continue from ${CameoDeliverySpeed.place(savedResume)}?" else "Continue from ${remotePercent.toInt()}% watched on Trakt?")
                .setPositiveButton("Resume") { _, _ -> launch(true) }
                .setNeutralButton("Start over") { _, _ -> launch(false) }
                .setNegativeButton("Cancel") { _, _ -> launchingPlayer = false }.setOnCancelListener { launchingPlayer = false }.show()
            else launch(true)
        } catch (error: Exception) {
            launchingPlayer = false
            toast(uiErrorMessage(error))
        }
    }

    private fun traktPage() {
        current = { traktPage() }
        destination = if (theme.isConcept) "library" else "trakt"; refreshNavigation()
        val personalProgress = originalViewingProfile
        val id = page("My Trakt", if (personalProgress) "Your watchlist. Your progress. Your next episode." else "Watchlists from the shared Trakt account.")
        if (!trakt.connected()) { body.addView(button("Connect Trakt") { startTrakt() }, margin(190, 44)); return }
        read(id, { Triple(if (personalProgress) trakt.continueWatching() else emptyList(), trakt.watchlist("movie"), trakt.watchlist("series")) }) { (progress, movies, series) ->
            val visibleProgress = progress.filterNot { history.isHidden(identity = it.first) }
            if (visibleProgress.isNotEmpty()) { section("Continue watching"); visibleProgress.forEach { (identity, percent) ->
                remoteProgress[identityKey(identity)] = percent
                val resume = { navigate { showSources(identity) } }
                body.addView(button("${identity.title}${if (identity.type == "series") "  ·  S${identity.season} E${identity.episode}" else ""}   ·   ${percent.toInt()}%", resume).apply {
                    bindContinueOptions(this, "", identity, identity.title, resume)
                }, margin(-1, 44, bottom = 7))
            } }
            val nextGroup = column(); body.addView(nextGroup, margin(-1, -2, top = 16))
            if (personalProgress) read(id, { trakt.nextEpisodes() }) { next ->
                if (next.isNotEmpty()) {
                    nextGroup.addView(text("Up next", 20, ink, true), margin(-1, -2, bottom = 12))
                    next.forEach { identity -> nextGroup.addView(button("${identity.title}   ·   S${identity.season} E${identity.episode}") { navigate { showSources(identity) } }, margin(-1, 44, bottom = 7)) }
                }
            }
            mediaRow("Movie watchlist", movies); mediaRow("TV watchlist", series)
            body.addView(button("Personal lists") { navigate { traktLists() } }, margin(180, 42, top = 18))
        }
    }

    private fun traktLists() {
        current = { traktLists() }
        val id = page("Your Trakt lists")
        read(id, { trakt.lists() }) { lists ->
            if (lists.isEmpty()) body.addView(text("No personal lists yet.", 15, muted))
            lists.forEach { (listId, title) -> body.addView(button(title) {
                navigate { val pageId = page(title); read(pageId, { trakt.listItems(listId) }) { mediaGrid(it) } }
            }, margin(-1, 44, bottom = 8)) }
        }
    }

    private fun settings() {
        if (kidsActive) { kidsHome(); return }
        current = { settings() }
        destination = "settings"; refreshNavigation()
        val glass = mobileMode && MobileCameoTheme.from(theme).design.isGlass
        page("Settings", if (glass || cameoTv) "" else "Make Cameo yours.")
        tvSettingsPage(CameoTvSettingsStage.Glyph.GEAR)
        val list = if (glass) CameoGlassList(this, MobileCameoTheme.from(theme), body, ::showActionFailure) else null
        fun group(title: String) { if (list != null) list.section(title) else section(title) }
        fun note(value: String) {
            if (list != null) list.note(value) else body.addView(text(value, 13, muted), margin(-1, -2, bottom = 9))
        }
        fun row(title: String, detail: String? = null, legacy: String = title, connected: Boolean = false,
            legacyHeight: Int = 44, legacyWidth: Int = -1, action: () -> Unit) {
            if (list != null) list.row(title, detail, connected, action)
            else if (cameoTv) tvSettingsRow(title, detail, legacy, connected, action = action)
            else body.addView(button(legacy, action), margin(legacyWidth, legacyHeight, bottom = 8))
        }
        fun services() {
            row("Connections", legacy = "Connections · all services", legacyHeight = 48) { navigate { connectionsPage() } }
            row("Library", "Playlists and downloads", legacy = "My library, playlists and downloads", legacyHeight = 48) { navigate { libraryPage() } }
            row("Add-ons", legacyHeight = 48) { navigate { addonPage() } }
        }
        fun maintenance() {
            row("Troubleshooting report", legacyHeight = 48) { exportDiagnostics() }
            if (originalViewingProfile) row("Playback reporting queue", legacyHeight = 48) { navigate { reportingQueue() } }
            row("Offline catalog cache", legacyHeight = 48) {
                val info = catalog.cacheInfo()
                CameoPanels.builder(this, theme).setTitle("Public metadata cache")
                    .setMessage("${info.entries} entries · ${info.bytes / 1_000_000} MB. Only public title metadata is cached; streams and accounts are excluded.")
                    .setPositiveButton("Clear cache") { _, _ -> catalog.clearCache(); toast("Public metadata cache cleared") }
                    .setNegativeButton("Close", null).show()
            }
        }
        if (!publicPreview) {
            group("Household")
            row("Viewing profile", profile.name, legacy = "Viewing profile · ${profile.name}  ›", legacyHeight = 48) {
                navigate { profilePage() }
            }
        }
        if (!glass && !cameoTv) { services(); maintenance() }
        // A phone has one look, so it has nothing to choose under Appearance.
        if (!mobileMode) {
            group("Appearance")
            val appearanceName = theme.displayName
            row("Themes", appearanceName, legacy = "Themes · $appearanceName  ›", legacyHeight = 46) { navigate { appearance() } }
        }
        if (cameoTv) row("Glass and motion", CameoTvGlassSettings.summary(this), legacy = "Glass and motion") {
            val restore = focusController.capture()
            val shelves = browseShelfOffsets()
            val reopen = current
            CameoTvGlassSettings.show(this, theme) {
                shell(); pendingFocus = restore; pendingShelfOffsets = shelves
                reopen(); refreshNavigation(); focusAfterRender(generation)
                if (resumed) updateMiniPlayer()
            }
        }
        group("Playback")
        val engine = if (playbackPreferences.selectedEngine == PlaybackEngine.VLC) "VLC" else "Media3"
        row("Playback engine", engine, legacy = "Playback engine · $engine  ›") {
            val engines = arrayOf(PlaybackEngine.MEDIA3, PlaybackEngine.VLC)
            choiceDialog("Playback engine", listOf("Media3", "VLC"), selected = engines.indexOf(playbackPreferences.selectedEngine)) { index ->
                playbackPreferences.selectedEngine = engines[index]
                toast("Playback engine saved for the next video"); settings()
            }.show()
        }
        val automatic = playbackPreferences.startAutomatically
        row("When you press Play", if (automatic) "Start automatically" else "Choose a source") {
            choiceDialog("When you press Play", listOf("Start the best version automatically", "Show the source list"),
                selected = if (automatic) 0 else 1) { index ->
                playbackPreferences.startAutomatically = index == 0
                settings()
            }.show()
        }
        val qualityLimit = CameoAutoSource.Limit.from(playbackPreferences.qualityLimit)
        row("Best quality", "Up to ${qualityLimit.label}") {
            val limits = CameoAutoSource.Limit.entries
            choiceDialog("Highest quality to start automatically", limits.map { "Up to ${it.label}" },
                selected = limits.indexOf(qualityLimit)) { index ->
                playbackPreferences.qualityLimit = limits[index].id
                settings()
            }.show()
        }
        if (cameoTv) {
            row("Movie-night queue", "Choose and reorder upcoming titles") {
                CameoMovieNight(this).show(this, theme.cameoDesign) { identity ->
                    navigate { showSources(identity) }
                }
            }
            if (CameoTvFrameRate.supports(this)) {
                val matching = playbackPreferences.matchContentFrameRate
                row("Match content frame rate", if (matching) "On" else "Off") {
                    choiceDialog("Match content frame rate", listOf("Off", "On"), selected = if (matching) 1 else 0) {
                        playbackPreferences.matchContentFrameRate = it == 1
                        settings()
                    }.show()
                }
            }
            if (CameoTvWatchNext.supported(this)) {
                val shared = CameoTvWatchNext.enabled(this)
                row("TV Home Continue Watching", if (shared) "On · compatible launchers" else "Off") {
                    choiceDialog("Share unfinished Cameo titles with the TV Home screen",
                        listOf("Off", "On"), selected = if (shared) 1 else 0) {
                        if (!publicPreview) CameoTvWatchNext.setEnabled(this, it == 1)
                        settings()
                    }.show()
                }
            }
        }
        val audioLanguage = playbackPreferences.audioLanguage?.let(::subtitleLanguageName) ?: "Automatic"
        row("Preferred audio language", audioLanguage) { chooseAudioLanguage() }
        val language = subtitleLanguageName(playbackPreferences.subtitleLanguage)
        row("Subtitles", language, legacy = "Subtitles · $language  ›") { navigate { subtitleSettings() } }
        val provider = ProviderHub.SPECS.first { it.id == playbackPreferences.providerId }.label
        row("Playback service", provider, legacy = "Playback service · $provider  ›") { chooseProvider { settings() } }

        group("Accounts")
        row("Playback service accounts", legacy = "Playback service accounts  ›") { navigate { providerAccounts() } }
        val torBoxLinked = store.has("torbox.token")
        row("TorBox", if (torBoxLinked) "Connected · Reconnect" else "Connect account",
            legacy = if (torBoxLinked) "TorBox · connected · reconnect" else "Connect TorBox", connected = torBoxLinked) { startTorBox() }
        row("Use TorBox API key") { inputSetting("TorBox API key", "Paste your own TorBox API key", "", true) { key ->
            load(generation, { torbox.setApiKey(key) }) { updateBadge(); toast("TorBox connected"); settings() }
        } }
        if (torBoxLinked) row("Disconnect TorBox") { confirm("Disconnect TorBox on this device?") { torbox.disconnect(); settings(); updateBadge() } }
        val realDebridLinked = providers.connected("realdebrid")
        row("Real-Debrid", if (realDebridLinked) "Connected · Sign in again" else "Sign in with a code",
            legacy = if (realDebridLinked) "Real-Debrid · connected · sign in again" else "Sign in to Real-Debrid", connected = realDebridLinked) { startRealDebrid() }
        val traktLinked = trakt.connected()
        row("Trakt", if (traktLinked) "Connected · Reconnect" else "Connect account",
            legacy = if (traktLinked) "Trakt · connected · reconnect" else "Connect Trakt", connected = traktLinked) { startTrakt() }
        if (traktLinked) row("Disconnect Trakt") { confirm("Disconnect Trakt on this device?") {
            trakt.disconnect(); history.clearPending(); remoteProgress.clear(); settings(); updateBadge()
        } }
        val mdbLinked = mdblist.connected()
        val simklLinked = simkl.connected()
        row("MDBList", if (mdbLinked) "Connected" else "Connect account",
            legacy = "MDBList · ${if (mdbLinked) "connected" else "not linked"}  ›", connected = mdbLinked) { navigate { mdbSettings() } }
        row("Simkl", if (simklLinked) "Connected" else "Connect account",
            legacy = "Simkl · ${if (simklLinked) "connected" else "not linked"}  ›", connected = simklLinked) { navigate { simklSettings() } }

        if (glass || cameoTv) {
            group("Services and catalogs"); services()
            group("Diagnostics"); maintenance()
        }
        group("App connections")
        note("Cameo uses your own Trakt app Client ID. Create an app at developer.trakt.tv, then enter its Client ID here before linking your account.")
        row("Trakt app Client ID") { configureTraktClientId() }
        row("Trakt registered callback URI") { inputSetting("Trakt callback URI", "Must match your registered Trakt app callback", store.get("trakt.redirect_uri", "urn:ietf:wg:oauth:2.0:oob")) { value ->
            store.put("trakt.redirect_uri", value.trim()); toast("Registered callback saved")
        } }
        row("Source provider address") { inputSetting("Source provider", "HTTPS Stremio-compatible add-on address", store.get("sources.endpoint", "https://torrentio.strem.fun")) { value ->
            val uri = Uri.parse(value.trim()); if (uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null) { store.put("sources.endpoint", value.trim()); toast("Source provider saved") } else toast("Enter a valid HTTPS address")
        } }
        group("About")
        note("Cameo · ${BuildConfig.VERSION_NAME}\nStandalone app made by Mark Mateo.\nBased on the original POV Kodi add-on by kodifitzwell.\nOriginal project: github.com/kodifitzwell/repo\nLicensed under GNU GPL version 3.\nCatalogs: Cinemeta and Kitsu. Playback: AndroidX Media3 and VideoLAN LibVLC.")
        note("Cast headshots from TMDb use image links supplied by Cinemeta.\n${CameoPortraitCredits.TMDB_NOTICE}")
        row("Open-source notices", legacyWidth = 230, legacyHeight = 42) { CameoPanels.builder(this, theme).setTitle("Open-source notices").setMessage(assets.open("NOTICE.txt").bufferedReader().use { it.readText() }).setPositiveButton("Close", null).show() }
    }

    private fun bindProfile(value: CameoProfile) {
        profile = value
        history = PlaybackStore(this, value.id)
        library = CameoLibraryStore(store, value.id)
        playbackPreferences = PlaybackPreferences(this, value.id)
    }

    private fun whoIsWatching() = CameoTvWhoIsWatching(this, activePalette) { weight -> ConceptUi(this, theme).font(weight) }

    private fun profilePeople() = profiles.list().map {
        CameoTvWhoIsWatching.Person(it.id, it.name, kids.isChild(it.id), it.id == profile.id, profiles.picture(it.id))
    }

    /** tvOS's user picker on the Profiles page, with the management rows under it. */
    private fun tvProfilePage(id: Int) {
        // The picker stands in the middle of the screen, so the title, the explanation and the rows do too.
        (body.getChildAt(0) as? TextView)?.apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(dp(30).toFloat()))
        }
        (body.getChildAt(1) as? TextView)?.gravity = Gravity.CENTER_HORIZONTAL
        val list = LinearLayout(this).apply {
            tag = "cameo-tv:profile-rows"
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val row = whoIsWatching().row(profilePeople(), { person ->
            profiles.list().firstOrNull { it.id == person.id }?.let { chosen -> if (chosen.id != profile.id) requestProfile(chosen) }
        }, add = if (profiles.list().size < 8) ({
            inputSetting("Add profile", "Profile name", "") { name -> profiles.create(name); profilePage() }
        }) else null)
        body.addView(row, margin(-1, -2, top = 26, bottom = 30))
        // As wide as the list of every other Settings page (which fills the screen's right half).
        body.addView(list, LinearLayout.LayoutParams(dp(960 - CameoTvSettingsStage.LIST_START - CameoTvSafeArea.SIDE - 12), -2).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })
        row.findViewWithTag<View>("cameo-tv:who:${profile.id}")?.let { start -> body.post { if (generation == id) start.requestFocus() } }
        tvSettingsRow("Rename ${profile.name}", null, "profile:rename", false, list) {
            inputSetting("Rename profile", "Profile name", profile.name) { name ->
                profiles.rename(profile.id, name)
                profile = profiles.active()
                profilePage()
            }
        }
        val picture = CameoProfilePictures.find(profiles.picture(profile.id))
        tvSettingsRow("Picture", picture?.name ?: "Initials", "profile:picture", false, list) {
            val me = profilePeople().firstOrNull { it.current } ?: return@tvSettingsRow
            whoIsWatching().choosePicture(this, me) { key ->
                runCatching { profiles.setPicture(profile.id, key) }.onFailure { toast(it.message ?: "The picture could not be saved.") }
                val restore = focusController.capture()
                val reopen = current
                // The tab bar's profile button wears the picture too, so the shell is drawn again.
                shell(); pendingFocus = restore; reopen(); refreshNavigation(); focusAfterRender(generation)
            }
        }
        val asks = CameoProfiles.asksAtLaunch(this)
        tvSettingsRow("Ask who’s watching", if (asks) "When Cameo opens" else "Off", "profile:ask", false, list) {
            CameoProfiles.setAsksAtLaunch(this, !asks)
            profilePage()
        }
        tvSettingsRow("Household controls", null, "profile:household", false, list) { navigate { kidsSettings() } }
        if (!originalViewingProfile) {
            list.addView(text("Shared tracker accounts report playback from the original profile.", 13, muted).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }, margin(-1, -2, top = 8))
        }
        focusAfterRender(id)
    }

    /** At launch, with more than one profile, tvOS asks who is watching before Home. */
    private fun askWhoIsWatching() {
        if (!cameoTv || publicPreview || kidsActive || profiles.list().size < 2 || !CameoProfiles.asksAtLaunch(this)) return
        whoIsWatching().showAtLaunch(this, profilePeople(), { person ->
            profiles.list().firstOrNull { it.id == person.id }?.let { chosen ->
                if (chosen.id != profile.id) requestProfile(chosen, openSettings = false)
            }
        }, keep = {})
    }

    /** The Bluetooth headphones or speaker the TV is playing through, as Control Center names it. */
    private fun bluetoothOutput(): String? = runCatching {
        val audio = getSystemService(android.media.AudioManager::class.java) ?: return@runCatching null
        audio.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
            it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == 26 || it.type == 27
        }?.productName?.toString()?.trim()?.takeIf(String::isNotEmpty)
    }.getOrNull()

    /** tvOS's Control Center: who is watching, what is playing, and the most used switches. */
    private fun showQuickPanel() {
        val glass = CameoTvGlassPreferences(this)
        var glassChanged = false
        val panel = CameoTvQuickPanel(this, activePalette) { weight -> ConceptUi(this, theme).font(weight) }.show(
            profilePeople(),
            { person -> profiles.list().firstOrNull { it.id == person.id }?.let { requestProfile(it, openSettings = false) } },
            nowPlaying = if (InAppPlaybackSession.hasActive()) InAppPlaybackSession.currentIdentity?.title?.takeIf(String::isNotBlank) ?: "Video" else null,
            returnToVideo = { returnToVideo() },
            toggles = {
                listOf(
                    CameoTvQuickPanel.Toggle("Navigation sounds", if (glass.navigationSounds) "On" else "Off", "sounds") {
                        glass.navigationSounds = !glass.navigationSounds
                    },
                    CameoTvQuickPanel.Toggle("Reduce motion", if (glass.reducedMotion) "On" else "Off", "motion") {
                        glass.reducedMotion = !glass.reducedMotion
                    },
                    CameoTvQuickPanel.Toggle("Glass", glass.mode.label, "glass") {
                        val modes = CameoTvGlassMode.entries
                        glass.mode = modes[(modes.indexOf(glass.mode) + 1) % modes.size]
                        glassChanged = true
                    },
                    CameoTvQuickPanel.Toggle("Ask who\u2019s watching", if (CameoProfiles.asksAtLaunch(this)) "On" else "Off", "ask") {
                        CameoProfiles.setAsksAtLaunch(this, !CameoProfiles.asksAtLaunch(this))
                    },
                    CameoTvQuickPanel.Toggle("Sleep timer", if (PlaybackSleepTimer.isActive)
                        "${(PlaybackSleepTimer.remainingMillis + 59_999) / 60_000} min" else "Off", "sleep") {
                        // Each press steps through the times, then off; a running timer starts from its next step.
                        val steps = PlaybackSleepTimer.minuteChoices
                        val left = (PlaybackSleepTimer.remainingMillis + 59_999) / 60_000
                        val next = if (!PlaybackSleepTimer.isActive) steps.first() else steps.firstOrNull { it > left }
                        if (next == null) PlaybackSleepTimer.cancel() else PlaybackSleepTimer.setMinutes(next)
                    },
                    CameoTvQuickPanel.Toggle("Subtitles", if (playbackPreferences.subtitlesOff) "Off" else "On", "subtitles") {
                        runCatching { playbackPreferences.subtitlesOff = !playbackPreferences.subtitlesOff }
                    },
                    CameoTvQuickPanel.Toggle("Headphones", bluetoothOutput() ?: "Not connected", "headphones") {
                        runCatching { startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) }
                            .onFailure { toast("Bluetooth settings are not available on this TV.") }
                    },
                    CameoTvQuickPanel.Toggle("Bold Text", if (glass.boldText) "On" else "Off", "bold") {
                        glass.boldText = !glass.boldText
                        glassChanged = true
                    },
                    CameoTvQuickPanel.Toggle("Larger Text", if (glass.largerText) "On" else "Off", "larger") {
                        glass.largerText = !glass.largerText
                        glassChanged = true
                    },
                )
            },
            openSettings = { destinations().firstOrNull { it.key == "settings" }?.let(::selectDestination) },
        )
        // A new glass material is drawn by the page; rebuild it once the panel closes.
        panel.setOnDismissListener {
            if (!glassChanged || isDestroyed) return@setOnDismissListener
            val restore = focusController.capture()
            val shelves = browseShelfOffsets()
            val reopen = current
            shell(); pendingFocus = restore; pendingShelfOffsets = shelves
            reopen(); refreshNavigation(); focusAfterRender(generation)
            if (resumed) updateMiniPlayer()
        }
    }

    private fun profilePage() {
        if (kidsActive) { exitKidsMode(); return }
        current = { profilePage() }
        if (cameoTv) {
            tvProfilePage(page("Profiles", "Each profile keeps its own Continue Watching, watchlist and languages. Connections and files are shared."))
            return
        }
        val id = page("Viewing profiles", "Each profile has its own Continue Watching, watchlist and language choices. Connections and files are shared.")
        val glassList = if (mobileMode && MobileCameoTheme.from(theme).design.isGlass)
            CameoGlassList(this, MobileCameoTheme.from(theme), body, ::showActionFailure) else null
        profiles.list().forEach { item ->
            val selected = item.id == profile.id
            val activate = { if (!selected) requestProfile(item) }
            val detail = when {
                selected -> "Current profile"
                kids.isChild(item.id) -> "Kids profile"
                else -> null
            }
            val view = when {
                glassList != null -> glassList.row(item.name, detail, false, activate)
                cameoTv -> tvSettingsRow(item.name, detail, item.name, false, action = activate)
                else -> button(if (selected) "${item.name} · Current" else item.name, activate).also {
                    body.addView(it, margin(-1, 48, bottom = 8))
                }
            }
            view.tag = "profile:${item.id}"
            view.isSelected = selected
        }
        if (!originalViewingProfile) {
            body.addView(text("Shared tracker accounts report playback from the original profile.", 13, muted), margin(-1, -2, top = 8))
        }
        body.addView(button("Add profile") {
            inputSetting("Add profile", "Profile name", "") { name -> profiles.create(name); profilePage() }
        }.apply { tag = "profile:add" }, margin(-1, 48, top = 12, bottom = 8))
        body.addView(button("Rename current profile") {
            inputSetting("Rename profile", "Profile name", profile.name) { name ->
                profiles.rename(profile.id, name)
                profile = profiles.active()
                profilePage()
            }
        }.apply { tag = "profile:rename" }, margin(-1, 48, bottom = 8))
        body.addView(button("Household controls") { navigate { kidsSettings() } },
            margin(-1, 48, bottom = 8))
        focusAfterRender(id)
    }

    private fun kidsSettings() {
        if (kidsActive) return
        current = { kidsSettings() }
        val id = page("Household controls", "Age limits use the ages you assign to reviewed titles. Unreviewed titles stay hidden.")
        tvSettingsPage(CameoTvSettingsStage.Glyph.SHIELD)
        val configured = kids.hasPin()
        body.addView(button(if (configured) "Change household PIN" else "Set household PIN") {
            fun setPin() = inputSetting("Household PIN", "4 to 8 digits", "", secret = true) { first ->
                require(first.length in 4..8 && first.all { it in '0'..'9' }) { "Enter a 4 to 8 digit PIN." }
                body.post {
                    inputSetting("Confirm household PIN", "Enter the same PIN", "", secret = true) { repeat ->
                        require(first == repeat) { "The PINs did not match." }
                        kids.setPin(repeat)
                        kidsSettings()
                    }
                }
            }
            if (configured) inputSetting("Current household PIN", "Enter current PIN", "", secret = true) {
                require(kids.verify(it)) { "Incorrect household PIN." }
                body.post { setPin() }
            } else setPin()
        }, margin(-1, 54, bottom = 10))
        if (configured) {
            body.addView(button("Create Kids profile") {
                inputSetting("Create Kids profile", "Profile name", "") { name ->
                    val added = profiles.create(name)
                    kids.enable(added.id, 12)
                    kidsSettings()
                }
            }, margin(-1, 54, bottom = 10))
            profiles.list().filter { kids.isChild(it.id) }.forEach { child ->
                val rules = kids.rules(child.id)
                body.addView(button("${child.name} · Ages ${rules.maximumAge} and under") {
                    navigate { reviewKidsProfile(child) }
                }, margin(-1, 54, bottom = 8))
            }
        }
        focusAfterRender(id)
    }

    private fun reviewKidsProfile(child: CameoProfile) {
        if (kidsActive) return
        current = { reviewKidsProfile(child) }
        val rules = kids.rules(child.id)
        val id = page(child.name, "Open any movie or show and choose Approve for Kids profile to add it here.")
        body.addView(button("Change maximum age · ${rules.maximumAge}") {
            inputSetting("Maximum viewing age", "Enter an age from 0 to 18", rules.maximumAge.toString()) { value ->
                val age = value.toIntOrNull() ?: error("Enter a number from 0 to 18.")
                kids.enable(child.id, age)
                reviewKidsProfile(child)
            }
        }, margin(-1, 54, bottom = 12))
        rules.approvals.forEach { approval ->
            val description = if (approval.exception) "Parent exception" else "Ages ${approval.minimumAge}+"
            body.addView(button("${approval.item.title} · $description") {
                confirm("Remove this title from ${child.name}?") {
                    kids.remove(child.id, approval.item)
                    reviewKidsProfile(child)
                }
            }, margin(-1, 54, bottom = 8))
        }
        focusAfterRender(id)
    }

    private fun approveForKids(item: MediaItemData) {
        if (kidsActive) return
        val children = profiles.list().filter { kids.isChild(it.id) }
        if (children.isEmpty()) return
        CameoPanels.builder(this, theme).setTitle("Approve ${item.title}").setItems(children.map { it.name }.toTypedArray()) { _, index ->
            val child = children[index]
            val existing = kids.rules(child.id).approvals.firstOrNull { it.item.imdbId == item.imdbId && it.item.type == item.type }
            CameoPanels.builder(this, theme).setTitle("Viewing rule for ${child.name}")
                .setItems(arrayOf("Assign a minimum age", "Always allow this title")) { _, selection ->
                    if (selection == 1) {
                        kids.approve(child.id, item, existing?.minimumAge ?: 0, exception = true)
                        toast("Title approved for ${child.name}")
                    } else inputSetting("Age for ${item.title}", "Enter an age from 0 to 18", existing?.minimumAge?.toString().orEmpty()) { value ->
                        kids.approve(child.id, item, value.toIntOrNull() ?: error("Enter a number from 0 to 18."), exception = false)
                        toast("Viewing rule saved for ${child.name}")
                    }
                }.setNegativeButton("Cancel", null).show()
        }.setNegativeButton("Cancel", null).show()
    }

    private fun kidsHome() {
        current = { kidsHome() }
        destination = "home"
        val id = page("Kids Home", "Choose a title your household has approved.")
        refreshNavigation()
        val allowed = runCatching { kids.rules(profile.id).available() }.getOrDefault(emptyList())
        if (allowed.isEmpty()) body.addView(text("An adult can add titles from their viewing profile.", 16, muted),
            margin(-1, -2, bottom = 18))
        if (cameoTv && allowed.isNotEmpty()) {
            // On TV the approved titles are posters, as everywhere else in Cameo.
            tvCatalogGrid(allowed.map { approval ->
                val item = approval.item
                tile(item) { navigate { kidsTitle(item) } }.apply { tag = "kids:title:${item.type}:${item.imdbId}" } to
                    if (item.year.isBlank()) 31 else 43
            })
            body.addView(button("Exit Kids mode") { exitKidsMode() }, margin(-1, 52, top = 18))
            focusAfterRender(id)
            return
        }
        allowed.forEach { approval ->
            val item = approval.item
            body.addView(button(item.title) { navigate { kidsTitle(item) } }.apply {
                tag = "kids:title:${item.type}:${item.imdbId}"
            }, margin(-1, 56, bottom = 10))
        }
        body.addView(button("Exit Kids mode") { exitKidsMode() }, margin(-1, 52, top = 8))
        focusAfterRender(id)
    }

    private fun kidsTitle(item: MediaItemData) {
        val identity = PlaybackIdentity(item.imdbId, item.type, item.title)
        if (!kidsActive || !kids.permits(profile.id, identity)) { kidsHome(); return }
        current = { kidsTitle(item) }
        val id = page(item.title)
        if (item.type == "movie") {
            body.addView(button("Find viewing options") { navigate { showSources(identity) } }, margin(-1, 56, bottom = 10))
            focusAfterRender(id)
        } else read(id, { catalog.details(item) }) { full ->
            if (full.episodes.isEmpty()) body.addView(text("Episode information is unavailable.", 15, muted))
            full.episodes.forEach { episode ->
                body.addView(button("S${episode.season} E${episode.episode} · ${episode.title}") {
                    navigate { showSources(identity.copy(season = episode.season, episode = episode.episode)) }
                }, margin(-1, 56, bottom = 8))
            }
        }
    }

    private fun exitKidsMode(target: CameoProfile? = null) {
        if (!kidsActive) return
        inputSetting("Exit Kids mode", "Household PIN", "", secret = true) {
            require(kids.verify(it)) { "Incorrect household PIN." }
            body.post {
                val adults = profiles.list().filterNot { child -> kids.isChild(child.id) }
                if (target != null) requestProfile(target, unlocked = true)
                else if (adults.size == 1) requestProfile(adults.single(), unlocked = true)
                else if (adults.isNotEmpty()) CameoPanels.builder(this, theme).setTitle("Choose an adult profile")
                    .setItems(adults.map { adult -> adult.name }.toTypedArray()) { _, index ->
                        requestProfile(adults[index], unlocked = true)
                    }.setNegativeButton("Cancel", null).show()
            }
        }
    }

    private fun requestProfile(value: CameoProfile, unlocked: Boolean = false, openSettings: Boolean = true) {
        if (kidsActive && !unlocked) { exitKidsMode(value); return }
        if (launchingPlayer) {
            toast("Finish opening the video before switching profiles.")
            return
        }
        fun switch() {
            if (InAppPlaybackSession.hasActive()) InAppPlaybackSession.stop()
            else CameoPlaybackQueue.clear()
            captureTvLocation()?.let { runCatching { CameoTvLocationStore(this).save(it) } }
            profiles.activate(value.id)
            CameoTvWatchNext.onProfileChanged(this)
            val present = {
                presentProfile(value, openSettings = openSettings)
                if (originalViewingProfile) { retrySync(); AdditionalTracking.retry(this) }
            }
            // tvOS marks the change with the next person's picture growing over "Switching to Name".
            if (cameoTv && !publicPreview) CameoTvProfileSwitch.show(this, theme,
                CameoTvWhoIsWatching.monogram(value.name, kids.isChild(value.id), ConceptUi(this, theme).font(700), profiles.picture(value.id)),
                value.name) { if (!isFinishing && !isDestroyed) present() }
            else present()
        }
        if (InAppPlaybackSession.hasActive()) {
            confirm("Stop this video and switch to ${value.name}?") { switch() }
        } else {
            switch()
        }
    }

    private fun presentProfile(value: CameoProfile, openSettings: Boolean) {
        val restrictedBefore = kidsActive
        bindProfile(value)
        currentContinueOptionsDialog?.dismiss()
        remoteProgress.clear()
        launcherResume = null
        pendingChannelTune = null
        studioNextEpisodes = emptyList()
        studioNextRevision = ""
        studioNextLoadedAt = 0
        backStack.clear()
        tvCategorySnapshots.clear()
        mobileCategorySnapshots.clear()
        tvCategoryEntryFocus = null
        pendingFocus = null
        pendingShelfOffsets = emptyMap()
        if (restrictedBefore != kidsActive) shell()
        if (openSettings && !kidsActive) {
            // Rebuild Settings first so Back has a fresh destination for the newly active profile.
            settings()
            navigate { profilePage() }
            toast("Now using ${value.name}")
        } else home()
    }

    private var tvSettingsStage = false

    /**
     * tvOS Settings: a large icon holds the left of the screen with the page's explanation under it, the title is
     * centred over the whole screen, and the rows (and any [button] or [section] of the page) fill the right half.
     * Called straight after [page], while its title and explanation are the page's first views.
     */
    private fun tvSettingsPage(glyph: CameoTvSettingsStage.Glyph) {
        if (!cameoTv || mobileMode || !::shellRoot.isInitialized) return
        tvSettingsStage = true
        if (CameoSpatial.active) { visionSettingsPage(); return }
        val heading = body.getChildAt(0) as? TextView
        val explanation = if (heading != null && body.childCount > 1) body.getChildAt(1) as? TextView else null
        explanation?.let(body::removeView)
        val side = (scroller.layoutParams as? ViewGroup.MarginLayoutParams)?.leftMargin ?: dp(CameoTvSafeArea.SIDE)
        val column = (dp(CameoTvSettingsStage.LIST_START) - side).coerceAtLeast(0)
        // A little room on the right keeps a focused row's lift inside the page.
        body.setPaddingRelative(column, body.paddingTop, body.paddingEnd + dp(12), body.paddingBottom)
        heading?.apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(dp(30).toFloat()))
            (layoutParams as? LinearLayout.LayoutParams)?.let { params ->
                params.marginStart = -column
                params.bottomMargin = dp(20)
                layoutParams = params
            }
        }
        val anchor = heading ?: View(this).also { body.addView(it, 0, LinearLayout.LayoutParams(0, 0)) }
        CameoTvSettingsStage.install(shellRoot, scroller, anchor, glyph, explanation?.text, ConceptUi(this, theme), activePalette)
    }

    /**
     * Settings on the Quest, as visionOS lays out a settings page: the title at the top leading edge (Bold 29, the kit's
     * header), beside the back button when there is one, the page's explanation under it in Callout (15, white at 60%),
     * and the rows across the window on visionOS's resting platter (tvSettingsRow), with no tvOS icon beside them.
     */
    private fun visionSettingsPage() {
        val point = resources.displayMetrics.widthPixels / 1280f
        val heading = body.getChildAt(0) as? TextView
        val explanation = if (heading != null && body.childCount > 1) body.getChildAt(1) as? TextView else null
        body.setPaddingRelative(0, body.paddingTop, dp(12), body.paddingBottom)
        heading?.apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            typeface = CameoTvPlayerChrome.typeface(this@MainActivity, 700)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(29f * point))
            (layoutParams as? LinearLayout.LayoutParams)?.let { params ->
                params.bottomMargin = (8f * point).roundToInt()
                layoutParams = params
            }
        }
        explanation?.apply {
            typeface = CameoTvPlayerChrome.typeface(this@MainActivity, 400)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(15f * point))
            setTextColor(0x99FFFFFF.toInt())
            (layoutParams as? LinearLayout.LayoutParams)?.let { params ->
                params.bottomMargin = (16f * point).roundToInt()
                layoutParams = params
            }
        }
    }

    private fun tvSettingsRow(title: String, detail: String?, legacy: String, connected: Boolean,
        into: LinearLayout = body, action: () -> Unit): View {
        // A row of Apple's tvOS kit list: a 72 point plate, rows 78 points apart, Medium 25 type added to the screen
        // at rest and black on a white plate under focus. It never grows, so nothing reaches past the page's edge.
        val ui = ConceptUi(this, theme)
        val frame = CameoTvKitList.row(ui, title, detail, detailInk = if (connected) activePalette.success else null).apply {
            tag = "action:$legacy"
            setOnClickListener { try { action() } catch (error: Exception) { showActionFailure(error) } }
            // visionOS's list rows rest on a soft platter and light up where the pointer rests.
            if (CameoSpatial.active) background = CameoSpatial.hoverPlate(oval = false,
                corner = 16f * resources.displayMetrics.widthPixels / 1280f, rest = CameoTvKit.VISION_PLATTER)
        }
        into.addView(frame, CameoTvKitList.rowParams(ui))
        return frame
    }

    private fun subtitleLanguageName(code: String): String = java.util.Locale.forLanguageTag(code)
        .getDisplayName(java.util.Locale.getDefault()).ifBlank { code }

    private fun chooseAudioLanguage() {
        val common = listOf(null, "en", "ja", "ko", "zh", "es", "fr", "de", "it", "pt", "pt-br", "ar", "hi")
        val labels = common.map { it?.let(::subtitleLanguageName) ?: "Automatic" } + "Other language…"
        val selected = common.indexOf(playbackPreferences.audioLanguage).takeIf { it >= 0 } ?: labels.lastIndex
        choiceDialog("Preferred audio language", labels, selected) { index ->
            if (index < common.size) {
                playbackPreferences.audioLanguage = common[index]
                settings()
            } else {
                inputSetting("Preferred audio language", "Language code, e.g. en, ja, or ko", playbackPreferences.audioLanguage.orEmpty()) {
                    playbackPreferences.audioLanguage = it
                    settings()
                }
            }
        }.show()
    }

    private fun subtitleSettings() {
        current = { subtitleSettings() }
        page("Subtitles", "Choose a preferred language. Local SRT files can be loaded from the player’s Subtitles menu.")
        tvSettingsPage(CameoTvSettingsStage.Glyph.CAPTIONS)
        body.addView(button("Preferred language · ${subtitleLanguageName(playbackPreferences.subtitleLanguage)}") {
            val common = listOf("en", "es", "fr", "de", "it", "pt", "pt-br", "ja", "ko", "zh", "ar", "hi")
            val languages = (common + java.util.Locale.getISOLanguages().sortedBy(::subtitleLanguageName)).distinct()
            choiceDialog("Preferred subtitle language", languages.map { "${subtitleLanguageName(it)} ($it)" },
                selected = languages.indexOf(playbackPreferences.subtitleLanguage)) { index ->
                playbackPreferences.subtitleLanguage = languages[index]; subtitleSettings()
            }.show()
        }, margin(-1, 44, bottom = 12))
        listOf(Triple("OpenSubtitles", SubtitleSettings.OPEN_SUBTITLES_API_KEY, SubtitleProvider.OPEN_SUBTITLES),
            Triple("SubDL", SubtitleSettings.SUBDL_API_KEY, SubtitleProvider.SUBDL),
            Triple("SubSource", SubtitleSettings.SUBSOURCE_API_KEY, SubtitleProvider.SUBSOURCE)).forEach { (label, key, provider) ->
            section(label)
            body.addView(button("$label API key · ${if (store.has(key)) "saved" else "not configured"}") {
                inputSetting("$label API key", "Enter your own $label API key", "", true) { value ->
                    SubtitleSettings.saveCredentials(store, mapOf(key to value)); subtitleSettings()
                }
            }, margin(-1, 44, bottom = 7))
            if (label == "OpenSubtitles") {
                body.addView(text("Downloads require your OpenSubtitles account as well as an API key.", 12, muted), margin(-1, -2, bottom = 7))
                body.addView(button("OpenSubtitles account") {
                    inputSetting("OpenSubtitles username", "Your OpenSubtitles username", "") { username ->
                        inputSetting("OpenSubtitles password", "Your OpenSubtitles password", "", true, trimInput = false) { password ->
                            SubtitleSettings.saveCredentials(store, mapOf(SubtitleSettings.OPEN_SUBTITLES_USERNAME to username, SubtitleSettings.OPEN_SUBTITLES_PASSWORD to password))
                            subtitleSettings()
                        }
                    }
                }, margin(-1, 44, bottom = 7))
            }
            if (store.has(key)) body.addView(button("Clear $label connection") {
                confirm("Remove $label credentials from this device?") {
                    SubtitleSettings.clearConnection(store, provider)
                    subtitleSettings()
                }
            }, margin(-1, 42, bottom = 8))
        }
    }

    private fun providerAccounts() {
        current = { providerAccounts() }
        page("Playback accounts", "Choose your service. Accounts stay separate; selecting one does not disconnect another.")
        tvSettingsPage(CameoTvSettingsStage.Glyph.LINK)
        ProviderHub.SPECS.forEach { spec ->
            body.addView(button("${spec.label} · ${if (providers.connected(spec.id)) "connected" else "not linked"}${if (spec.experimental) " · experimental" else ""}  ›") {
                navigate { providerSettings(spec.id) }
            }, margin(-1, 44, bottom = 8))
        }
    }

    private fun providerSettings(providerId: String) {
        current = { providerSettings(providerId) }
        val spec = ProviderHub.SPECS.first { it.id == providerId }
        page(spec.label, "Use your own ${spec.label} account. ${spec.credentialLabel} setup: ${spec.credentialUrl}")
        tvSettingsPage(CameoTvSettingsStage.Glyph.LINK)
        body.addView(button("Saved accounts · add or switch"){navigate{providerProfiles(providerId)}},margin(-1,48,bottom=10))
        if(providerId=="torbox") body.addView(button("Sign in to TorBox with a code"){startTorBox()},margin(-1,48,bottom=8))
        if(providerId=="realdebrid") body.addView(button("Sign in to Real-Debrid with a code"){startRealDebrid()},margin(-1,48,bottom=8))
        if (spec.experimental) body.addView(text("Easynews uses its member search service. Provider behavior may change; protected playback uses Media3.", 13, muted), margin(-1, -2, bottom = 10))
        body.addView(button("${if (providers.connected(providerId)) "Reconnect" else "Connect"} ${spec.label}") {
            val connect: (String) -> Unit = { username ->
                inputSetting("${spec.label} ${spec.credentialLabel}", "Enter your own ${spec.credentialLabel}", "", true, trimInput = providerId != "easynews") { token ->
                    load(generation, { providers.connect(providerId, token, username) }) {
                        toast("${spec.label} connected"); providerSettings(providerId); updateBadge()
                    }
                }
            }
            if (providerId == "easynews") inputSetting("Easynews username", "Your Easynews username", "", done = connect) else connect("")
        }, margin(-1, 44, bottom = 8))
        if (providers.connected(providerId)) {
            body.addView(button("Use ${spec.label} for playback") {
                playbackPreferences.providerId = providerId; updateBadge(); toast("${spec.label} selected for playback"); providerSettings(providerId)
            }, margin(-1, 44, bottom = 8))
            if (spec.cloud) body.addView(button("Browse ${spec.label} cloud") { navigate { providerCloud(providerId) } }, margin(-1, 44, bottom = 8))
            body.addView(button("Disconnect ${spec.label}") {
                confirm("Remove ${spec.label} credentials from this device?") { providers.disconnect(providerId); providerSettings(providerId); updateBadge() }
            }, margin(-1, 44, bottom = 8))
        }
    }

    private fun listConnectionsRow() {
        val row = horizontalRow()
        row.addView(button("Trakt library") { navigate { traktPage() } }, margin(190, 40, right = 10))
        row.addView(button("MDBList lists") { navigate { mdbPage() } }, margin(190, 40, right = 10))
        row.addView(button("Simkl library") { navigate { simklPage() } }, margin(190, 40, right = 10))
    }

    private fun mdbSettings() {
        current = { mdbSettings() }
        page("MDBList", "Use your own MDBList API key from mdblist.com/preferences. This connection is independent of Trakt.")
        tvSettingsPage(CameoTvSettingsStage.Glyph.LINK)
        body.addView(button(if (mdblist.connected()) "Replace MDBList API key" else "Connect MDBList") {
            inputSetting("MDBList API key", "Your MDBList API key", "", true) { key ->
                load(generation, { mdblist.connectApiKey(key) }) { AdditionalTracking.clear(this, "mdblist"); toast("MDBList connected"); mdbSettings() }
            }
        }, margin(-1, 44, bottom = 8))
        if (mdblist.connected()) {
            body.addView(button("Open MDBList library") { navigate { mdbPage() } }, margin(-1, 44, bottom = 8))
            trackingToggle("mdblist", "MDBList")
            body.addView(button("Disconnect MDBList") { confirm("Disconnect MDBList on this device?") {
                mdblist.disconnect(); AdditionalTracking.clear(this, "mdblist"); mdbSettings()
            } }, margin(-1, 44, bottom = 8))
        }
    }

    private fun simklSettings() {
        current = { simklSettings() }
        page("Simkl", "Link a separately registered Simkl AUTH V2 TV/device application. Trakt settings stay independent.")
        tvSettingsPage(CameoTvSettingsStage.Glyph.LINK)
        body.addView(button("Simkl app Client ID") {
            inputSetting("Simkl AUTH V2 Client ID", "Register a TV/device app at simkl.com/settings/developer", "") { value ->
                simkl.setClientId(value); AdditionalTracking.clear(this, "simkl"); remoteProgress.clear(); simklSettings()
            }
        }, margin(-1, 44, bottom = 8))
        body.addView(button(if (simkl.connected()) "Reconnect Simkl" else "Connect Simkl") {
            if (!simkl.configured()) toast("Enter your Simkl AUTH V2 app Client ID first")
            else authorize("Simkl", { simkl.startDeviceAuth() }, { simkl.pollDeviceAuth(it) }, cancel = { simkl.cancelDeviceAuth(it) })
        }, margin(-1, 44, bottom = 8))
        if (simkl.connected()) {
            body.addView(button("Open Simkl library") { navigate { simklPage() } }, margin(-1, 44, bottom = 8))
            trackingToggle("simkl", "Simkl")
            body.addView(button("Disconnect Simkl") { confirm("Disconnect Simkl on this device?") {
                simkl.disconnect(); AdditionalTracking.clear(this, "simkl"); remoteProgress.clear(); simklSettings()
            } }, margin(-1, 44, bottom = 8))
        }
    }

    private fun mdbPage() {
        current = { mdbPage() }; destination = "library"; refreshNavigation()
        val id = page("My MDBList", "Your watchlist and personal, liked, and external lists.")
        if (!mdblist.connected()) { body.addView(button("Connect MDBList") { navigate { mdbSettings() } }, margin(-1, 44)); return }
        val revision = mdblist.accountRevision()
        read(id, {
            check(mdblist.accountRevision() == revision) { "The MDBList account changed. Reopen this library." }
            Triple(mdblist.watchlist("movie"), mdblist.watchlist("series"), mdblist.lists()).also {
                check(mdblist.accountRevision() == revision) { "The MDBList account changed. Reopen this library." }
            }
        }) { (movies, shows, lists) ->
            if (mdblist.accountRevision() != revision) return@read
            mediaRow("Movie watchlist", movies); mediaRow("Show watchlist", shows)
            section("Lists")
            lists.forEach { list -> body.addView(button("${list.name} · ${list.kind}") { navigate {
                current = { mdbListItems(list.id, list.kind, list.name, revision) }; mdbListItems(list.id, list.kind, list.name, revision)
            } }, margin(-1, 44, bottom = 7)) }
            if (movies.isEmpty() && shows.isEmpty() && lists.isEmpty()) body.addView(text("Your MDBList library is empty.", 14, muted))
        }
    }

    private fun mdbListItems(listId: String, kind: String, title: String, accountRevision: String) {
        current = { mdbListItems(listId, kind, title, accountRevision) }
        val id = page(title)
        read(id, {
            check(mdblist.accountRevision() == accountRevision) { "The MDBList account changed. Reopen this library." }
            mdblist.listItems(listId, kind)
        }) { if (mdblist.accountRevision() == accountRevision) mediaGrid(it) }
    }

    private fun simklPage() {
        current = { simklPage() }; destination = "library"; refreshNavigation()
        val personalProgress = originalViewingProfile
        val id = page("My Simkl", if (personalProgress) "Your movie/show watchlists and saved playback. Continue Watching removal stays local to Cameo."
            else "Watchlists from the shared Simkl account.")
        if (!simkl.connected()) { body.addView(button("Connect Simkl") { navigate { simklSettings() } }, margin(-1, 44)); return }
        val revision = simkl.accountRevision()
        read(id, {
            check(simkl.accountRevision() == revision) { "The Simkl account changed. Reopen this library." }
            Triple(simkl.watchlist("movie"), simkl.watchlist("series"), if (personalProgress) simkl.paused() else emptyList()).also {
                check(simkl.accountRevision() == revision) { "The Simkl account changed. Reopen this library." }
            }
        }) { (movies, shows, progress) ->
            if (simkl.accountRevision() != revision) return@read
            val visible = progress.filterNot { history.isHidden(identity = it.identity) }
            if (visible.isNotEmpty()) section("Continue Watching")
            visible.forEach { saved ->
                remoteProgress[identityKey(saved.identity)] = saved.progress
                val action = { navigate { showSources(saved.identity) } }
                body.addView(button("${saved.identity.title} · ${saved.progress.toInt()}%", action).apply {
                    bindContinueOptions(this, "", saved.identity, saved.identity.title, action)
                }, margin(-1, 44, bottom = 7))
            }
            mediaRow("Movie watchlist", movies); mediaRow("Show watchlist", shows)
            body.addView(button("Custom lists · Simkl PRO/VIP") { navigate { simklLists() } }, margin(-1, 44, top = 12))
        }
    }

    private fun simklLists() {
        current = { simklLists() }; val id = page("Simkl custom lists", "Custom lists require Simkl PRO or VIP.")
        val revision = simkl.accountRevision()
        read(id, { simkl.customLists() }) { lists ->
            if (simkl.accountRevision() != revision) return@read
            lists.forEach { list -> body.addView(button(list.name) { navigate {
                current = { simklListItems(list.id, list.name, revision) }; simklListItems(list.id, list.name, revision)
            } }, margin(-1, 44, bottom = 7)) }
            if (lists.isEmpty()) body.addView(text("No custom lists found.", 14, muted))
        }
    }

    private fun simklListItems(listId: String, title: String, accountRevision: String) {
        current = { simklListItems(listId, title, accountRevision) }; val id = page(title)
        read(id, {
            check(simkl.accountRevision() == accountRevision) { "The Simkl account changed. Reopen this library." }
            simkl.listItems(listId)
        }) { if (simkl.accountRevision() == accountRevision) mediaGrid(it) }
    }

    private fun trackingToggle(providerId: String, label: String) {
        val enabled = AdditionalTracking.isEnabled(this, providerId)
        body.addView(button("$label playback tracking · ${if (enabled) "On" else "Off"}") {
            if (enabled) { AdditionalTracking.setEnabled(this, providerId, false); current() }
            else CameoPanels.builder(this, theme).setTitle("Enable $label playback tracking?")
                .setMessage("Cameo will send identified movie/episode IDs, playback percentage, and play/pause/stop events to your connected $label account. This can update its viewing history and resume progress. Trakt is independent. You can turn this off at any time.")
                .setPositiveButton("Enable tracking") { _, _ -> AdditionalTracking.setEnabled(this, providerId, true); current() }
                .setNegativeButton("Cancel", null).show()
        }, margin(-1, 44, bottom = 8))
    }

    private fun startTorBox() { authorize("TorBox", { torbox.startDeviceAuth() }, { torbox.pollDeviceAuth(it) }, cancel = { torbox.cancelDeviceAuth(it) }) }

    private val realDebridSignIn by lazy { RealDebridSignIn() }

    /** Real-Debrid by a short code at real-debrid.com/device instead of its long private API token. */
    private fun startRealDebrid() {
        authorize("Real-Debrid", { realDebridSignIn.start() }, { auth ->
            val credential = realDebridSignIn.credential(auth)
            if (credential != null) providers.connect("realdebrid", credential)
            credential != null
        })
    }
    private fun startTrakt() {
        authorize("Trakt", { trakt.startDeviceAuth() }, { trakt.pollDeviceAuth(it) },
            cancel = { trakt.cancelDeviceAuth(it) }, configure = ::configureTraktClientId)
    }

    private fun authorize(name: String, start: () -> DeviceAuth, poll: (DeviceAuth) -> Boolean,
                          cancel: (DeviceAuth?) -> Unit = {}, configure: (() -> Unit)? = null) {
        if (authorization?.isShowing == true) return
        authorization = DeviceAuthorizationDialog(this, name, authWorker, start, poll, onConnected = {
            if (name == "Trakt") { history.clearPending(); remoteProgress.clear() }
            if (name == "Simkl") { AdditionalTracking.clear(this, "simkl"); remoteProgress.clear() }
            updateBadge(); toast("$name connected"); current()
        }, onCancel = cancel, configure = configure).also { it.show() }
    }

    private fun configureTraktClientId() {
        val content = column().apply { setPadding(dp(24), dp(12), dp(24), dp(12)) }
        content.addView(text("Cameo needs a registered Trakt application Client ID to request an activation code. It is different from your Trakt username, password, or activation code.", 16, Color.LTGRAY), margin(-1, -2, bottom = 12))
        content.addView(text("Create or manage your application at developer.trakt.tv/apps.", 15, accent), margin(-1, -2, bottom = 12))
        val input = EditText(this).apply {
            hint = "Registered Trakt application Client ID"; setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val errorText = text("", 14, Color.rgb(255, 185, 170))
        try { input.setText(store.get("trakt.client_id")) } catch (_: Exception) { errorText.text = "The saved Client ID could not be read. Enter it again to replace it." }
        content.addView(input, margin(-1, -2)); content.addView(errorText, margin(-1, -2, top = 8))
        val dialog = CameoPanels.builder(this, theme).setTitle("Set up Trakt").setView(content)
            .setPositiveButton("Save & get code", null).setNegativeButton("Cancel", null).create()
        dialog.show()
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val value = input.text.toString().trim()
            if (!value.matches(Regex("[A-Za-z0-9_-]{1,256}"))) {
                val message = "Enter the Client ID from your registered Trakt application."
                if (cameoTv) errorText.text = message else input.error = message
                input.requestFocus(); return@setOnClickListener
            }
            try {
                val changed = trakt.setClientId(value)
                if (changed) { history.clearPending(); remoteProgress.clear() }
                dialog.dismiss(); updateBadge(); startTrakt()
            } catch (_: Exception) {
                errorText.text = "Trakt setup could not be saved on this device. Check available storage and try again."
            }
        }
    }

    private fun retrySync() {
        worker.execute { try {
            val accountRevision = trakt.accountRevision()
            if (trakt.connected()) history.pending().forEach { event ->
                try {
                    if (trakt.progressForAccount(event.identity, event.percent, event.action, accountRevision)) {
                        history.acknowledge(event.identity, event.revision)
                    }
                } catch (_: Exception) { /* Retain for the next launch. */ }
            }
        } catch (_: Exception) { /* Account storage may be temporarily unavailable. */ } }
    }

    private fun identityKey(identity: PlaybackIdentity) = "${identity.imdbId}:${identity.season}:${identity.episode}"

    private fun inputSetting(title: String, hintText: String, initial: String, secret: Boolean = false, trimInput: Boolean = true, done: (String) -> Unit) {
        if (cameoTv) {
            CameoTvTextEntry.show(this, theme, title, hintText, initial, secret, trimInput, describe = ::uiErrorMessage, save = done)
            return
        }
        val input = EditText(this).apply { hint = hintText; setText(initial); setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT or if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD }
        val errorLine = if (cameoTv) text("", 14, 0xFFFFB9AA.toInt()).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        } else null
        val form = if (errorLine == null) input else column().apply {
            addView(input, margin(-1, -2))
            addView(errorLine, margin(-1, -2, top = 7))
        }
        val dialog = CameoPanels.builder(this, theme).setTitle(title).setView(form)
            .setPositiveButton("Save", null).setNegativeButton("Cancel", null).create()
        if (secret) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val value = input.text.toString().let { if (trimInput) it.trim() else it }
            fun showInputError(message: String) {
                if (errorLine != null) errorLine.text = message else input.error = message
                input.requestFocus()
            }
            if (value.isBlank()) { showInputError("Enter a value before saving."); return@setOnClickListener }
            try { done(value); dialog.dismiss() }
            catch (error: Exception) { showInputError(uiErrorMessage(error)) }
        }
    }

    /** Back can draw a visited public catalog without keeping its old views or re-reading it. */
    private fun <T : Any> readBrowsePage(id: Int, restored: T?, work: () -> T, reopen: (T) -> Unit, draw: (T) -> Unit) {
        val render: (T) -> Unit = { data ->
            draw(data)
            if (id == generation && cameoTv) restoreTvBrowse = { reopen(data) }
        }
        if (restored == null) read(id, work, render)
        else {
            tvPagePresentation?.primaryReadStarted = true
            render(restored)
            focusAfterRender(id)
        }
    }

    private fun <T> read(id: Int, work: () -> T, done: (T) -> Unit) = load(id, work, readOnly = true, done = done)

    private fun <T> load(id: Int, work: () -> T, readOnly: Boolean = false, done: (T) -> Unit) {
        val waitsForContent = readOnly && mobileMode && id == generation
        if (waitsForContent) queueMobileRead(id)
        val tvRead = tvPagePresentation?.takeIf { readOnly && id == generation && !it.primaryReadStarted }
        if (tvRead != null) {
            tvRead.primaryReadStarted = true
            tvRead.waitingForContent = true
        }
        // tvOS draws the shape of a page that is still coming; actions (not reads) keep a short line.
        val pinned = !readOnly && mobileMode && ::shellRoot.isInitialized && phoneKitScreen() != null
        val progress: View = if (pinned) busyLine("Loading…") else if (cameoTv && readOnly) CameoTvShimmer(this) else text("Loading…", 13, muted)
        if (!pinned) body.addView(progress, margin(-1, -2, top = 12, bottom = 12))
        worker.execute {
            if (readOnly && id != generation) return@execute
            val result = try { Result.success(work()) } catch (error: Exception) { Result.failure(error) }
            runOnUiThread {
                if (id != generation || isFinishing || isDestroyed) return@runOnUiThread
                endBusy(progress)
                try {
                    result.fold(done) { error -> showError(error as Exception) }
                } finally {
                    if (tvRead != null) tvRead.waitingForContent = false
                    if (waitsForContent) finishMobileRead(id) else focusAfterRender(id)
                }
            }
        }
    }

    private fun showError(error: Exception) {
        val message = uiErrorMessage(error)
        val phone = phoneKitScreen() != null
        if (phone) for (index in 0 until body.childCount) {
            val line = body.getChildAt(index) as? TextView ?: continue
            if (line.text.startsWith("Loading ") && line.text.endsWith("…")) line.visibility = View.GONE
        }
        body.addView(text(message, 14, if (phone) CameoPhoneKit.RED else if (theme == ThemeSpec.EDITORIAL) Color.rgb(150, 37, 28) else Color.rgb(255, 185, 170)), margin(-1, -2, top = 12, bottom = 10))
        body.addView(button("Try again") { current() }, margin(150, 40, bottom = 12))
    }
    /**
     * Posters to a row in the phone layouts, each about as wide as on a phone: two on a phone, three on a wide cover
     * screen, four to six on an unfolded or tablet screen.
     */
    /** The page's width less its margins (and the rail's column, where the tabs stand at the side), in dp. */
    private fun mobilePageWidth(): Float {
        val width = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val kit = phoneKitScreen() ?: return width - 44
        return width - kit.margin * 2 - kit.endClearance - 12
    }
    private fun mobileColumns(): Int = (mobilePageWidth() / 180f).roundToInt().coerceIn(2, 7)
    private fun cardWidth(): Int {
        if (mobileMode) {
            val columns = mobileColumns()
            // Two to a row keeps its old width; more to a row share the same margins.
            return ((mobilePageWidth() - (columns - 2) * theme.layout.cardGapDp) / columns).toInt().coerceAtLeast(120)
        }
        val visible = when (theme) { ThemeSpec.CINEMATIC -> 4; ThemeSpec.DASHBOARD -> 3; else -> 5 }
        val available = catalogContentWidth() - 13
        return minOf(theme.layout.cardWidthDp, (available - (visible - 1) * theme.layout.cardGapDp) / visible)
    }

    private fun catalogContentWidth(): Int {
        if (cameoTv) {
            val profile = theme.conceptProfile
            return 960 - maxOf(48, profile?.contentLeft ?: 0) - maxOf(48, profile?.contentRight ?: 0)
        }
        return 960 - theme.layout.railWidthDp - theme.layout.contentInsetDp * 2
    }

    private fun section(title: String) {
        if (tvSettingsStage) {
            // The kit's section header over the kit's list rows.
            val ui = ConceptUi(this, theme)
            body.addView(CameoTvKitList.section(ui, title), CameoTvKitList.sectionParams(ui).apply {
                if (body.childCount <= 1) topMargin = CameoTvKitList.pt(ui, CameoTvKitList.RISE)
            })
            return
        }
        body.addView(text(title, if (cameoTv) 22 else theme.layout.sectionTitleSizeSp, ink, true),
            margin(-1, -2, top = if (isHome && body.childCount == 1) 3 else if (cameoTv) 20 else 11,
                bottom = if (cameoTv) 10 else 7))
    }
    private fun mediaRow(title: String, items: List<MediaItemData>) {
        if (items.isEmpty()) return
        section(title); val row = horizontalRow()
        items.take(20).forEach { row.addView(card(it).apply { tag = "row:$title:${it.type}:${it.imdbId}" }, margin(cardWidth(), if(mobileMode)215 else theme.layout.cardHeightDp, right = theme.layout.cardGapDp)) }
    }
    private fun mediaGrid(items: List<MediaItemData>) {
        if (items.isEmpty()) { body.addView(text("No titles found. Try a different search.", 14, muted)); return }
        if (cameoTv) {
            tvCatalogGrid(items.map { item -> card(item) to if (item.year.isBlank()) 31 else 43 })
            return
        }
        val count = if (mobileMode) mobileColumns() else (catalogContentWidth() / (cardWidth() + theme.layout.cardGapDp)).coerceAtLeast(1)
        items.chunked(count).forEach { chunk ->
            val row = LinearLayout(this); body.addView(row, margin(-1, -2, top = 14))
            chunk.forEach { row.addView(card(it), margin(cardWidth(), if(mobileMode)215 else theme.layout.cardHeightDp, right = theme.layout.cardGapDp)) }
        }
    }
    private fun tvCatalogGrid(tiles: List<Pair<View, Int>>) {
        val grid = CameoTvCatalogGrid(this)
        tiles.forEach { (tile, captionHeight) -> grid.addTile(tile, captionHeight) }
        body.addView(grid, margin(-1, -2, top = 16))
    }
    private fun tvPosterPool() = CameoTvCatalogPosterPool(this, theme, ::image, ::cancelImageArtwork)

    /** A title's tile; [lockup] makes it the kit's Library lockup: its wide picture, 16:9, with 20 point corners. */
    private fun card(item: MediaItemData, lockup: Boolean = false): View =
        detailTile(item, "media:${item.type}:${item.imdbId.ifBlank { item.title }}",
            readDetails = { catalog.details(item) }, lockup = lockup) {
            details(item, prepared = it)
        }

    private fun <T : Any> detailTile(
        item: MediaItemData,
        key: String,
        caption: String = "",
        readDetails: () -> T,
        lockup: Boolean = false,
        showDetails: (Result<T>?) -> Unit,
    ): View {
        if (mobileMode || theme.isCameoTv) {
            val screen = if (mobileMode) "mobile" else "tv"
            return tile(item, caption = caption, artworkOrigin = "$screen:catalog:$key", lockup = lockup && cameoTv,
                bindArtwork = { view, art -> if (cameoTv) bindMediaCardOptions(view, item, art) }) {
                openCatalogTitle(it, item.title, readDetails, showDetails)
            }
        }
        return tile(item, caption = caption) { navigate { showDetails(null) } }
    }

    private var finishedCache: Pair<Int, Set<String>>? = null

    /** Films and episodes played to the end (from the last 40 played), read once per page. */
    private fun finishedTitles(): Set<String> {
        if (publicPreview || !::history.isInitialized) return emptySet()
        finishedCache?.takeIf { it.first == generation }?.let { return it.second }
        return history.recent().filter { it.duration > 0 && it.position >= it.duration * .95 }
            .mapNotNull { recent -> recent.identity?.let { "${it.type}:${it.imdbId}:${if (it.type == "movie") 0 else it.season}:${if (it.type == "movie") 0 else it.episode}" } }
            .toSet().also { finishedCache = generation to it }
    }

    private fun tile(
        item: MediaItemData,
        progress: Double? = null,
        caption: String = "",
        artworkOrigin: String? = null,
        lockup: Boolean = false,
        bindArtwork: ((View, ImageView) -> Unit)? = null,
        action: (ImageView) -> Unit,
    ): View {
        val shape = theme.layout.cards
        val television = cameoTv
        // The kit's Library lockup has 20 point corners (10 of Cameo's units).
        val radius = if (lockup) 10 else if (television) 12 else theme.layout.cornerRadiusDp
        val captionHeight = if (television) if (caption.isBlank() && item.year.isBlank()) 31 else 43 else 0
        val frame = FrameLayout(this).apply {
            if (!television) background = rounded(panel, radius)
            clipChildren = !television
            isFocusable = true; isFocusableInTouchMode = !mobileMode; isClickable = true
            contentDescription = listOf(item.title, item.year, caption).filter(String::isNotBlank).joinToString(", ")
            tag = "media:${item.type}:${item.imdbId.ifBlank { item.title }}"
        }
        val artFrame = FrameLayout(this).apply { background = rounded(panel, radius); clipToOutline = true }
        // On a TV the card fixes the poster's size, so an arriving picture repaints without a page layout.
        val art = (if (television) CameoTvArtworkImage(this) else ImageView(this)).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setTag(R.id.cameo_artwork_origin, artworkOrigin)
        }
        artFrame.addView(art, FrameLayout.LayoutParams(-1, -1))
        image(art, if (lockup) item.background.ifBlank { catalogArtwork(item, shape) } else catalogArtwork(item, shape))
        // The kit's lockup: an inner hairline of white at 16%, half a point wide.
        if (lockup) artFrame.foreground = GradientDrawable().apply {
            cornerRadius = dp(radius).toFloat()
            setStroke((dp(1) / 4f).roundToInt().coerceAtLeast(1), CameoTvKit.PICTURE_EDGE)
        }
        val secondary = caption.ifBlank { item.year }
        var captions: View? = null
        if (television) {
            val focusGutter = dp(5)
            frame.addView(artFrame, FrameLayout.LayoutParams(-1, -1).apply {
                setMargins(focusGutter, focusGutter, focusGutter, dp(captionHeight))
            })
            val labels = column().apply { setPaddingRelative(focusGutter, dp(7), focusGutter, 0) }
            labels.addView(text(item.title, 14, ink, true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            if (secondary.isNotBlank()) labels.addView(text(secondary, 11, muted).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, margin(-1, -2, top = 3))
            frame.addView(labels, FrameLayout.LayoutParams(-1, dp(captionHeight), Gravity.BOTTOM))
            captions = labels
        } else {
            artFrame.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xE8000000.toInt(), 0x08000000, Color.TRANSPARENT)) }, FrameLayout.LayoutParams(-1, -1))
            val labels = column().apply { setPadding(dp(10), dp(5), dp(9), dp(if (progress != null) 17 else 9)) }
            labels.addView(text(item.title, if (theme == ThemeSpec.DASHBOARD) 14 else 12, Color.WHITE, true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            if (secondary.isNotBlank() && (shape == CardFormat.LANDSCAPE || theme == ThemeSpec.DASHBOARD)) {
                labels.addView(text(secondary, 10, 0xFFCFD8E4.toInt()), margin(-1, -2, top = 2))
            }
            artFrame.addView(labels, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            frame.addView(artFrame, FrameLayout.LayoutParams(-1, -1))
        }
        if (progress != null) {
            val track = FrameLayout(this).apply { background = rounded(0xFF34424D.toInt(), 3) }
            track.addView(View(this).apply { background = rounded(activePalette.progress, 3) }, FrameLayout.LayoutParams(0, -1))
            frame.addView(track, FrameLayout.LayoutParams(-1, dp(4), Gravity.BOTTOM).apply {
                leftMargin = dp(9); rightMargin = dp(9); bottomMargin = dp(6 + captionHeight)
            })
            track.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                val targetWidth = (track.width * progress.coerceIn(0.0, 1.0)).roundToInt()
                val fill = track.getChildAt(0)
                if (fill.layoutParams.width != targetWidth) fill.layoutParams = fill.layoutParams.apply { width = targetWidth }
            }
        }
        if (television && item.type == "movie" && item.imdbId.isNotBlank() && "movie:${item.imdbId}:0:0" in finishedTitles()) {
            artFrame.addView(CameoTvWatchedMark(this), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(8); marginEnd = dp(8)
            })
            frame.contentDescription = "${frame.contentDescription}, watched"
        }
        if (television) {
            // The kit's focused Library lockup: 50 points wider (370 x 208 from 320 x 180) on its shadow, no bright
            // edge, the caption stepping down under it. At the screen's right margin it grows inward.
            val depth = if (lockup) CameoTvPosterDepth(artFrame, radius, growth = 25).also { it.follower = captions }
                else CameoTvPosterDepth(artFrame, radius)
            frame.setOnFocusChangeListener { view, focused ->
                view.translationZ = if (focused) dp(4).toFloat() else 0f
                if (lockup && focused) {
                    val place = IntArray(2).also(view::getLocationOnScreen)
                    depth.lean = if (place[0] + view.width > resources.displayMetrics.widthPixels - dp(60)) -1 else 0
                }
                depth.focus(focused)
            }
        } else {
            frame.foreground = FocusRingDrawable(activePalette.border, dp(radius).toFloat(), false, dp(1).toFloat())
            frame.setOnFocusChangeListener { view, focused ->
                view.foreground = FocusRingDrawable(if (focused) accent else activePalette.border, dp(radius).toFloat(), focused, dp(1).toFloat())
                view.animate().scaleX(if (focused) theme.layout.focusScale else 1f).scaleY(if (focused) theme.layout.focusScale else 1f).setDuration(130).start()
            }
        }
        frame.setOnClickListener { action(art) }
        bindArtwork?.invoke(frame, art)
        return frame
    }

    private fun catalogArtwork(item: MediaItemData, shape: CardFormat): String {
        val folder = if (shape == CardFormat.POSTER) "poster" else "background"
        val fallback = item.imdbId.takeIf { it.matches(Regex("tt\\d+")) }
            ?.let { "https://images.metahub.space/$folder/medium/$it/img" }.orEmpty()
        return (if (shape == CardFormat.POSTER) item.poster else item.background).ifBlank { fallback.ifBlank { item.poster } }
    }

    private fun cancelImageArtwork(view: ImageView) {
        imageWork.remove(view)?.cancel(true)
        view.setTag(R.id.cameo_artwork_request, null)
        view.setImageDrawable(null)
    }

    private fun image(view: ImageView, address: String) {
        if (view.getTag(R.id.cameo_artwork_request) == address) {
            if (view.drawable != null || imageWork[view]?.isDone == false) return
        } else cancelImageArtwork(view)
        view.setTag(R.id.cameo_artwork_request, address)
        if (!address.startsWith("https://")) return
        val isBackdrop = ::backdropArt.isInitialized && view === backdropArt
        val largeArtwork = isBackdrop || view.tag == "cameo-tv:hero-incoming" || view.width >= dp(350)
        val televisionEdge = when {
            !cameoTv -> 0
            largeArtwork || view.id == R.id.cameo_detail_artwork -> resources.displayMetrics.widthPixels.coerceIn(960, 2560)
            (view.getTag(R.id.cameo_artwork_origin) as? String)?.startsWith("tv:catalog:") == true -> {
                val measuredEdge = maxOf(view.width, view.height).takeIf { it > 0 } ?: dp(245)
                ((measuredEdge + 127) / 128 * 128).coerceIn(256, 1280)
            }
            // Shelf art is drawn at roughly 250x500 logical pixels or less. A measured view gives its own size.
            else -> (maxOf(view.width, view.height).takeIf { it > 0 }?.let { (it * 21 / 20 + 63) / 64 * 64 } ?: dp(290))
                .coerceIn(256, 1280)
        }
        val cacheKey = if (televisionEdge > 0) "$address#tv:$televisionEdge" else address
        bitmapCache.get(cacheKey)?.let { view.setImageBitmap(it); return }
        fun failed() {
            runOnUiThread {
                if (!isDestroyed && view.getTag(R.id.cameo_artwork_request) == address) (view as? CameoArtworkTarget)?.artworkFailed(address)
            }
        }
        // A picture the catalog does not have (a title without a logo) is not asked for again this session.
        if (synchronized(missingArtwork) { address in missingArtwork }) { failed(); return }
        // While Cameo closes, a grid can still build rows in idle time after the picture workers have stopped.
        if (images.isShutdown || isDestroyed) return
        val requestedPage = generation
        imageWork[view] = images.submit {
            if (Thread.currentThread().isInterrupted || televisionEdge > 0 && requestedPage != generation) return@submit
            try {
                val connection = URL(address).openConnection() as HttpsURLConnection
                connection.connectTimeout = 12_000; connection.readTimeout = 12_000
                if (CameoCommonsPortraits.isThumbnailUrl(address)) {
                    connection.instanceFollowRedirects = false
                    connection.setRequestProperty("User-Agent", CameoCommonsPortraits.userAgent)
                } else if (CameoTmdbPortraits.isThumbnailUrl(address)) {
                    connection.instanceFollowRedirects = false
                }
                if (connection.responseCode == 404) {
                    connection.disconnect()
                    synchronized(missingArtwork) { if (missingArtwork.size < 2000) missingArtwork += address }
                    failed()
                    return@submit
                }
                val bitmap = try {
                    connection.inputStream.buffered().use { stream ->
                        val sampleSize = if (televisionEdge > 0) {
                            // A TV tile may request artwork before it has a measured width.
                            // Bound large images without decoding small poster files at half resolution.
                            stream.mark(1024 * 1024)
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeStream(stream, null, bounds)
                            if (Thread.currentThread().isInterrupted || requestedPage != generation) return@use null
                            stream.reset()
                            val longest = maxOf(bounds.outWidth, bounds.outHeight)
                            if (longest <= 0) return@use null
                            Integer.highestOneBit((longest / televisionEdge).coerceAtLeast(1))
                        } else if (largeArtwork) 1 else 2
                        BitmapFactory.decodeStream(stream, null, BitmapFactory.Options().apply { inSampleSize = sampleSize })
                    }
                } finally { connection.disconnect() }?.let { decoded ->
                    // Sampling only halves. Bring television artwork down to the edge it is drawn at, so the GPU
                    // samples a texture near screen size instead of minifying a large one on every frame.
                    val longest = maxOf(decoded.width, decoded.height)
                    if (televisionEdge <= 0 || longest <= televisionEdge * 23 / 20) decoded else {
                        val ratio = televisionEdge.toFloat() / longest
                        Bitmap.createScaledBitmap(decoded, (decoded.width * ratio).toInt().coerceAtLeast(1),
                            (decoded.height * ratio).toInt().coerceAtLeast(1), true).also { if (it !== decoded) decoded.recycle() }
                    }
                }
                // A cast photo is cut square around the face, so a round frame never keeps a tall picture's middle.
                val shown = bitmap?.let { decoded -> if (CameoPortraitCrop.isPortrait(address)) CameoPortraitCrop.square(decoded) else decoded }
                if (shown != null) {
                    if (Thread.currentThread().isInterrupted || televisionEdge > 0 && requestedPage != generation) return@submit
                    val ready = if (televisionEdge > 0) gpuReady(shown, glassSample = (largeArtwork || view.id == R.id.cameo_detail_artwork) && view !is CameoArtworkTarget) else shown
                    bitmapCache.put(cacheKey, ready)
                    runOnUiThread {
                        if (!isDestroyed && view.getTag(R.id.cameo_artwork_request) == address) view.setImageBitmap(ready)
                    }
                } else if (!Thread.currentThread().isInterrupted) failed()
            } catch (_: InterruptedException) {
            } catch (_: Exception) { failed() /* The title remains usable when artwork is unavailable. */ }
        }
    }

    /**
     * Moves TV artwork into graphics memory here, on the image worker. A software bitmap is copied to the GPU by the
     * render thread the first time it is drawn (10 ms for a 1920x1080 backdrop on the Hisense), which made every
     * Home focus move miss one refresh. Software-only readers (the tab bar glass) get a small copy kept beside it.
     */
    private fun gpuReady(bitmap: Bitmap, glassSample: Boolean): Bitmap {
        // One copy at a time: three workers copying at once took GPU time from the frames of a held-key scroll.
        val hardware = synchronized(gpuCopies) { try { bitmap.copy(Bitmap.Config.HARDWARE, false) } catch (_: Exception) { null } }
        if (hardware == null) {
            bitmap.prepareToDraw()
            return bitmap
        }
        if (glassSample) CameoTvGlassScene.rememberSample(hardware, bitmap)
        bitmap.recycle()
        return hardware
    }

    private fun horizontalRow(container: LinearLayout = body): LinearLayout {
        val scroller = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; clipChildren = false; clipToPadding = false; isFocusable = false; isFocusableInTouchMode = false; descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS }
        val row = LinearLayout(this).apply { setPadding(dp(3), dp(4), dp(10), dp(4)); clipChildren = false; clipToPadding = false }
        scroller.addView(row); container.addView(scroller, margin(-1, -2)); return row
    }
    private fun libraryPage() {
        if (kidsActive) { kidsHome(); return }
        current = { libraryPage() }; destination = "library"; refreshNavigation()
        if (mobileMode && MobileCameoTheme.from(theme).design.isGlass) {
            glassLibrary()
            return
        }
        if (cameoTv && ::shellRoot.isInitialized) { tvLibraryPage(); return }
        page(if (cameoTv) "Library" else "My Library",
            if (cameoTv) "" else "Local videos, watchlist, playlists, connected services and downloads.")
        rememberTvLocation(CameoTvLocation("library"))
        val watchlist = if (publicPreview) emptyList() else library.watchlist()
        val recent = if (publicPreview) emptyList() else history.continueWatching()
        val local = if (publicPreview) emptyList() else library.local()
        if (cameoTv) {
            val entries = watchlist.filter { it.identity?.catalogNamespace.isNullOrBlank() }.mapNotNull { it.media }.take(20)
                .map { CameoTvJumpEntry("row:My watchlist:${it.type}:${it.imdbId}", it.title, it.year) } +
                local.map { CameoTvJumpEntry("library:${it.id}", it.name, it.media?.year.orEmpty()) }
            if (entries.isNotEmpty()) {
                val id = generation
                body.addView(button("Jump in displayed titles") {
                    CameoTvJumpTo.show(this, theme, "Jump in displayed library titles", entries, loadedOnly = false) { key ->
                        if (id == generation) jumpToTvEntry(key)
                    }
                }.apply { tag = "library:jump" }, margin(224, 40, bottom = 14))
            }
        }
        fun renderWatchlist() {
            val saved = watchlist.filter { it.identity?.catalogNamespace.isNullOrBlank() }.mapNotNull { it.media }
            if (saved.isNotEmpty()) mediaRow("My watchlist", saved)
            watchlist.filter { !it.identity?.catalogNamespace.isNullOrBlank() }.forEach { entry ->
                body.addView(button(entry.name) { playLibraryEntry(entry) }, margin(-1, 48, bottom = 8))
            }
        }
        fun actions(title: String, entries: List<Pair<String, () -> Unit>>) {
            if (!cameoTv) {
                entries.forEach { (label, open) -> body.addView(button(label, open), margin(-1, 48, bottom = 8)) }
                return
            }
            section(title)
            entries.chunked(3).forEach { group ->
                val row = LinearLayout(this).apply { clipChildren = false; clipToPadding = false }
                val width = (catalogContentWidth() - 24) / 3
                group.forEachIndexed { index, (label, open) ->
                    row.addView(button(label, open), margin(width, 58, right = if (index < group.lastIndex) 12 else 0))
                }
                body.addView(row, margin(-1, -2, bottom = 8))
            }
        }
        if (cameoTv) {
            if (recent.isNotEmpty()) resumeRow(recent)
            renderWatchlist()
        }
        actions("Open video", listOf(
            "Open video files" to { openLocalFiles() },
            "Import a folder" to ::openLocalFolder,
            "Open stream address" to ::openStream,
        ))
        actions("Collection", listOf(
            "Available now" to { navigate { unifiedLibraryPage() } },
            "Release calendar" to { navigate { releaseCalendarPage() } },
            "Personal channels" to { navigate { personalChannelsPage() } },
            "Saved playlists" to { navigate { playlistsPage() } },
            "Downloads" to { navigate { downloadsPage() } },
            "Import an Easynews NZB" to ::importNzb,
            "Device sharing" to ::showDeviceSharing,
        ))
        actions("Connected services", listOf(
            "My services" to { navigate { myServicesPage() } },
            "Connections" to { navigate { connectionsPage() } },
            "Add-on catalogs" to { navigate { addonPage() } },
            "Trakt lists and Up Next" to { navigate { traktPage() } },
        ))
        if (!publicPreview) listConnectionsRow()
        if (!cameoTv) renderWatchlist()
        section("Local videos")
        if (local.isEmpty()) body.addView(text("Choose files or a folder. Storage, USB and available network document providers are supported.", 14, muted))
        local.forEach { entry ->
            body.addView(button(entry.name) { localEntryOptions(entry) }.apply { tag = "library:${entry.id}" },
                margin(-1, 52, bottom = 8))
        }
        if (!cameoTv && recent.isNotEmpty()) resumeRow(recent)
    }

    private var tvLibrarySection = "recent"
    private var tvLibrarySidebar: CameoTvLibrarySidebar? = null

    /**
     * tvOS's Library: collections down the left (Recently Added, Movies, TV Shows, Downloads, Playlists and More)
     * and the chosen one beside them, as a poster grid or a list.
     */
    private fun tvLibraryPage() {
        val id = page("")
        rememberTvLocation(CameoTvLocation("library"))
        val side = (scroller.layoutParams as? ViewGroup.MarginLayoutParams)?.leftMargin ?: dp(CameoTvSafeArea.SIDE)
        body.setPaddingRelative(dp(CameoTvLibrarySidebar.PANE_START) - side, body.paddingTop, body.paddingEnd, body.paddingBottom)
        val pane = LinearLayout(this).apply {
            tag = "library:pane"
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        body.addView(pane, margin(-1, -2))
        // The kit's Library starts the collection level with the list's first row: 160 points down the screen.
        run {
            val ui = ConceptUi(this, theme)
            val above = ((scroller.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0) + body.paddingTop
            (pane.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin =
                (CameoTvKitList.pt(ui, CameoTvLibrarySidebar.PANE_TOP_POINTS) - above).coerceAtLeast(0)
        }
        val sections = listOf("recent" to "Recently Added", "movies" to "Movies", "shows" to "TV Shows",
            "downloads" to "Downloads", "playlists" to "Playlists", "more" to "More")
        if (sections.none { it.first == tvLibrarySection }) tvLibrarySection = "recent"
        val sidebar = CameoTvLibrarySidebar(this, theme, activePalette, sections, tvLibrarySection) { key, enter ->
            if (id == generation) {
                tvLibrarySection = key
                renderTvLibrarySection(pane, key)
                if (enter) pane.post { if (id == generation) focusController.first() }
            }
        }
        sidebar.install(shellRoot, scroller, pane)
        tvLibrarySidebar = sidebar
        renderTvLibrarySection(pane, tvLibrarySection)
        if (pendingFocus == null) {
            wantsContentFocus = false
            body.post { if (id == generation && navigationViews.values.none { it.hasFocus() }) sidebar.focusSelected() }
        }
        focusAfterRender(id)
    }

    private fun renderTvLibrarySection(pane: LinearLayout, key: String) {
        pane.removeAllViews()
        scroller.scrollTo(0, 0)
        val watchlist = if (publicPreview) emptyList() else library.watchlist()
        // The watchlist keeps the order titles were added in, so the newest comes last.
        val saved = watchlist.filter { it.identity?.catalogNamespace.isNullOrBlank() }.mapNotNull { it.media }.asReversed()
        val ui = ConceptUi(this, theme)
        fun count(size: Int, one: String, many: String) = if (size == 1) "1 $one" else "$size $many"
        // The kit's Library has no heading over the collection: the list beside it says which one it is.
        // The collection is still named for screen readers.
        fun heading(title: String, detail: String = "") {
            pane.contentDescription = listOf(title, detail).filter(String::isNotBlank).joinToString(", ")
        }
        // The kit's section header: Bold 23 white at 30% added, its first one level with the list's first row.
        fun group(title: String) = pane.addView(CameoTvKitList.section(ui, title), CameoTvKitList.sectionParams(ui).apply {
            if (pane.childCount == 0) topMargin = 0
        })
        // A note where a collection is empty: the kit's Medium 25 at half strength, level with the rows' labels.
        fun empty(message: String) = pane.addView(CameoTvKitList.Label(this, CameoTvKit.TEXT_SECONDARY).apply {
            isDuplicateParentStateEnabled = false
            text = message
            CameoTvKitList.type(ui, this, CameoTvKitList.LABEL, CameoTvKitList.LINE)
            maxLines = 4
            tag = "library:empty"
        }, LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = CameoTvKitList.pt(ui, CameoTvKitList.SECTION_X - CameoTvKitList.INSET)
            bottomMargin = CameoTvKitList.pt(ui, CameoTvKitList.CELL - CameoTvKitList.LINE)
        })
        fun row(label: String, detail: String? = null, action: () -> Unit) =
            tvSettingsRow(label, detail, "library:$label", false, into = pane, action = action)
        // The kit's Library: four 320 x 180 pictures across the 1400 points beside the list, 40 apart, rows 284
        // apart. Each tile carries 10 points of room around its picture for focus, so the grid stands 10 points
        // wider on each side and its tiles 20 apart.
        fun grid(items: List<MediaItemData>) {
            val room = dp(5)
            val grid = CameoTvCatalogGrid(this, columns = 4, gapUnits = 10, rowGapUnits = 4,
                pictureHeight = { width -> ((width - room * 2) * 9f / 16f).roundToInt() + room })
            items.forEach { item -> grid.addTile(card(item, lockup = true), if (item.year.isBlank()) 31 else 43) }
            pane.addView(grid, LinearLayout.LayoutParams(-1, -2).apply {
                marginStart = -room
                marginEnd = -room
                topMargin = -room
            })
        }
        fun titles(title: String, items: List<MediaItemData>, emptyText: String) {
            heading(title, if (items.isEmpty()) "" else count(items.size, "title", "titles"))
            if (items.isEmpty()) empty(emptyText) else grid(items)
        }
        when (key) {
            "movies" -> titles("Movies", saved.filter { it.type == "movie" }, "Films you add with the + button on a title page appear here.")
            "shows" -> titles("TV Shows", saved.filter { it.type == "series" }, "Shows you add with the + button on a title page appear here.")
            "downloads" -> {
                val local = if (publicPreview) emptyList() else library.local()
                heading("Downloads", if (local.isEmpty()) "" else count(local.size, "video", "videos"))
                if (local.isEmpty()) empty("Videos you download, or open from storage, USB or your network, appear here.")
                local.forEach { entry -> row(entry.name, entry.media?.year?.takeIf(String::isNotBlank)) { localEntryOptions(entry) } }
                group("Add videos")
                row("Download Queue") { navigate { downloadsPage() } }
                row("Open Video Files") { openLocalFiles() }
                row("Import a Folder") { openLocalFolder() }
            }
            "playlists" -> {
                val playlists = if (publicPreview) emptyList() else library.playlists()
                heading("Playlists", if (playlists.isEmpty()) "" else count(playlists.size, "playlist", "playlists"))
                if (playlists.isEmpty()) empty("Playlists keep titles, episodes and files in the order you choose.")
                playlists.forEach { playlist ->
                    row(playlist.name, count(playlist.entries.size, "entry", "entries")) { navigate { playlistPage(playlist.id) } }
                }
                row("New Playlist") {
                    inputSetting("Create playlist", "Playlist name", "") { name ->
                        val created = library.createPlaylist(name)
                        navigate { playlistPage(created) }
                    }
                }
            }
            "more" -> {
                heading("More")
                group("Open")
                row("Open Stream Address", action = ::openStream)
                group("Collection")
                row("Available Now") { navigate { unifiedLibraryPage() } }
                row("Release Calendar") { navigate { releaseCalendarPage() } }
                row("Personal Channels") { navigate { personalChannelsPage() } }
                row("Import an Easynews NZB", action = ::importNzb)
                row("Device Sharing", action = ::showDeviceSharing)
                group("Connected services")
                row("My Services") { navigate { myServicesPage() } }
                row("Connections") { navigate { connectionsPage() } }
                row("Add-on Catalogs") { navigate { addonPage() } }
                row("Trakt Lists and Up Next") { navigate { traktPage() } }
            }
            else -> {
                titles("Recently Added", saved, "Titles you add with the + button on a title page appear here, newest first.")
                watchlist.filter { !it.identity?.catalogNamespace.isNullOrBlank() }.asReversed().forEach { entry ->
                    row(entry.name, "Saved") { playLibraryEntry(entry) }
                }
            }
        }
    }

    private fun showDeviceSharing() {
        if (kidsActive || publicPreview) return
        CameoDeviceSharing(this).show(theme,
            onChanged = { if (destination == "library") libraryPage() },
            onOpenSources = { title -> navigate { showSources(title) } },
        )
    }

    private fun personalChannelsPage() {
        if (kidsActive) return
        current = { personalChannelsPage() }
        pendingChannelTune = null
        val id = page("Personal channels", "Tune into a schedule made from your saved playlists.")
        CameoTvChannelScreen(this, theme, CameoTvChannelStore(store, profile.id),
            { if (publicPreview) emptyList() else library.playlists() }, profile.id,
            onTune = { tune ->
                pendingChannelTune = tune
                CameoPlaybackQueue.clear()
                playLibraryEntry(tune.entry)
            }, onError = ::showActionFailure,
        ).mount(body)
        focusAfterRender(id)
    }

    private fun unifiedLibraryPage(restored: CameoTvLibraryPage? = null) {
        if (kidsActive) return
        current = { unifiedLibraryPage() }
        val id = page("Available now", "Imported files, your watchlist, and titles from connected services.")
        val activeLibrary = library
        val activeProfile = profile.id
        readBrowsePage(id, restored, { if (publicPreview) CameoTvLibraryPage(emptyList())
            else CameoTvLibraryIndex.load(contentResolver, activeLibrary, desktopServices, providers) }, ::unifiedLibraryPage) { result ->
            if (!publicPreview) libraryAvailabilityCache = LibraryAvailabilityCache(activeProfile, SystemClock.elapsedRealtime(), result)
            CameoTvDiscoveryRenderer(this, theme, body, ::image).library(result,
                openEntry = { playLibraryEntry(it) },
                openTitle = ::openDiscoveryTitle,
                restoreKey = pendingFocus?.key,
            )
        }
    }

    private fun openDiscoveryTitle(item: MediaItemData, art: ImageView?) {
        if (cameoTv && art != null) openMediaTitle(item, art)
        else navigate { details(item) }
    }

    private fun releaseCalendarPage(week: java.time.LocalDate = CameoWeeklyCalendar.weekStart()) {
        if (kidsActive) return
        current = { releaseCalendarPage(week) }
        val id = page("Release calendar", "Release dates for the shows and anime you follow.")
        val follows = CameoReleaseFollows(this, profile.id)
        val activeLibrary = library
        read(id, {
            val data = CameoWeeklyCalendar.load(week, if (publicPreview) emptyList() else follows.items(), catalog, anime)
            val requested = data.releases.mapNotNull { it.playback?.copy(title = "") }.toSet()
            if (requested.isEmpty()) data else {
                val ready = activeLibrary.local().filter { file ->
                    file.identity?.copy(title = "") in requested && runCatching {
                        contentResolver.openFileDescriptor(Uri.parse(file.uri), "r")?.use { true } == true
                    }.getOrDefault(false)
                }.groupBy { it.identity?.copy(title = "") }
                data.copy(releases = data.releases.map { release ->
                    release.copy(availableFiles = ready[release.playback?.copy(title = "")].orEmpty())
                })
            }
        }) { data ->
            CameoTvDiscoveryRenderer(this, theme, body, ::image).calendar(data,
                onWeek = { date -> releaseCalendarPage(date) },
                openRelease = { release ->
                    val exact = release.playback
                    if (release.availableFiles.isNotEmpty()) CameoPanels.builder(this, theme)
                        .setTitle(release.episodeTitle.ifBlank { release.series.title })
                        .setItems((release.availableFiles.map { it.name } + "Find other sources").toTypedArray()) { _, index ->
                            val local = release.availableFiles.getOrNull(index)
                            if (local != null) playLibraryEntry(local)
                            else if (exact != null) navigate { showSources(exact) }
                        }.setNegativeButton("Cancel", null).show()
                    else if (exact != null && !release.date.isAfter(java.time.LocalDate.now())) navigate { showSources(exact) }
                    else if (release.series.catalogNamespace == "kitsu") read(id, { anime.titleById(release.series.imdbId) }) { title ->
                        navigate { animeDetails(title) }
                    } else toast("This episode is scheduled for ${release.date}.")
                },
                onUnfollow = { follows.set(it, false); releaseCalendarPage(week) },
            )
        }
    }

    private fun creditsPage(item: MediaItemData) {
        if (kidsActive) return
        current = { creditsPage(item) }
        val id = page("Cast and crew", item.title)
        read(id, { CameoCreditsApi(this, catalog).credits(item) }) { result ->
            val open = { person: CameoPersonCredit -> navigate { filmographyPage(person, work = item.imdbId) } }
            if (phoneKitScreen() != null) phoneCredits(result, open)
            else CameoTvDiscoveryRenderer(this, theme, body, ::image).credits(result, open)
        }
    }

    /**
     * Cast and crew as Apple's own apps show people: a round portrait for each, the name under it and the part
     * played under that, in rows across the page.
     */
    private fun phoneCredits(people: List<CameoPersonCredit>, open: (CameoPersonCredit) -> Unit) {
        if (people.isEmpty()) {
            body.addView(text("No cast or directors are listed for this title.", 14, muted), margin(-1, -2, top = 8))
            return
        }
        CameoPortraitCredits.action(this, people)?.let { body.addView(it, margin(-2, -2, top = 8)) }
        val available = (body.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) - body.paddingLeft - body.paddingRight
        val gap = dp(16)
        val columns = ((available + gap) / (dp(104) + gap)).coerceIn(3, 8)
        val circle = minOf((available - gap * (columns - 1)) / columns, dp(112))
        people.groupBy { it.role }.forEach { (role, group) ->
            body.addView(CameoPhoneKit.text(this, if (role == "director") "Directors" else "Cast", CameoPhoneKit.TITLE3, ink, emphasized = true).apply {
                if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            }, margin(-1, -2, top = 18, bottom = 12))
            group.chunked(columns).forEach { across ->
                val row = LinearLayout(this)
                repeat(columns) { index ->
                    val view = across.getOrNull(index)?.let { personCell(it, circle, open) } ?: View(this).apply {
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                    row.addView(view, LinearLayout.LayoutParams(0, -2, 1f).apply { if (index > 0) marginStart = gap })
                }
                body.addView(row, margin(-1, -2, bottom = 18))
            }
        }
    }

    private fun personCell(person: CameoPersonCredit, circle: Int, open: (CameoPersonCredit) -> Unit): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        tag = "credit:${person.role}:${person.id.ifBlank { person.name }}"
        contentDescription = listOf(person.name, person.character).filter(String::isNotBlank).joinToString(", ")
        val portrait = FrameLayout(this@MainActivity).apply {
            tag = "credit:portrait"
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(CameoPhoneKit.FILL_SECONDARY) }
            clipToOutline = true
            // The person's initials stand in until a photo arrives, and stay where there is none.
            val initials = person.name.split(' ').filter(String::isNotBlank).let { words ->
                (words.firstOrNull()?.take(1).orEmpty() + (if (words.size > 1) words.last().take(1) else "")).uppercase(java.util.Locale.ROOT)
            }
            addView(CameoPhoneKit.text(this@MainActivity, initials, CameoPhoneKit.TITLE2, CameoPhoneKit.LABEL_SECONDARY, emphasized = true).apply {
                gravity = Gravity.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(-1, -1))
            person.portrait?.let { credited ->
                // A portrait is taller than wide: its upper part, where the face is, fills the circle.
                val photo = ImageView(this@MainActivity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                addView(photo, FrameLayout.LayoutParams(-1, circle * 3 / 2, Gravity.TOP).apply { topMargin = -circle / 16 })
                image(photo, credited.thumbnailUrl)
            }
        }
        addView(portrait, LinearLayout.LayoutParams(circle, circle))
        addView(CameoPhoneKit.text(this@MainActivity, person.name, CameoPhoneKit.FOOTNOTE, ink, emphasized = true).apply {
            gravity = Gravity.CENTER; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        if (person.character.isNotBlank()) addView(CameoPhoneKit.text(this@MainActivity, person.character, CameoPhoneKit.CAPTION1, CameoPhoneKit.LABEL_SECONDARY).apply {
            gravity = Gravity.CENTER; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(1) })
        // Someone the catalog cannot identify has no filmography to open.
        if (person.id.isNotBlank()) {
            isClickable = true
            isFocusable = true
            setOnClickListener { open(person) }
        }
    }

    /** [work] is the title whose cast list the person was chosen from, which settles who is meant by a shared name. */
    private fun filmographyPage(person: CameoPersonCredit, restored: Pair<List<MediaItemData>, CameoTvLibraryPage?>? = null,
        work: String? = null) {
        if (kidsActive) return
        current = { filmographyPage(person, work = work) }
        val id = page(person.name, "Filmography")
        val activeLibrary = library
        val activeProfile = profile.id
        readBrowsePage(id, restored, {
            // A cast list that gives only names still opens: the person is found by that name and this title.
            val credits = CameoCreditsApi(this, catalog)
            val items = credits.resolve(person, work)?.let(credits::filmography).orEmpty()
            val cached = libraryAvailabilityCache?.takeIf {
                it.profileId == activeProfile && SystemClock.elapsedRealtime() - it.checked < 120_000
            }?.page
            // The TV shows the films as posters, each opening its own page, so it needs no library lookup here.
            val available = if (publicPreview || items.isEmpty() || cameoTv) null else cached ?: runCatching {
                CameoTvLibraryIndex.load(contentResolver, activeLibrary, desktopServices, providers)
            }.getOrNull()
            items to available
        }, { filmographyPage(person, it, work) }) { (titles, available) ->
            if (available != null) libraryAvailabilityCache = LibraryAvailabilityCache(activeProfile, SystemClock.elapsedRealtime(), available)
            if (cameoTv) {
                // The same full posters as Movies and Shows, newest first, instead of a list of rows.
                if (titles.isEmpty()) body.addView(text("No movies or shows are listed for ${person.name}.", 14, muted))
                else mediaGrid(titles)
            } else if (glassCatalogRenderer() != null) {
                val glass = requireNotNull(glassCatalogRenderer())
                if (titles.isEmpty()) body.addView(text("No movies or shows are listed for ${person.name}.", 14, muted), margin(-1, -2, top = 8))
                else {
                    val renderer = CameoTvDiscoveryRenderer(this, theme, body, ::image)
                    val inLibrary = available?.availableTitles.orEmpty()
                    // What is already in the library comes first, as it did in the list.
                    glass.grid(body, titles.sortedByDescending { it.type to it.imdbId in inLibrary }.map { item ->
                        val note = when {
                            item.type to item.imdbId in inLibrary -> "In Library"
                            item.type == "series" -> "TV show"
                            else -> ""
                        }
                        CameoGlassCatalogRenderer.Tile(item, "filmography:${item.type}:${item.imdbId}",
                            listOf(item.year, note).filter(String::isNotBlank).joinToString(" · ")) { poster ->
                            val match = available?.availableTitle(item)
                            if (match == null) openMediaTitle(item, poster)
                            else renderer.librarySources(match, { playLibraryEntry(it) }, { title -> openMediaTitle(title, poster) })
                        }
                    })
                }
            } else {
                val renderer = CameoTvDiscoveryRenderer(this, theme, body, ::image)
                renderer.filmography(titles, available?.availableTitles.orEmpty()) { item, art ->
                    val match = available?.availableTitle(item)
                    if (match == null) openDiscoveryTitle(item, art)
                    else renderer.librarySources(match, { playLibraryEntry(it) }, { title -> openDiscoveryTitle(title, art) })
                }
            }
        }
    }

    private fun glassLibrary() {
        // One of the five places of the bar across the top, so a swipe reaches it and leaves it like the others.
        page("Library", homeCategory = true)
        val list = CameoGlassList(this, MobileCameoTheme.from(theme), body, ::showActionFailure)
        val watched = history.continueWatching()
        if (watched.isNotEmpty()) resumeRow(watched)
        val watchlist = library.watchlist()
        val catalogTitles = watchlist.filter { it.identity?.catalogNamespace.isNullOrBlank() }.mapNotNull { it.media }
        if (catalogTitles.isNotEmpty()) mediaRow("Watchlist", catalogTitles)
        val addOnTitles = watchlist.filter { !it.identity?.catalogNamespace.isNullOrBlank() }
        if (addOnTitles.isNotEmpty()) {
            list.section(if (catalogTitles.isEmpty()) "Watchlist" else "Saved from add-ons")
            addOnTitles.forEach { entry -> list.row(entry.name) { playLibraryEntry(entry) } }
        }
        list.section("Your collection")
        list.row("Available now") { navigate { unifiedLibraryPage() } }
        list.row("Release calendar") { navigate { releaseCalendarPage() } }
        list.row("Device sharing") { showDeviceSharing() }
        list.row("Playlists") { navigate { playlistsPage() } }
        list.row("Downloads") { navigate { downloadsPage() } }

        list.section("Local videos")
        library.local().forEach { entry -> list.row(entry.name) { localEntryOptions(entry) }.tag = "library:${entry.id}" }
        list.row("Open video files") { openLocalFiles() }
        list.row("Import a folder") { openLocalFolder() }
        list.row("Open a stream address") { openStream() }

        list.section("Services and catalogs")
        list.row("My services") { navigate { myServicesPage() } }
        list.row("Connections") { navigate { connectionsPage() } }
        list.row("Add-on catalogs") { navigate { addonPage() } }
        list.row("Trakt", "Lists and Up Next") { navigate { traktPage() } }
        list.row("MDBList", "Lists") { navigate { mdbPage() } }
        list.row("Simkl", "Library") { navigate { simklPage() } }
        list.row("Import an Easynews NZB") { importNzb() }
    }

    private fun connectionsPage() {current={connectionsPage()};destination="settings";refreshNavigation();serviceScreens().connections()}
    private fun myServicesPage() {current={myServicesPage()};destination="library";refreshNavigation();serviceScreens().myServices()}
    private fun addonPage() {current={addonPage()};destination="library";refreshNavigation();serviceScreens().addons()}
    private fun serviceScreens()=CameoServiceScreens(object:CameoServiceScreens.Host {
        override val context:android.content.Context get()=this@MainActivity
        override fun page(title:String,subtitle:String):LinearLayout {this@MainActivity.page(title,subtitle);return body}
        override fun overview(body: LinearLayout): CameoServiceScreens.Overview? {
            if (!mobileMode) return null
            val mobileTheme = MobileCameoTheme.from(theme)
            if (!mobileTheme.design.isGlass) return null
            val list = CameoGlassList(context, mobileTheme, body, ::showActionFailure)
            return object : CameoServiceScreens.Overview {
                override fun section(title: String, showInLegacy: Boolean) = list.section(title)
                override fun note(text: String) = list.note(text)
                override fun row(title: String, detail: String?, connected: Boolean, action: () -> Unit) {
                    list.row(title, detail, connected, action)
                }
            }
        }
        override fun navigate(screen:()->Unit)=this@MainActivity.navigate(screen)
        override fun <T> load(work:()->T,done:(T)->Unit)=this@MainActivity.load(generation,work,done=done)
        override fun text(body:LinearLayout,message:String,size:Int){body.addView(this@MainActivity.text(message,size,muted),margin(-1,-2,top=8,bottom=12))}
        override fun button(body:LinearLayout,label:String,action:()->Unit){body.addView(this@MainActivity.button(label,action),margin(-1,-2,bottom=10))}
        override fun input(body:LinearLayout,label:String,value:String,secret:Boolean):EditText {
            body.addView(this@MainActivity.text(label,14,ink,true),margin(-1,-2,top=9,bottom=5))
            return EditText(this@MainActivity).apply {setText(value);hint=label;setTextColor(ink);setHintTextColor(muted);setSingleLine(true)
                inputType=if(secret)InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT
                minHeight=dp(48);body.addView(this,margin(-1,52,bottom=10))}
        }
        override fun prepareSource(source:SourceItem,identity:PlaybackIdentity,download:Boolean)=prepareAddonSource(source,identity,download)
        override fun play(playback:ProviderPlayback,title:String,identity:PlaybackIdentity?,key:String,download:Boolean)=this@MainActivity.play(playback.url,title,identity,key,playback.headers,download)
        override fun playlist(connectionId:String,entry:DesktopMediaEntry) {playlistPicker(CameoLibraryEntry("server:$connectionId:${entry.id}:${entry.mediaSourceId}",entry.name,"server",
            media=entry.media,providerId=connectionId,folderId=entry.remotePath,fileId=entry.id,accountRevision=entry.accountRevision.ifBlank{desktopServices.accountRevision(connectionId)},remoteSourceId=entry.mediaSourceId))}
        override fun playlist(entry:CameoLibraryEntry)=playlistPicker(entry)
        override fun isWatchlisted(entry:CameoLibraryEntry)=library.watchlist().any{it.id==entry.id}
        override fun watchlist(entry:CameoLibraryEntry,added:Boolean){library.setWatchlist(entry,added);toast(if(added)"Added to your watchlist" else "Removed from your watchlist")}
        override fun subtitle(url:String,language:String,name:String){read(generation,{runCatching{CameoAddonSubtitles.fetch(this@MainActivity,url,language,name)}}){result->
            result.onSuccess{offerAddonSubtitle(it,language)}.onFailure{failure->
                if(failure is AddonSubtitleChoiceRequired)CameoPanels.builder(this@MainActivity, theme).setTitle("Choose the exact subtitle file")
                    .setItems(failure.candidates.toTypedArray()){_,index->read(generation,{CameoAddonSubtitles.fetchSelected(this@MainActivity,failure.requestToken,failure.candidates[index])}){offerAddonSubtitle(it,language)}}
                    .setNegativeButton("Cancel",null).show()
                else showError(failure as? Exception?:Exception("The subtitle could not be opened."))
            }
        }}
        override fun existingConnections(body: LinearLayout) {
            val rows = overview(body)
            fun group(title: String) {
                if (rows != null) rows.section(title) else section(title)
            }
            fun row(label: String, connected: Boolean? = null, action: () -> Unit) {
                if (rows != null) {
                    val detail = connected?.let { if (it) "Connected" else "Not linked" }
                    rows.row(label, detail, connected == true, action)
                    return
                }
                val legacyLabel = connected?.let { "$label · ${if (it) "connected" else "not linked"}" } ?: label
                body.addView(this@MainActivity.button(legacyLabel, action), margin(-1, 48, bottom = 8))
            }
            group("Playback services")
            ProviderHub.SPECS.forEach { spec ->
                row(spec.label, providers.connected(spec.id)) { navigate { providerSettings(spec.id) } }
            }
            group("Tracking")
            row("Trakt", trakt.connected()) { if (trakt.connected()) navigate { traktPage() } else startTrakt() }
            row("MDBList", mdblist.connected()) { navigate { mdbSettings() } }
            row("Simkl", simkl.connected()) { navigate { simklSettings() } }
            group("Subtitles")
            SubtitleProvider.entries.forEach { provider -> row(provider.label) { navigate { subtitleSettings() } } }
        }
        override fun existingServices(body: LinearLayout) {
            val rows = overview(body)
            var hasRows = false
            fun row(label: String, action: () -> Unit) {
                if (rows != null) {
                    if (!hasRows) rows.section("Connected libraries")
                    hasRows = true
                    rows.row(label, action = action)
                } else body.addView(this@MainActivity.button(label, action), margin(-1, 48, bottom = 8))
            }
            ProviderHub.SPECS.filter { it.cloud && providers.connected(it.id) }.forEach { spec ->
                row(spec.label) { navigate { providerCloud(spec.id) } }
            }
            if (trakt.connected()) row("Trakt lists and Up Next") { navigate { traktPage() } }
            if (mdblist.connected()) row("MDBList lists") { navigate { mdbPage() } }
            if (simkl.connected()) row("Simkl lists") { navigate { simklPage() } }
        }
        override fun notice(message:String)=toast(message)
        override fun error(error:Throwable)=showError(error as? Exception?:Exception("This action could not complete."))
    },desktopServices,addons)

    private fun prepareAddonSource(source:SourceItem,identity:PlaybackIdentity,download:Boolean=false) {
        if(source.directUrl.isNotBlank()) {play(source.directUrl,identity.title,identity,"addon:${identity.catalogNamespace}:${identity.type}:${source.resourceId}",source.requestHeaders,download,videoName="${source.title} ${source.detail}");return}
        if(!identity.imdbId.matches(Regex("tt[0-9]+"))&&identity.type=="series"&&identity.episode<=0){toast("Choose the exact episode before selecting a source");return}
        val provider=playbackPreferences.providerId
        val prepare={if(provider=="torbox")resolve(source,identity,torbox.accountRevision(),download)else prepareProviderSource(provider,source,identity,providers.accountRevision(provider),download)}
        confirm("Prepare this selected source using ${ProviderHub.SPECS.first{it.id==provider}.label}? A transfer may be created.",prepare)
    }

    private fun mobileAppearance() {
        current={mobileAppearance()};destination="settings";page("Appearance")
        MobileThemePickerRenderer(this).render(body,MobileCameoTheme.from(theme)) { choice->
            getSharedPreferences("cameo_mobile_appearance",MODE_PRIVATE).edit().putString("theme",choice.name).apply()
            theme=choice.foundation;destination="home";backStack.clear();current={home()};shell();home()
            if (resumed) updateMiniPlayer()
            animatePage()
        }
        focusAfterRender(generation)
    }
    private fun applyMobileSystemBars() {
        window.statusBarColor=bg;window.navigationBarColor=bg
        val light=if(MobileCameoTheme.from(theme)==MobileCameoTheme.PEARL)
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
        // The mobile root owns bar padding. Do not let Decor consume it after a display switch.
        if(android.os.Build.VERSION.SDK_INT>=30) {
            window.decorView.systemUiVisibility=light
            window.setDecorFitsSystemWindows(false)
        } else window.decorView.systemUiVisibility=light or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }
    private fun mobilePageInsets(categories: Boolean) {
        if(!mobileMode||!::shellRoot.isInitialized||!::scroller.isInitialized)return
        val mobileTheme = MobileCameoTheme.from(theme)
        val premiere = if (categories) CameoPremiereLayout.forScreen(this, mobileTheme) else null
        // A glass design with no reference layout of its own follows the iOS 27 kit.
        val kit = if (mobileTheme.design.isGlass && CameoPremiereLayout.forScreen(this, mobileTheme) == null)
            CameoPhoneKit.screen(this) else null
        if (kit != null) {
            // The iOS 27 toolbar is clear: the page runs on under it and fades there. Back shows on a page that
            // was reached from another, and Home's picture goes back to being an ordinary view.
            shellRoot.findViewWithTag<View>("mobile:top-fade")?.alpha = 0f
            shellRoot.findViewWithTag<View>("mobile:toolbar-title")?.alpha = 0f
            shellRoot.findViewWithTag<View>("mobile:toolbar-back")?.visibility =
                if (!categories && backStack.isNotEmpty()) View.VISIBLE else View.GONE
            if (!slidingKeepsPicture) (shellRoot.findViewWithTag<View>("mobile:hero-backdrop") as? MobileHeroBackdrop)?.release()
        }
        shellRoot.findViewWithTag<View>("mobile:header")?.apply {
            visibility = View.VISIBLE
            setBackgroundColor(if (kit != null) Color.TRANSPARENT else bg)
            val params = layoutParams as? FrameLayout.LayoutParams
            val top = dp(premiere?.topControls ?: 0)
            if (params != null && params.topMargin != top) {
                params.topMargin = top
                layoutParams = params
            }
            if (kit != null) MobileCameoRenderer.headerPadding(this@MainActivity, mobileTheme, null).let { setPadding(it.left, it.top, it.right, it.bottom) }
            else setPaddingRelative(dp(premiere?.contentInset ?: 12), 0, dp(premiere?.categoryInset ?: 5), 0)
        }
        shellRoot.findViewWithTag<View>("mobile:bottom-nav")?.visibility = View.VISIBLE
        val categoryVisibility = if (categories) View.VISIBLE else View.GONE
        shellRoot.findViewWithTag<View>("mobile:categories")?.visibility = categoryVisibility
        shellRoot.findViewWithTag<View>("mobile:category-divider")?.visibility = categoryVisibility
        val params=scroller.layoutParams as? FrameLayout.LayoutParams?:return
        val top = dp(when {
            !categories -> kit?.contentTop ?: 48
            premiere != null -> premiere.browseContentTop
            kit != null -> kit.contentTop
            mobileTheme.design.isGlass -> 101
            mobileTheme == MobileCameoTheme.SLATE -> 96
            else -> 92
        })
        val clearance = dp(mobileTheme.bottomClearanceDp(this))
        val bottom = if (mobileTheme.design.isGlass) 0 else clearance
        if (mobileTheme.design.isGlass && scroller.paddingBottom != clearance) scroller.setPadding(0, 0, 0, clearance)
        if(params.topMargin!=top || params.bottomMargin!=bottom){
            params.topMargin=top
            params.bottomMargin=bottom
            scroller.layoutParams=params
        }
        updateMiniPlayerPlacement()
    }
    private fun exportDiagnostics() {saveDocument("Cameo-Diagnostics-${BuildConfig.VERSION_NAME}.json","application/json"){uri->
        load(generation,{val report=CameoDiagnostics.report(this);contentResolver.openOutputStream(uri,"w")?.bufferedWriter()?.use{it.write(report)}?:error("The save location is unavailable.")}){toast("Sanitized report saved. Nothing was uploaded.")}
    }}

    private fun localEntryOptions(entry: CameoLibraryEntry) {
        val labels = arrayOf("Play", "Add to playlist", "Save a copy", "Remove from library",
            if (entry.identity == null) "Match to a title" else "Change title match")
        CameoPanels.builder(this, theme).setTitle(entry.name).setItems(labels) { _, index ->
            when (index) {
                0 -> playLibraryEntry(entry)
                1 -> playlistPicker(entry)
                2 -> requestDownload(entry.uri, entry.name, emptyMap())
                3 -> { library.removeLocal(entry.id); libraryPage() }
                4 -> inputSetting("Match a library video", "Movie or show title", entry.media?.title.orEmpty()) { query ->
                    navigate { localTitleMatchPage(entry, query) }
                }
            }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun localTitleMatchPage(entry: CameoLibraryEntry, query: String) {
        current = { localTitleMatchPage(entry, query) }
        val id = page("Match a library video", "Choose the exact title for ${entry.name}.")
        body.addView(button("Search again") {
            inputSetting("Match a library video", "Movie or show title", query) { localTitleMatchPage(entry, it) }
        }, margin(-1, 48, bottom = 10))
        read(id, { catalog.search(query, "movie") + catalog.search(query, "series") }) { items ->
            if (items.isEmpty()) body.addView(text("No catalog titles matched.", 15, muted))
            items.distinctBy { it.type to it.imdbId }.forEach { item ->
                val format = if (item.type == "movie") "Movie" else "TV show"
                body.addView(button(listOf(item.title, item.year, format).filter(String::isNotBlank).joinToString(" · ")) {
                    if (item.type == "movie") confirm("Match this file to ${item.title}?") {
                        finishLocalTitleMatch(entry, item, PlaybackIdentity(item.imdbId, item.type, item.title))
                    } else read(generation, { catalog.details(item) }) { details ->
                        navigate { localEpisodeMatchPage(entry, details) }
                    }
                }, margin(-1, 52, bottom = 8))
            }
        }
    }

    private fun localEpisodeMatchPage(entry: CameoLibraryEntry, item: MediaItemData) {
        current = { localEpisodeMatchPage(entry, item) }
        val id = page(item.title, "Choose the exact episode in ${entry.name}.")
        val seasons = item.episodes.groupBy { it.season }
        if (seasons.isEmpty()) body.addView(text("The catalog has no verified episodes for this title.", 15, muted))
        seasons.toSortedMap().forEach { (season, episodes) ->
            body.addView(button(if (season == 0) "Specials" else "Season $season") {
                CameoPanels.builder(this, theme).setTitle(if (season == 0) "Specials" else "Season $season")
                    .setItems(episodes.map { "E${it.episode} · ${it.title}" }.toTypedArray()) { _, index ->
                        val episode = episodes[index]
                        finishLocalTitleMatch(entry, item, PlaybackIdentity(item.imdbId, item.type, item.title, season, episode.episode))
                    }.setNegativeButton("Cancel", null).show()
            }, margin(-1, 52, bottom = 8))
        }
        focusAfterRender(id)
    }

    private fun finishLocalTitleMatch(file: CameoLibraryEntry, item: MediaItemData, identity: PlaybackIdentity) {
        library.matchLocal(file.id, item, identity)
        libraryAvailabilityCache = null
        toast("Local video matched")
        backStack.clear()
        libraryPage()
        navigate { unifiedLibraryPage() }
    }

    private fun openLocalFiles(playlist: String?=null) {
        // A TV has no Android document picker: Cameo's own picker reads its storage and USB drives.
        if (cameoTv) {
            CameoTvFileBrowser(this, theme, CameoTvFileBrowser.Mode.VIDEOS, "Open Video Files", accepts = CameoTvFileBrowser::isVideo) { uris ->
                if (uris.isNotEmpty()) importSelection(uris, false, playlist)
            }.show()
            return
        }
        pendingPlaylistImport=playlist
        val intent=Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type="video/*";addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) }
        try { startActivityForResult(intent,2101) } catch(_:android.content.ActivityNotFoundException){pendingPlaylistImport=null;toast("No document picker is available. Install a compatible file provider.")}
    }
    private fun openLocalFolder() {
        if (cameoTv) {
            CameoTvFileBrowser(this, theme, CameoTvFileBrowser.Mode.FOLDER, "Import a Folder") { uris ->
                if (uris.isNotEmpty()) importSelection(uris, true, null)
            }.show()
            return
        }
        try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),2102) }
        catch(_:android.content.ActivityNotFoundException){toast("This device has no folder picker. Use Open video files instead.")}
    }
    private fun openStream() { inputSetting("Open stream","HTTPS video address, or HTTP on your local network"," "){address->
        if(MediaAddressPolicy.accepts(address)&&Uri.parse(address).scheme!="content")play(address,"Network stream",null,"stream:"+opaqueId(address))
        else toast("Enter an HTTPS address or a local-network HTTP video address.")
    } }
    @Suppress("DEPRECATION") private fun openIncomingVideos() {
        if (kidsActive) return
        val incoming=intent
        val uris=when(incoming.action){
            Intent.ACTION_VIEW->listOfNotNull(incoming.data)
            Intent.ACTION_SEND->listOfNotNull(incoming.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE->incoming.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else->return
        }
        incoming.action=null;incoming.removeExtra(Intent.EXTRA_STREAM)
        val videos=uris.distinct().filter{it.scheme=="content"&&!it.authority.isNullOrBlank()}.take(2000)
        if(videos.isEmpty()){toast("Choose videos using a document provider.");return}
        CameoPanels.builder(this, theme).setTitle("Add shared videos?")
            .setMessage("Add ${videos.size} selected video${if(videos.size==1)""else"s"} to your Cameo library, then choose what to play. Some providers grant access only for this session.")
            .setPositiveButton("Add to library"){_,_->
                videos.forEach{uri->try{contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)}catch(_:SecurityException){}}
                importSelection(videos,false,null)
            }.setNegativeButton("Cancel",null).show()
    }
    private fun opaqueId(value:String)=java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}

    @Deprecated("Document picker result") override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if (requestCode == VOICE_SEARCH_REQUEST) {
            val heard = if (resultCode == RESULT_OK) data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() else null
            if (!heard.isNullOrBlank()) tvSearchOverlay?.takeIf { it.isShowing }?.dictated(heard) ?: activeTvSearch?.dictated(heard)
            return
        }
        if(requestCode==2103) {val save=pendingSave;pendingSave=null;if(resultCode==RESULT_OK)data?.data?.let { uri->
            val grants=data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            try{when(grants){
                Intent.FLAG_GRANT_READ_URI_PERMISSION->contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION->contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)->contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }}catch(_:SecurityException){/* Some providers offer only a session grant. */}
            if(save!=null)save(uri)else toast("The save request was interrupted. Choose Download or Export again.")
        };return}
        if(requestCode==2104){if(resultCode==RESULT_OK)data?.data?.let(::readNzb);return}
        if(requestCode !in setOf(2101,2102))return
        val playlist=pendingPlaylistImport;pendingPlaylistImport=null
        if(resultCode!=RESULT_OK||data==null)return
        val uris=mutableListOf<Uri>();data.clipData?.let { clips->repeat(clips.itemCount){uris+=clips.getItemAt(it).uri} }?:data.data?.let{uris+=it}
        uris.forEach { uri -> try {contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)}catch(_:SecurityException){ /* A temporary provider grant can still be used in this session. */ } }
        if(uris.isEmpty()){toast("The file provider returned no selection.");return}
        importSelection(uris,requestCode==2102,playlist)
    }

    private fun importSelection(uris:List<Uri>,folder:Boolean,playlist:String?) {
        if(importCancellation!=null){toast("Finish the current import first.");return}
        val cancellation=android.os.CancellationSignal();importCancellation=cancellation
        val progress=CameoPanels.builder(this, theme).setTitle(if(folder)"Scanning folder"else"Importing videos")
            .setMessage("Finding videos. No playback will start.").setNegativeButton("Cancel scan"){_,_->cancellation.cancel()}
            .setOnCancelListener{cancellation.cancel()}.create()
        progress.show()
        worker.execute {
            val result=runCatching {
                val files=if(folder)CameoMediaImporter.videos(this,uris.first(),cancellation){count->runOnUiThread{if(progress.isShowing)progress.setMessage("Found $count videos. No playback will start.")}}
                    else uris.map{cancellation.throwIfCanceled();it to CameoMediaImporter.name(this,it)}
                cancellation.throwIfCanceled()
                val imported=library.addLocalFiles(files.map{it.first.toString() to it.second})
                if(playlist!=null)imported.forEach{library.addToPlaylist(playlist,it)}
                imported.size
            }
            runOnUiThread {
                if(importCancellation===cancellation)importCancellation=null
                if(!isDestroyed) {
                    progress.dismiss()
                    result.onSuccess{count->toast("Imported $count video${if(count==1)""else"s"}${if(count>=2000)" (folder scan limit reached)"else""}")
                        if(playlist==null)libraryPage()else playlistPage(playlist)}
                        .onFailure{if(it is android.os.OperationCanceledException)toast("Import cancelled.")else showError(it as? Exception?:Exception("Import could not finish."))}
                }
            }
        }
    }

    private fun playlistsPage() {
        current={playlistsPage()};page("Playlists","Saved order, exact episodes and files. Importing never starts playback.")
        body.addView(button("Create playlist"){inputSetting("Create playlist","Playlist name",""){name->val id=library.createPlaylist(name);playlistPage(id)}},margin(-1,48,bottom=12))
        library.playlists().forEach {playlist->body.addView(button("${playlist.name} · ${playlist.entries.size} entries"){navigate{playlistPage(playlist.id)}},margin(-1,48,bottom=8))}
    }
    private fun playlistPage(id:String) {
        val playlist=library.playlists().firstOrNull {it.id==id}?:run{playlistsPage();return}
        current={playlistPage(id)};page(playlist.name,"Catalog entries ask for a source. Files use their saved identity.")
        val actions=horizontalRow()
        actions.addView(button("Play in order"){if(playlist.entries.isEmpty())toast("Add entries first")else startPlaylist(playlist,0)},margin(155,48,right=8))
        actions.addView(button("Import videos"){openLocalFiles(id)},margin(155,48,right=8))
        actions.addView(button("Add from library"){val entries=library.local()+library.watchlist();if(entries.isEmpty())toast("Add videos or watchlist titles first")else CameoPanels.builder(this, theme).setTitle("Choose an entry").setItems(entries.map{it.name}.toTypedArray()){_,i->library.addToPlaylist(id,entries[i]);playlistPage(id)}.show()},margin(170,48,right=8))
        actions.addView(button("Rename"){inputSetting("Rename playlist","Name",playlist.name){library.renamePlaylist(id,it);playlistPage(id)}},margin(120,48,right=8))
        actions.addView(button("Delete playlist"){confirm("Delete this playlist? Your video files stay in place."){library.deletePlaylist(id);playlistsPage()}},margin(160,48,right=8))
        playlist.entries.forEachIndexed {index,entry->body.addView(button("${index+1}. ${entry.name}"){
            val labels=mutableListOf("Play from here","Remove entry");if(index>0)labels+="Move up";if(index<playlist.entries.lastIndex)labels+="Move down"
            CameoPanels.builder(this, theme).setTitle(entry.name).setItems(labels.toTypedArray()){_,choice->when(labels[choice]){
                "Play from here"->startPlaylist(playlist,index);"Remove entry"->{library.removeFromPlaylist(id,index);playlistPage(id)}
                "Move up"->{library.moveInPlaylist(id,index,index-1);playlistPage(id)};"Move down"->{library.moveInPlaylist(id,index,index+1);playlistPage(id)}
            }}.show()
        },margin(-1,52,top=10))}
    }
    private fun startPlaylist(playlist:CameoPlaylist,index:Int) {CameoPlaybackQueue.start(playlist.name,playlist.entries,index){entry->Handler(Looper.getMainLooper()).post{if(!isDestroyed)playLibraryEntry(entry)}}}
    private fun playlistPicker(entry:CameoLibraryEntry) {
        val lists=library.playlists();val labels=lists.map{it.name}+"Create a playlist"
        CameoPanels.builder(this, theme).setTitle("Add ${entry.name}").setItems(labels.toTypedArray()){_,index->
            if(index<lists.size){library.addToPlaylist(lists[index].id,entry);toast("Added to ${lists[index].name}")}
            else inputSetting("New playlist","Name",""){name->val id=library.createPlaylist(name);library.addToPlaylist(id,entry);toast("Playlist saved")}
        }.setNegativeButton("Cancel",null).show()
    }
    private fun playLibraryEntry(entry: CameoLibraryEntry) = playLibraryEntry(entry, entry.id)

    private fun playLibraryEntry(entry:CameoLibraryEntry, historyKey: String) {
        when(entry.kind){
            "local","stream"->play(entry.uri,entry.name,entry.identity,historyKey)
            "catalog"->{val identity=entry.identity;if(!resumed)startActivity(Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                if(!identity?.catalogNamespace.isNullOrBlank())navigate{serviceScreens().openSaved(entry)}
                else if(identity!=null&&(identity.type=="movie"||identity.episode>0))navigate{showSources(identity)}else entry.media?.let{navigate{details(it)}}}
            "server"->read(generation,{val connection=desktopServices.connections().firstOrNull{it.id==entry.providerId}?:error("Reconnect this service first.");val file=DesktopMediaEntry(entry.fileId,entry.name,remotePath=entry.folderId,mediaSourceId=entry.remoteSourceId);desktopServices.playback(connection.id,file,expectedRevision=entry.accountRevision)}){playProvider(it,entry.name,entry.identity,historyKey)}
            "provider"->{if(providers.accountRevision(entry.providerId)!=entry.accountRevision){toast("This service account changed. Add the file from its library again.");return}
                read(generation,{val file=providers.files(entry.providerId,entry.folderId,expectedRevision=entry.accountRevision).firstOrNull{it.id==entry.fileId}?:error("This saved file is no longer available.");providers.playback(entry.providerId,file,expectedRevision=entry.accountRevision)}){playback->playProvider(playback,entry.name,entry.identity,historyKey)}}
        }
    }

    private fun editionsPage(item: MediaItemData) {
        if (kidsActive) { kidsHome(); return }
        current = { editionsPage(item) }
        val id = page("Editions and extras", item.title)
        val identity = PlaybackIdentity(item.imdbId, item.type, item.title)
        val editions = CameoEditions(store)
        val saved = editions.list(identity)
        if (saved.isEmpty()) body.addView(text("Link an exact video file to give a cut or bonus feature its own place and resume point.",
            16, muted), margin(-1, -2, bottom = 12))
        body.addView(button("Link a video file") {
            val files = (library.local() + library.playlists().flatMap { it.entries }).distinctBy { it.id }
                .filter { CameoEditions.isLinkable(it) }.filter { file -> saved.none { it.file.id == file.id } }
            if (files.isEmpty()) toast("Import a video or save an exact server file to a playlist first.")
            else CameoPanels.builder(this, theme).setTitle("Choose the exact video file")
                .setItems(files.map { it.name }.toTypedArray()) { _, index ->
                    val file = files[index]
                    val categories = CameoEditionKind.entries
                    CameoPanels.builder(this, theme).setTitle("Edition type")
                        .setItems(categories.map { it.label }.toTypedArray()) { _, selection ->
                            val kind = categories[selection]
                            inputSetting("Name this edition", "Edition name", kind.label) { name ->
                                editions.attach(identity, name, kind, file)
                                editionsPage(item)
                            }
                        }.setNegativeButton("Cancel", null).show()
                }.setNegativeButton("Cancel", null).show()
        }, margin(-1, 54, bottom = 12))
        for (edition in saved) {
            val progress = history.resume(edition.playbackKey).takeIf { it > 0 }?.let { " · Resume at ${it / 60_000} min" }.orEmpty()
            val label = if (edition.name == edition.kind.label) edition.name else "${edition.name} · ${edition.kind.label}"
            body.addView(button(label + progress) {
                CameoPanels.builder(this, theme).setTitle(edition.name)
                    .setItems(arrayOf("Play this edition", "Remove this link")) { _, choice ->
                        if (choice == 0) {
                            val file = edition.file.copy(name = "${item.title} · ${edition.name}",
                                identity = identity.takeIf { edition.kind.isMainCut })
                            playLibraryEntry(file, edition.playbackKey)
                        } else confirm("Remove this link? The original video file stays in place.") {
                            editions.remove(identity, edition.id)
                            editionsPage(item)
                        }
                    }.setNegativeButton("Cancel", null).show()
            }.apply { tag = "edition:${edition.id}" }, margin(-1, 55, bottom = 10))
        }
        focusAfterRender(id)
    }
    private fun requestDownload(address:String,name:String,headers:Map<String,String>) {
        val proposal=DownloadValidation.documentProposal(name,address)
        saveDocument(proposal.first,proposal.second){uri->
            runCatching{CameoDownloads.start(this,address,headers,uri,name)}.onSuccess{navigate{downloadsPage()}}.onFailure{toast(uiErrorMessage(it as? Exception?:Exception("Download failed")))}
        }
    }
    private fun saveDocument(name:String,mime:String,save:(Uri)->Unit) {
        if(pendingSave!=null){toast("Finish the open save dialog first");return}
        if (cameoTv) {
            val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            CameoTvFileBrowser(this, theme, CameoTvFileBrowser.Mode.SAVE, "Save", saveName = safe) { uris -> uris.firstOrNull()?.let(save) }.show()
            return
        }
        pendingSave=save
        try{startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply{type=mime;addCategory(Intent.CATEGORY_OPENABLE);putExtra(Intent.EXTRA_TITLE,name.replace(Regex("[\\\\/:*?\"<>|]"),"_"));addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)},2103)}
        catch(_:android.content.ActivityNotFoundException){pendingSave=null;toast("This device has no save-document provider.")}
    }
    private fun downloadsPage() {
        current={downloadsPage()};page("Downloads","Direct files save to the location you choose. Keep Cameo running until completion.")
        body.addView(button("Refresh progress"){downloadsPage()},margin(-1,48,bottom=12))
        body.addView(button("Import an Easynews NZB"){importNzb()},margin(-1,48,bottom=12))
        val jobs=CameoDownloads.list();if(jobs.isEmpty())body.addView(text("Choose Download on a title or file to save an offline copy.",14,muted))
        CameoDownloads.loadError?.let{body.addView(text(it,14,muted),margin(-1,-2,bottom=10))}
        jobs.forEach {job->
            val progress=if(job.total>0)"${(job.bytes*100/job.total).coerceIn(0,100)}%" else "${job.bytes/1_000_000} MB"
            body.addView(button("${job.name}\n${job.status} · $progress${if(job.message.isNotBlank())"\n${job.message}" else ""}"){
                val video=job.kind=="video"||job.name.substringAfterLast('.',"").lowercase() in setOf("mkv","mp4","m4v","avi","mov","webm","ts","m2ts","mpg","mpeg","wmv","flv","ogv","3gp")
                val labels=when(job.status){"completed"->if(video)arrayOf("Play downloaded file","Add to library","Remove from list")else arrayOf("Remove from list");"downloading","queued"->arrayOf("Cancel download");else->arrayOf("Remove from list")}
                CameoPanels.builder(this, theme).setTitle(job.name).setItems(labels){_,choice->when(labels[choice]){
                    "Play downloaded file"->play(job.destination,job.name,null,"download:${job.id}")
                    "Add to library"->{library.addLocal(job.destination,job.name);toast("Added to library")}
                    "Cancel download"->{CameoDownloads.cancel(job.id);downloadsPage()}
                    else->{CameoDownloads.forget(job.id);downloadsPage()}
                }}.show()
            },margin(-1,-2,bottom=10))
        }
    }

    private fun readNzb(uri: Uri) {
        load(generation,{CameoNzb.parse(this,uri)}){files->
            if(files.isEmpty())toast("This NZB contains no supported files")else CameoPanels.builder(this, theme).setTitle("Choose the exact NZB file")
                .setItems(files.map{"${it.name} · ${it.estimatedBytes/1_000_000} MB"}.toTypedArray()){_,index->saveNzb(files[index])}.setNegativeButton("Cancel",null).show()
        }
    }

    private fun importNzb() {
        if(!providers.connected("easynews")){toast("Connect your own Easynews account first");navigate{providerSettings("easynews")};return}
        if (cameoTv) {
            CameoTvFileBrowser(this, theme, CameoTvFileBrowser.Mode.FILE, "Import an NZB", accepts = { it.extension.equals("nzb", true) }) { uris ->
                uris.firstOrNull()?.let(::readNzb)
            }.show()
            return
        }
        try{startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{type="*/*";addCategory(Intent.CATEGORY_OPENABLE)},2104)}
        catch(_:android.content.ActivityNotFoundException){toast("This device has no document picker.")}
    }
    private fun addQualityFilter(choices: TvChoiceList, sources: List<SourceItem>, state: SourcePickerState,
        service: View, offerFilter: Boolean = true) {
        val rows = (0 until choices.childCount).map(choices::getChildAt)
        val options = if (offerFilter) CameoSourceQuality.options(sources) else emptyList()
        if (options.size <= 1) {
            service.nextFocusDownId = rows.firstOrNull()?.id ?: View.NO_ID
            rows.firstOrNull()?.nextFocusUpId = service.id
            return
        }
        val labels = listOf("All sources") + options
        val qualities = sources.map(CameoSourceQuality::label)
        var selection = state.quality?.takeIf(options::contains)
        val picker = playbackChoiceControl("Quality") {}.apply {
            id = View.generateViewId()
            tag = "playback:source-quality"
            nextFocusUpId = service.id
        }
        service.nextFocusDownId = picker.id
        body.addView(picker, body.indexOfChild(choices), margin(-1, playbackChoiceHeight(48), bottom = 10))
        fun applySelection(): View? {
            picker.text = "Quality · ${selection ?: labels.first()}"
            picker.contentDescription = picker.text
            rows.forEachIndexed { index, row ->
                row.visibility = if (selection == null || selection == qualities.getOrNull(index)) View.VISIBLE else View.GONE
            }
            val visible = rows.filter { it.visibility == View.VISIBLE }
            picker.nextFocusDownId = visible.firstOrNull()?.id ?: View.NO_ID
            visible.forEachIndexed { index, row ->
                row.nextFocusUpId = visible.getOrNull(index - 1)?.id ?: picker.id
                row.nextFocusDownId = visible.getOrNull(index + 1)?.id ?: View.NO_ID
            }
            return visible.firstOrNull()
        }
        // Initial visibility must be ready before the page restores row focus and scroll.
        applySelection()
        picker.setOnClickListener {
            val selected = selection?.let(labels::indexOf) ?: 0
            choiceDialog("Choose quality", labels, selected = selected) { index ->
                selection = labels[index].takeIf { index != 0 }
                state.quality = selection
                val first = applySelection()
                if (!mobileMode) first?.requestFocus()
            }.show()
        }
    }
    private fun providerProfiles(providerId:String) {
        current={providerProfiles(providerId)}
        val spec=ProviderHub.SPECS.first{it.id==providerId};page("${spec.label} accounts","Saved accounts stay separate. Choose which account this playback service uses.")
        body.addView(button("Add another account"){
            inputSetting("Account name","A name for this account",""){label->
                fun credential(username:String){inputSetting(spec.credentialLabel,"Enter your own ${spec.credentialLabel}","",secret=true,trimInput=providerId!="easynews"){token->
                    load(generation,{providers.connect(providerId,token,username,profileLabel=label)}){updateBadge();providerProfiles(providerId)}
                }}
                if(providerId=="easynews")inputSetting("Easynews username","Your username",""){credential(it)}else credential("")
            }
        },margin(-1,48,bottom=12))
        providers.accounts(providerId).forEach{account->body.addView(button("${account.label}${if(account.active)" · Active" else ""}"){
            CameoPanels.builder(this, theme).setTitle(account.label).setItems(arrayOf("Use this account","Remove saved account")){_,choice->
                if(choice==0)load(generation,{providers.selectAccount(providerId,account.id)}){updateBadge();providerProfiles(providerId)}
                else confirm("Remove ${account.label} from this device?"){load(generation,{providers.removeAccount(providerId,account.id)}){updateBadge();providerProfiles(providerId)}}
            }.setNegativeButton("Cancel",null).show()
        },margin(-1,48,bottom=8))}
    }
    private fun reportingQueue() {
        current={reportingQueue()};page("Playback reporting","Review saved progress updates. Retries respect service cooldowns and the connected account.");tvSettingsPage(CameoTvSettingsStage.Glyph.SYNC)
        body.addView(button("Retry pending updates"){retrySync();AdditionalTracking.retry(this);toast("Pending updates scheduled for retry");reportingQueue()},margin(-1,48,bottom=10))
        val traktEntries=history.pending();section("Trakt · ${traktEntries.size} pending")
        traktEntries.forEach{entry->body.addView(button("${entry.identity.title}${if(entry.identity.episode>0)" · S${entry.identity.season} E${entry.identity.episode}" else ""} · ${entry.percent.toInt()}%"){
            confirm("Discard this pending Trakt update? Your local viewing progress stays saved."){load(generation,{history.acknowledge(entry.identity,entry.revision)}){reportingQueue()}}
        },margin(-1,48,bottom=8))}
        read(generation,{AdditionalTracking.pending(this)}){entries->
            section("MDBList and Simkl · ${entries.size} pending")
            entries.forEach{entry->body.addView(button("${entry.provider} · ${entry.title}${if(entry.episode>0)" · S${entry.season} E${entry.episode}" else ""}\n${entry.action} · ${entry.attempts} attempts"){
                confirm("Discard this selected ${entry.provider} update?"){load(generation,{AdditionalTracking.discard(this,entry.provider,entry.revision)}){removed->toast(if(removed)"Pending update discarded" else "This update already changed or finished");reportingQueue()}}
            },margin(-1,-2,bottom=8))}
        }
    }
    private fun watchedActions(identity:PlaybackIdentity) {
        if (!originalViewingProfile) return
        val choices=mutableListOf<Pair<String,()->Unit>>()
        listOf("Trakt" to trakt.connected(),"MDBList" to mdblist.connected(),"Simkl" to simkl.connected()).filter{it.second}.forEach{(service,_)->
            listOf(true,false).forEach{watched->val label="$service · Mark ${if(watched)"watched" else "unwatched"}"
                choices+=label to {confirm("$label for ${identity.title}${if(identity.episode>0)" S${identity.season} E${identity.episode}" else ""}?"){
                    load(generation,{when(service){"Trakt"->trakt.setWatched(identity,watched);"MDBList"->mdblist.setWatched(identity,watched);else->simkl.setWatched(identity,watched)}}){toast("$service history updated")}
                }}
            }
        }
        if(choices.isEmpty()){toast("Connect a tracking service first");return}
        CameoPanels.builder(this, theme).setTitle("Watched status").setItems(choices.map{it.first}.toTypedArray()){_,index->choices[index].second()}.setNegativeButton("Cancel",null).show()
    }
    private fun offerAddonSubtitle(imported:ImportedSubtitle,language:String) {
        CameoPanels.builder(this, theme).setTitle(imported.displayName).setItems(arrayOf("Attach to current video","Save subtitle")){_,choice->
            if(choice==0){
                if(imported.requiresVlc&&InAppPlaybackSession.currentPlayer !is LibVlcPlayer){toast("This subtitle format needs VLC. Select VLC for this video.");return@setItems}
                if(InAppPlaybackSession.loadSubtitle(imported.uri,imported.displayName,language,imported.mimeType))toast("Subtitle attached")else toast("Start a compatible video first")
            }else saveDocument(imported.displayName,"text/plain"){target->load(generation,{
                contentResolver.openOutputStream(target,"w")?.use{out->contentResolver.openInputStream(imported.uri)?.use{it.copyTo(out)}?:error("Subtitle unavailable.")}?:error("Save location unavailable.")
            }){toast("Subtitle saved")}}
        }.setNegativeButton("Cancel",null).show()
    }
    private fun saveNzb(file:NzbFile) {
        confirm("Download ${file.name} using your Easynews NNTP account? RAR extraction and PAR2 repair are not included."){
            saveDocument(file.name,"application/octet-stream"){destination->
                val username=store.get("easynews.username");val password=store.get("easynews.token")
                CameoDownloads.startCustom(this,file.name,destination,file.estimatedBytes){cancel,progress->CameoNzb.download(this,file,username,password,destination,cancel,progress)}
                navigate{downloadsPage()}
            }
        }
    }
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun text(value: String, size: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value; setTextSize(if(mobileMode)TypedValue.COMPLEX_UNIT_SP else TypedValue.COMPLEX_UNIT_PX, if(mobileMode)size.toFloat()else CameoTvTextStyle.size(dp(size).toFloat())); setTextColor(color)
        typeface = if (theme.isConcept) ConceptUi(this@MainActivity, theme).font(if (bold) 650 else 400)
            else Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
        includeFontPadding = false
        // On the phone every text stands on the iOS 27 kit's type scale: its size, line height and tracking.
        if (phoneKitScreen() != null) CameoPhoneKit.apply(this, CameoPhoneKit.nearest(size.toFloat()), emphasized = bold)
    }
    private fun button(label: String, action: () -> Unit): TextView = text(label, 13, ink, true).apply {
        if(mobileMode)minHeight=dp(48)
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true; isFocusableInTouchMode = !mobileMode; isClickable = true; contentDescription = label; tag = "action:$label"
        if (cameoTv) {
            val controls = CameoTvControlStyle(ConceptUi(this@MainActivity, theme), activePalette)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(15).toFloat())
            setPaddingRelative(dp(16), dp(5), dp(16), dp(5))
            defaultFocusHighlightEnabled = false
            background = if (tvSettingsStage) CameoTvSettingsStage.rowSurface(ConceptUi(this@MainActivity, theme)) else controls.buttonSurface(14)
            setTextColor(controls.labelColors(ink))
            if (tvSettingsStage) {
                // A row of the kit's list: Medium 25 white at 50% added to the screen, black on the lit plate.
                val ui = ConceptUi(this@MainActivity, theme)
                CameoTvKitList.type(ui, this, CameoTvKitList.LABEL, CameoTvKitList.LINE)
                minHeight = CameoTvKitList.pt(ui, CameoTvKitList.PLATE)
                setPaddingRelative(CameoTvKitList.pt(ui, CameoTvKitList.SECTION_X - CameoTvKitList.INSET), 0,
                    CameoTvKitList.pt(ui, CameoTvKitList.END), 0)
                setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
                    intArrayOf(CameoTvKit.INK, CameoTvKit.TEXT_SECONDARY)))
                if (android.os.Build.VERSION.SDK_INT >= 29) paint.blendMode = android.graphics.BlendMode.PLUS
            }
            setOnFocusChangeListener { view, focused ->
                // A settings row is a row of the kit's list: its plate lights without growing.
                if (tvSettingsStage) {
                    if (android.os.Build.VERSION.SDK_INT >= 29) {
                        (view as TextView).paint.blendMode = if (focused) null else android.graphics.BlendMode.PLUS
                        view.invalidate()
                    }
                    return@setOnFocusChangeListener
                }
                // A button at the page's left edge grows away from it: the page cuts whatever passes its side.
                if (view.left <= dp(2)) { view.pivotX = 0f; view.pivotY = view.height / 2f }
                controls.moveFocus(view, focused)
            }
            ellipsize = TextUtils.TruncateAt.END
            maxLines = if ('\n' in label) 2 else 1
            setAutoSizeTextTypeUniformWithConfiguration(
                dp(12), dp(15), dp(1).coerceAtLeast(1), TypedValue.COMPLEX_UNIT_PX,
            )
        } else if (phoneKitScreen() != null) {
            // The kit's large bordered button: a capsule 50 points tall on the tertiary fill, its label in Body
            // in the tint, 20 points in from its ends.
            CameoPhoneKit.apply(this, CameoPhoneKit.BODY)
            setTextColor(accent)
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            minHeight = dp(CameoPhoneKit.BUTTON_LARGE)
            setPadding(dp(20), dp(4), dp(20), dp(4))
            background = CameoPhoneKit.pressable(
                CameoPhoneKit.rounded(this@MainActivity, CameoPhoneKit.FILL_TERTIARY, CameoPhoneKit.BUTTON_LARGE / 2),
                CameoPhoneKit.rounded(this@MainActivity, Color.WHITE, CameoPhoneKit.BUTTON_LARGE / 2))
            setOnFocusChangeListener { view, focus ->
                view.foreground = if (focus) FocusRingDrawable(accent, dp(CameoPhoneKit.BUTTON_LARGE / 2).toFloat(), true, dp(1).toFloat()) else null
            }
        } else {
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = rounded(panel, 7)
            setOnFocusChangeListener { view, focus ->
                view.background = rounded(if (focus) accent else panel, 7)
                view.foreground = if (focus) FocusRingDrawable(accent, dp(7).toFloat(), true, dp(1).toFloat()) else null
                setTextColor(if (focus) activePalette.buttonText else ink)
            }
        }
        setOnClickListener { try { action() } catch (error: Exception) { showActionFailure(error) } }
    }
    private fun showActionFailure(error: Exception) {
        CameoPanels.builder(this, theme).setTitle("Cameo").setMessage(uiErrorMessage(error)).setPositiveButton("Close", null).show()
    }
    private fun primaryButton(label: String, action: () -> Unit): TextView = text(label, 15, activePalette.buttonText, true).apply {
        tag = "primary:$label"
        gravity = Gravity.CENTER; isFocusable = true; isFocusableInTouchMode = !mobileMode; isClickable = true
        if (cameoTv) {
            // The one tvOS focus look: lit white surface and the shared lift.
            val controls = CameoTvControlStyle(ConceptUi(this@MainActivity, theme), activePalette)
            defaultFocusHighlightEnabled = false
            background = controls.buttonSurface(14, prominent = true)
            setTextColor(controls.labelColors(ink))
            setOnFocusChangeListener { view, focused -> controls.moveFocus(view, focused) }
            setOnClickListener { action() }
            return@apply
        }
        background = rounded(activePalette.primaryButton, if (theme == ThemeSpec.EDITORIAL || theme == ThemeSpec.NEON) 23 else 6)
        if (phoneKitScreen() != null) {
            // The kit's large prominent button: a capsule 50 points tall on the tint, its label in Body.
            CameoPhoneKit.apply(this, CameoPhoneKit.BODY, weight = 500)
            minHeight = dp(CameoPhoneKit.BUTTON_LARGE)
            setPadding(dp(20), 0, dp(20), 0)
            background = CameoPhoneKit.pressable(CameoPhoneKit.rounded(this@MainActivity, activePalette.primaryButton, 25),
                CameoPhoneKit.rounded(this@MainActivity, Color.WHITE, 25))
        }
        setOnFocusChangeListener { view, focused ->
            view.foreground = if (focused) FocusRingDrawable(if (theme == ThemeSpec.NEON) activePalette.secondaryAccent else accent,
                dp(if (theme == ThemeSpec.EDITORIAL || theme == ThemeSpec.NEON) 23 else 6).toFloat(), true, dp(1).toFloat()) else null
        }
        setOnClickListener { action() }
    }
    private fun rounded(color: Int, radius: Int, stroke: Int = Color.TRANSPARENT) = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE; setColor(color); cornerRadius = dp(radius).toFloat(); if (stroke != Color.TRANSPARENT) setStroke(dp(2), stroke) }
    private fun withAlpha(color: Int, alpha: Int) = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    private fun margin(width: Int, height: Int, top: Int = 0, bottom: Int = 0, right: Int = 0) = LinearLayout.LayoutParams(if (width < 0) width else dp(width), if (height < 0) height else dp(height)).apply { setMargins(0, dp(top), dp(right), dp(bottom)) }
    private fun dp(value: Int) = (value * if(mobileMode)resources.displayMetrics.density else resources.displayMetrics.widthPixels/960f).roundToInt()
    private fun toast(message: String) {
        if (cameoTv) CameoTvNotices.show(this, message, long = true)
        else Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }
    private fun confirm(message: String, action: () -> Unit) { CameoPanels.builder(this, theme).setMessage(message).setPositiveButton("Continue") { _, _ -> action() }.setNegativeButton("Cancel", null).show() }
}

/** startActivityForResult code for the TV voice input used by Search. */
private const val VOICE_SEARCH_REQUEST = 2207

/** Width (logical pixels) of a tvOS episode card on a title page. */
private const val EPISODE_CARD_WIDTH = 232
