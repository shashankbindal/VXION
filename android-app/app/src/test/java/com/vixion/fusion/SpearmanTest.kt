package com.vixion.fusion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpearmanTest {
    private val eps = 1e-9

    @Test fun perfectMonotoneIsOne() =
        assertEquals(1.0, Spearman.rho(doubleArrayOf(1.0, 2.0, 3.0, 4.0), doubleArrayOf(10.0, 20.0, 35.0, 90.0))!!, eps)

    @Test fun nonlinearMonotoneIsStillOne() =
        assertEquals(1.0, Spearman.rho(doubleArrayOf(1.0, 2.0, 3.0, 4.0, 5.0), doubleArrayOf(1.0, 8.0, 27.0, 64.0, 125.0))!!, eps)

    @Test fun reversedIsMinusOne() =
        assertEquals(-1.0, Spearman.rho(doubleArrayOf(1.0, 2.0, 3.0), doubleArrayOf(9.0, 5.0, 1.0))!!, eps)

    @Test fun matchesClassicFormulaWithoutTies() {
        // ranks d = [1,2,3,4,5] vs [2,1,4,3,5]: sum d^2 = 4 -> 1 - 6*4/(5*24) = 0.8
        assertEquals(0.8, Spearman.rho(doubleArrayOf(1.0, 2.0, 3.0, 4.0, 5.0), doubleArrayOf(2.0, 1.0, 4.0, 3.0, 5.0))!!, eps)
    }

    @Test fun tiesUseAverageRanks() {
        val ranks = Spearman.averageRanks(doubleArrayOf(5.0, 1.0, 5.0, 3.0))
        assertEquals(listOf(3.5, 1.0, 3.5, 2.0), ranks.toList())
    }

    @Test fun tiedDataStaysWithinBounds() {
        val rho = Spearman.rho(doubleArrayOf(1.0, 1.0, 2.0, 3.0), doubleArrayOf(1.0, 2.0, 2.0, 3.0))!!
        assertEquals(0.8, rho, 0.2)
        assert(rho in -1.0..1.0)
    }

    @Test fun constantInputIsUndefined() = assertNull(Spearman.rho(doubleArrayOf(2.0, 2.0, 2.0), doubleArrayOf(1.0, 2.0, 3.0)))

    @Test fun tooFewPairsIsUndefined() = assertNull(Spearman.rho(doubleArrayOf(1.0), doubleArrayOf(1.0)))

    @Test(expected = IllegalArgumentException::class)
    fun mismatchedLengthsRejected() { Spearman.rho(doubleArrayOf(1.0, 2.0), doubleArrayOf(1.0)) }
}
