package com.project.lol.ui

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import coil.imageLoader
import coil.request.ImageRequest
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.project.lol.SpotiPlayApp
import com.project.lol.engine.SpotifyEngine
import com.project.lol.service.PlaybackService
import com.project.lol.ui.theme.SpotiPlayTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.StorageController

class MainActivity : ComponentActivity() {

    private var playbackService: PlaybackService? = null
    private var serviceBound   = false
    private var lastArtUrl = ""
    private var metadataTrack: Pair<String, String>? = null
    private var artworkGeneration = 0L
    private var switchingAccount by mutableStateOf(false)
    private var switchError by mutableStateOf(false)
    private var geckoViewRef: GeckoView? = null
    private var canGoBackState = false

    // Active Gecko C++ MediaSession is stored in SpotifyEngine.geckoMediaSession
    private var popupSessionState = mutableStateOf<GeckoSession?>(null)
    private var forceClassicWeb = mutableStateOf(false)
    private var hasSavedSession = mutableStateOf(false)
    private var fullPlayerOpenState = mutableStateOf(false)
    private val nativeBackStack = mutableStateListOf<AppRoute>(AppRoute.Home)

    // isInitialLoading is true ONLY on a cold start when the user has NOT logged in yet.
    // Returning users go straight to Native Home (cached) with zero splash delay.
    private var isInitialLoading = mutableStateOf(false)
    private var hasEverLoaded   = SpotiPlayApp.mainSession != null

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? PlaybackService.PlaybackBinder ?: return
            playbackService = binder.getService().apply {
                // PRIMARY: route via SpotifyEngine (GeckoMediaSession <16ms, WebExtension fallback)
                onMediaAction = { action ->
                    when (action) {
                        "PLAY"       -> SpotifyEngine.play()
                        "PAUSE"      -> SpotifyEngine.pause()
                        "PLAY_PAUSE" -> SpotifyEngine.togglePlayPause()
                        "NEXT"       -> SpotifyEngine.next()
                        "PREVIOUS"   -> SpotifyEngine.previous()
                        else -> sendToExtension(JSONObject().apply {
                            put("type",   "control")
                            put("action", action)
                        })
                    }
                }
                onSeekAction = { positionMs ->
                    SpotifyEngine.seekTo(positionMs)
                }
            }
            serviceBound = true
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            playbackService  = null
            serviceBound     = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("spotiplay_prefs", Context.MODE_PRIVATE)
        val loggedInSaved = prefs.getBoolean("has_logged_in", false)
        hasSavedSession.value = loggedInSaved
        if (loggedInSaved) {
            SpotifyEngine.restoreCachedSession(this)
        }
        // Returning users go straight to Native Home (cached) without waiting on splash
        isInitialLoading.value = !loggedInSaved && SpotiPlayApp.mainSession == null

        SpotiPlayApp.messageListener       = { message -> handleExtensionMessage(message) }
        SpotiPlayApp.portConnectedListener = {
            pushSavedSettingsToExtension()
            SpotifyEngine.triggerClickPlayIfPending()
        }

        if (prefs.getBoolean("switch_account_pending", false)) {
            switchAccount()
        } else {
            initMainGeckoSession(loggedInSaved)
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val popup = popupSessionState.value
                if (popup != null) {
                    popup.close()
                    popupSessionState.value = null
                    return
                }
                val isNativeActive = !forceClassicWeb.value &&
                    (hasSavedSession.value || (SpotifyEngine.authState.value.isLoggedIn && SpotifyEngine.authState.value.hasValidTokens)) &&
                    !SpotifyEngine.authState.value.requiresLoginUi
                if (isNativeActive) {
                    if (fullPlayerOpenState.value) {
                        fullPlayerOpenState.value = false
                        return
                    }
                    if (nativeBackStack.size > 1) {
                        nativeBackStack.removeAt(nativeBackStack.lastIndex)
                        return
                    }
                    moveTaskToBack(true)
                    return
                }
                if (canGoBackState) {
                    SpotiPlayApp.mainSession?.goBack()
                } else {
                    moveTaskToBack(true)
                }
            }
        })

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        bindService(
            Intent(this, PlaybackService::class.java),
            serviceConnection,
            Context.BIND_AUTO_CREATE
        )

        setContent {
            SpotiPlayTheme {
                Scaffold(
                    modifier       = Modifier.fillMaxSize(),
                    containerColor = Color.Black
                ) { innerPadding ->
                    Box(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
                        SpotifyGeckoScreen()
                    }
                }
            }
        }
    }

    private companion object {
        const val LOGIN_URL = "https://accounts.spotify.com/en/login?continue=https%3A%2F%2Fopen.spotify.com%2F"
        const val HOME_URL  = "https://open.spotify.com/"
    }

    private fun initMainGeckoSession(hasLoggedInBefore: Boolean) {
        val runtime = SpotiPlayApp.getOrCreateRuntime(this) ?: return
        val existing = SpotiPlayApp.mainSession
        if (existing != null) {
            // Re-attach session delegates to the current Activity if recreated
            attachSessionDelegates(existing, runtime)
            return
        }

        // FIX 1: VIEWPORT_MODE_MOBILE + MOBILE UA mode so GeckoView renders at the
        // device's true pixel width (1:1) — no 980px desktop layout zoom.
        // The desktop Firefox User-Agent is set at the HTTP header level via
        // userAgentOverride so Spotify grants free-tier on-demand playback, while
        // the viewport stays at the phone's native width.
        val sessionSettings = GeckoSessionSettings.Builder()
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
            .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
            .userAgentOverride(
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:130.0) Gecko/20100101 Firefox/130.0"
            )
            .usePrivateMode(false)
            .suspendMediaWhenInactive(false)
            .allowJavascript(true)
            .build()

        val session = GeckoSession(sessionSettings)
        attachSessionDelegates(session, runtime)
        session.open(runtime)
        session.setActive(true)
        SpotiPlayApp.mainSession = session

        val initialTarget = if (hasLoggedInBefore) HOME_URL else LOGIN_URL
        val ext = SpotiPlayApp.builtInExtension
        if (ext != null) {
            session.webExtensionController.setMessageDelegate(
                ext, SpotiPlayApp.sharedMessageDelegate, "com.project.lol"
            )
            session.loadUri(SpotifyEngine.pendingAutoPlayUrl ?: initialTarget)
        } else {
            // Defer initial navigation until WebExtension delegate binds (~50-150ms) so early tokens/hashes aren't missed
            SpotiPlayApp.extensionReadyListener = { readyExt ->
                runOnUiThread {
                    session.webExtensionController.setMessageDelegate(
                        readyExt, SpotiPlayApp.sharedMessageDelegate, "com.project.lol"
                    )
                    session.loadUri(SpotifyEngine.pendingAutoPlayUrl ?: initialTarget)
                }
            }
        }
    }

    private fun attachSessionDelegates(session: GeckoSession, runtime: org.mozilla.geckoview.GeckoRuntime) {
        session.apply {

            permissionDelegate = object : GeckoSession.PermissionDelegate {
                override fun onContentPermissionRequest(
                    session: GeckoSession,
                    perm: GeckoSession.PermissionDelegate.ContentPermission
                ): GeckoResult<Int> {
                    return when (perm.permission) {
                        GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS,
                        GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE,
                        GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE ->
                            GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW)
                        else ->
                            GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
                    }
                }
            }

            progressDelegate = object : GeckoSession.ProgressDelegate {
                override fun onPageStop(session: GeckoSession, success: Boolean) {
                    if (!hasEverLoaded) {
                        hasEverLoaded = true
                        isInitialLoading.value = false
                    }
                    SpotifyEngine.markEngineReady(true)
                    pushSavedSettingsToExtension()
                    SpotifyEngine.triggerClickPlayIfPending()
                }
            }

            contentDelegate = object : GeckoSession.ContentDelegate {
                override fun onFirstContentfulPaint(session: GeckoSession) {
                    // FIX 3: dismiss splash on first paint (fastest possible signal)
                    if (!hasEverLoaded) {
                        hasEverLoaded = true
                        isInitialLoading.value = false
                    }
                    SpotifyEngine.markEngineReady(true)
                    SpotifyEngine.triggerClickPlayIfPending()
                }

                override fun onCrash(session: GeckoSession) {
                    Log.w("SpotiPlay", "Content process crashed — recovering")
                    SpotifyEngine.geckoMediaSession = null
                    SpotifyEngine.markEngineReady(false)
                    val rt = SpotiPlayApp.getOrCreateRuntime(this@MainActivity)
                    if (rt != null) { session.open(rt); session.loadUri("https://open.spotify.com") }
                }

                override fun onKill(session: GeckoSession) {
                    Log.w("SpotiPlay", "Content process killed — recovering")
                    SpotifyEngine.geckoMediaSession = null
                    SpotifyEngine.markEngineReady(false)
                    val rt = SpotiPlayApp.getOrCreateRuntime(this@MainActivity)
                    if (rt != null) { session.open(rt); session.loadUri("https://open.spotify.com") }
                }
            }

            // FIX 2: GeckoMediaSession.Delegate — captures playback events directly
            // from Gecko's C++ media engine. This is the fastest possible path for
            // lock-screen metadata and state updates (no JS polling round-trip).
            setMediaSessionDelegate(object : MediaSession.Delegate {

                override fun onActivated(session: GeckoSession, mediaSession: MediaSession) {
                    Log.d("SpotiPlay", "GeckoMediaSession activated")
                    SpotifyEngine.geckoMediaSession = mediaSession
                }

                override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) {
                    Log.d("SpotiPlay", "GeckoMediaSession deactivated")
                    if (SpotifyEngine.geckoMediaSession == mediaSession) {
                        SpotifyEngine.geckoMediaSession = null
                    }
                }

                override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
                    SpotifyEngine.onGeckoPlayState(true)
                    ContextCompat.startForegroundService(
                        this@MainActivity, Intent(this@MainActivity, PlaybackService::class.java)
                    )
                    playbackService?.updatePlaybackState(true)
                }

                override fun onPause(session: GeckoSession, mediaSession: MediaSession) {
                    SpotifyEngine.onGeckoPlayState(false)
                    playbackService?.updatePlaybackState(false)
                }

                override fun onMetadata(
                    session: GeckoSession,
                    mediaSession: MediaSession,
                    meta: MediaSession.Metadata
                ) {
                    val title  = meta.title  ?: return
                    val artist = meta.artist ?: ""
                    SpotifyEngine.onGeckoMetadata(title, artist)
                    val generation = publishTrack(title, artist)
                    meta.artwork?.getBitmap(512)?.accept(
                        { bmp -> runOnUiThread {
                            if (generation == artworkGeneration && !isDestroyed && bmp != null) {
                                playbackService?.updateMetadata(title, artist, bmp)
                            }
                        } },
                        { Log.d("SpotiPlay", "Gecko artwork unavailable") }
                    )
                }

                override fun onPositionState(
                    session: GeckoSession,
                    mediaSession: MediaSession,
                    state: MediaSession.PositionState
                ) {
                    val positionMs = (state.position * 1000.0).toLong().coerceAtLeast(0L)
                    val durationMs = (state.duration * 1000.0).toLong().coerceAtLeast(0L)
                    SpotifyEngine.onGeckoPosition(positionMs, durationMs)
                    // Update the seek bar in the notification / lock screen
                    playbackService?.updatePositionState(positionMs, durationMs)
                }
            })

            navigationDelegate = object : GeckoSession.NavigationDelegate {
                override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                    canGoBackState = canGoBack
                }

                override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession> {
                    val child = GeckoSession(session.settings).apply {
                        contentDelegate = object : GeckoSession.ContentDelegate {
                            override fun onCloseRequest(closedSession: GeckoSession) {
                                closedSession.close()
                                if (popupSessionState.value == closedSession)
                                    popupSessionState.value = null
                            }
                        }
                    }
                    popupSessionState.value = child
                    return GeckoResult.fromValue(child)
                }
            }
        }
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────────
    // Detach GeckoView's surface onStop() and re-attach onStart() WITHOUT calling
    // mainSession.setActive(false). Audio keeps playing in background while
    // GeckoView cleanly releases/rebinds the Android SurfaceView on resume.

    override fun onStart() {
        super.onStart()
        SpotiPlayApp.mainSession?.let { session ->
            geckoViewRef?.let { view ->
                if (view.session != session) {
                    view.setSession(session)
                }
            }
            session.setActive(true)
        }
    }

    override fun onResume() {
        super.onResume()
        SpotiPlayApp.mainSession?.setActive(true)
        // Re-push settings so the extension has them after returning from background.
        // isInitialLoading is NOT reset here — page is already loaded.
        pushSavedSettingsToExtension()
    }

    override fun onStop() {
        super.onStop()
        // Release ONLY the view's Surface binding (not session.setActive(false))
        // so background audio continues and reopening from Recents never black-screens.
        geckoViewRef?.releaseSession()
    }

    // ─────────────────────────────────────────────────────────────────────────

    private fun publishTrack(title: String, artist: String, durationMs: Long = 0L): Long {
        val track = title to artist
        if (track != metadataTrack) {
            artworkGeneration++
            metadataTrack = track
            lastArtUrl = ""
        }
        playbackService?.updateMetadata(title, artist, null, durationMs)
        return artworkGeneration
    }

    private fun handleExtensionMessage(message: Any) {
        if (switchingAccount || switchError || isDestroyed) return
        val json = when (message) {
            is JSONObject -> message
            is String     -> runCatching { JSONObject(message) }.getOrNull()
            else          -> runCatching { JSONObject(message.toString()) }.getOrNull()
        } ?: return

        val msgType = json.optString("type")

        SpotifyEngine.onExtensionMessage(json)
        if (msgType == "user-profile" || msgType == "auth-tokens") {
            SpotifyEngine.persistProfileAndTokens(this)
        }

        if (msgType == "playback-update") {
            val title      = json.optString("title")
            val artist     = json.optString("artist")
            val artUrl     = json.optString("albumArt")
            val isPlaying  = json.optBoolean("isPlaying", false)
            val positionMs = json.optLong("positionMs", 0L)
            val durationMs = json.optLong("durationMs", 0L)

            if (isPlaying && playbackService?.isCurrentlyPlaying() != true) {
                ContextCompat.startForegroundService(
                    this, Intent(this, PlaybackService::class.java)
                )
            }

            // Extension message is a secondary/fallback data path.
            // GeckoMediaSession.Delegate handles the primary path above.
            // Still update if GeckoMediaSession hasn't populated metadata yet.
            playbackService?.updatePlaybackState(isPlaying, positionMs)

            val generation = publishTrack(title, artist, durationMs)
            if (artUrl.isNotBlank() && artUrl != lastArtUrl) {
                lastArtUrl = artUrl
                lifecycleScope.launch {
                    val bmp = runCatching {
                        val req = ImageRequest.Builder(this@MainActivity)
                            .data(artUrl)
                            .allowHardware(false)
                            .build()
                        val res = imageLoader.execute(req)
                        (res.drawable as? BitmapDrawable)?.bitmap
                    }.getOrNull()
                    if (generation == artworkGeneration && lastArtUrl == artUrl && bmp != null) {
                        playbackService?.updateMetadata(title, artist, bmp, durationMs)
                    }
                }
            }
        }
    }

    private fun switchAccount() {
        if (switchingAccount) return
        switchError = false
        switchingAccount = true
        val prefs = getSharedPreferences("spotiplay_prefs", MODE_PRIVATE)
        prefs.edit().putBoolean("switch_account_pending", true).apply()
        artworkGeneration++
        metadataTrack = null
        lastArtUrl = ""
        sendToExtension(JSONObject().put("type", "clear-account"))
        geckoViewRef?.releaseSession()
        popupSessionState.value?.close()
        popupSessionState.value = null
        SpotiPlayApp.extensionReadyListener = null
        SpotiPlayApp.mainSession?.close()
        SpotiPlayApp.mainSession = null
        SpotifyEngine.geckoMediaSession = null
        SpotifyEngine.clearSessionCache(this)
        com.project.lol.data.SpotifyRepository.clearAllCache(this)
        hasSavedSession.value = false
        forceClassicWeb.value = false
        nativeBackStack.clear()
        nativeBackStack.add(AppRoute.Home)
        fullPlayerOpenState.value = false
        playbackService?.resetPlayback()
        stopService(Intent(this, PlaybackService::class.java))

        val clear = SpotiPlayApp.getOrCreateRuntime(this)?.storageController
            ?.clearData(StorageController.ClearFlags.ALL)
        if (clear == null) {
            switchingAccount = false
            switchError = true
            return
        }
        clear.accept({
            runOnUiThread {
                if (!isDestroyed) {
                    prefs.edit().remove("switch_account_pending").apply()
                    switchingAccount = false
                    initMainGeckoSession(false)
                    SpotiPlayApp.mainSession?.let { geckoViewRef?.setSession(it) }
                }
            }
        }, {
            runOnUiThread {
                if (!isDestroyed) {
                    switchingAccount = false
                    switchError = true
                }
            }
        })
    }

    private fun pushSavedSettingsToExtension() {
        val prefs      = getSharedPreferences("spotiplay_prefs", Context.MODE_PRIVATE)
        val filterMode = prefs.getString("filter_mode", "strict") ?: "strict"
        val layoutMode = prefs.getString("layout_mode", "mobile") ?: "mobile"
        val zoom       = prefs.getString("zoom_scale",  "0.56")   ?: "0.56"
        sendToExtension(JSONObject().apply {
            put("type",       "settings")
            put("filterMode", filterMode)
            put("layoutMode", layoutMode)
            put("zoom",       zoom)
        })
    }

    private fun sendToExtension(payload: JSONObject) {
        runCatching { SpotiPlayApp.activePort?.postMessage(payload) }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun SpotifyGeckoScreen() {
        val context = LocalContext.current
        val prefs   = remember { context.getSharedPreferences("spotiplay_prefs", Context.MODE_PRIVATE) }

        val activePopup by popupSessionState
        val loading     by isInitialLoading
        val authState   by SpotifyEngine.authState.collectAsState()
        val engineReady by SpotifyEngine.isEngineReady.collectAsState()
        val classicWeb  by forceClassicWeb
        val savedSession by hasSavedSession
        var showSettingsSheet by remember { mutableStateOf(false) }
        var filterMode by remember { mutableStateOf(prefs.getString("filter_mode", "strict") ?: "strict") }

        // Persist login once Spotify redirects from Login -> open.spotify.com with valid tokens
        LaunchedEffect(authState.isLoggedIn, authState.hasValidTokens, authState.requiresLoginUi) {
            if (authState.isLoggedIn && authState.hasValidTokens && !authState.requiresLoginUi) {
                if (!hasSavedSession.value) {
                    hasSavedSession.value = true
                    prefs.edit().putBoolean("has_logged_in", true).apply()
                }
            } else if (authState.requiresLoginUi && authState.currentUrl.contains("accounts.spotify.com")) {
                if (hasSavedSession.value) {
                    hasSavedSession.value = false
                    prefs.edit().putBoolean("has_logged_in", false).apply()
                }
            }
        }

        val showNativeUi = !classicWeb && !authState.requiresLoginUi &&
            (savedSession || (authState.isLoggedIn && authState.hasValidTokens))

        // FIX 3: 2500ms failsafe — if onFirstContentfulPaint never fires (e.g. slow
        // network), dismiss the splash anyway so the user isn't stuck on a loading screen.
        LaunchedEffect(Unit) {
            delay(2500)
            if (!hasEverLoaded) {
                hasEverLoaded = true
                isInitialLoading.value = false
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {

            // ── Main GeckoView — permanently mounted; 1dp headless when Native UI is active ──
            AndroidView(
                factory = { ctx ->
                    GeckoView(ctx).apply {
                        geckoViewRef = this
                        coverUntilFirstPaint(android.graphics.Color.parseColor("#121212"))
                        SpotiPlayApp.mainSession?.let { setSession(it) }
                    }
                },
                update = { view ->
                    geckoViewRef = view
                    SpotiPlayApp.mainSession?.let { session ->
                        if (view.session != session) {
                            view.setSession(session)
                        }
                    }
                },
                modifier = if (showNativeUi) {
                    Modifier.size(1.dp).alpha(0f)
                } else {
                    Modifier.fillMaxSize()
                }
            )

            // ── 100% Native Jetpack Compose Spotify UI (Orpheon/MySpoti-style) ──
            if (showNativeUi) {
                NativeSpotifyShell(
                    currentRoute = nativeBackStack.lastOrNull() ?: AppRoute.Home,
                    fullPlayerOpen = fullPlayerOpenState.value,
                    onFullPlayerChange = { fullPlayerOpenState.value = it },
                    onSelectTab = { tab ->
                        nativeBackStack.clear()
                        nativeBackStack.add(tab)
                    },
                    onNavigate = { route ->
                        nativeBackStack.add(route)
                    },
                    onBack = {
                        if (nativeBackStack.size > 1) {
                            nativeBackStack.removeAt(nativeBackStack.lastIndex)
                        }
                    },
                    onOpenSettings = { showSettingsSheet = true },
                    onOpenWebLogin = { forceClassicWeb.value = true }
                )
            }

            // ── OAuth popup overlay ──────────────────────────────────────────
            activePopup?.let { popup ->
                AndroidView(
                    factory = { ctx ->
                        GeckoView(ctx).apply {
                            coverUntilFirstPaint(android.graphics.Color.parseColor("#121212"))
                            setSession(popup)
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }

            // ── Splash / loading overlay (cold start only, 2500ms max) ───────
            AnimatedVisibility(visible = loading, exit = fadeOut()) {
                Box(
                    modifier         = Modifier.fillMaxSize().background(Color(0xFF121212)),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Surface(shape = CircleShape, color = Color(0xFF1DB954), modifier = Modifier.size(72.dp)) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector        = Icons.Rounded.MusicNote,
                                    contentDescription = null,
                                    tint               = Color.Black,
                                    modifier           = Modifier.size(38.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                        Text("SpotiPlay", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
                        Spacer(modifier = Modifier.height(16.dp))
                        CircularProgressIndicator(
                            color       = Color(0xFF1DB954),
                            strokeWidth = 2.5.dp,
                            modifier    = Modifier.size(26.dp)
                        )
                    }
                }
            }

            // ── Floating Quick-Settings pill (shown only in Web/Login mode; Native UI has Settings icon in Home) ──
            if (!showNativeUi) {
                Surface(
                    shape    = CircleShape,
                    color    = Color(0xCC181818),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(top = 10.dp, end = 12.dp)
                        .size(38.dp)
                ) {
                    IconButton(onClick = { showSettingsSheet = true }) {
                        Icon(
                            imageVector        = Icons.Rounded.Tune,
                            contentDescription = "SpotiPlay Quick Settings",
                            tint               = Color(0xFF1DB954),
                            modifier           = Modifier.size(18.dp)
                        )
                    }
                }
            }

            // ── Settings Bottom Sheet ────────────────────────────────────────
            if (switchingAccount || switchError) {
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = {},
                    title = { Text(if (switchError) "Couldn’t finish signing out" else "Signing out") },
                    text = { Text(if (switchError) "Retry to clear the previous account before signing in." else "Clearing the previous account’s session…") },
                    confirmButton = {
                        if (switchError) {
                            androidx.compose.material3.TextButton(onClick = { switchAccount() }) { Text("Retry") }
                        } else {
                            CircularProgressIndicator()
                        }
                    }
                )
            }

            if (showSettingsSheet) {
                val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                ModalBottomSheet(
                    onDismissRequest = { showSettingsSheet = false },
                    sheetState       = sheetState,
                    containerColor   = Color(0xFF181818),
                    contentColor     = Color.White
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)
                    ) {
                        Text("SpotiPlay Controls", style = MaterialTheme.typography.titleMedium, color = Color.White)
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = buildString {
                                append("Engine: ")
                                append(if (engineReady) "Ready ✓" else "Booting…")
                                append("  •  Auth: ")
                                append(if (authState.isLoggedIn) "Signed In ✓" else "Guest")
                                append("  •  Token: ")
                                append(if (authState.hasValidTokens) "Captured ✓" else "Pending")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF1DB954)
                        )

                        Spacer(modifier = Modifier.height(14.dp))
                        Text("UI Mode", style = MaterialTheme.typography.labelLarge, color = Color.LightGray)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                            FilterChip(
                                selected = !classicWeb,
                                onClick  = { forceClassicWeb.value = false },
                                label    = { Text("Native 2.0") }
                            )
                            FilterChip(
                                selected = classicWeb,
                                onClick  = { forceClassicWeb.value = true },
                                label    = { Text("Web Login / Fallback") }
                            )
                        }

                        Spacer(modifier = Modifier.height(14.dp))
                        Text("Ad Filter Mode", style = MaterialTheme.typography.labelLarge, color = Color.LightGray)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                            listOf("balanced" to "Balanced", "strict" to "Strict").forEach { (mode, label) ->
                                FilterChip(
                                    selected = filterMode == mode,
                                    onClick  = {
                                        filterMode = mode
                                        prefs.edit().putString("filter_mode", mode).apply()
                                        pushSavedSettingsToExtension()
                                    },
                                    label = { Text(label) }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))
                        val hasNotifPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                        if (!hasNotifPerm) {
                            OutlinedButton(
                                onClick  = { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply { putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName) }) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.NotificationsActive, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Enable Lock-Screen Media Notifications")
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                        }

                        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                        OutlinedButton(
                            onClick = { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.BatteryChargingFull, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(if (pm.isIgnoringBatteryOptimizations(context.packageName)) "Battery unrestricted" else "Open app battery settings")
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick  = { SpotiPlayApp.mainSession?.reload(); showSettingsSheet = false },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Reload")
                            }
                            OutlinedButton(
                                onClick  = {
                                    SpotiPlayApp.getOrCreateRuntime(context)
                                        ?.storageController
                                        ?.clearData(StorageController.ClearFlags.ALL_CACHES)
                                    SpotiPlayApp.mainSession?.reload()
                                    showSettingsSheet = false
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.DeleteSweep, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Clear Cache")
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = {
                                showSettingsSheet = false
                                switchAccount()
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Sign Out / Switch Spotify Account")
                        }

                        Spacer(modifier = Modifier.height(24.dp))
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        artworkGeneration++
        if (serviceBound) {
            unbindService(serviceConnection)
            serviceBound = false
        }
        geckoViewRef?.releaseSession()
        geckoViewRef = null
        SpotifyEngine.geckoMediaSession = null
        popupSessionState.value?.close()
        super.onDestroy()
    }
}
