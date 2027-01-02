package com.pureraw.cam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LooksTest {
    @Test fun lookIdsAreUnique() = assertEquals(Looks.ALL.size, Looks.ALL.map { it.id }.toSet().size)

    @Test fun darkGreyIsNotCrushedToBlack() {
        val size = Looks.LUT_SIZE
        val step = size / 4 // about 25 percent grey
        for (look in Looks.ALL.filter { it.id != Looks.ORIGINAL_ID }) {
            val lut = Looks.buildProceduralLutBuffer(look)
            val bytesPerEntry = lut.capacity() / (size * size * size)
            val index = (step + step * size + step * size * size) * bytesPerEntry
            val brightest = (0..2).maxOf { lut.get(index + it).toInt() and 0xFF }
            assertTrue("${look.id} gives $brightest", brightest > 8)
        }
    }
}
