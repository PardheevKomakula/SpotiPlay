package com.project.lol.data

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaylistPagingTest {
    private fun page(offset: Int, vararg ids: String) = JSONObject().apply {
        put("offset", offset)
        put("items", JSONArray(ids.map { JSONObject().put("id", it) }))
    }

    private fun parse(row: JSONObject): SpotifyTrack? {
        val id = row.getString("id")
        if (id.isBlank()) return null
        return SpotifyTrack(id, "spotify:track:$id", id, "", "", "", "", 0)
    }

    @Test fun advancesByRawRowsAndPreservesRepeatedSongs() = runBlocking {
        val tracks = SpotifyRepository.readPlaylistPages(page(0, "a", ""), 4, ::parse) { offset ->
            assertEquals(2, offset)
            page(offset, "a", "b")
        }
        assertEquals(listOf("a", "a", "b"), tracks?.map { it.id })
    }

    @Test fun laterPageFailureIsNotACompletePlaylist() = runBlocking {
        assertNull(SpotifyRepository.readPlaylistPages(page(0, "a"), 2, ::parse) { null })
    }

    @Test fun rejectsRepeatedOrNonAdvancingPages() = runBlocking {
        assertNull(SpotifyRepository.readPlaylistPages(page(0, "a"), 2, ::parse) { page(0, "a") })
        assertNull(SpotifyRepository.readPlaylistPages(page(0), 2, ::parse) { error("No progress") })
    }

    @Test fun restFollowsNextUntilExplicitEnd() = runBlocking {
        val first = page(0, "a").put("next", "next page")
        val result = SpotifyRepository.readPlaylistPages(first, -1, ::parse) { offset ->
            assertEquals(1, offset)
            page(1, "b").put("next", JSONObject.NULL)
        }
        assertEquals(listOf("a", "b"), result?.map { it.id })
    }
}
