package com.ljyh.mei.playback

/** Identifies likely short previews without classifying genuine short tracks as failures. */
internal object PreviewDurationPolicy {
    const val PREVIEW_MIN_MS = 25_000L
    const val PREVIEW_MAX_MS = 32_000L
    const val MIN_EXPECTED_FULL_TRACK_MS = 45_000L

    fun isSuspectedPreview(actualDurationMs: Long, expectedTrackDurationMs: Long?): Boolean {
        if (actualDurationMs !in PREVIEW_MIN_MS..PREVIEW_MAX_MS) return false
        return expectedTrackDurationMs == null || expectedTrackDurationMs <= 0L ||
            expectedTrackDurationMs >= MIN_EXPECTED_FULL_TRACK_MS
    }
}
