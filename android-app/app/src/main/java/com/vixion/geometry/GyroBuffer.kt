package com.vixion.geometry

/** Thread-safe time-ordered store of recent gyro samples, written by the sensor thread and read by the analyzer. */
class GyroBuffer(private val retentionNs: Long = 6_000_000_000L) {
    private val samples = ArrayDeque<GyroSample>()

    @Synchronized
    fun add(sample: GyroSample) {
        samples.addLast(sample)
        while (samples.size > 1 && sample.timestampNs - samples.first().timestampNs > retentionNs) samples.removeFirst()
    }

    /** Body rotation between two timestamps, using the samples that span them. */
    @Synchronized
    fun rotationBetween(fromNs: Long, toNs: Long): Mat3 = GyroMath.integrate(samples.toList(), fromNs, toNs)

    @Synchronized
    fun clear() = samples.clear()
}
