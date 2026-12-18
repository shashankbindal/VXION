package com.vixion.geometry

/** Pinhole intrinsics in pixels of the analysis image. */
data class CameraIntrinsics(val fx: Double, val fy: Double, val cx: Double, val cy: Double) {

    fun matrix(): Mat3 = doubleArrayOf(fx, 0.0, cx, 0.0, fy, cy, 0.0, 0.0, 1.0)

    fun inverseMatrix(): Mat3 = doubleArrayOf(1 / fx, 0.0, -cx / fx, 0.0, 1 / fy, -cy / fy, 0.0, 0.0, 1.0)

    companion object {
        /**
         * Intrinsics for an image of [widthPx] x [heightPx] whose longer side spans the sensor's longer side.
         * [focalLengthMm] and [sensorLongSideMm] come from CameraCharacteristics; square pixels and a centred
         * principal point are assumed (a first-order model, to be verified against LENS_INTRINSIC_CALIBRATION).
         */
        fun fromPhysical(focalLengthMm: Double, sensorLongSideMm: Double, widthPx: Int, heightPx: Int): CameraIntrinsics {
            val focalPx = focalLengthMm / sensorLongSideMm * maxOf(widthPx, heightPx)
            return CameraIntrinsics(focalPx, focalPx, widthPx / 2.0, heightPx / 2.0)
        }
    }
}
