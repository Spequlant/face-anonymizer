package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShutterTest {
    private fun action(mode: CaptureMode, rec: Boolean = false, fin: Boolean = false, off: Boolean = false) =
        Shutter.action(mode, rec, fin, off)

    @Test
    fun photoModeTakesPhoto() {
        assertEquals(ShutterAction.TAKE_PHOTO, action(CaptureMode.PHOTO))
    }

    @Test
    fun videoModeStartsRecording() {
        assertEquals(ShutterAction.START_RECORDING, action(CaptureMode.VIDEO))
    }

    @Test
    fun whileRecordingEveryTapStopsRegardlessOfSelectedMode() {
        assertEquals(ShutterAction.STOP_RECORDING, action(CaptureMode.VIDEO, rec = true))
        assertEquals(ShutterAction.STOP_RECORDING, action(CaptureMode.PHOTO, rec = true))
    }

    @Test
    fun nothingHappensWhileFinalizingOrProcessingGalleryVideo() {
        for (mode in CaptureMode.entries) {
            assertEquals(ShutterAction.NONE, action(mode, fin = true))
            assertEquals(ShutterAction.NONE, action(mode, off = true))
        }
    }

    @Test
    fun shutterNeedsReadyCameraExceptForStopping() {
        assertFalse(Shutter.enabled(CaptureMode.PHOTO, false, false, false, cameraReady = false))
        assertTrue(Shutter.enabled(CaptureMode.PHOTO, false, false, false, cameraReady = true))
        assertTrue(Shutter.enabled(CaptureMode.VIDEO, true, false, false, cameraReady = false))
        assertFalse(Shutter.enabled(CaptureMode.VIDEO, false, true, false, cameraReady = true))
        assertFalse(Shutter.enabled(CaptureMode.VIDEO, false, false, true, cameraReady = true))
    }

    @Test
    fun styleIsWhiteForPhotoRedForVideoAndShrunkWhileRecording() {
        val photo = Shutter.style(CaptureMode.PHOTO, recording = false)
        val video = Shutter.style(CaptureMode.VIDEO, recording = false)
        val rec = Shutter.style(CaptureMode.VIDEO, recording = true)
        assertFalse(photo.red)
        assertTrue(video.red)
        assertTrue(rec.red)
        assertEquals(1f, photo.innerScale, 1e-6f)
        assertEquals(1f, video.innerScale, 1e-6f)
        assertTrue(rec.innerScale < 0.6f)
        // kruh → zaoblený čtverec
        assertEquals(0.5f, video.cornerFraction, 1e-6f)
        assertTrue(rec.cornerFraction < 0.3f)
        assertNotEquals(video, rec)
    }

    @Test
    fun recordingStyleDoesNotDependOnSelectedModeOnlyVideoHasItIdle() {
        assertEquals(
            Shutter.style(CaptureMode.VIDEO, true),
            Shutter.style(CaptureMode.PHOTO, true),
        )
    }

    @Test
    fun captureModeCanChangeOnlyWhenIdle() {
        assertTrue(Shutter.canChangeCaptureMode(recording = false, finalizing = false))
        assertFalse(Shutter.canChangeCaptureMode(recording = true, finalizing = false))
        assertFalse(Shutter.canChangeCaptureMode(recording = false, finalizing = true))
    }

    @Test
    fun captureModeNameParsingFallsBackToPhoto() {
        assertEquals(CaptureMode.VIDEO, CaptureMode.fromName("VIDEO"))
        assertEquals(CaptureMode.PHOTO, CaptureMode.fromName("hologram"))
        assertEquals(CaptureMode.PHOTO, CaptureMode.fromName(null))
    }

    @Test
    fun timerFormatsMinutesAndHours() {
        assertEquals("00:00", StatusFormat.timer(0))
        assertEquals("00:09", StatusFormat.timer(9_999))
        assertEquals("01:05", StatusFormat.timer(65_000))
        assertEquals("59:59", StatusFormat.timer(3_599_000))
        assertEquals("1:00:00", StatusFormat.timer(3_600_000))
        assertEquals("00:00", StatusFormat.timer(-5_000))
    }
}
