package com.vixion.recorder

import java.io.Writer
import java.util.Locale

/** One raw gyroscope reading in the Android device frame; [timestampNs] is on the SensorEvent clock. */
class RawGyroSample(val timestampNs: Long, val wx: Float, val wy: Float, val wz: Float)

/** Writes the CSV the Python extractor reads: header `timestamp,wx,wy,wz`, seconds from the video origin, rad/s. */
object GyroCsv {
    const val HEADER = "timestamp,wx,wy,wz"

    /**
     * Writes samples at or after [originNs], as seconds relative to it. Rows are kept strictly increasing in time:
     * a sample sharing the previous row's timestamp is dropped. Returns the number of rows written.
     */
    fun write(out: Writer, samples: List<RawGyroSample>, originNs: Long): Int {
        out.write(HEADER)
        out.write("\n")
        var rows = 0
        var lastNs = Long.MIN_VALUE
        for (s in samples) {
            if (s.timestampNs < originNs || s.timestampNs <= lastNs) continue
            out.write(row(TimestampAlignment.secondsSince(originNs, s.timestampNs), s.wx, s.wy, s.wz))
            out.write("\n")
            lastNs = s.timestampNs
            rows++
        }
        return rows
    }

    /** Locale-independent, full-precision row; Python's float() parses every form this produces. */
    fun row(seconds: Double, wx: Float, wy: Float, wz: Float): String =
        String.format(Locale.ROOT, "%.9f,%.9g,%.9g,%.9g", seconds, wx, wy, wz)
}

/** Maps the sensor and camera clock domains onto the CSV's "0 = first video frame" convention. */
object TimestampAlignment {

    /** Seconds from [originNs] to [timestampNs]; both must be on the same clock. */
    fun secondsSince(originNs: Long, timestampNs: Long): Double = (timestampNs - originNs) / 1e9

    /**
     * Origin of the video in the SensorEvent clock (SystemClock.elapsedRealtimeNanos domain).
     *
     * [startEventNs] is elapsedRealtimeNanos read when CameraX reports VideoRecordEvent.Start. When the camera's
     * SENSOR_INFO_TIMESTAMP_SOURCE is REALTIME, per-frame SENSOR_TIMESTAMPs share that clock, so the origin snaps to
     * the first frame at or after one frame period before the start event (the start callback can trail the first
     * encoded frame). Otherwise frame timestamps are not comparable and the start event itself is used.
     */
    fun originNs(startEventNs: Long, frameTimestampsNs: List<Long>, timestampsRealtime: Boolean, framePeriodNs: Long): Alignment {
        if (timestampsRealtime) {
            frameTimestampsNs.filter { it >= startEventNs - framePeriodNs }.minOrNull()?.let { return Alignment(it, AlignmentMethod.FIRST_FRAME_SENSOR_TIMESTAMP) }
        }
        return Alignment(startEventNs, AlignmentMethod.START_EVENT)
    }

    data class Alignment(val originNs: Long, val method: AlignmentMethod)

    enum class AlignmentMethod { FIRST_FRAME_SENSOR_TIMESTAMP, START_EVENT }
}
