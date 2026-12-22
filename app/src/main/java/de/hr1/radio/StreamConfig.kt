package de.hr1.radio

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata

object StreamConfig {
    // Offizielle ARD / Hessischer Rundfunk Livestream-URLs für hr1 (mit Fallback-Reihenfolge)
    val STREAM_URLS = listOf(
        "https://dispatcher.rndfnk.com/hr/hr1/live/mp3/high",
        "https://dispatcher.rndfnk.com/hr/hr1/live/mp3/128/stream.mp3",
        "https://dispatcher.rndfnk.com/hr/hr1/live/mp3/low"
    )

    val PRIMARY_STREAM_URL: String
        get() = STREAM_URLS.first()

    /**
     * Stream für den n-ten Verbindungsversuch nach einem Abbruch (ab 0). Die ersten beiden Versuche
     * bleiben beim besten Stream, damit ein kurzes Funkloch nicht dauerhaft die Tonqualität senkt.
     */
    fun urlForReconnectAttempt(attempt: Int): String =
        STREAM_URLS[(attempt - 1).coerceAtLeast(0) % STREAM_URLS.size]

    fun createMediaItem(url: String = PRIMARY_STREAM_URL): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle("hr1 Live")
            .setArtist("Hessischer Rundfunk")
            .setStation("hr1")
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .build()

        return MediaItem.Builder()
            .setUri(url)
            .setMediaMetadata(metadata)
            .build()
    }
}
