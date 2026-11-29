package com.project.lol.data

enum class HomeItemType {
    TRACK,
    PLAYLIST,
    ALBUM,
    ARTIST
}

data class SpotifyTrack(
    val id: String,
    val uri: String,
    val name: String,
    val artist: String,
    val albumName: String,
    val albumId: String,
    val imageUrl: String,
    val durationMs: Long
) {
    val webUrl: String
        get() = "https://open.spotify.com/track/$id"
}

data class SpotifyPlaylist(
    val id: String,
    val uri: String,
    val name: String,
    val description: String,
    val owner: String,
    val imageUrl: String,
    val trackCount: Int
) {
    val webUrl: String
        get() = "https://open.spotify.com/playlist/$id"
}

data class SpotifyAlbum(
    val id: String,
    val uri: String,
    val name: String,
    val artist: String,
    val imageUrl: String,
    val releaseYear: String,
    val trackCount: Int
) {
    val webUrl: String
        get() = "https://open.spotify.com/album/$id"
}

data class SpotifyArtist(
    val id: String,
    val uri: String,
    val name: String,
    val imageUrl: String
) {
    val webUrl: String
        get() = "https://open.spotify.com/artist/$id"
}

data class HomeItem(
    val id: String,
    val uri: String,
    val title: String,
    val subtitle: String,
    val imageUrl: String,
    val type: HomeItemType
) {
    val webUrl: String
        get() = when (type) {
            HomeItemType.TRACK    -> "https://open.spotify.com/track/$id"
            HomeItemType.PLAYLIST -> "https://open.spotify.com/playlist/$id"
            HomeItemType.ALBUM    -> "https://open.spotify.com/album/$id"
            HomeItemType.ARTIST   -> "https://open.spotify.com/artist/$id"
        }
}

data class SpotifyUserProfile(
    val id: String,
    val displayName: String,
    val email: String,
    val product: String,
    val imageUrl: String
)

data class HomeSection(
    val title: String,
    val items: List<HomeItem>
)

data class SearchResults(
    val tracks: List<SpotifyTrack> = emptyList(),
    val artists: List<SpotifyArtist> = emptyList(),
    val albums: List<SpotifyAlbum> = emptyList(),
    val playlists: List<SpotifyPlaylist> = emptyList()
)

data class LibraryData(
    val likedSongs: List<SpotifyTrack> = emptyList(),
    val playlists: List<SpotifyPlaylist> = emptyList(),
    val albums: List<SpotifyAlbum> = emptyList(),
    val artists: List<SpotifyArtist> = emptyList()
)

data class PlaylistDetails(
    val playlist: SpotifyPlaylist,
    val tracks: List<SpotifyTrack>
)

data class AlbumDetails(
    val album: SpotifyAlbum,
    val tracks: List<SpotifyTrack>
)
