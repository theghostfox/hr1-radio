package de.hr1.radio

import org.junit.Assert.assertEquals
import org.junit.Test

class RadioLogicTest {
    @Test
    fun `reconnect keeps best stream first and then cycles through fallbacks`() {
        val (high, medium, low) = StreamConfig.STREAM_URLS
        assertEquals(
            listOf(high, high, medium, low, high),
            (0..4).map(StreamConfig::urlForReconnectAttempt)
        )
    }

    @Test
    fun `remaining minutes are rounded up and never zero`() {
        assertEquals(15L, SleepTimer.remainingMinutes(900_000L, 0L))
        assertEquals(15L, SleepTimer.remainingMinutes(900_000L, 1_000L))
        assertEquals(1L, SleepTimer.remainingMinutes(900_000L, 899_000L))
        assertEquals(1L, SleepTimer.remainingMinutes(900_000L, 950_000L))
    }
}
