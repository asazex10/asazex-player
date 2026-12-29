package com.asazex.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.asazex.player.util.MediaControls

/**
 * Foreground service that owns the lock-screen / background media
 * controls: an active [MediaSession] (metadata + playback state with
 * ACTION_SEEK_TO, which is what makes Android show the draggable seek
 * bar with elapsed/total times on the lock screen) and a MediaStyle
 * notification with close / previous / play-pause / next actions.
 *
 * The ExoPlayer itself stays in PlayerActivity (the smallest robust
 * change: PiP, tools, vault and playlist all live there). This service
 * talks to it through [PlaybackHub], a same-process holder the activity
 * registers while it is alive. The service is only started while the
 * activity is in the foreground (background-play toggle, or onPause),
 * so foreground-service start restrictions are respected; later state
 * refreshes go through the running instance directly instead of
 * re-starting the service from the background.
 */
class PlaybackService : Service() {

    private var mediaSession: MediaSession? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Defensive (v2.1): media controls must NEVER crash the app.
        // Any failure here just disables lock-screen controls.
        try {
            createChannel()
            setupSession()
        } catch (e: Exception) {
            mediaSession = null
        }
    }

    private fun setupSession() {
        val session = MediaSession(this, SESSION_TAG)
        @Suppress("DEPRECATION")
        session.setFlags(
            MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
                MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
        )
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = dispatch { it.play() }
            override fun onPause() = dispatch { it.pause() }
            override fun onStop() = dispatch { it.close() }
            override fun onSkipToNext() = dispatch { it.next() }
            override fun onSkipToPrevious() = dispatch { it.previous() }
            override fun onSeekTo(pos: Long) = dispatch { it.seekTo(pos) }
            override fun onFastForward() = dispatch { it.seekBy(MediaControls.SEEK_STEP_MS) }
            override fun onRewind() = dispatch { it.seekBy(-MediaControls.SEEK_STEP_MS) }
        }, mainHandler)
        session.isActive = true
        mediaSession = session
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (MediaControls.ControlAction.fromIntentAction(intent?.action)) {
            MediaControls.ControlAction.CLOSE -> {
                // Stop playback, remove notification + session cleanly.
                // PlayerActivity.closeFromNotification() finishes the
                // activity, whose onDestroy stops this service; if the
                // activity is already gone, stop ourselves.
                val controller = PlaybackHub.controller
                if (controller != null) controller.close() else stopSelf()
                return START_NOT_STICKY
            }
            MediaControls.ControlAction.PREVIOUS ->
                PlaybackHub.controller?.previous()
            MediaControls.ControlAction.PLAY_PAUSE ->
                PlaybackHub.controller?.togglePlayPause()
            MediaControls.ControlAction.NEXT ->
                PlaybackHub.controller?.next()
            MediaControls.ControlAction.REFRESH, null -> Unit
        }
        refresh()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }

    /** Run a controller action on the main thread, then republish state. */
    private fun dispatch(block: (PlaybackHub.Controller) -> Unit) {
        mainHandler.post {
            val controller = PlaybackHub.controller ?: return@post
            block(controller)
            // Give ExoPlayer a moment to settle (seek/play) before the
            // state snapshot is read back.
            mainHandler.postDelayed({ refresh() }, STATE_SETTLE_MS)
        }
    }

    /** Republish metadata, playback state and the notification. */
    fun refresh() {
        // Defensive (v2.1): never let notification/session errors
        // crash playback or app startup.
        try {
            refreshInternal()
        } catch (e: Exception) {
            // Lock-screen controls unavailable; playback continues.
        }
    }

    private fun refreshInternal() {
        val snapshot = PlaybackHub.controller?.snapshot() ?: run {
            stopSelf()
            return
        }
        val session = mediaSession ?: return
        session.setMetadata(buildMetadata(snapshot))
        session.setPlaybackState(buildPlaybackState(snapshot))
        val notification = buildNotification(snapshot, session.sessionToken)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            // E.g. notification permission denied on Android 13+:
            // playback and the media session still continue.
        }
    }

    private fun buildMetadata(snapshot: PlaybackHub.Snapshot): MediaMetadata {
        val builder = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, snapshot.title)
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, snapshot.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "NS. Player")
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, "NS. Player")
        if (snapshot.durationMs > 0) {
            builder.putLong(MediaMetadata.METADATA_KEY_DURATION, snapshot.durationMs)
        }
        if (snapshot.artwork != null) {
            builder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, snapshot.artwork)
            builder.putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, snapshot.artwork)
        }
        return builder.build()
    }

    private fun buildPlaybackState(snapshot: PlaybackHub.Snapshot): PlaybackState {
        return PlaybackState.Builder()
            .setActions(
                MediaControls.playbackActions(snapshot.hasPrevious, snapshot.hasNext)
            )
            .setState(
                MediaControls.playbackState(snapshot.isPlaying, snapshot.isBuffering),
                snapshot.positionMs.coerceAtLeast(0L),
                MediaControls.playbackSpeed(snapshot.isPlaying, snapshot.speed),
                SystemClock.elapsedRealtime()
            )
            .build()
    }

    private fun buildNotification(
        snapshot: PlaybackHub.Snapshot,
        token: MediaSession.Token
    ): Notification {
        val contentIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, PlayerActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_play)
            .setContentTitle(snapshot.title)
            .setContentText(snapshot.text)
            .setContentIntent(contentIntent)
            .setDeleteIntent(actionIntent(MediaControls.ACTION_CLOSE, REQ_CLOSE))
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(snapshot.isPlaying)
        if (snapshot.artwork != null) builder.setLargeIcon(snapshot.artwork)

        // Order matches the reference lock-screen layout:
        // close, previous, play/pause, next.
        builder.addAction(
            Notification.Action.Builder(
                R.drawable.ic_close, "Close",
                actionIntent(MediaControls.ACTION_CLOSE, REQ_CLOSE)
            ).build()
        )
        builder.addAction(
            Notification.Action.Builder(
                R.drawable.ic_prev, "Previous",
                actionIntent(MediaControls.ACTION_PREVIOUS, REQ_PREVIOUS)
            ).build()
        )
        builder.addAction(
            Notification.Action.Builder(
                if (snapshot.isPlaying) R.drawable.ic_pause else R.drawable.ic_play,
                if (snapshot.isPlaying) "Pause" else "Play",
                actionIntent(MediaControls.ACTION_PLAY_PAUSE, REQ_PLAY_PAUSE)
            ).build()
        )
        builder.addAction(
            Notification.Action.Builder(
                R.drawable.ic_next, "Next",
                actionIntent(MediaControls.ACTION_NEXT, REQ_NEXT)
            ).build()
        )
        builder.style = Notification.MediaStyle()
            .setMediaSession(token)
            .setShowActionsInCompactView(*MediaControls.COMPACT_ACTION_INDICES)
        return builder.build()
    }

    private fun actionIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, PlaybackService::class.java).setAction(action)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(this, requestCode, intent, flags)
        } else {
            PendingIntent.getService(this, requestCode, intent, flags)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID, "Background Play",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Lock-screen playback controls"
                    setShowBadge(false)
                }
            )
        }
    }

    companion object {
        private const val CHANNEL_ID = "background_play"
        private const val NOTIFICATION_ID = 2001
        private const val SESSION_TAG = "NSPlayerSession"
        private const val STATE_SETTLE_MS = 250L
        private const val REQ_CLOSE = 1
        private const val REQ_PREVIOUS = 2
        private const val REQ_PLAY_PAUSE = 3
        private const val REQ_NEXT = 4

        @Volatile
        private var instance: PlaybackService? = null

        val isRunning: Boolean get() = instance != null

        /**
         * Start (or refresh) the foreground service. Call only while
         * the app is in the foreground; when already running this just
         * republishes state through the live instance.
         */
        fun start(context: Context) {
            val running = instance
            if (running != null) {
                running.refresh()
                return
            }
            val intent = Intent(context, PlaybackService::class.java)
                .setAction(MediaControls.ACTION_REFRESH)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                // Background-start restriction or missing permission:
                // playback itself is unaffected.
            }
        }

        /** Republish state if running; never starts the service. */
        fun refreshIfRunning() {
            instance?.refresh()
        }

        fun stop(context: Context) {
            try {
                instance?.stopForeground(STOP_FOREGROUND_REMOVE)
                context.stopService(Intent(context, PlaybackService::class.java))
            } catch (e: Exception) {
                // Already stopped / unavailable: nothing to do.
            }
        }
    }
}

/**
 * Same-process bridge between PlayerActivity (owns the ExoPlayer) and
 * [PlaybackService] (owns the media session + notification).
 */
object PlaybackHub {

    interface Controller {
        fun play()
        fun pause()
        fun togglePlayPause()
        fun next()
        fun previous()
        fun seekTo(positionMs: Long)
        fun seekBy(deltaMs: Long)
        fun close()
        fun snapshot(): Snapshot?

        /** v3.9 mini audio bar queue (audio controller only). */
        fun queueTitles(): List<String> = emptyList()
        fun queueIndex(): Int = -1
        fun playQueueIndex(index: Int) = Unit
    }

    data class Snapshot(
        val title: String,
        val text: String,
        val durationMs: Long,
        val positionMs: Long,
        val isPlaying: Boolean,
        val isBuffering: Boolean,
        val speed: Float,
        val hasPrevious: Boolean,
        val hasNext: Boolean,
        val artwork: Bitmap?,
        /** v3.9: true only for the audio player (mini bar gate). */
        val isAudio: Boolean = false
    )

    @Volatile
    var controller: Controller? = null
}
