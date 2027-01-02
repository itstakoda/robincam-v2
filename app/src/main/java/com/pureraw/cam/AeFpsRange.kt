package com.pureraw.cam

/** Chooses the auto-exposure frame-rate range from (lower, upper) pairs. */
object AeFpsRange {
    // Up to 30 fps in good light, with the lowest floor so exposure can lengthen in dim light.
    fun pick(ranges: List<Pair<Int, Int>>): Pair<Int, Int>? =
        ranges.filter { it.second <= 30 }
            .maxWithOrNull(compareBy<Pair<Int, Int>> { it.second }.thenByDescending { it.first })
            ?: ranges.minByOrNull { it.first }
}
