package com.project.lol.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media.MediaBrowserServiceCompat
import androidx.media.app.NotificationCompat.MediaStyle
import androidx.media.session.MediaButtonReceiver
import com.project.lol.ui.MainActivity

class PlaybackService : MediaBrowserServiceCompat() {

    private val binder = PlaybackBinder()
    private lateinit var mediaSession: MediaSessionCompat
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var isForegroundStarted = false
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    private var noisyReceiverRegistered = false

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (isPlaying) {
                    onMediaAction?.invoke("PAUSE")
                }
                if (focusChange == AudioManager.AUDIOFOCUS_LOSS) {
                    hasAudioFocus = false
                }
            }
        }
    }

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && isPlaying) {
                onMediaAction?.invoke("PAUSE")
            }
        }
    }

    private var isPlaying = false
    private var currentTitle    = "SpotiPlay"
    private var currentArtist   = "Spotify"
    private var currentCover: Bitmap? = null
    private var fallbackCover: Bitmap? = null
    private var currentDurationMs = 0L
    private var currentPositionMs = 0L

    var onMediaAction: ((String) -> Unit)? = null
    var onSeekAction:  ((Long)   -> Unit)? = null

    companion object {
        const val CHANNEL_ID      = "spotiplay_playback_v2"
        const val NOTIFICATION_ID = 1001
    }

    inner class PlaybackBinder : Binder() {
        fun getService(): PlaybackService = this@PlaybackService
    }

    override fun onBind(intent: Intent?): IBinder? {
        return if (SERVICE_INTERFACE == intent?.action) super.onBind(intent) else binder
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        fallbackCover = createFallbackArtwork()
        createNotificationChannel()
        setupMediaSession()
        runCatching {
            registerReceiver(becomingNoisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
            noisyReceiverRegistered = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        MediaButtonReceiver.handleIntent(mediaSession, intent)
        // Start foreground IMMEDIATELY with whatever metadata we have.
        // Don't wait for album art — the notification updates again once art arrives.
        ensureForeground()
        return START_STICKY
    }

    private fun ensureForeground() {
        if (isForegroundStarted) return
        try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            isForegroundStarted = true
        } catch (e: Exception) {
            android.util.Log.e("PlaybackService", "Failed to start foreground", e)
        }
    }

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot {
        return BrowserRoot("spotiplay_root", null)
    }

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaBrowserCompat.MediaItem>>) {
        result.sendResult(mutableListOf())
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Now Playing Controls",
                NotificationManager.IMPORTANCE_LOW  // LOW = silent, no heads-up, but persistent
            ).apply {
                description        = "Lock-screen and notification media player"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun setupMediaSession() {
        mediaSession = MediaSessionCompat(this, "SpotiPlaySession").apply {
            @Suppress("DEPRECATION")
            setFlags(
                MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS or
                MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS
            )
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    updatePlaybackState(true)
                    onMediaAction?.invoke("PLAY")
                }
                override fun onPause() {
                    updatePlaybackState(false)
                    onMediaAction?.invoke("PAUSE")
                }
                override fun onSkipToNext()     { onMediaAction?.invoke("NEXT")     }
                override fun onSkipToPrevious() { onMediaAction?.invoke("PREVIOUS") }
                override fun onSeekTo(pos: Long) {
                    currentPositionMs = pos
                    updatePlaybackState(isPlaying, pos)
                    onSeekAction?.invoke(pos)
                }
            })
            isActive = true
        }
        sessionToken = mediaSession.sessionToken
    }

    /**
     * Called from MainActivity when new track metadata arrives (title, artist, art, duration).
     * Fires immediately — art bitmap may be null on first call; updates again when art loads.
     */
    fun updateMetadata(title: String, artist: String, bitmap: Bitmap?, durationMs: Long = 0L) {
        if (title.ifBlank { "SpotiPlay" } != currentTitle || artist.ifBlank { "Spotify" } != currentArtist) {
            currentCover = null
            currentPositionMs = 0L
            currentDurationMs = 0L
        }
        currentTitle  = title.ifBlank  { "SpotiPlay" }
        currentArtist = artist.ifBlank { "Spotify"   }
        if (bitmap != null) currentCover = bitmap
        if (durationMs > 0L) currentDurationMs = durationMs

        val art = currentCover ?: fallbackCover
        val metadata = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE,     currentTitle)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST,    currentArtist)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM,     "Spotify")
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION,    currentDurationMs)
            .apply { if (art != null) putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art) }
            .build()
        mediaSession.setMetadata(metadata)
        postNotification()
    }

    fun resetPlayback() {
        releaseLocks()
        isPlaying = false
        currentTitle = "SpotiPlay"
        currentArtist = "Spotify"
        currentCover = null
        currentDurationMs = 0L
        currentPositionMs = 0L
        mediaSession.setMetadata(null)
        mediaSession.setPlaybackState(null)
        mediaSession.isActive = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        isForegroundStarted = false
    }

    fun isCurrentlyPlaying(): Boolean = isPlaying

    fun updatePositionState(positionMs: Long, durationMs: Long) {
        if (durationMs > 0L && durationMs != currentDurationMs) {
            currentDurationMs = durationMs
            val art = currentCover ?: fallbackCover
            val metadata = MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE,  currentTitle)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, currentArtist)
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM,  "Spotify")
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, currentDurationMs)
                .apply { if (art != null) putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art) }
                .build()
            mediaSession.setMetadata(metadata)
        }
        updatePlaybackState(isPlaying, positionMs)
    }

    fun updatePlaybackState(playing: Boolean, positionMs: Long = currentPositionMs) {
        isPlaying = playing
        if (positionMs >= 0L) currentPositionMs = positionMs
        mediaSession.isActive = true

        val actions = PlaybackStateCompat.ACTION_PLAY         or
                      PlaybackStateCompat.ACTION_PAUSE        or
                      PlaybackStateCompat.ACTION_PLAY_PAUSE   or
                      PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                      PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                      PlaybackStateCompat.ACTION_SEEK_TO

        val state = PlaybackStateCompat.Builder()
            .setActions(actions)
            .setState(
                if (playing) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED,
                currentPositionMs,
                if (playing) 1f else 0f,
                SystemClock.elapsedRealtime()
            )
            .build()
        mediaSession.setPlaybackState(state)

        if (playing) {
            ensureForeground()
            requestAudioFocus()
            acquireLocks()
        } else {
            releaseLocks()
        }
        postNotification()
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val prevIntent      = MediaButtonReceiver.buildMediaButtonPendingIntent(this, PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS)
        val playPauseIntent = MediaButtonReceiver.buildMediaButtonPendingIntent(this, PlaybackStateCompat.ACTION_PLAY_PAUSE)
        val nextIntent      = MediaButtonReceiver.buildMediaButtonPendingIntent(this, PlaybackStateCompat.ACTION_SKIP_TO_NEXT)

        val playPauseIcon  = if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val playPauseLabel = if (isPlaying) "Pause" else "Play"

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(currentTitle)
            .setContentText(currentArtist)
            .setSubText("SpotiPlay")
            .setContentIntent(openAppIntent)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(isPlaying)
            .addAction(android.R.drawable.ic_media_previous, "Previous",  prevIntent)
            .addAction(playPauseIcon,                        playPauseLabel, playPauseIntent)
            .addAction(android.R.drawable.ic_media_next,    "Next",       nextIntent)
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
        (currentCover ?: fallbackCover)?.let { builder.setLargeIcon(it) }
        return builder.build()
    }

    private fun postNotification() {
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun createFallbackArtwork(): Bitmap {
        val size   = 256
        val bmp    = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(android.graphics.Color.parseColor("#181818"))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#1DB954")
        }
        canvas.drawCircle(size / 2f, size / 2f, size * 0.34f, paint)
        return bmp
    }

    private fun requestAudioFocus() {
        if (hasAudioFocus) return
        val am = audioManager ?: return
        val req = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setOnAudioFocusChangeListener(audioFocusListener)
            .build()
            .also { audioFocusRequest = it }
        val res = am.requestAudioFocus(req)
        hasAudioFocus = (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
    }

    private fun abandonAudioFocus() {
        if (!hasAudioFocus) return
        audioFocusRequest?.let { audioManager?.abandonAudioFocusRequest(it) }
        hasAudioFocus = false
    }

    private fun acquireLocks() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            @Suppress("DEPRECATION")
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SpotiPlay:WakeLock").apply {
                acquire(3 * 60 * 60 * 1000L)
            }
        }
        if (wifiLock == null) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL, "SpotiPlay:WifiLock").apply {
                acquire()
            }
        }
    }

    private fun releaseLocks() {
        wakeLock?.let { if (it.isHeld) it.release() }; wakeLock = null
        wifiLock?.let { if (it.isHeld) it.release() }; wifiLock = null
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        abandonAudioFocus()
        releaseLocks()
        mediaSession.isActive = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        isForegroundStarted = false
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (noisyReceiverRegistered) {
            runCatching { unregisterReceiver(becomingNoisyReceiver) }
            noisyReceiverRegistered = false
        }
        abandonAudioFocus()
        releaseLocks()
        mediaSession.release()
        isForegroundStarted = false
        super.onDestroy()
    }
}
