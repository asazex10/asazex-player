package com.asazex.player.data

import android.content.Context
import com.asazex.player.util.MediaFileOps

/**
 * Local user playlists, stored in private SharedPreferences.
 * Same key/format since v1.x (name + MediaStore video ids), so
 * playlists made by older versions carry over untouched.
 */
class PlaylistStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun playlists(): List<MediaFileOps.Playlist> =
        MediaFileOps.parsePlaylists(prefs.getString(KEY_PLAYLISTS, null))

    private fun save(playlists: List<MediaFileOps.Playlist>) {
        prefs.edit()
            .putString(KEY_PLAYLISTS, MediaFileOps.serializePlaylists(playlists))
            .apply()
    }

    fun addVideo(playlistName: String, videoId: Long) {
        save(MediaFileOps.addToPlaylist(playlists(), playlistName, videoId))
    }

    /** v5.0: add many at once (deduped). Returns how many were new. */
    fun addVideos(playlistName: String, videoIds: List<Long>): Int {
        val (updated, added) =
            MediaFileOps.addManyToPlaylist(playlists(), playlistName, videoIds)
        save(updated)
        return added
    }

    /** v5.0: create an empty playlist. False = blank/taken name. */
    fun create(playlistName: String): Boolean {
        val updated = MediaFileOps.createPlaylist(playlists(), playlistName)
            ?: return false
        save(updated)
        return true
    }

    fun removeVideo(playlistName: String, videoId: Long) {
        save(MediaFileOps.removeFromPlaylist(playlists(), playlistName, videoId))
    }

    /** v5.0: rename, keeping videos. False = blank/taken name. */
    fun rename(oldName: String, newName: String): Boolean {
        val updated = MediaFileOps.renamePlaylist(playlists(), oldName, newName)
            ?: return false
        save(updated)
        return true
    }

    fun delete(playlistName: String) {
        save(MediaFileOps.deletePlaylist(playlists(), playlistName))
    }

    companion object {
        private const val PREFS = "playlists"
        private const val KEY_PLAYLISTS = "playlists_v1"
    }
}
