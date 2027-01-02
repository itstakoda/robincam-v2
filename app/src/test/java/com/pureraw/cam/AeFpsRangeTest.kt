package com.pureraw.cam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AeFpsRangeTest {
    @Test fun allowsLongExposureOnSog02Ranges() {
        val sog02 = listOf(1, 10, 15, 24, 30, 60).flatMap { listOf(1 to it, it to it) }
        assertEquals(1 to 30, AeFpsRange.pick(sog02))
    }

    @Test fun emptyGivesNull() = assertNull(AeFpsRange.pick(emptyList()))
}
