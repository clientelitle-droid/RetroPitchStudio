package com.glowteddy.retropitchstudio

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackMathTest {
    @Test
    fun formatsElapsedTimeAsMinutesAndSeconds() {
        assertEquals("00:00", PlaybackMath.clock(0))
        assertEquals("01:05", PlaybackMath.clock(65_000))
        assertEquals("60:00", PlaybackMath.clock(3_600_000))
    }

    @Test
    fun standardPitchRangeIsPreserved() {
        assertEquals(8, PlaybackMath.effectivePitchRange(8, false))
        assertEquals(16, PlaybackMath.effectivePitchRange(16, false))
        assertEquals(24, PlaybackMath.effectivePitchRange(24, false))
    }

    @Test
    fun masterTempoHalvesPitchRange() {
        assertEquals(2, PlaybackMath.effectivePitchRange(4, true))
        assertEquals(4, PlaybackMath.effectivePitchRange(8, true))
        assertEquals(6, PlaybackMath.effectivePitchRange(12, true))
    }
}
