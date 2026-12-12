package com.project.lol.engine

import android.content.Context
import android.util.Log
import com.project.lol.SpotiPlayApp
import com.project.lol.data.HomeItem
import com.project.lol.data.HomeItemType
import com.project.lol.data.HomeSection
import com.project.lol.data.LibraryData
import com.project.lol.data.SpotifyAlbum
import com.project.lol.data.SpotifyArtist
import com.project.lol.data.SpotifyPlaylist
import com.project.lol.data.SpotifyRepository
import com.project.lol.data.SpotifyUserProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.mozilla.geckoview.MediaSession
import java.util.concurrent.ConcurrentHashMap

data class PlaybackUiState(
    val title: String = "",
    val artist: String = "",
    val albumArtUrl: String = "",
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isAd: Boolean = false
)

data class AuthState(
    val isLoggedIn: Boolean = false,
    val requiresLoginUi: Boolean = false,
    val currentUrl: String = "",
    val accessToken: String? = null,
    val clientToken: String? = null,
    val appVersion: String? = null,
    val tokenExpiresAtMs: Long = 0L
) {
    val hasValidTokens: Boolean
        get() = !accessToken.isNullOrBlank()

    val isTokenLikelyExpired: Boolean
        get() = tokenExpiresAtMs > 0L && System.currentTimeMillis() >= tokenExpiresAtMs
}

/**
 * Central Kotlin state & command bridge for the headless GeckoView Spotify engine.
 * Holds reactive StateFlows for Auth/Tokens and Playback state, and dispatches
 * playback commands to GeckoMediaSession (primary) or WebExtension port (fallback).
 */
object SpotifyEngine {

    private const val TAG = "SpotifyEngine"

    private val _playbackState = MutableStateFlow(PlaybackUiState())
    val playbackState: StateFlow<PlaybackUiState> = _playbackState.asStateFlow()

    private val _authState = MutableStateFlow(AuthState())
    val authState: StateFlow<AuthState> = _authState.asStateFlow()

    private val _isEngineReady = MutableStateFlow(false)
    val isEngineReady: StateFlow<Boolean> = _isEngineReady.asStateFlow()

    private val _userProfile = MutableStateFlow<SpotifyUserProfile?>(null)
    val userProfile: StateFlow<SpotifyUserProfile?> = _userProfile.asStateFlow()

    private val _scrapedHomeSections = MutableStateFlow<List<HomeSection>>(emptyList())
    val scrapedHomeSections: StateFlow<List<HomeSection>> = _scrapedHomeSections.asStateFlow()

    private val _scrapedLibraryData = MutableStateFlow(LibraryData())
    val scrapedLibraryData: StateFlow<LibraryData> = _scrapedLibraryData.asStateFlow()

    private val _importedSearchHistory = MutableStateFlow<List<HomeItem>>(emptyList())
    val importedSearchHistory: StateFlow<List<HomeItem>> = _importedSearchHistory.asStateFlow()

    private val _hashVersion = MutableStateFlow(0)
    val hashVersion: StateFlow<Int> = _hashVersion.asStateFlow()

    @Volatile
    var pendingAutoPlayUrl: String? = null

    fun restoreCachedSession(context: Context) {
        val prefs = context.getSharedPreferences("spotiplay_prefs", Context.MODE_PRIVATE)
        val name = prefs.getString("cached_profile_name", null)
        val avatar = prefs.getString("cached_profile_avatar", "").orEmpty()
        val token = prefs.getString("cached_access_token", null)
        val clientTok = prefs.getString("cached_client_token", null)
        val expiresAt = prefs.getLong("cached_token_expires_at", 0L)
        prefs.getString("cached_pf_hashes", null)?.let { jsonStr ->
            runCatching {
                val obj = JSONObject(jsonStr)
                obj.keys().forEach { k ->
                    val v = obj.optString(k)
                    if (v.isNotBlank()) pathfinderHashes[k] = v
                }
            }
        }
        prefs.getString("cached_pf_vars", null)?.let { jsonStr ->
            runCatching {
                val obj = JSONObject(jsonStr)
                obj.keys().forEach { k ->
                    val v = obj.optString(k)
                    if (v.isNotBlank()) pathfinderVariables[k] = v
                }
            }
        }
        if (!name.isNullOrBlank() && _userProfile.value == null) {
            _userProfile.value = SpotifyUserProfile(
                id = name,
                displayName = name,
                email = "",
                product = "Spotify",
                imageUrl = avatar
            )
        }
        if (!token.isNullOrBlank() && _authState.value.accessToken == null) {
            _authState.update {
                it.copy(
                    isLoggedIn = prefs.getBoolean("has_logged_in", false),
                    accessToken = token,
                    clientToken = clientTok,
                    tokenExpiresAtMs = expiresAt
                )
            }
        }
    }

    fun persistProfileAndTokens(context: Context) {
        val prefs = context.getSharedPreferences("spotiplay_prefs", Context.MODE_PRIVATE).edit()
        _userProfile.value?.let {
            prefs.putString("cached_profile_name", it.displayName)
            prefs.putString("cached_profile_avatar", it.imageUrl)
        }
        _authState.value.accessToken?.let { prefs.putString("cached_access_token", it) }
        _authState.value.clientToken?.let { prefs.putString("cached_client_token", it) }
        if (_authState.value.tokenExpiresAtMs > 0L) {
            prefs.putLong("cached_token_expires_at", _authState.value.tokenExpiresAtMs)
        }
        if (pathfinderHashes.isNotEmpty()) {
            val hObj = JSONObject()
            pathfinderHashes.forEach { (k, v) -> hObj.put(k, v) }
            prefs.putString("cached_pf_hashes", hObj.toString())
        }
        if (pathfinderVariables.isNotEmpty()) {
            val vObj = JSONObject()
            pathfinderVariables.forEach { (k, v) -> vObj.put(k, v) }
            prefs.putString("cached_pf_vars", vObj.toString())
        }
        prefs.apply()
    }

    fun clearSessionCache(context: Context) {
        playJob?.cancel()
        pathfinderVariables.clear()
        context.getSharedPreferences("spotiplay_prefs", Context.MODE_PRIVATE)
            .edit()
            .remove("has_logged_in")
            .remove("cached_profile_name")
            .remove("cached_profile_avatar")
            .remove("cached_access_token")
            .remove("cached_client_token")
            .remove("cached_token_expires_at")
            .remove("cached_pf_hashes")
            .remove("cached_pf_vars")
            .apply()
        _userProfile.value = null
        _scrapedHomeSections.value = emptyList()
        _scrapedLibraryData.value = LibraryData()
        _importedSearchHistory.value = emptyList()
        _authState.value = AuthState()
        _playbackState.value = PlaybackUiState()
        pendingAutoPlayUrl = null
    }

    val pathfinderHashes = ConcurrentHashMap<String, String>().apply {
        put("searchDesktop", "0dff51c99e552b992377a2a6f40d213dc42b62db86ca0bcf16cf3934aec1aae6")
        put("libraryV3", "973e511ca44261fda7eebac8b653155e7caee3675abb4fb110cc1b8c78b091c3")
        put("fetchLibraryTracks", "087278b20b743578a6262c2b0b4bcd20d879c503cc359a2285baf083ef944240")
        put("fetchPlaylist", "7982b11e21535cd2594badc40030b745671b61a1fa66766e569d45e6364f3422")
        put("getAlbum", "b9bfabef66ed756e5e13f68a942deb60bd4125ec1f1be8cc42769dc0259b4b10")
        put("queryArtistOverview", "ae0e2958a4ab645b35ca19ac04d0495ae12d9c5d7b7286217674801a9aab281a")
    }

    val pathfinderVariables = ConcurrentHashMap<String, String>()

    @Volatile
    var pathfinderEndpoint: String = "https://api-partner.spotify.com/pathfinder/v2/query"

    @Volatile
    var geckoMediaSession: MediaSession? = null

    fun markEngineReady(ready: Boolean) {
        _isEngineReady.value = ready
    }

    /**
     * Waits up to [timeoutMs] for GeckoView to emit a new Bearer token different from [staleToken].
     */
    suspend fun awaitFreshToken(staleToken: String?, timeoutMs: Long = 5_000L): String? {
        val current = _authState.value
        if (!current.accessToken.isNullOrBlank() && current.accessToken != staleToken && !current.isTokenLikelyExpired) {
            return current.accessToken
        }
        return withTimeoutOrNull(timeoutMs) {
            authState.first {
                !it.accessToken.isNullOrBlank() && it.accessToken != staleToken
            }.accessToken
        }
    }

    fun onExtensionMessage(json: JSONObject) {
        when (json.optString("type")) {
            "auth-tokens" -> {
                val bearer = json.optString("accessToken").takeIf { it.isNotBlank() }
                val client = json.optString("clientToken").takeIf { it.isNotBlank() }
                val appVer = json.optString("appVersion").takeIf { it.isNotBlank() }
                _authState.update { state ->
                    val newExpiry = if (bearer != null && bearer != state.accessToken) {
                        System.currentTimeMillis() + 55 * 60_000L
                    } else {
                        state.tokenExpiresAtMs
                    }
                    state.copy(
                        accessToken = bearer ?: state.accessToken,
                        clientToken = client ?: state.clientToken,
                        appVersion = appVer ?: state.appVersion,
                        tokenExpiresAtMs = newExpiry
                    )
                }
                if (bearer != null) {
                    Log.d(TAG, "Captured Spotify Bearer token (len=${bearer.length})")
                }
            }

            "pathfinder-hash" -> {
                val op = json.optString("op")
                val hash = json.optString("hash")
                val varsJson = json.optString("variables")
                val endpoint = json.optString("endpoint")
                if (op.isNotBlank() && hash.isNotBlank()) {
                    pathfinderHashes[op] = hash
                    if (varsJson.isNotBlank()) {
                        pathfinderVariables[op] = varsJson
                    }
                    if (endpoint == "https://api-partner.spotify.com/pathfinder/v1/query" ||
                        endpoint == "https://api-partner.spotify.com/pathfinder/v2/query") {
                        pathfinderEndpoint = endpoint
                    }
                    _hashVersion.value++
                    Log.d(TAG, "Captured Pathfinder hash: $op")
                }
            }

            "library-items" -> {
                val arr = json.optJSONArray("items") ?: return
                val pls = mutableListOf<SpotifyPlaylist>()
                val albs = mutableListOf<SpotifyAlbum>()
                val arts = mutableListOf<SpotifyArtist>()
                for (i in 0 until arr.length()) {
                    val it = arr.optJSONObject(i) ?: continue
                    val id = it.optString("id")
                    val title = it.optString("title")
                    if (id.isBlank() || title.isBlank()) continue
                    val img = it.optString("imageUrl")
                    val sub = it.optString("subtitle")
                    when (it.optString("type")) {
                        "PLAYLIST" -> pls.add(SpotifyPlaylist(id, "spotify:playlist:$id", title, "", sub, img, 0))
                        "ALBUM"    -> albs.add(SpotifyAlbum(id, "spotify:album:$id", title, sub, img, "", 0))
                        "ARTIST"   -> arts.add(SpotifyArtist(id, "spotify:artist:$id", title, img))
                    }
                }
                if (pls.isNotEmpty() || albs.isNotEmpty() || arts.isNotEmpty()) {
                    _scrapedLibraryData.value = LibraryData(emptyList(), pls, albs, arts)
                }
            }

            "user-profile" -> {
                val name = json.optString("displayName")
                val avatar = json.optString("imageUrl")
                if (name.isNotBlank()) {
                    _userProfile.value = SpotifyUserProfile(
                        id = name,
                        displayName = name,
                        email = "",
                        product = "Spotify",
                        imageUrl = avatar
                    )
                }
            }

            "home-shelves" -> {
                val secArr = json.optJSONArray("sections") ?: return
                val parsed = mutableListOf<HomeSection>()
                for (i in 0 until secArr.length()) {
                    val sObj = secArr.optJSONObject(i) ?: continue
                    val title = sObj.optString("title").ifBlank { continue }
                    val itemsArr = sObj.optJSONArray("items") ?: continue
                    val items = mutableListOf<HomeItem>()
                    for (j in 0 until itemsArr.length()) {
                        val it = itemsArr.optJSONObject(j) ?: continue
                        val id = it.optString("id")
                        val itemTitle = it.optString("title")
                        if (id.isBlank() || itemTitle.isBlank()) continue
                        val type = runCatching { HomeItemType.valueOf(it.optString("type")) }
                            .getOrDefault(HomeItemType.PLAYLIST)
                        items.add(
                            HomeItem(
                                id = id,
                                uri = "spotify:${type.name.lowercase()}:$id",
                                title = itemTitle,
                                subtitle = it.optString("subtitle"),
                                imageUrl = it.optString("imageUrl"),
                                type = type
                            )
                        )
                    }
                    if (items.isNotEmpty()) parsed.add(HomeSection(title, items))
                }
                if (parsed.isNotEmpty()) {
                    _scrapedHomeSections.value = parsed
                }
            }

            "search-history" -> {
                val arr = json.optJSONArray("items") ?: return
                val parsed = mutableListOf<HomeItem>()
                for (i in 0 until arr.length()) {
                    val it = arr.optJSONObject(i) ?: continue
                    val id = it.optString("id")
                    val title = it.optString("title")
                    if (id.isBlank() || title.isBlank()) continue
                    val type = runCatching { HomeItemType.valueOf(it.optString("type")) }
                        .getOrDefault(HomeItemType.TRACK)
                    parsed.add(
                        HomeItem(
                            id = id,
                            uri = "spotify:${type.name.lowercase()}:$id",
                            title = title,
                            subtitle = it.optString("subtitle"),
                            imageUrl = it.optString("imageUrl"),
                            type = type
                        )
                    )
                }
                if (parsed.isNotEmpty()) {
                    _importedSearchHistory.value = parsed
                }
            }

            "auth-state" -> {
                val loggedIn = json.optBoolean("isLoggedIn", false)
                val needsLogin = json.optBoolean("requiresLoginUi", !loggedIn)
                val url = json.optString("url")
                _authState.update {
                    it.copy(
                        isLoggedIn = loggedIn,
                        requiresLoginUi = needsLogin,
                        currentUrl = url
                    )
                }
            }

            "playback-update" -> {
                val title = json.optString("title")
                val artist = json.optString("artist")
                val artUrl = json.optString("albumArt")
                val isPlaying = json.optBoolean("isPlaying", false)
                val positionMs = json.optLong("positionMs", 0L)
                val durationMs = json.optLong("durationMs", 0L)
                val isAd = json.optBoolean("isAd", false)
                _playbackState.update {
                    it.copy(
                        title = title.ifBlank { it.title },
                        artist = artist.ifBlank { it.artist },
                        albumArtUrl = artUrl.ifBlank { it.albumArtUrl },
                        isPlaying = isPlaying,
                        positionMs = positionMs,
                        durationMs = if (durationMs > 0L) durationMs else it.durationMs,
                        isAd = isAd
                    )
                }
            }
        }
    }

    fun onGeckoPlayState(playing: Boolean) {
        _playbackState.update { it.copy(isPlaying = playing) }
    }

    fun onGeckoMetadata(title: String, artist: String) {
        _playbackState.update {
            it.copy(
                title = title.ifBlank { it.title },
                artist = artist.ifBlank { it.artist }
            )
        }
    }

    fun onGeckoPosition(positionMs: Long, durationMs: Long) {
        _playbackState.update {
            it.copy(
                positionMs = positionMs.coerceAtLeast(0L),
                durationMs = if (durationMs > 0L) durationMs else it.durationMs
            )
        }
    }

    // ── Playback Commands ─────────────────────────────────────────────────────

    fun play() {
        val handled = geckoMediaSession?.let { it.play(); true } ?: false
        onGeckoPlayState(true)
        if (!handled) sendControl("PLAY")
    }

    fun pause() {
        val handled = geckoMediaSession?.let { it.pause(); true } ?: false
        onGeckoPlayState(false)
        if (!handled) sendControl("PAUSE")
    }

    fun togglePlayPause() {
        if (_playbackState.value.isPlaying) pause() else play()
    }

    fun next() {
        val handled = geckoMediaSession?.let { it.nextTrack(); true } ?: false
        if (!handled) sendControl("NEXT")
    }

    fun previous() {
        val handled = geckoMediaSession?.let { it.previousTrack(); true } ?: false
        if (!handled) sendControl("PREVIOUS")
    }

    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        val handled = geckoMediaSession?.let { it.seekTo(clamped / 1000.0, false); true } ?: false
        _playbackState.update { it.copy(positionMs = clamped) }
        if (!handled) {
            sendToExtension(JSONObject().apply {
                put("type", "control")
                put("action", "SEEK")
                put("positionMs", clamped)
            })
        }
    }

    fun toggleShuffle() = sendControl("SHUFFLE")
    fun toggleRepeat() = sendControl("REPEAT")

    fun loadUri(uri: String) {
        SpotiPlayApp.mainSession?.loadUri(uri)
    }

    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var playJob: Job? = null

    private fun webUrlToSpotifyUri(webUrl: String): String? {
        val parts = runCatching { java.net.URI(webUrl).path.trim('/').split('/') }.getOrNull() ?: return null
        if (parts.size < 2) return null
        val type = parts[parts.size - 2]
        val id = parts[parts.size - 1]
        if (id.isBlank()) return null
        return when (type) {
            "track", "album", "playlist", "artist" -> "spotify:$type:$id"
            else -> null
        }
    }

    /**
     * Plays a Spotify track/album/playlist URL using:
     * 1) Spotify Connect (`PUT /me/player/play`) for near-instant switching on Premium,
     * 2) Reliable `loadUri(webUrl)` + `CLICK_PLAY` on Free accounts or fallback
     *    (also breaks cleanly out of paused ads or stale background WebExtension ports).
     */
    fun playUrl(
        webUrl: String,
        titleHint: String = "",
        artistHint: String = "",
        imageUrlHint: String = ""
    ) {
        if (titleHint.isNotBlank()) {
            _playbackState.update {
                it.copy(
                    title = titleHint,
                    artist = artistHint.ifBlank { it.artist },
                    albumArtUrl = imageUrlHint.ifBlank { it.albumArtUrl },
                    isAd = false
                )
            }
        }
        playJob?.cancel()
        playJob = engineScope.launch {
            val uri = webUrlToSpotifyUri(webUrl)
            if (uri != null && SpotifyRepository.connectPlayUri(uri)) {
                pendingAutoPlayUrl = null
                return@launch
            }
            pendingAutoPlayUrl = webUrl
            SpotiPlayApp.mainSession?.loadUri(webUrl)
        }
    }

    fun triggerClickPlayIfPending() {
        if (pendingAutoPlayUrl != null) {
            if (sendControl("CLICK_PLAY")) {
                pendingAutoPlayUrl = null
            }
        }
    }

    private fun sendControl(action: String): Boolean {
        return sendToExtension(JSONObject().apply {
            put("type", "control")
            put("action", action)
        })
    }

    fun sendToExtension(payload: JSONObject): Boolean {
        val port = SpotiPlayApp.activePort ?: return false
        return runCatching {
            port.postMessage(payload)
            true
        }.getOrDefault(false)
    }
}
