package com.ljyh.mei.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewDurationPolicyTest {
    @Test
    fun detectsPreviewAtBothInclusiveBoundariesWhenExpectedLengthIsLongOrUnknown() {
        for (expected in listOf(null, 0L, -1L, 45_000L, 180_000L)) {
            assertTrue(PreviewDurationPolicy.isSuspectedPreview(25_000L, expected))
            assertTrue(PreviewDurationPolicy.isSuspectedPreview(32_000L, expected))
        }
    }

    @Test
    fun ignoresActualDurationsOutsidePreviewWindow() {
        assertFalse(PreviewDurationPolicy.isSuspectedPreview(24_999L, 180_000L))
        assertFalse(PreviewDurationPolicy.isSuspectedPreview(32_001L, 180_000L))
        assertFalse(PreviewDurationPolicy.isSuspectedPreview(Long.MIN_VALUE, 180_000L))
    }

    @Test
    fun preservesGenuineShortTracksAndTracksWithUnknownStreamDuration() {
        assertFalse(PreviewDurationPolicy.isSuspectedPreview(30_000L, 44_999L))
        assertFalse(PreviewDurationPolicy.isSuspectedPreview(0L, 180_000L))
        assertFalse(PreviewDurationPolicy.isSuspectedPreview(-1L, null))
    }
}
