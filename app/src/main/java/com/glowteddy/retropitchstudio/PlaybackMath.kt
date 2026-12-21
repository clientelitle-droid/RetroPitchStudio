package com.glowteddy.retropitchstudio

import java.util.Locale

/** Pure playback calculations shared by the player and regression tests. */
object PlaybackMath {
    fun effectivePitchRange(pitchRange: Int, masterTempo: Boolean): Int =
        if (masterTempo) pitchRange / 2 else pitchRange

    fun clock(ms: Int): String =
        String.format(Locale.US, "%02d:%02d", ms / 60000, (ms / 1000) % 60)
}
