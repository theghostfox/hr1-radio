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
}
