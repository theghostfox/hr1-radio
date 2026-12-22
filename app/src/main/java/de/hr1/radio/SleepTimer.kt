package de.hr1.radio

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Prozessweiter Sleep-Timer: Die Oberfläche stellt ihn, der PlaybackService führt den Stopp aus. */
object SleepTimer {
    val OPTIONS_MINUTES = listOf(15, 30, 45, 60, 90)

    private val _endAtElapsedMs = MutableStateFlow<Long?>(null)

    /** Endzeitpunkt auf Basis von [SystemClock.elapsedRealtime] oder null, wenn kein Timer läuft. */
    val endAtElapsedMs: StateFlow<Long?> = _endAtElapsedMs.asStateFlow()

    fun start(minutes: Int) {
        _endAtElapsedMs.value = SystemClock.elapsedRealtime() + minutes * 60_000L
    }

    fun cancel() {
        _endAtElapsedMs.value = null
    }

    /** Aufgerundete Restminuten, mindestens 1. */
    fun remainingMinutes(endAtMs: Long, nowMs: Long): Long =
        ((endAtMs - nowMs + 59_999L) / 60_000L).coerceAtLeast(1L)
}
