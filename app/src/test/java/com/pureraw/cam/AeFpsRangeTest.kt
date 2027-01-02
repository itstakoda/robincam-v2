package com.pureraw.cam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AeFpsRangeTest {
    @Test fun avoidsOneFpsFloorOnSog02Ranges() {
        val sog02 = listOf(1, 15, 24, 25, 30, 60).flatMap { listOf(1 to it, it to it) }
        assertEquals(30 to 30, AeFpsRange.pick(sog02))
    }

    @Test fun prefersFlexibleRangeWithUsableFloor() {
        assertEquals(15 to 30, AeFpsRange.pick(listOf(1 to 30, 30 to 30, 15 to 30)))
    }

    @Test fun fallsBackToHighestFloor() {
        assertEquals(10 to 30, AeFpsRange.pick(listOf(1 to 30, 10 to 30)))
    }

    @Test fun emptyGivesNull() = assertNull(AeFpsRange.pick(emptyList()))
}
