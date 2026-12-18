package com.vixion.fusion

import kotlin.math.sqrt

/** Spearman rank correlation, tie-aware (Pearson correlation of average ranks). */
object Spearman {

    /** Returns rho in [-1, 1], or null when it is undefined (fewer than 2 pairs or a constant input). */
    fun rho(x: DoubleArray, y: DoubleArray): Double? {
        require(x.size == y.size) { "inputs must have equal length" }
        if (x.size < 2) return null
        val rx = averageRanks(x)
        val ry = averageRanks(y)
        val meanX = rx.average()
        val meanY = ry.average()
        var cov = 0.0
        var varX = 0.0
        var varY = 0.0
        for (i in rx.indices) {
            val dx = rx[i] - meanX
            val dy = ry[i] - meanY
            cov += dx * dy
            varX += dx * dx
            varY += dy * dy
        }
        if (varX == 0.0 || varY == 0.0) return null
        return (cov / sqrt(varX * varY)).coerceIn(-1.0, 1.0)
    }

    /** 1-based ranks; tied values share the mean of the ranks they span. */
    internal fun averageRanks(values: DoubleArray): DoubleArray {
        val order = values.indices.sortedBy { values[it] }
        val ranks = DoubleArray(values.size)
        var start = 0
        while (start < order.size) {
            var end = start
            while (end + 1 < order.size && values[order[end + 1]] == values[order[start]]) end++
            val mean = (start + end) / 2.0 + 1.0
            for (k in start..end) ranks[order[k]] = mean
            start = end + 1
        }
        return ranks
    }
}
