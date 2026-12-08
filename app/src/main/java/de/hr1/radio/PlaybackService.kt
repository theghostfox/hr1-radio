package de.hr1.radio

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var reconnectJob: Job? = null
    private var streamIndex = 0
    private var retryCount = 0

    private val retryDelaysMs = longArrayOf(2_000L, 3_000L, 5_000L, 8_000L, 12_000L)

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()

        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("hr1RadioAndroid/1.0")
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(10_000)
            .setAllowCrossProtocolRedirects(true)

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(httpDataSourceFactory))
            // Automatischer Audio-Fokus: pausiert bei Anrufen oder Navigationsansagen
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            // Pausiert automatisch, wenn Kopfhörer oder Bluetooth-Lautsprecher getrennt werden
            .setHandleAudioBecomingNoisy(true)
            // Hält WLAN & CPU bei ausgeschaltetem Bildschirm aktiv
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) {
                    cancelReconnect()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> {
                        retryCount = 0
                        reconnectJob?.cancel()
                    }
                    Player.STATE_ENDED -> {
                        // Manche Stream-Server schließen die Verbindung sauber statt mit Fehler
                        if (player.playWhenReady) {
                            scheduleReconnect(player)
                        }
                    }
                    Player.STATE_IDLE -> {
                        if (!player.playWhenReady || player.mediaItemCount == 0) {
                            cancelReconnect()
                        }
                    }
                    else -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (player.playWhenReady) {
                    scheduleReconnect(player)
                }
            }
        })

        // Tippen auf die Sperrbildschirm-/Statusleisten-Benachrichtigung öffnet die App
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivityPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(sessionActivityPendingIntent)
            .build()
    }

    private fun cancelReconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
        retryCount = 0
    }

    private fun scheduleReconnect(player: ExoPlayer) {
        if (retryCount >= retryDelaysMs.size) {
            // Nach allen Versuchen sauber stoppen, um Akku zu schonen
            cancelReconnect()
            player.pause()
            player.stop()
            player.clearMediaItems()
            return
        }

        val waitMs = retryDelaysMs[retryCount]
        retryCount += 1

        reconnectJob?.cancel()
        reconnectJob = serviceScope.launch {
            delay(waitMs)
            if (!player.playWhenReady) return@launch

            streamIndex = (streamIndex + 1) % StreamConfig.STREAM_URLS.size
            val nextUrl = StreamConfig.STREAM_URLS[streamIndex]
            player.setMediaItem(StreamConfig.createMediaItem(nextUrl))
            player.prepare()
            player.play()
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        // Wenn das Radio NICHT läuft, Service sauber beenden; wenn es läuft, im Hintergrund weiterspielen!
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        cancelReconnect()
        serviceScope.cancel()
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        super.onDestroy()
    }
}
