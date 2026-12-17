package sbs.moxtu.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TaskTimingTest {
    @Test
    fun countdownUsesServerTimeAndMonotonicElapsedTime() {
        assertEquals(5, remainingSeconds(1000.0, 1005.0, 100L, 100L))
        assertEquals(4, remainingSeconds(1000.0, 1005.0, 100L, 1900L))
        assertEquals(1, remainingSeconds(1000.0, 1005.0, 100L, 4900L))
        assertEquals(0, remainingSeconds(1000.0, 1005.0, 100L, 5100L))
        assertEquals(5, remainingSeconds(1000.0, 1005.0, 200L, 100L))
        assertEquals(0, remainingSeconds(null, 1005.0, 100L, 100L))
    }
}
