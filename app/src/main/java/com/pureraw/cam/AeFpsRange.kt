package com.pureraw.cam

/** Chooses the auto-exposure frame-rate range from (lower, upper) pairs. */
object AeFpsRange {
    // Below this the viewfinder turns into a slideshow and handheld shots blur.
    private const val MIN_FPS = 15

    fun pick(ranges: List<Pair<Int, Int>>): Pair<Int, Int>? {
        val upTo30 = ranges.filter { it.second <= 30 }
        // Highest ceiling first, then the lowest floor that is still usable
        return upTo30.filter { it.first >= MIN_FPS }
            .maxWithOrNull(compareBy<Pair<Int, Int>> { it.second }.thenByDescending { it.first })
            ?: upTo30.maxWithOrNull(compareBy<Pair<Int, Int>> { it.first }.thenBy { it.second })
            ?: ranges.minByOrNull { it.first }
    }
}
