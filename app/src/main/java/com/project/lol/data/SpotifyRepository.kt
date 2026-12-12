package com.project.lol.data

import android.content.Context
import android.util.Log
import com.project.lol.engine.SpotifyEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Fetches structured Spotify catalog & user data directly using the Bearer token
 * captured by SpotifyEngine, with lightweight local JSON caching for instant cold starts.
 */
object SpotifyRepository {

    private const val TAG = "SpotifyRepository"
    private const val PREFS_CACHE = "spotiplay_api_cache"
    private const val KEY_HOME_CACHE = "home_sections_v1"
    private const val KEY_SEARCH_HISTORY = "search_history_v1"

    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:130.0) Gecko/20100101 Firefox/130.0"

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    @Volatile
    var lastApiError: String? = null
        private set

    @Volatile
    var lastLibraryError: String? = null
        private set

    private suspend fun resolveValidToken(): String? {
        val auth = SpotifyEngine.authState.value
        val current = auth.accessToken
        if (current.isNullOrBlank()) {
            return SpotifyEngine.awaitFreshToken(null, 3_000L)
        }
        if (auth.isTokenLikelyExpired) {
            return SpotifyEngine.awaitFreshToken(current, 2_500L) ?: current
        }
        return current
    }

    private suspend fun apiGet(path: String): JSONObject? {
        var token = resolveValidToken() ?: run {
            lastApiError = "No access token captured yet"
            return null
        }
        repeat(2) { attempt ->
            val req = Request.Builder()
                .url("https://api.spotify.com/v1$path")
                .get()
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/json")
                .header("User-Agent", DESKTOP_UA)
                .build()
            val result = runCatching {
                httpClient.newCall(req).execute().use { resp ->
                    val code = resp.code
                    val body = resp.body?.string().orEmpty()
                    code to body
                }
            }
            val (code, body) = result.getOrElse {
                lastApiError = it.message ?: "Network error"
                Log.e(TAG, "GET $path exception", it)
                return null
            }
            if (code in 200..299) {
                lastApiError = null
                return runCatching { JSONObject(body) }.getOrNull()
            }
            if (code == 401 && attempt == 0) {
                val fresh = SpotifyEngine.awaitFreshToken(token, 5_000L)
                if (fresh != null) {
                    token = fresh
                    return@repeat
                }
            }
            lastApiError = "HTTP $code ($path)"
            Log.w(TAG, "GET $path failed with HTTP $code: ${body.take(200)}")
            return null
        }
        return null
    }

    private suspend fun pathfinderQuery(operationName: String, variables: JSONObject): JSONObject? {
        var token = resolveValidToken() ?: return null
        val hash = SpotifyEngine.pathfinderHashes[operationName] ?: return null
        val endpoints = listOf(
            SpotifyEngine.pathfinderEndpoint,
            "https://api-partner.spotify.com/pathfinder/v2/query",
            "https://api-partner.spotify.com/pathfinder/v1/query"
        ).distinct()

        val payload = JSONObject().apply {
            put("operationName", operationName)
            put("variables", variables)
            put("extensions", JSONObject().apply {
                put("persistedQuery", JSONObject().apply {
                    put("version", 1)
                    put("sha256Hash", hash)
                })
            })
        }.toString()

        for (ep in endpoints) {
            repeat(2) { attempt ->
                val auth = SpotifyEngine.authState.value
                val reqBuilder = Request.Builder()
                    .url(ep)
                    .post(payload.toRequestBody(jsonMediaType))
                    .header("Authorization", "Bearer $token")
                    .header("Content-Type", "application/json;charset=UTF-8")
                    .header("Accept", "application/json")
                    .header("app-platform", "WebPlayer")
                    .header("User-Agent", DESKTOP_UA)
                auth.clientToken?.takeIf { it.isNotBlank() }?.let {
                    reqBuilder.header("client-token", it)
                }
                auth.appVersion?.takeIf { it.isNotBlank() }?.let {
                    reqBuilder.header("spotify-app-version", it)
                }
                val respPair = runCatching {
                    httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                        resp.code to resp.body?.string().orEmpty()
                    }
                }.getOrNull() ?: return@repeat
                val (code, body) = respPair
                if (body.contains("PersistedQueryNotFound")) {
                    Log.w(TAG, "Pathfinder $operationName hash stale (PersistedQueryNotFound) — evicting")
                    SpotifyEngine.pathfinderHashes.remove(operationName)
                    lastApiError = "Pathfinder hash expired ($operationName)"
                    return null
                }
                if (code in 200..299) {
                    val data = runCatching { JSONObject(body) }
                        .getOrNull()
                        ?.takeIf { it.has("data") && !it.isNull("data") }
                        ?.optJSONObject("data")
                    if (data != null) {
                        lastApiError = null
                        return data
                    }
                    return@repeat
                } else if (code == 401 && attempt == 0) {
                    val fresh = SpotifyEngine.awaitFreshToken(token, 5_000L)
                    if (fresh != null) {
                        token = fresh
                        return@repeat
                    }
                } else {
                    lastApiError = "Pathfinder HTTP $code ($operationName)"
                    Log.w(TAG, "Pathfinder $operationName on $ep failed: HTTP $code body=${body.take(300)}")
                    return@repeat
                }
            }
        }
        return null
    }

    suspend fun fetchUserProfile(): SpotifyUserProfile? = withContext(Dispatchers.IO) {
        SpotifyEngine.userProfile.value?.let { return@withContext it }
        val json = apiGet("/me") ?: return@withContext SpotifyEngine.userProfile.value
        val id = json.optString("id")
        if (id.isBlank()) return@withContext SpotifyEngine.userProfile.value
        SpotifyUserProfile(
            id = id,
            displayName = json.optString("display_name").ifBlank { id },
            email = json.optString("email"),
            product = json.optString("product", "free"),
            imageUrl = bestImage(json.optJSONArray("images"))
        )
    }

    fun loadCachedHome(context: Context): List<HomeSection> {
        val raw = context.getSharedPreferences(PREFS_CACHE, Context.MODE_PRIVATE)
            .getString(KEY_HOME_CACHE, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                val title = obj.optString("title")
                val itemsArr = obj.optJSONArray("items") ?: JSONArray()
                val items = (0 until itemsArr.length()).mapNotNull { j ->
                    val it = itemsArr.optJSONObject(j) ?: return@mapNotNull null
                    HomeItem(
                        id = it.optString("id"),
                        uri = it.optString("uri"),
                        title = it.optString("title"),
                        subtitle = it.optString("subtitle"),
                        imageUrl = it.optString("imageUrl"),
                        type = runCatching { HomeItemType.valueOf(it.optString("type")) }
                            .getOrDefault(HomeItemType.TRACK)
                    )
                }
                if (items.isNotEmpty()) HomeSection(title, items) else null
            }
        }.getOrDefault(emptyList())
    }

    fun saveCachedHome(context: Context, sections: List<HomeSection>) {
        runCatching {
            val arr = JSONArray()
            sections.forEach { sec ->
                val itemsArr = JSONArray()
                sec.items.forEach { item ->
                    itemsArr.put(JSONObject().apply {
                        put("id", item.id)
                        put("uri", item.uri)
                        put("title", item.title)
                        put("subtitle", item.subtitle)
                        put("imageUrl", item.imageUrl)
                        put("type", item.type.name)
                    })
                }
                arr.put(JSONObject().apply {
                    put("title", sec.title)
                    put("items", itemsArr)
                })
            }
            context.getSharedPreferences(PREFS_CACHE, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_HOME_CACHE, arr.toString())
                .apply()
        }
    }

    fun loadSearchHistory(context: Context): List<HomeItem> {
        val raw = context.getSharedPreferences(PREFS_CACHE, Context.MODE_PRIVATE)
            .getString(KEY_SEARCH_HISTORY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val it = arr.optJSONObject(i) ?: return@mapNotNull null
                HomeItem(
                    id = it.optString("id"),
                    uri = it.optString("uri"),
                    title = it.optString("title"),
                    subtitle = it.optString("subtitle"),
                    imageUrl = it.optString("imageUrl"),
                    type = runCatching { HomeItemType.valueOf(it.optString("type")) }
                        .getOrDefault(HomeItemType.TRACK)
                )
            }
        }.getOrDefault(emptyList())
    }

    fun addSearchHistory(context: Context, item: HomeItem): List<HomeItem> {
        val current = loadSearchHistory(context).filterNot { it.id == item.id && it.type == item.type }
        val updated = (listOf(item) + current).take(15)
        saveSearchHistory(context, updated)
        return updated
    }

    fun removeSearchHistory(context: Context, item: HomeItem): List<HomeItem> {
        val updated = loadSearchHistory(context).filterNot { it.id == item.id && it.type == item.type }
        saveSearchHistory(context, updated)
        return updated
    }

    fun clearSearchHistory(context: Context) {
        context.getSharedPreferences(PREFS_CACHE, Context.MODE_PRIVATE)
            .edit().remove(KEY_SEARCH_HISTORY).apply()
    }

    fun clearAllCache(context: Context) {
        context.getSharedPreferences(PREFS_CACHE, Context.MODE_PRIVATE)
            .edit().clear().apply()
    }

    private fun saveSearchHistory(context: Context, items: List<HomeItem>) {
        runCatching {
            val arr = JSONArray()
            items.forEach { item ->
                arr.put(JSONObject().apply {
                    put("id", item.id)
                    put("uri", item.uri)
                    put("title", item.title)
                    put("subtitle", item.subtitle)
                    put("imageUrl", item.imageUrl)
                    put("type", item.type.name)
                })
            }
            context.getSharedPreferences(PREFS_CACHE, Context.MODE_PRIVATE)
                .edit().putString(KEY_SEARCH_HISTORY, arr.toString()).apply()
        }
    }

    suspend fun fetchHomeSections(context: Context): List<HomeSection> = withContext(Dispatchers.IO) {
        // Wait for Pathfinder `home` hash from headless GeckoView instead of hitting rate-limited /v1/
        if (!SpotifyEngine.pathfinderHashes.containsKey("home")) {
            return@withContext emptyList()
        }
        val capturedVars = SpotifyEngine.pathfinderVariables["home"]
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
        val vars = capturedVars ?: JSONObject().apply {
            put("timeZone", java.util.TimeZone.getDefault().id)
            put("sp_t", "")
            put("facet", "")
            put("sectionItemsLimit", 10)
        }
        val pfHome = pathfinderQuery("home", vars)
        val pfSections = parsePathfinderHome(pfHome)
        if (pfSections.isNotEmpty()) {
            saveCachedHome(context, pfSections)
        }
        pfSections
    }

    suspend fun search(query: String): SearchResults = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext SearchResults()

        // 1. Primary: Pathfinder GraphQL `searchDesktop` (bypasses api.spotify.com/v1 429)
        val pfData = pathfinderQuery(
            "searchDesktop",
            JSONObject().apply {
                put("searchTerm", trimmed)
                put("offset", 0)
                put("limit", 10)
                put("numberOfTopResults", 5)
                put("includeAudiobooks", false)
                put("includeArtistHasConcertsField", false)
                put("includePreReleases", false)
                put("includeLocalConcertsField", false)
            }
        )
        val searchV2 = pfData?.optJSONObject("searchV2")
        if (searchV2 != null) {
            return@withContext parsePathfinderSearch(searchV2)
        }

        // 2. Fallback: REST v1
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val json = apiGet("/search?q=$encoded&type=track,artist,album,playlist&limit=10")
            ?: return@withContext SearchResults()

        val tracks = json.optJSONObject("tracks")?.optJSONArray("items")?.let { arr ->
            (0 until arr.length()).mapNotNull { parseTrack(arr.optJSONObject(it)) }
        } ?: emptyList()

        val artists = json.optJSONObject("artists")?.optJSONArray("items")?.let { arr ->
            (0 until arr.length()).mapNotNull { parseArtist(arr.optJSONObject(it)) }
        } ?: emptyList()

        val albums = json.optJSONObject("albums")?.optJSONArray("items")?.let { arr ->
            (0 until arr.length()).mapNotNull { parseAlbum(arr.optJSONObject(it)) }
        } ?: emptyList()

        val playlists = json.optJSONObject("playlists")?.optJSONArray("items")?.let { arr ->
            (0 until arr.length()).mapNotNull { parsePlaylist(arr.optJSONObject(it)) }
        } ?: emptyList()

        SearchResults(tracks, artists, albums, playlists)
    }

    private suspend fun fetchLikedSongs(): List<SpotifyTrack> {
        val all = LinkedHashMap<String, SpotifyTrack>()
        var pfComplete = false

        if (SpotifyEngine.pathfinderHashes.containsKey("fetchLibraryTracks")) {
            var offset = 0
            while (offset < 5000) {
                val pf = pathfinderQuery("fetchLibraryTracks", JSONObject().apply {
                    put("offset", offset)
                    put("limit", 50)
                }) ?: break
                val tracksObj = pf.optJSONObject("me")?.optJSONObject("library")?.optJSONObject("tracks")
                val items = tracksObj?.optJSONArray("items") ?: break
                if (items.length() == 0) {
                    pfComplete = true
                    break
                }
                for (i in 0 until items.length()) {
                    val node = items.optJSONObject(i)?.optJSONObject("track") ?: continue
                    val data = node.optJSONObject("data") ?: node
                    if (data.optString("uri").isBlank()) {
                        node.optString("_uri").takeIf { it.isNotBlank() }?.let { data.put("uri", it) }
                    }
                    parsePathfinderTrackNode(data)?.let { all[it.uri] = it }
                }
                offset += items.length()
                val total = tracksObj.optInt("totalCount", -1)
                Log.d(TAG, "fetchLibraryTracks page offset=$offset total=$total collected=${all.size}")
                if (items.length() < 50 || (total >= 0 && offset >= total)) {
                    pfComplete = true
                    break
                }
            }
            if (pfComplete && all.isNotEmpty()) return all.values.toList()
        }

        // REST fallback, paginated (max limit is 50 per page)
        var offset = 0
        while (offset < 5000) {
            var json = apiGet("/me/tracks?limit=50&offset=$offset")
            if (json == null && lastApiError?.contains("429") == true) {
                kotlinx.coroutines.delay(1200)
                json = apiGet("/me/tracks?limit=50&offset=$offset")
            }
            val arr = json?.optJSONArray("items") ?: break
            if (arr.length() == 0) break
            for (i in 0 until arr.length()) {
                parseTrack(arr.optJSONObject(i)?.optJSONObject("track"))?.let { all[it.uri] = it }
            }
            offset += arr.length()
            if (json.isNull("next")) break
        }
        return all.values.toList()
    }

    suspend fun fetchLibrary(): LibraryData = withContext(Dispatchers.IO) {
        coroutineScope {
            lastLibraryError = null
            val likedDef = async { fetchLikedSongs() }

            val hasLibV3Hash = SpotifyEngine.pathfinderHashes.containsKey("libraryV3")
            val hasCapturedVars = SpotifyEngine.pathfinderVariables.containsKey("libraryV3")
            Log.d(TAG, "libraryV3 hashPresent=$hasLibV3Hash capturedVarsPresent=$hasCapturedVars")

            var pfLibData = LibraryData()
            var pfErr: String? = null
            if (hasLibV3Hash) {
                val capturedVars = SpotifyEngine.pathfinderVariables["libraryV3"]
                    ?.let { runCatching { JSONObject(it) }.getOrNull() }
                val vars = (capturedVars ?: JSONObject().apply {
                    put("filters", JSONArray())
                    put("order", JSONObject.NULL)
                    put("textFilter", "")
                    put("flatten", false)
                    put("expandedFolders", JSONArray())
                    put("folderUri", JSONObject.NULL)
                    put("includeFoldersWhenFlattening", true)
                    put("limit", 50)
                    put("offset", 0)
                }).apply {
                    if (!has("limit") || optInt("limit", 0) <= 0) put("limit", 50)
                    put("offset", 0)
                }
                var pfLib = pathfinderQuery("libraryV3", vars)
                if (pfLib == null && !hasCapturedVars) {
                    val altHash = "e25e473b160efdd4ababa7d98aa909ce0e5ab9c49c81f6d040da077a09e34ab3"
                    if (SpotifyEngine.pathfinderHashes["libraryV3"] != altHash) {
                        SpotifyEngine.pathfinderHashes["libraryV3"] = altHash
                        pfLib = pathfinderQuery("libraryV3", vars)
                    }
                }
                if (pfLib == null) {
                    pfErr = lastApiError ?: "libraryV3 returned null"
                } else {
                    pfLibData = parsePathfinderLibrary(pfLib)
                    if (pfLibData.playlists.isEmpty() && pfLibData.albums.isEmpty() && pfLibData.artists.isEmpty()) {
                        Log.w(TAG, "libraryV3 returned 0 parsed items! Raw snippet: ${pfLib.toString().take(1500)}")
                    }
                }
                Log.d(TAG, "pf lib: pl=${pfLibData.playlists.size} al=${pfLibData.albums.size} ar=${pfLibData.artists.size} err=$pfErr")
            }

            val scraped = SpotifyEngine.scrapedLibraryData.value

            val playlistsDef = if (pfLibData.playlists.isEmpty()) {
                async {
                    val res = apiGet("/me/playlists?limit=50")
                    if (res == null) Log.w(TAG, "/me/playlists failed: $lastApiError")
                    res?.optJSONArray("items")?.let { arr ->
                        (0 until arr.length()).mapNotNull { parsePlaylist(arr.optJSONObject(it)) }
                    } ?: emptyList()
                }
            } else null

            val albumsDef = if (pfLibData.albums.isEmpty()) {
                async {
                    val res = apiGet("/me/albums?limit=50")
                    if (res == null) Log.w(TAG, "/me/albums failed: $lastApiError")
                    res?.optJSONArray("items")?.let { arr ->
                        (0 until arr.length()).mapNotNull {
                            parseAlbum(arr.optJSONObject(it)?.optJSONObject("album"))
                        }
                    } ?: emptyList()
                }
            } else null

            val artistsDef = if (pfLibData.artists.isEmpty()) {
                async {
                    val res = apiGet("/me/following?type=artist&limit=50")
                    if (res == null) Log.w(TAG, "/me/following failed: $lastApiError")
                    res?.optJSONObject("artists")?.optJSONArray("items")?.let { arr ->
                        (0 until arr.length()).mapNotNull { parseArtist(arr.optJSONObject(it)) }
                    } ?: emptyList()
                }
            } else null

            val finalPlaylists = pfLibData.playlists
                .ifEmpty { playlistsDef?.await().orEmpty() }
                .ifEmpty { scraped.playlists }
            val finalAlbums = pfLibData.albums
                .ifEmpty { albumsDef?.await().orEmpty() }
                .ifEmpty { scraped.albums }
            val finalArtists = pfLibData.artists
                .ifEmpty { artistsDef?.await().orEmpty() }
                .ifEmpty { scraped.artists }

            if (finalPlaylists.isEmpty() && finalAlbums.isEmpty() && finalArtists.isEmpty()) {
                lastLibraryError = pfErr ?: lastApiError ?: "No playlists/albums returned (hash=$hasLibV3Hash)"
            }
            Log.d(TAG, "final lib: liked=${likedDef.await().size} pl=${finalPlaylists.size} al=${finalAlbums.size} ar=${finalArtists.size} err=$lastLibraryError")

            LibraryData(
                likedSongs = likedDef.await(),
                playlists = finalPlaylists,
                albums = finalAlbums,
                artists = finalArtists
            )
        }
    }

    suspend fun fetchPlaylistDetails(playlistId: String): PlaylistDetails? = withContext(Dispatchers.IO) {
        val vars = JSONObject().apply {
            put("uri", "spotify:playlist:$playlistId")
            put("offset", 0)
            put("limit", 50)
            put("enableWatchFeedEntrypoint", false)
        }
        var pfData = if (SpotifyEngine.pathfinderHashes.containsKey("fetchPlaylist")) {
            pathfinderQuery("fetchPlaylist", vars)
        } else null
        if (pfData == null) {
            val altHash = "a65e12194ed5fc443a1cdebed5fabe33ca5b07b987185d63c72483867ad13cb4"
            if (SpotifyEngine.pathfinderHashes["fetchPlaylist"] != altHash) {
                SpotifyEngine.pathfinderHashes["fetchPlaylist"] = altHash
                pfData = pathfinderQuery("fetchPlaylist", vars)
            }
        }
        val pf = pfData?.optJSONObject("playlistV2")
        val content = pf?.optJSONObject("content")
        if (pf != null && content != null && pf.optString("name").isNotBlank()) {
            val total = content.optInt("totalCount", -1)
            val tracks = readPlaylistPages(content, total, { row ->
                row.optJSONObject("itemV2")?.optJSONObject("data")?.let(::parsePathfinderTrackNode)
            }) { offset ->
                vars.put("offset", offset)
                pathfinderQuery("fetchPlaylist", vars)?.optJSONObject("playlistV2")?.optJSONObject("content")
            }
            if (tracks != null) {
                val owner = pf.optJSONObject("ownerV2")?.optJSONObject("data")?.optString("name").orEmpty()
                val image = pf.optJSONObject("images")?.optJSONArray("items")?.optJSONObject(0)
                    ?.optJSONArray("sources")?.optJSONObject(0)?.optString("url").orEmpty()
                val playlist = SpotifyPlaylist(playlistId, "spotify:playlist:$playlistId", pf.optString("name"),
                    pf.optString("description"), owner, image, if (total >= 0) total else tracks.size)
                return@withContext PlaylistDetails(playlist, tracks)
            }
        }
        val json = apiGet("/playlists/$playlistId") ?: return@withContext null
        val playlist = parsePlaylist(json) ?: return@withContext null
        val collection = if (json.has("tracks") && !json.has("items")) "tracks" else "items"
        val path = "/playlists/$playlistId/$collection"
        val embedded = json.optJSONObject(collection)
        val first = embedded?.takeIf { it.has("items") } ?: apiGet("$path?limit=50&offset=0")
            ?: return@withContext null
        val total = first.optInt("total", -1)
        val tracks = readPlaylistPages(first, total, { row ->
            val item = row.optJSONObject("item") ?: row.optJSONObject("track")
            parseTrack(item?.takeIf { it.optString("type", "track") == "track" })
        }) { offset -> apiGet("$path?limit=50&offset=$offset") } ?: return@withContext null
        PlaylistDetails(playlist.copy(trackCount = if (total >= 0) total else tracks.size), tracks)
    }

    internal suspend fun readPlaylistPages(
        first: JSONObject,
        total: Int,
        parse: (JSONObject) -> SpotifyTrack?,
        fetch: suspend (Int) -> JSONObject?
    ): List<SpotifyTrack>? {
        val tracks = mutableListOf<SpotifyTrack>()
        var page = first
        var offset = 0
        while (true) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (page.optInt("offset", offset) != offset) return null
            val rows = page.optJSONArray("items") ?: return null
            for (index in 0 until rows.length()) {
                rows.optJSONObject(index)?.let(parse)?.let(tracks::add)
            }
            offset += rows.length()
            val hasMore = when {
                page.has("next") -> !page.isNull("next")
                total >= 0 -> offset < total
                else -> rows.length() == 50
            }
            if (!hasMore) return tracks
            if (rows.length() == 0) return null
            page = fetch(offset) ?: return null
        }
    }

    suspend fun fetchAlbumDetails(albumId: String): AlbumDetails? = withContext(Dispatchers.IO) {
        if (SpotifyEngine.pathfinderHashes.containsKey("getAlbum")) {
            val pf = pathfinderQuery(
                "getAlbum",
                JSONObject().apply {
                    put("uri", "spotify:album:$albumId")
                    put("locale", "")
                    put("offset", 0)
                    put("limit", 50)
                }
            )?.optJSONObject("albumUnion")
            if (pf != null) {
                val name = pf.optString("name")
                val img = pf.optJSONObject("coverArt")?.optJSONArray("sources")?.optJSONObject(0)?.optString("url").orEmpty()
                val artistNames = pf.optJSONObject("artists")?.optJSONArray("items")?.let { arr ->
                    (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optJSONObject("profile")?.optString("name") }
                        .filter { it.isNotBlank() }.joinToString(", ")
                }.orEmpty()
                val year = pf.optJSONObject("date")?.optString("isoString").orEmpty().take(4)
                val items = pf.optJSONObject("tracksV2")?.optJSONArray("items")
                    ?: pf.optJSONObject("tracks")?.optJSONArray("items")
                    ?: JSONArray()
                val tracks = (0 until items.length()).mapNotNull { i ->
                    val t = items.optJSONObject(i)?.optJSONObject("track") ?: return@mapNotNull null
                    val uri = t.optString("uri")
                    val id = uri.substringAfterLast(":")
                    if (id.isBlank()) return@mapNotNull null
                    val tArtists = t.optJSONObject("artists")?.optJSONArray("items")?.let { arr ->
                        (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optJSONObject("profile")?.optString("name") }
                            .filter { it.isNotBlank() }.joinToString(", ")
                    }.orEmpty().ifBlank { artistNames }
                    val dur = t.optJSONObject("duration")?.optLong("totalMilliseconds", 0L) ?: 0L
                    SpotifyTrack(id, uri, t.optString("name"), tArtists, name, albumId, img, dur)
                }
                if (name.isNotBlank()) {
                    return@withContext AlbumDetails(
                        SpotifyAlbum(albumId, "spotify:album:$albumId", name, artistNames, img, year, tracks.size),
                        tracks
                    )
                }
            }
        }
        val json = apiGet("/albums/$albumId") ?: return@withContext null
        val album = parseAlbum(json) ?: return@withContext null
        val items = json.optJSONObject("tracks")?.optJSONArray("items") ?: JSONArray()
        val tracks = (0 until items.length()).mapNotNull { i ->
            val obj = items.optJSONObject(i) ?: return@mapNotNull null
            val id = obj.optString("id")
            if (id.isBlank()) return@mapNotNull null
            SpotifyTrack(
                id = id,
                uri = obj.optString("uri", "spotify:track:$id"),
                name = obj.optString("name"),
                artist = joinArtists(obj.optJSONArray("artists")),
                albumName = album.name,
                albumId = album.id,
                imageUrl = album.imageUrl,
                durationMs = obj.optLong("duration_ms", 0L)
            )
        }
        AlbumDetails(album, tracks)
    }

    suspend fun fetchLyrics(trackName: String, artistName: String): String? = withContext(Dispatchers.IO) {
        if (trackName.isBlank()) return@withContext null
        runCatching {
            val tEnc = URLEncoder.encode(trackName, "UTF-8")
            val aEnc = URLEncoder.encode(artistName.substringBefore(",").trim(), "UTF-8")
            val req = Request.Builder()
                .url("https://lrclib.net/api/get?track_name=$tEnc&artist_name=$aEnc")
                .get()
                .header("User-Agent", "SpotiPlay/0.1.0")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val obj = JSONObject(resp.body?.string().orEmpty())
                val synced = obj.optString("syncedLyrics")
                val plain = obj.optString("plainLyrics")
                when {
                    synced.isNotBlank() -> synced.replace(Regex("\\[\\d{2}:\\d{2}\\.\\d{2,3}\\]\\s*"), "").trim()
                    plain.isNotBlank()  -> plain.trim()
                    else                -> null
                }
            }
        }.getOrNull()
    }

    suspend fun fetchArtistTopTracks(artistId: String): Pair<SpotifyArtist?, List<SpotifyTrack>> = withContext(Dispatchers.IO) {
        if (SpotifyEngine.pathfinderHashes.containsKey("queryArtistOverview")) {
            val pf = pathfinderQuery(
                "queryArtistOverview",
                JSONObject().apply {
                    put("uri", "spotify:artist:$artistId")
                    put("locale", "")
                }
            )?.optJSONObject("artistUnion")
            if (pf != null) {
                val name = pf.optJSONObject("profile")?.optString("name").orEmpty()
                val img = pf.optJSONObject("visuals")?.optJSONObject("avatarImage")
                    ?.optJSONArray("sources")?.optJSONObject(0)?.optString("url").orEmpty()
                val topItems = pf.optJSONObject("discography")?.optJSONObject("topTracks")
                    ?.optJSONArray("items") ?: JSONArray()
                val tracks = (0 until topItems.length()).mapNotNull { i ->
                    val t = topItems.optJSONObject(i)?.optJSONObject("track") ?: return@mapNotNull null
                    parsePathfinderTrackNode(t)
                }
                if (name.isNotBlank()) {
                    val artist = SpotifyArtist(
                        id = artistId,
                        uri = "spotify:artist:$artistId",
                        name = name,
                        imageUrl = img
                    )
                    return@withContext artist to tracks
                }
            }
        }
        coroutineScope {
            val artistDef = async { apiGet("/artists/$artistId") }
            val topDef = async { apiGet("/artists/$artistId/top-tracks?market=from_token") }
            val artist = parseArtist(artistDef.await())
            val tracks = topDef.await()?.optJSONArray("tracks")?.let { arr ->
                (0 until arr.length()).mapNotNull { parseTrack(arr.optJSONObject(it)) }
            } ?: emptyList()
            artist to tracks
        }
    }

    /**
     * Attempts instant playback via Spotify Connect (`PUT /v1/me/player/play`).
     * Succeeds on Premium accounts when the headless Web Player device is registered;
     * returns false on Free accounts or if no active device is ready yet.
     */
    suspend fun connectPlayUri(spotifyUri: String): Boolean = withContext(Dispatchers.IO) {
        val token = resolveValidToken() ?: return@withContext false
        val bodyJson = JSONObject().apply {
            if (spotifyUri.startsWith("spotify:track:")) {
                put("uris", JSONArray().put(spotifyUri))
            } else {
                put("context_uri", spotifyUri)
            }
        }.toString()
        val req = Request.Builder()
            .url("https://api.spotify.com/v1/me/player/play")
            .put(bodyJson.toRequestBody(jsonMediaType))
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .header("User-Agent", DESKTOP_UA)
            .build()
        runCatching {
            httpClient.newCall(req).execute().use { it.code in 200..299 }
        }.getOrDefault(false)
    }

    // ── JSON Parsers ──────────────────────────────────────────────────────────

    private fun parseTrack(obj: JSONObject?): SpotifyTrack? {
        if (obj == null) return null
        val id = obj.optString("id")
        if (id.isBlank()) return null
        val albumObj = obj.optJSONObject("album")
        return SpotifyTrack(
            id = id,
            uri = obj.optString("uri", "spotify:track:$id"),
            name = obj.optString("name"),
            artist = joinArtists(obj.optJSONArray("artists")),
            albumName = albumObj?.optString("name").orEmpty(),
            albumId = albumObj?.optString("id").orEmpty(),
            imageUrl = bestImage(albumObj?.optJSONArray("images")),
            durationMs = obj.optLong("duration_ms", 0L)
        )
    }

    private fun parsePlaylist(obj: JSONObject?): SpotifyPlaylist? {
        if (obj == null) return null
        val id = obj.optString("id")
        if (id.isBlank()) return null
        return SpotifyPlaylist(
            id = id,
            uri = obj.optString("uri", "spotify:playlist:$id"),
            name = obj.optString("name"),
            description = obj.optString("description"),
            owner = obj.optJSONObject("owner")?.optString("display_name").orEmpty(),
            imageUrl = bestImage(obj.optJSONArray("images")),
            trackCount = obj.optJSONObject("tracks")?.optInt("total", 0) ?: 0
        )
    }

    private fun parseAlbum(obj: JSONObject?): SpotifyAlbum? {
        if (obj == null) return null
        val id = obj.optString("id")
        if (id.isBlank()) return null
        return SpotifyAlbum(
            id = id,
            uri = obj.optString("uri", "spotify:album:$id"),
            name = obj.optString("name"),
            artist = joinArtists(obj.optJSONArray("artists")),
            imageUrl = bestImage(obj.optJSONArray("images")),
            releaseYear = obj.optString("release_date").take(4),
            trackCount = obj.optInt("total_tracks", 0)
        )
    }

    private fun parseArtist(obj: JSONObject?): SpotifyArtist? {
        if (obj == null) return null
        val id = obj.optString("id")
        if (id.isBlank()) return null
        return SpotifyArtist(
            id = id,
            uri = obj.optString("uri", "spotify:artist:$id"),
            name = obj.optString("name"),
            imageUrl = bestImage(obj.optJSONArray("images"))
        )
    }

    private fun joinArtists(arr: JSONArray?): String {
        if (arr == null) return ""
        val names = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("name")?.takeIf { n -> n.isNotBlank() } }
        return names.joinToString(", ")
    }

    private fun bestImage(arr: JSONArray?): String {
        if (arr == null || arr.length() == 0) return ""
        return arr.optJSONObject(0)?.optString("url").orEmpty()
    }

    // ── Pathfinder GraphQL Parsers ────────────────────────────────────────────

    private fun parsePathfinderHome(data: JSONObject?): List<HomeSection> {
        if (data == null) return emptyList()
        val sectionsArr = data.optJSONObject("home")
            ?.optJSONObject("sectionContainer")
            ?.optJSONObject("sections")
            ?.optJSONArray("items") ?: return emptyList()

        val result = mutableListOf<HomeSection>()
        for (i in 0 until sectionsArr.length()) {
            val sec = sectionsArr.optJSONObject(i) ?: continue
            val secData = sec.optJSONObject("data")
            val secTitle = secData?.optJSONObject("title")?.optString("text").orEmpty()
                .ifBlank { secData?.optJSONObject("title")?.optString("transformedLabel").orEmpty() }
                .ifBlank { "For You" }
            val itemsArr = sec.optJSONObject("sectionItems")?.optJSONArray("items") ?: continue
            val items = mutableListOf<HomeItem>()
            for (j in 0 until itemsArr.length()) {
                val content = itemsArr.optJSONObject(j)?.optJSONObject("content") ?: continue
                val rawData = content.optJSONObject("data") ?: continue
                val wrapper = rawData.optJSONObject("data") ?: rawData
                val uri = wrapper.optString("uri").ifBlank { content.optString("uri") }
                val id = uri.substringAfterLast(":")
                if (id.isBlank()) continue
                val type = when {
                    uri.contains(":playlist:") -> HomeItemType.PLAYLIST
                    uri.contains(":album:")    -> HomeItemType.ALBUM
                    uri.contains(":artist:")   -> HomeItemType.ARTIST
                    else                       -> HomeItemType.TRACK
                }
                val title = wrapper.optString("name")
                    .ifBlank { wrapper.optJSONObject("profile")?.optString("name").orEmpty() }
                    .ifBlank { wrapper.optString("title") }
                if (title.isBlank()) continue
                val subtitle = wrapper.optString("description")
                    .ifBlank { wrapper.optJSONObject("ownerV2")?.optJSONObject("data")?.optString("name").orEmpty() }
                    .ifBlank {
                        wrapper.optJSONObject("artists")?.optJSONArray("items")?.let { arr ->
                            (0 until arr.length()).mapNotNull {
                                arr.optJSONObject(it)?.optJSONObject("profile")?.optString("name")
                            }.filter { it.isNotBlank() }.joinToString(", ")
                        }.orEmpty()
                    }
                val img = wrapper.optJSONObject("images")?.optJSONArray("items")?.optJSONObject(0)
                    ?.optJSONArray("sources")?.optJSONObject(0)?.optString("url")
                    ?: wrapper.optJSONObject("coverArt")?.optJSONArray("sources")?.optJSONObject(0)?.optString("url")
                    ?: wrapper.optJSONObject("visuals")?.optJSONObject("avatarImage")
                        ?.optJSONArray("sources")?.optJSONObject(0)?.optString("url")
                    ?: ""
                items.add(HomeItem(id = id, uri = uri, title = title, subtitle = subtitle, imageUrl = img, type = type))
            }
            if (items.isNotEmpty()) result.add(HomeSection(secTitle, items))
        }
        return result
    }

    private fun parsePathfinderTrackNode(d: JSONObject): SpotifyTrack? {
        val uri = d.optString("uri")
        val id = d.optString("id").ifBlank { uri.substringAfterLast(":") }
        if (id.isBlank()) return null
        val albumObj = d.optJSONObject("albumOfTrack") ?: d.optJSONObject("album")
        val artistsArr = d.optJSONObject("artists")?.optJSONArray("items")
        val artistNames = if (artistsArr != null) {
            (0 until artistsArr.length()).mapNotNull {
                val a = artistsArr.optJSONObject(it)
                a?.optJSONObject("profile")?.optString("name") ?: a?.optString("name")
            }.filter { it.isNotBlank() }.joinToString(", ")
        } else ""
        val img = albumObj?.optJSONObject("coverArt")?.optJSONArray("sources")?.optJSONObject(0)?.optString("url")
            ?: albumObj?.optJSONArray("images")?.optJSONObject(0)?.optString("url")
            ?: ""
        val dur = d.optJSONObject("trackDuration")?.optLong("totalMilliseconds", 0L)
            ?: d.optJSONObject("duration")?.optLong("totalMilliseconds", 0L)
            ?: 0L
        return SpotifyTrack(
            id = id,
            uri = uri.ifBlank { "spotify:track:$id" },
            name = d.optString("name"),
            artist = artistNames,
            albumName = albumObj?.optString("name").orEmpty(),
            albumId = albumObj?.optString("uri").orEmpty().substringAfterLast(":"),
            imageUrl = img,
            durationMs = dur
        )
    }

    private fun parsePathfinderLibrary(data: JSONObject?): LibraryData {
        val items = data?.optJSONObject("me")?.optJSONObject("libraryV3")?.optJSONArray("items")
            ?: return LibraryData()
        val playlists = mutableListOf<SpotifyPlaylist>()
        val albums = mutableListOf<SpotifyAlbum>()
        val artists = mutableListOf<SpotifyArtist>()
        for (i in 0 until items.length()) {
            val row = items.optJSONObject(i) ?: continue
            val item = row.optJSONObject("item") ?: row
            var d = item.optJSONObject("data") ?: item
            if (d.optString("uri").isBlank()) {
                d.optJSONObject("data")?.let { d = it }
            }
            val uri = listOf(
                d.optString("uri"),
                item.optString("_uri"),
                item.optString("uri"),
                row.optString("uri")
            ).firstOrNull { it.isNotBlank() }.orEmpty()
            val id = uri.substringAfterLast(":")
            if (id.isBlank()) continue
            when {
                uri.contains(":playlist:") -> {
                    val img = d.optJSONObject("images")?.optJSONArray("items")?.optJSONObject(0)
                        ?.optJSONArray("sources")?.optJSONObject(0)?.optString("url").orEmpty()
                    val owner = d.optJSONObject("ownerV2")?.optJSONObject("data")?.optString("name").orEmpty()
                    val count = d.optJSONObject("content")?.optInt("totalCount", 0) ?: 0
                    playlists.add(SpotifyPlaylist(id, uri, d.optString("name"), "", owner, img, count))
                }
                uri.contains(":album:") -> {
                    val img = d.optJSONObject("coverArt")?.optJSONArray("sources")?.optJSONObject(0)?.optString("url").orEmpty()
                    val artistNames = d.optJSONObject("artists")?.optJSONArray("items")?.let { arr ->
                        (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optJSONObject("profile")?.optString("name") }
                            .filter { it.isNotBlank() }.joinToString(", ")
                    }.orEmpty()
                    albums.add(SpotifyAlbum(id, uri, d.optString("name"), artistNames, img, "", 0))
                }
                uri.contains(":artist:") -> {
                    val name = d.optJSONObject("profile")?.optString("name").orEmpty()
                    val img = d.optJSONObject("visuals")?.optJSONObject("avatarImage")
                        ?.optJSONArray("sources")?.optJSONObject(0)?.optString("url").orEmpty()
                    artists.add(SpotifyArtist(id, uri, name, img))
                }
            }
        }
        return LibraryData(emptyList(), playlists, albums, artists)
    }

    private fun unwrapNode(obj: JSONObject?): JSONObject? {
        if (obj == null) return null
        return obj.optJSONObject("item")?.optJSONObject("data")
            ?: obj.optJSONObject("data")
            ?: obj.optJSONObject("item")
            ?: obj
    }

    private fun parsePathfinderSearch(searchV2: JSONObject): SearchResults {
        val tracks = mutableListOf<SpotifyTrack>()
        val tracksArr = (searchV2.optJSONObject("tracksV2") ?: searchV2.optJSONObject("tracks"))?.optJSONArray("items")
        if (tracksArr != null) {
            for (i in 0 until tracksArr.length()) {
                val d = unwrapNode(tracksArr.optJSONObject(i)) ?: continue
                val uri = d.optString("uri")
                val id = d.optString("id").ifBlank { uri.substringAfterLast(":") }
                if (id.isBlank()) continue
                val albumObj = d.optJSONObject("albumOfTrack") ?: d.optJSONObject("album")
                val artistsArr = d.optJSONObject("artists")?.optJSONArray("items")
                val artistNames = if (artistsArr != null) {
                    (0 until artistsArr.length()).mapNotNull {
                        val a = artistsArr.optJSONObject(it)
                        a?.optJSONObject("profile")?.optString("name")
                            ?: a?.optString("name")
                    }.filter { it.isNotBlank() }.joinToString(", ")
                } else ""
                val img = albumObj?.optJSONObject("coverArt")?.optJSONArray("sources")?.optJSONObject(0)?.optString("url")
                    ?: albumObj?.optJSONArray("images")?.optJSONObject(0)?.optString("url")
                    ?: ""
                tracks.add(
                    SpotifyTrack(
                        id = id,
                        uri = uri.ifBlank { "spotify:track:$id" },
                        name = d.optString("name"),
                        artist = artistNames,
                        albumName = albumObj?.optString("name").orEmpty(),
                        albumId = albumObj?.optString("uri").orEmpty().substringAfterLast(":"),
                        imageUrl = img,
                        durationMs = d.optJSONObject("duration")?.optLong("totalMilliseconds", 0L) ?: 0L
                    )
                )
            }
        }

        val artists = mutableListOf<SpotifyArtist>()
        val artistsArr = searchV2.optJSONObject("artists")?.optJSONArray("items")
        if (artistsArr != null) {
            for (i in 0 until artistsArr.length()) {
                val d = unwrapNode(artistsArr.optJSONObject(i)) ?: continue
                val uri = d.optString("uri")
                val id = uri.substringAfterLast(":")
                if (id.isBlank()) continue
                val name = d.optJSONObject("profile")?.optString("name").orEmpty().ifBlank { d.optString("name") }
                val img = d.optJSONObject("visuals")?.optJSONObject("avatarImage")
                    ?.optJSONArray("sources")?.optJSONObject(0)?.optString("url").orEmpty()
                artists.add(SpotifyArtist(id = id, uri = uri, name = name, imageUrl = img))
            }
        }

        val albums = mutableListOf<SpotifyAlbum>()
        val albumsArr = (searchV2.optJSONObject("albumsV2") ?: searchV2.optJSONObject("albums"))?.optJSONArray("items")
        if (albumsArr != null) {
            for (i in 0 until albumsArr.length()) {
                val d = unwrapNode(albumsArr.optJSONObject(i)) ?: continue
                val uri = d.optString("uri")
                val id = uri.substringAfterLast(":")
                if (id.isBlank()) continue
                val aArr = d.optJSONObject("artists")?.optJSONArray("items")
                val artistNames = if (aArr != null) {
                    (0 until aArr.length()).mapNotNull {
                        val a = aArr.optJSONObject(it)
                        a?.optJSONObject("profile")?.optString("name")
                            ?: a?.optString("name")
                    }.filter { it.isNotBlank() }.joinToString(", ")
                } else ""
                val img = d.optJSONObject("coverArt")?.optJSONArray("sources")?.optJSONObject(0)?.optString("url").orEmpty()
                val year = d.optJSONObject("date")?.optInt("year", 0)?.takeIf { it > 0 }?.toString().orEmpty()
                albums.add(SpotifyAlbum(id = id, uri = uri, name = d.optString("name"), artist = artistNames, imageUrl = img, releaseYear = year, trackCount = 0))
            }
        }

        val playlists = mutableListOf<SpotifyPlaylist>()
        val plArr = searchV2.optJSONObject("playlists")?.optJSONArray("items")
        if (plArr != null) {
            for (i in 0 until plArr.length()) {
                val d = unwrapNode(plArr.optJSONObject(i)) ?: continue
                val uri = d.optString("uri")
                val id = uri.substringAfterLast(":")
                if (id.isBlank()) continue
                val img = d.optJSONObject("images")?.optJSONArray("items")?.optJSONObject(0)
                    ?.optJSONArray("sources")?.optJSONObject(0)?.optString("url").orEmpty()
                val owner = d.optJSONObject("ownerV2")?.optJSONObject("data")?.optString("name").orEmpty()
                playlists.add(SpotifyPlaylist(id = id, uri = uri, name = d.optString("name"), description = d.optString("description"), owner = owner, imageUrl = img, trackCount = 0))
            }
        }

        return SearchResults(tracks = tracks, artists = artists, albums = albums, playlists = playlists)
    }
}
