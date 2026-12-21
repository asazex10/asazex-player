package com.asazex.player.data

import android.content.Context
import com.asazex.player.util.MediaFileOps

/** Local user playlists, stored in private SharedPreferences. */
class PlaylistStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun playlists(): List<MediaFileOps.Playlist> =
        MediaFileOps.parsePlaylists(prefs.getString(KEY_PLAYLISTS, null))

    fun addVideo(playlistName: String, videoId: Long) {
        val updated = MediaFileOps.addToPlaylist(playlists(), playlistName, videoId)
        prefs.edit()
            .putString(KEY_PLAYLISTS, MediaFileOps.serializePlaylists(updated))
            .apply()
    }

    companion object {
        private const val PREFS = "playlists"
        private const val KEY_PLAYLISTS = "playlists_v1"
    }
}
