package com.project.lol.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.project.lol.data.AlbumDetails
import com.project.lol.data.HomeItem
import com.project.lol.data.HomeItemType
import com.project.lol.data.HomeSection
import com.project.lol.data.LibraryData
import com.project.lol.data.PlaylistDetails
import com.project.lol.data.SearchResults
import com.project.lol.data.SpotifyAlbum
import com.project.lol.data.SpotifyArtist
import com.project.lol.data.SpotifyPlaylist
import com.project.lol.data.SpotifyRepository
import com.project.lol.data.SpotifyTrack
import com.project.lol.data.SpotifyUserProfile
import com.project.lol.engine.PlaybackUiState
import com.project.lol.engine.SpotifyEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar

private val SpotifyGreen = Color(0xFF1DB954)
private val SpotifyBg = Color(0xFF121212)
private val SpotifySurface = Color(0xFF1E1E1E)
private val SpotifyCard = Color(0xFF282828)
private val SpotifySubtext = Color(0xFFB3B3B3)

sealed class AppRoute {
    data object Home : AppRoute()
    data object Search : AppRoute()
    data object Library : AppRoute()
    data class PlaylistDetail(val id: String, val titleHint: String = "") : AppRoute()
    data class AlbumDetail(val id: String, val titleHint: String = "") : AppRoute()
    data class ArtistDetail(val id: String, val nameHint: String = "") : AppRoute()
}

@Composable
fun NativeSpotifyShell(
    currentRoute: AppRoute,
    fullPlayerOpen: Boolean,
    onFullPlayerChange: (Boolean) -> Unit,
    onSelectTab: (AppRoute) -> Unit,
    onNavigate: (AppRoute) -> Unit,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenWebLogin: () -> Unit
) {
    val playback by SpotifyEngine.playbackState.collectAsState()
    val auth by SpotifyEngine.authState.collectAsState()
    val engineProfile by SpotifyEngine.userProfile.collectAsState()
    val scrapedHome by SpotifyEngine.scrapedHomeSections.collectAsState()
    val scrapedLibrary by SpotifyEngine.scrapedLibraryData.collectAsState()
    val hashVersion by SpotifyEngine.hashVersion.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var apiProfile by remember { mutableStateOf<SpotifyUserProfile?>(null) }
    val userProfile = engineProfile ?: apiProfile
    var homeSections by remember { mutableStateOf(SpotifyRepository.loadCachedHome(context)) }
    var homeLoading by remember { mutableStateOf(false) }
    var homeError by remember { mutableStateOf<String?>(null) }
    var libraryData by remember { mutableStateOf(LibraryData()) }
    var libraryLoading by remember { mutableStateOf(false) }
    var libraryError by remember { mutableStateOf<String?>(null) }

    // Apply live scraped Home shelves from headless GeckoView only if we don't already have fuller Pathfinder shelves
    LaunchedEffect(scrapedHome) {
        if (scrapedHome.isNotEmpty() && (homeSections.isEmpty() || scrapedHome.size >= homeSections.size)) {
            homeSections = scrapedHome
            homeError = null
            homeLoading = false
            SpotifyRepository.saveCachedHome(context, scrapedHome)
        }
    }

    // Fetch User Profile & Pathfinder Home once Bearer token + Pathfinder hashes are captured
    LaunchedEffect(auth.accessToken, hashVersion) {
        if (auth.hasValidTokens) {
            if (userProfile == null) {
                apiProfile = SpotifyRepository.fetchUserProfile()
            }
            if (homeSections.isEmpty()) homeLoading = true
            val fresh = SpotifyRepository.fetchHomeSections(context)
            if (fresh.isNotEmpty()) {
                homeSections = fresh
                homeError = null
            }
            homeLoading = false
        }
    }

    LaunchedEffect(auth.accessToken, hashVersion, scrapedLibrary) {
        if (auth.hasValidTokens) {
            if (libraryData.playlists.isNotEmpty() || libraryData.likedSongs.isNotEmpty()) {
                return@LaunchedEffect
            }
            libraryLoading = true
            val freshLib = SpotifyRepository.fetchLibrary()
            libraryData = freshLib
            libraryError = if (freshLib.playlists.isEmpty() && freshLib.albums.isEmpty() && freshLib.artists.isEmpty()) {
                SpotifyRepository.lastLibraryError
            } else null
            libraryLoading = false
        } else if (scrapedLibrary.playlists.isNotEmpty() || scrapedLibrary.albums.isNotEmpty() || scrapedLibrary.artists.isNotEmpty()) {
            libraryData = scrapedLibrary
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SpotifyBg)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                when (currentRoute) {
                    AppRoute.Home -> HomeScreen(
                        userProfile = userProfile,
                        sections = homeSections,
                        isLoading = homeLoading,
                        errorText = homeError,
                        onRefresh = {
                            scope.launch {
                                homeLoading = true
                                apiProfile = SpotifyRepository.fetchUserProfile()
                                val fresh = SpotifyRepository.fetchHomeSections(context)
                                if (fresh.isNotEmpty()) {
                                    homeSections = fresh
                                    homeError = null
                                } else {
                                    homeError = SpotifyRepository.lastApiError ?: "Could not load Home feed"
                                }
                                homeLoading = false
                            }
                        },
                        onOpenSettings = onOpenSettings,
                        onOpenWebLogin = onOpenWebLogin,
                        onItemClick = { item ->
                            when (item.type) {
                                HomeItemType.TRACK    -> SpotifyEngine.playUrl(item.webUrl)
                                HomeItemType.PLAYLIST -> onNavigate(AppRoute.PlaylistDetail(item.id, item.title))
                                HomeItemType.ALBUM    -> onNavigate(AppRoute.AlbumDetail(item.id, item.title))
                                HomeItemType.ARTIST   -> onNavigate(AppRoute.ArtistDetail(item.id, item.title))
                            }
                        }
                    )

                    AppRoute.Search -> SearchScreen(
                        onPlayTrack = { SpotifyEngine.playUrl(it.webUrl, it.name, it.artist, it.imageUrl) },
                        onOpenPlaylist = { onNavigate(AppRoute.PlaylistDetail(it.id, it.name)) },
                        onOpenAlbum = { onNavigate(AppRoute.AlbumDetail(it.id, it.name)) },
                        onOpenArtist = { onNavigate(AppRoute.ArtistDetail(it.id, it.name)) }
                    )

                    AppRoute.Library -> LibraryScreen(
                        data = libraryData,
                        isLoading = libraryLoading,
                        errorText = libraryError,
                        onRefresh = {
                            scope.launch {
                                libraryLoading = true
                                val freshLib = SpotifyRepository.fetchLibrary()
                                libraryData = freshLib
                                libraryError = if (freshLib.playlists.isEmpty() && freshLib.albums.isEmpty() && freshLib.artists.isEmpty()) {
                                    SpotifyRepository.lastLibraryError
                                } else null
                                libraryLoading = false
                            }
                        },
                        onPlayTrack = { SpotifyEngine.playUrl(it.webUrl, it.name, it.artist, it.imageUrl) },
                        onOpenPlaylist = { onNavigate(AppRoute.PlaylistDetail(it.id, it.name)) },
                        onOpenAlbum = { onNavigate(AppRoute.AlbumDetail(it.id, it.name)) },
                        onOpenArtist = { onNavigate(AppRoute.ArtistDetail(it.id, it.name)) }
                    )

                    is AppRoute.PlaylistDetail -> PlaylistDetailScreen(
                        playlistId = currentRoute.id,
                        titleHint = currentRoute.titleHint,
                        onBack = onBack,
                        onPlayTrack = { SpotifyEngine.playUrl(it.webUrl, it.name, it.artist, it.imageUrl) },
                        onPlayPlaylist = { SpotifyEngine.playUrl("https://open.spotify.com/playlist/${currentRoute.id}") }
                    )

                    is AppRoute.AlbumDetail -> AlbumDetailScreen(
                        albumId = currentRoute.id,
                        titleHint = currentRoute.titleHint,
                        onBack = onBack,
                        onPlayTrack = { SpotifyEngine.playUrl(it.webUrl, it.name, it.artist, it.imageUrl) },
                        onPlayAlbum = { SpotifyEngine.playUrl("https://open.spotify.com/album/${currentRoute.id}") }
                    )

                    is AppRoute.ArtistDetail -> ArtistDetailScreen(
                        artistId = currentRoute.id,
                        nameHint = currentRoute.nameHint,
                        onBack = onBack,
                        onPlayTrack = { SpotifyEngine.playUrl(it.webUrl, it.name, it.artist, it.imageUrl) }
                    )
                }
            }

            if (playback.title.isNotBlank()) {
                NativeMiniPlayer(
                    state = playback,
                    onClick = { onFullPlayerChange(true) }
                )
            }

            NavigationBar(
                containerColor = Color(0xF5121212),
                contentColor = Color.White
            ) {
                val navColors = NavigationBarItemDefaults.colors(
                    selectedIconColor = Color.White,
                    selectedTextColor = Color.White,
                    unselectedIconColor = SpotifySubtext,
                    unselectedTextColor = SpotifySubtext,
                    indicatorColor = Color.Transparent
                )
                NavigationBarItem(
                    selected = currentRoute is AppRoute.Home,
                    onClick = { onSelectTab(AppRoute.Home) },
                    icon = { Icon(Icons.Rounded.Home, contentDescription = "Home") },
                    label = { Text("Home", fontSize = 11.sp) },
                    colors = navColors
                )
                NavigationBarItem(
                    selected = currentRoute is AppRoute.Search,
                    onClick = { onSelectTab(AppRoute.Search) },
                    icon = { Icon(Icons.Rounded.Search, contentDescription = "Search") },
                    label = { Text("Search", fontSize = 11.sp) },
                    colors = navColors
                )
                NavigationBarItem(
                    selected = currentRoute is AppRoute.Library,
                    onClick = { onSelectTab(AppRoute.Library) },
                    icon = { Icon(Icons.Rounded.LibraryMusic, contentDescription = "Library") },
                    label = { Text("Library", fontSize = 11.sp) },
                    colors = navColors
                )
            }
        }

        AnimatedVisibility(
            visible = fullPlayerOpen && playback.title.isNotBlank(),
            enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { it }) + fadeOut()
        ) {
            FullScreenPlayerSheet(
                state = playback,
                onDismiss = { onFullPlayerChange(false) }
            )
        }
    }
}

@Composable
private fun HomeScreen(
    userProfile: SpotifyUserProfile?,
    sections: List<HomeSection>,
    isLoading: Boolean,
    errorText: String?,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenWebLogin: () -> Unit,
    onItemClick: (HomeItem) -> Unit
) {
    val greeting = remember {
        when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            else -> "Good evening"
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    if (userProfile != null && userProfile.imageUrl.isNotBlank()) {
                        ArtworkBox(
                            url = userProfile.imageUrl,
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .clickable(onClick = onOpenWebLogin)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                    }
                    Column {
                        Text(
                            text = greeting,
                            color = Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            text = if (userProfile != null) {
                                "${userProfile.displayName} • ${userProfile.product.replaceFirstChar { it.uppercase() }}"
                            } else {
                                "Not signed in / Guest session"
                            },
                            color = if (userProfile != null) SpotifyGreen else SpotifySubtext,
                            fontSize = 12.sp
                        )
                    }
                }
                Row {
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", tint = Color.White)
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Settings", tint = SpotifyGreen)
                    }
                }
            }
        }

        if (userProfile == null && !isLoading && errorText != null) {
            item {
                Surface(
                    color = SpotifyCard,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Couldn’t load Home",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = errorText,
                            color = SpotifySubtext,
                            fontSize = 12.5.sp
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = onOpenWebLogin,
                                colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen, contentColor = Color.Black),
                                shape = CircleShape
                            ) {
                                Text("Open Account / Web", fontWeight = FontWeight.Bold)
                            }
                            Button(
                                onClick = onRefresh,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3A3A3A), contentColor = Color.White),
                                shape = CircleShape
                            ) {
                                Text("Retry")
                            }
                        }
                    }
                }
            }
        }

        if (isLoading && sections.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 80.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = SpotifyGreen)
                }
            }
        }

        val quickItems = sections.firstOrNull()?.items?.take(6).orEmpty()
        if (quickItems.isNotEmpty()) {
            item {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    quickItems.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            pair.forEach { item ->
                                QuickPickCard(
                                    item = item,
                                    modifier = Modifier.weight(1f),
                                    onClick = { onItemClick(item) }
                                )
                            }
                            if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }

        items(sections, key = { it.title }) { section ->
            Text(
                text = section.title,
                color = Color.White,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
            )
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(section.items, key = { "${section.title}_${it.id}" }) { item ->
                    HomeCarouselCard(item = item, onClick = { onItemClick(item) })
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
        }
    }
}

@Composable
private fun QuickPickCard(item: HomeItem, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        color = SpotifyCard,
        shape = RoundedCornerShape(6.dp),
        modifier = modifier
            .height(56.dp)
            .clickable(onClick = onClick)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ArtworkBox(url = item.imageUrl, modifier = Modifier.size(56.dp))
            Text(
                text = item.title,
                color = Color.White,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 10.dp)
            )
        }
    }
}

@Composable
private fun HomeCarouselCard(item: HomeItem, onClick: () -> Unit) {
    val isArtist = item.type == HomeItemType.ARTIST
    Column(
        modifier = Modifier
            .width(142.dp)
            .clickable(onClick = onClick)
    ) {
        ArtworkBox(
            url = item.imageUrl,
            modifier = Modifier
                .size(142.dp)
                .clip(if (isArtist) CircleShape else RoundedCornerShape(8.dp))
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = item.title,
            color = Color.White,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (item.subtitle.isNotBlank()) {
            Text(
                text = item.subtitle,
                color = SpotifySubtext,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SearchScreen(
    onPlayTrack: (SpotifyTrack) -> Unit,
    onOpenPlaylist: (SpotifyPlaylist) -> Unit,
    onOpenAlbum: (SpotifyAlbum) -> Unit,
    onOpenArtist: (SpotifyArtist) -> Unit
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val dismissKeyboard = {
        keyboardController?.hide()
        focusManager.clearFocus()
    }
    val importedHistory by SpotifyEngine.importedSearchHistory.collectAsState()
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(SearchResults()) }
    var isSearching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var selectedFilter by remember { mutableStateOf("All") }
    var history by remember { mutableStateOf(SpotifyRepository.loadSearchHistory(context)) }

    LaunchedEffect(importedHistory) {
        if (importedHistory.isNotEmpty() && history.isEmpty()) {
            var merged = history
            importedHistory.reversed().forEach { merged = SpotifyRepository.addSearchHistory(context, it) }
            history = merged
        }
    }

    LaunchedEffect(query) {
        if (query.isBlank()) {
            results = SearchResults()
            searchError = null
            isSearching = false
            return@LaunchedEffect
        }
        delay(320)
        isSearching = true
        searchError = null
        results = SpotifyRepository.search(query)
        if (results.tracks.isEmpty() && results.artists.isEmpty() && results.albums.isEmpty() && results.playlists.isEmpty()) {
            searchError = SpotifyRepository.lastApiError
        }
        isSearching = false
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Text(
            text = "Search",
            color = Color.White,
            fontSize = 24.sp,
            fontWeight = FontWeight.ExtraBold,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
        )

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Songs, artists, albums, playlists", color = SpotifySubtext) },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = Color.White) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Rounded.Close, contentDescription = "Clear", tint = Color.White)
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(10.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = Color(0xFF242424),
                unfocusedContainerColor = Color(0xFF242424),
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = SpotifyGreen,
                unfocusedBorderColor = Color.Transparent,
                cursorColor = SpotifyGreen
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
        )

        if (query.isNotBlank()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(listOf("All", "Songs", "Artists", "Albums", "Playlists")) { chip ->
                    FilterChip(
                        selected = selectedFilter == chip,
                        onClick = { selectedFilter = chip },
                        label = { Text(chip) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = SpotifyGreen,
                            selectedLabelColor = Color.Black,
                            containerColor = SpotifyCard,
                            labelColor = Color.White
                        )
                    )
                }
            }
        }

        if (isSearching) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = SpotifyGreen)
            }
        } else if (query.isBlank()) {
            if (history.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Rounded.Search,
                            contentDescription = null,
                            tint = SpotifySubtext,
                            modifier = Modifier.size(48.dp)
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text("Play what you love", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text("Search for songs, artists, albums, or playlists", color = SpotifySubtext, fontSize = 13.sp)
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Recent searches", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            Text(
                                text = "Clear",
                                color = SpotifySubtext,
                                fontSize = 13.sp,
                                modifier = Modifier.clickable {
                                    SpotifyRepository.clearSearchHistory(context)
                                    history = emptyList()
                                }
                            )
                        }
                    }
                    items(history, key = { "hist_${it.type}_${it.id}" }) { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    dismissKeyboard()
                                    history = SpotifyRepository.addSearchHistory(context, item)
                                    when (item.type) {
                                        HomeItemType.TRACK    -> SpotifyEngine.playUrl(item.webUrl)
                                        HomeItemType.PLAYLIST -> onOpenPlaylist(SpotifyPlaylist(item.id, item.uri, item.title, "", "", item.imageUrl, 0))
                                        HomeItemType.ALBUM    -> onOpenAlbum(SpotifyAlbum(item.id, item.uri, item.title, item.subtitle, item.imageUrl, "", 0))
                                        HomeItemType.ARTIST   -> onOpenArtist(SpotifyArtist(item.id, item.uri, item.title, item.imageUrl))
                                    }
                                }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ArtworkBox(
                                url = item.imageUrl,
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(if (item.type == HomeItemType.ARTIST) CircleShape else RoundedCornerShape(6.dp))
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.title, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(item.subtitle, color = SpotifySubtext, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(onClick = { history = SpotifyRepository.removeSearchHistory(context, item) }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Remove", tint = SpotifySubtext, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        } else {
            val isEmptyAll = results.tracks.isEmpty() && results.artists.isEmpty() &&
                results.albums.isEmpty() && results.playlists.isEmpty()
            if (isEmptyAll) {
                Box(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = searchError ?: "No results found for \"$query\"",
                        color = SpotifySubtext,
                        fontSize = 14.sp
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    if (selectedFilter == "All" || selectedFilter == "Songs") {
                        items(results.tracks, key = { "tr_${it.id}" }) { track ->
                            TrackRow(track = track, onClick = {
                                dismissKeyboard()
                                history = SpotifyRepository.addSearchHistory(
                                    context,
                                    HomeItem(track.id, track.uri, track.name, "Song • ${track.artist}", track.imageUrl, HomeItemType.TRACK)
                                )
                                onPlayTrack(track)
                            })
                        }
                    }
                    if (selectedFilter == "All" || selectedFilter == "Artists") {
                        items(results.artists, key = { "ar_${it.id}" }) { artist ->
                            SimpleEntityRow(
                                title = artist.name,
                                subtitle = "Artist",
                                imageUrl = artist.imageUrl,
                                circular = true,
                                onClick = {
                                    dismissKeyboard()
                                    history = SpotifyRepository.addSearchHistory(
                                        context,
                                        HomeItem(artist.id, artist.uri, artist.name, "Artist", artist.imageUrl, HomeItemType.ARTIST)
                                    )
                                    onOpenArtist(artist)
                                }
                            )
                        }
                    }
                    if (selectedFilter == "All" || selectedFilter == "Albums") {
                        items(results.albums, key = { "al_${it.id}" }) { album ->
                            SimpleEntityRow(
                                title = album.name,
                                subtitle = "Album • ${album.artist}",
                                imageUrl = album.imageUrl,
                                onClick = {
                                    dismissKeyboard()
                                    history = SpotifyRepository.addSearchHistory(
                                        context,
                                        HomeItem(album.id, album.uri, album.name, "Album • ${album.artist}", album.imageUrl, HomeItemType.ALBUM)
                                    )
                                    onOpenAlbum(album)
                                }
                            )
                        }
                    }
                    if (selectedFilter == "All" || selectedFilter == "Playlists") {
                        items(results.playlists, key = { "pl_${it.id}" }) { playlist ->
                            SimpleEntityRow(
                                title = playlist.name,
                                subtitle = "Playlist • ${playlist.owner}",
                                imageUrl = playlist.imageUrl,
                                onClick = {
                                    dismissKeyboard()
                                    history = SpotifyRepository.addSearchHistory(
                                        context,
                                        HomeItem(playlist.id, playlist.uri, playlist.name, "Playlist • ${playlist.owner}", playlist.imageUrl, HomeItemType.PLAYLIST)
                                    )
                                    onOpenPlaylist(playlist)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryScreen(
    data: LibraryData,
    isLoading: Boolean,
    errorText: String? = null,
    onRefresh: () -> Unit,
    onPlayTrack: (SpotifyTrack) -> Unit,
    onOpenPlaylist: (SpotifyPlaylist) -> Unit,
    onOpenAlbum: (SpotifyAlbum) -> Unit,
    onOpenArtist: (SpotifyArtist) -> Unit
) {
    var filter by remember { mutableStateOf("Playlists") }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Your Library", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
            IconButton(onClick = onRefresh) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", tint = Color.White)
            }
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(listOf("Playlists", "Liked Songs", "Albums", "Artists")) { chip ->
                FilterChip(
                    selected = filter == chip,
                    onClick = { filter = chip },
                    label = { Text(chip) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = SpotifyGreen,
                        selectedLabelColor = Color.Black,
                        containerColor = SpotifyCard,
                        labelColor = Color.White
                    )
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (!isLoading && errorText != null && data.playlists.isEmpty() && data.albums.isEmpty() && data.artists.isEmpty()) {
            Surface(
                color = SpotifyCard,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Library notice: $errorText",
                        color = SpotifySubtext,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Retry",
                        color = SpotifyGreen,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.5.sp,
                        modifier = Modifier.clickable(onClick = onRefresh)
                    )
                }
            }
        }

        if (isLoading && data.playlists.isEmpty() && data.likedSongs.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = SpotifyGreen)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                when (filter) {
                    "Liked Songs" -> {
                        items(data.likedSongs, key = { "liked_${it.id}" }) { track ->
                            TrackRow(track = track, onClick = { onPlayTrack(track) })
                        }
                    }
                    "Playlists" -> {
                        item {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { filter = "Liked Songs" }
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(56.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(
                                            Brush.linearGradient(listOf(Color(0xFF450AF5), Color(0xFFC4EFD9)))
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Rounded.Favorite, contentDescription = null, tint = Color.White)
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text("Liked Songs", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                    Text("${data.likedSongs.size} songs", color = SpotifySubtext, fontSize = 12.5.sp)
                                }
                            }
                        }
                        items(data.playlists, key = { "lib_pl_${it.id}" }) { pl ->
                            val sub = when {
                                pl.trackCount > 0 -> "Playlist • ${pl.trackCount} tracks"
                                pl.owner.isNotBlank() -> "Playlist • ${pl.owner}"
                                else -> "Playlist"
                            }
                            SimpleEntityRow(
                                title = pl.name,
                                subtitle = sub,
                                imageUrl = pl.imageUrl,
                                onClick = { onOpenPlaylist(pl) }
                            )
                        }
                    }
                    "Albums" -> {
                        items(data.albums, key = { "lib_al_${it.id}" }) { al ->
                            SimpleEntityRow(
                                title = al.name,
                                subtitle = "Album • ${al.artist}",
                                imageUrl = al.imageUrl,
                                onClick = { onOpenAlbum(al) }
                            )
                        }
                    }
                    "Artists" -> {
                        items(data.artists, key = { "lib_ar_${it.id}" }) { ar ->
                            SimpleEntityRow(
                                title = ar.name,
                                subtitle = "Artist",
                                imageUrl = ar.imageUrl,
                                circular = true,
                                onClick = { onOpenArtist(ar) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistDetailScreen(
    playlistId: String,
    titleHint: String,
    onBack: () -> Unit,
    onPlayTrack: (SpotifyTrack) -> Unit,
    onPlayPlaylist: () -> Unit
) {
    var details by remember(playlistId) { mutableStateOf<PlaylistDetails?>(null) }
    var loading by remember(playlistId) { mutableStateOf(true) }

    var attempt by remember(playlistId) { mutableStateOf(0) }
    LaunchedEffect(playlistId, attempt) {
        loading = true
        details = SpotifyRepository.fetchPlaylistDetails(playlistId)
        loading = false
    }

    if (!loading && details == null) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Couldn’t load this playlist.", color = Color.White)
            Button(onClick = { attempt++ }) { Text("Retry") }
            androidx.compose.material3.TextButton(onClick = onBack) { Text("Go back") }
        }
        return
    }

    DetailScaffold(
        title = details?.playlist?.name ?: titleHint,
        subtitle = details?.playlist?.let { "By ${it.owner} • ${it.trackCount} tracks" }.orEmpty(),
        imageUrl = details?.playlist?.imageUrl.orEmpty(),
        tracks = details?.tracks.orEmpty(),
        isLoading = loading,
        onBack = onBack,
        onPlayAll = onPlayPlaylist,
        onPlayTrack = onPlayTrack
    )
}

@Composable
private fun AlbumDetailScreen(
    albumId: String,
    titleHint: String,
    onBack: () -> Unit,
    onPlayTrack: (SpotifyTrack) -> Unit,
    onPlayAlbum: () -> Unit
) {
    var details by remember(albumId) { mutableStateOf<AlbumDetails?>(null) }
    var loading by remember(albumId) { mutableStateOf(true) }

    LaunchedEffect(albumId) {
        loading = true
        details = SpotifyRepository.fetchAlbumDetails(albumId)
        loading = false
    }

    DetailScaffold(
        title = details?.album?.name ?: titleHint,
        subtitle = details?.album?.let { "${it.artist} • ${it.releaseYear}" }.orEmpty(),
        imageUrl = details?.album?.imageUrl.orEmpty(),
        tracks = details?.tracks.orEmpty(),
        isLoading = loading,
        onBack = onBack,
        onPlayAll = onPlayAlbum,
        onPlayTrack = onPlayTrack
    )
}

@Composable
private fun ArtistDetailScreen(
    artistId: String,
    nameHint: String,
    onBack: () -> Unit,
    onPlayTrack: (SpotifyTrack) -> Unit
) {
    var artist by remember(artistId) { mutableStateOf<SpotifyArtist?>(null) }
    var tracks by remember(artistId) { mutableStateOf<List<SpotifyTrack>>(emptyList()) }
    var loading by remember(artistId) { mutableStateOf(true) }

    LaunchedEffect(artistId) {
        loading = true
        val res = SpotifyRepository.fetchArtistTopTracks(artistId)
        artist = res.first
        tracks = res.second
        loading = false
    }

    DetailScaffold(
        title = artist?.name ?: nameHint,
        subtitle = "Popular Tracks",
        imageUrl = artist?.imageUrl.orEmpty(),
        tracks = tracks,
        isLoading = loading,
        onBack = onBack,
        onPlayAll = { tracks.firstOrNull()?.let(onPlayTrack) },
        onPlayTrack = onPlayTrack
    )
}

@Composable
private fun DetailScaffold(
    title: String,
    subtitle: String,
    imageUrl: String,
    tracks: List<SpotifyTrack>,
    isLoading: Boolean,
    onBack: () -> Unit,
    onPlayAll: () -> Unit,
    onPlayTrack: (SpotifyTrack) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                ArtworkBox(
                    url = imageUrl,
                    modifier = Modifier
                        .size(200.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(subtitle, color = SpotifySubtext, fontSize = 13.sp)
                }
                Spacer(modifier = Modifier.height(14.dp))
                Button(
                    onClick = onPlayAll,
                    colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen, contentColor = Color.Black),
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 28.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Play", fontWeight = FontWeight.Bold)
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }

        if (isLoading && tracks.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(40.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = SpotifyGreen)
                }
            }
        } else {
            items(tracks) { track ->
                TrackRow(track = track, onClick = { onPlayTrack(track) })
            }
        }
    }
}

@Composable
private fun TrackRow(track: SpotifyTrack, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ArtworkBox(
            url = track.imageUrl,
            modifier = Modifier
                .size(50.dp)
                .clip(RoundedCornerShape(6.dp))
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.name,
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = track.artist,
                color = SpotifySubtext,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (track.durationMs > 0L) {
            Text(
                text = formatMs(track.durationMs),
                color = SpotifySubtext,
                fontSize = 12.sp,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
    }
}

@Composable
private fun SimpleEntityRow(
    title: String,
    subtitle: String,
    imageUrl: String,
    circular: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ArtworkBox(
            url = imageUrl,
            modifier = Modifier
                .size(54.dp)
                .clip(if (circular) CircleShape else RoundedCornerShape(6.dp))
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = SpotifySubtext, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun NativeMiniPlayer(
    state: PlaybackUiState,
    onClick: () -> Unit
) {
    val progress = if (state.durationMs > 0L) {
        (state.positionMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f

    var totalDrag by remember { mutableFloatStateOf(0f) }
    Surface(
        color = Color(0xFF262626),
        shape = RoundedCornerShape(12.dp),
        shadowElevation = 8.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .pointerInput(state.title) {
                detectHorizontalDragGestures(
                    onDragStart = { totalDrag = 0f },
                    onHorizontalDrag = { _, dragAmount -> totalDrag += dragAmount },
                    onDragEnd = {
                        if (totalDrag < -90f) SpotifyEngine.next()
                        else if (totalDrag > 90f) SpotifyEngine.previous()
                    }
                )
            }
            .clickable(onClick = onClick)
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ArtworkBox(
                    url = state.albumArtUrl,
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(8.dp))
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.title,
                        color = Color.White,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = state.artist.ifBlank { "Spotify" },
                        color = SpotifySubtext,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = { SpotifyEngine.previous() }) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous", tint = Color.White)
                }
                Surface(
                    shape = CircleShape,
                    color = SpotifyGreen,
                    modifier = Modifier.size(38.dp)
                ) {
                    IconButton(onClick = { SpotifyEngine.togglePlayPause() }) {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = "Play/Pause",
                            tint = Color.Black
                        )
                    }
                }
                IconButton(onClick = { SpotifyEngine.next() }) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Next", tint = Color.White)
                }
            }
            LinearProgressIndicator(
                progress = { progress },
                color = SpotifyGreen,
                trackColor = Color(0x24FFFFFF),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp)
            )
        }
    }
}

@Composable
private fun FullScreenPlayerSheet(
    state: PlaybackUiState,
    onDismiss: () -> Unit
) {
    var dragging by remember { mutableStateOf(false) }
    var dragRatio by remember { mutableFloatStateOf(0f) }
    var showLyrics by remember { mutableStateOf(false) }
    var lyricsText by remember(state.title, state.artist) { mutableStateOf<String?>(null) }
    val lyricsLoading = showLyrics && lyricsText == null

    LaunchedEffect(showLyrics, state.title, state.artist) {
        if (showLyrics && lyricsText == null) {
            lyricsText = SpotifyRepository.fetchLyrics(state.title, state.artist) ?: "No lyrics found for this track."
        }
    }

    val liveRatio = if (state.durationMs > 0L) {
        (state.positionMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val shownRatio = if (dragging) dragRatio else liveRatio
    val hiResArt = remember(state.albumArtUrl) {
        state.albumArtUrl.replace("ab67616d00004851", "ab67616d0000b273")
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF2E2E2E), SpotifyBg)))
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(onClick = onDismiss) {
                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Close", tint = Color.White, modifier = Modifier.size(30.dp))
            }
            Text(
                text = "NOW PLAYING",
                color = SpotifySubtext,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.4.sp
            )
            IconButton(onClick = { showLyrics = !showLyrics }) {
                Icon(
                    imageVector = Icons.Rounded.Lyrics,
                    contentDescription = "Lyrics",
                    tint = if (showLyrics) SpotifyGreen else Color.White
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center
        ) {
            if (showLyrics) {
                Surface(
                    color = Color(0x33000000),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(vertical = 8.dp)
                ) {
                    if (lyricsLoading) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = SpotifyGreen)
                        }
                    } else {
                        Text(
                            text = lyricsText.orEmpty(),
                            color = Color.White,
                            fontSize = 16.sp,
                            lineHeight = 26.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(18.dp)
                        )
                    }
                }
            } else {
                ArtworkBox(
                    url = hiResArt,
                    modifier = Modifier
                        .fillMaxWidth(0.86f)
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(16.dp))
                )
            }
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = state.title,
                color = Color.White,
                fontSize = 22.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = state.artist.ifBlank { "Spotify" },
                color = SpotifySubtext,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(16.dp))
            Slider(
                value = shownRatio,
                onValueChange = {
                    dragging = true
                    dragRatio = it
                },
                onValueChangeFinished = {
                    dragging = false
                    if (state.durationMs > 0L) {
                        SpotifyEngine.seekTo((dragRatio * state.durationMs).toLong())
                    }
                },
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = SpotifyGreen,
                    inactiveTrackColor = Color(0x33FFFFFF)
                )
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val shownPos = if (dragging) (dragRatio * state.durationMs).toLong() else state.positionMs
                Text(formatMs(shownPos), color = SpotifySubtext, fontSize = 12.sp)
                Text(formatMs(state.durationMs), color = SpotifySubtext, fontSize = 12.sp)
            }
            Spacer(modifier = Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { SpotifyEngine.toggleShuffle() }) {
                    Icon(Icons.Rounded.Shuffle, contentDescription = "Shuffle", tint = SpotifySubtext)
                }
                IconButton(onClick = { SpotifyEngine.previous() }) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous", tint = Color.White, modifier = Modifier.size(36.dp))
                }
                Surface(
                    shape = CircleShape,
                    color = SpotifyGreen,
                    modifier = Modifier.size(66.dp)
                ) {
                    IconButton(onClick = { SpotifyEngine.togglePlayPause() }) {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = "Play/Pause",
                            tint = Color.Black,
                            modifier = Modifier.size(36.dp)
                        )
                    }
                }
                IconButton(onClick = { SpotifyEngine.next() }) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Next", tint = Color.White, modifier = Modifier.size(36.dp))
                }
                IconButton(onClick = { SpotifyEngine.toggleRepeat() }) {
                    Icon(Icons.Rounded.Repeat, contentDescription = "Repeat", tint = SpotifySubtext)
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun ArtworkBox(url: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.background(SpotifySurface),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = Color(0xFF555555),
            modifier = Modifier.size(24.dp)
        )
        if (url.isNotBlank()) {
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

private fun formatMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val m = totalSec / 60L
    val s = totalSec % 60L
    return "$m:${if (s < 10) "0" else ""}$s"
}
