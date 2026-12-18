package com.vixion.fusion

/**
 * Output states of a capture assessment. [wireName] is the value sent to the backend.
 * None of these is a refund decision: they only describe how consistent the capture is with a real 3D scene.
 */
enum class Verdict(val wireName: String) {
    CAPTURE_CHECKS_PASSED("CAPTURE_CHECKS_PASSED"),
    INSUFFICIENT_EVIDENCE("INSUFFICIENT_EVIDENCE"),
    RECAPTURE_SUSPECTED("RECAPTURE_SUSPECTED"),
    ACCESSIBLE_FALLBACK("ACCESSIBLE_FALLBACK"),
}

/** Why a capture could not be scored. Shown to the user so a retry can fix the cause. */
enum class InsufficientReason {
    TOO_FEW_KEYPOINTS,
    POOR_SPATIAL_COVERAGE,
    TOO_LITTLE_TRANSLATION,
    GYRO_NOT_SYNCHRONIZED,
    TOO_MANY_GATE_VIOLATIONS,
    /** The planar fit diverged (implausible residual, no RANSAC consensus, flip or blow-up): not measurable evidence. */
    HOMOGRAPHY_FIT_FAILED,
    DEGENERATE_HOMOGRAPHY,
    FLAT_SCENE,
    DEGENERATE_CORRELATION,
    SCORE_IN_UNCERTAIN_BAND,
    /** The residual is low but the sweep was too short to tell a flat photo from a low-relief real item. */
    LOW_RELIEF_EVIDENCE,
    /** Geometry passed, but the depth model's depth order disagrees with the measured parallax (depth veto). */
    DEPTH_CONTRADICTS_GEOMETRY,
}
