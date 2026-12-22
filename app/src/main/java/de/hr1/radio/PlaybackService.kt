package de.hr1.radio

import android.app.PendingIntent
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.PowerManager
import android.os.SystemClock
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
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var reconnectJob: Job? = null
    private var stablePlaybackJob: Job? = null
    private var reconnectAttempt = 0

    /** Zeitpunkt des Verbindungsabbruchs, 0 = verbunden. */
    private var disconnectedAtMs = 0L

    /** Zeitpunkt, ab dem die Wiedergabe pausiert (Nutzer oder Audio-Fokus), 0 = nicht pausiert. */
    private var silentSinceMs = 0L

    private var reconnectWakeLock: PowerManager.WakeLock? = null
    private val isOnline = MutableStateFlow(true)

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            isOnline.value = true
        }

        override fun onLost(network: Network) {
            isOnline.value = false
        }
    }

    override fun onCreate() {
        super.onCreate()

        val connectivityManager = getSystemService(ConnectivityManager::class.java)
        isOnline.value = connectivityManager.activeNetwork != null
        connectivityManager.registerDefaultNetworkCallback(networkCallback)

        reconnectWakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hr1Radio:Reconnect")
            .apply { setReferenceCounted(false) }

        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("hr1RadioAndroid/1.1")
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
                handleSilenceChanged(player)
            }

            override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                handleSilenceChanged(player)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                stablePlaybackJob?.cancel()
                when (playbackState) {
                    Player.STATE_READY -> {
                        reconnectJob?.cancel()
                        disconnectedAtMs = 0L
                        // Zähler erst nach stabiler Wiedergabe zurücksetzen. Sonst würde ein Stream, der
                        // kurz startet und sofort abbricht, nie auf einen Fallback wechseln.
                        stablePlaybackJob = serviceScope.launch {
                            delay(STABLE_PLAYBACK_MS)
                            reconnectAttempt = 0
                        }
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
            .setCallback(SessionCallback())
            .build()

        observeSleepTimer(player)
    }

    /** Nach einem Stopp ist die Wiedergabeliste leer; die Play-Taste am Headset lädt dann wieder hr1. */
    private class SessionCallback : MediaSession.Callback {
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = Futures.immediateFuture(
            MediaSession.MediaItemsWithStartPosition(
                listOf(StreamConfig.createMediaItem()),
                C.INDEX_UNSET,
                C.TIME_UNSET
            )
        )
    }

    /** Lädt den Stream nach einer längeren Pause neu, damit Live-Programm statt altem Puffer läuft. */
    private fun handleSilenceChanged(player: ExoPlayer) {
        val isSilent = !player.playWhenReady ||
            player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE
        val now = SystemClock.elapsedRealtime()
        if (isSilent) {
            if (silentSinceMs == 0L) silentSinceMs = now
            return
        }
        val silentForMs = if (silentSinceMs == 0L) 0L else now - silentSinceMs
        silentSinceMs = 0L
        if (silentForMs > MAX_PAUSE_FROM_BUFFER_MS &&
            player.playbackState == Player.STATE_READY &&
            player.mediaItemCount > 0
        ) {
            player.setMediaItem(StreamConfig.createMediaItem())
            player.prepare()
        }
    }

    private fun observeSleepTimer(player: ExoPlayer) {
        serviceScope.launch {
            SleepTimer.endAtElapsedMs.collectLatest { endAtMs ->
                if (endAtMs == null) return@collectLatest
                try {
                    while (true) {
                        val remainingMs = endAtMs - SystemClock.elapsedRealtime()
                        if (remainingMs <= FADE_OUT_MS) break
                        delay(remainingMs - FADE_OUT_MS)
                    }
                    for (step in FADE_OUT_STEPS downTo 1) {
                        player.volume = step.toFloat() / FADE_OUT_STEPS
                        delay(FADE_OUT_MS / FADE_OUT_STEPS)
                    }
                    stopPlayback(player)
                } finally {
                    player.volume = 1f
                }
                SleepTimer.cancel()
            }
        }
    }

    private fun stopPlayback(player: ExoPlayer) {
        cancelReconnect()
        player.pause()
        player.stop()
        player.clearMediaItems()
    }

    private fun cancelReconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
        reconnectAttempt = 0
        disconnectedAtMs = 0L
    }

    private fun scheduleReconnect(player: ExoPlayer) {
        val now = SystemClock.elapsedRealtime()
        if (disconnectedAtMs == 0L) disconnectedAtMs = now
        val giveUpAtMs = disconnectedAtMs + MAX_DISCONNECTED_MS

        reconnectJob?.cancel()
        reconnectJob = serviceScope.launch {
            // Der Player hält im Fehlerzustand keinen WakeLock; ohne ihn schliefe das Warten bei
            // ausgeschaltetem Bildschirm ein.
            reconnectWakeLock?.acquire(MAX_DISCONNECTED_MS + 60_000L)
            try {
                val canRetry = if (isOnline.value) {
                    val hasAttemptsLeft = reconnectAttempt < RETRY_DELAYS_MS.size && now < giveUpAtMs
                    if (hasAttemptsLeft) delay(RETRY_DELAYS_MS[reconnectAttempt])
                    hasAttemptsLeft
                } else {
                    // Funkloch: nicht blind weiterversuchen, sondern auf die Rückkehr des Netzes warten
                    val isBack = withTimeoutOrNull(giveUpAtMs - now) { isOnline.first { it } } != null
                    if (isBack) delay(NETWORK_SETTLE_MS)
                    isBack
                }

                if (!canRetry) {
                    // Sauber stoppen, um den Akku zu schonen
                    stopPlayback(player)
                    return@launch
                }
                if (!player.playWhenReady) return@launch

                player.setMediaItem(
                    StreamConfig.createMediaItem(StreamConfig.urlForReconnectAttempt(reconnectAttempt))
                )
                reconnectAttempt += 1
                player.prepare()
            } finally {
                reconnectWakeLock?.release()
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        // Wenn das Radio NICHT läuft, Service sauber beenden; wenn es läuft, im Hintergrund weiterspielen!
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            pauseAllPlayersAndStopSelf()
        }
    }

    override fun onDestroy() {
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback)
        cancelReconnect()
        SleepTimer.cancel()
        serviceScope.cancel()
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        super.onDestroy()
    }

    private companion object {
        /** Wartezeiten, solange Netz da ist, der Stream aber nicht antwortet. */
        val RETRY_DELAYS_MS = longArrayOf(1_000L, 2_000L, 3_000L, 5_000L, 8_000L, 12_000L, 20_000L, 20_000L)

        /** Media3 hält den Vordergrunddienst nach einem Fehler 10 Minuten; vorher muss Schluss sein. */
        const val MAX_DISCONNECTED_MS = 9 * 60_000L
        const val NETWORK_SETTLE_MS = 500L
        const val STABLE_PLAYBACK_MS = 10_000L
        const val MAX_PAUSE_FROM_BUFFER_MS = 5_000L
        const val FADE_OUT_MS = 6_000L
        const val FADE_OUT_STEPS = 30
    }
}
