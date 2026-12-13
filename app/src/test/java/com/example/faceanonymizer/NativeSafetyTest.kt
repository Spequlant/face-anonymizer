package com.example.faceanonymizer

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeSafetyTest {
    private fun tmp(): File = Files.createTempDirectory("fa202").toFile().also { it.deleteOnExit() }

    // ---------------------------------------------------------------- ReleaseOnce

    @Test
    fun releaseOnceRunsActionExactlyOnce() {
        val calls = AtomicInteger()
        val r = ReleaseOnce { calls.incrementAndGet() }
        assertFalse(r.isReleased)
        assertTrue(r.release())
        assertFalse(r.release())
        assertFalse(r.release())
        assertTrue(r.isReleased)
        assertEquals(1, calls.get())
    }

    @Test
    fun releaseOnceSwallowsExceptionsAndStaysReleased() {
        val calls = AtomicInteger()
        val r = ReleaseOnce {
            calls.incrementAndGet()
            throw IllegalStateException("native")
        }
        assertTrue(r.release())
        assertFalse(r.release())
        assertEquals(1, calls.get())
    }

    @Test
    fun releaseOnceIsThreadSafe() {
        val calls = AtomicInteger()
        val r = ReleaseOnce { calls.incrementAndGet() }
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        repeat(8) { pool.execute { start.await(); r.release() } }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
        assertEquals(1, calls.get())
    }

    // ---------------------------------------------------------------- MediaNativeLock

    @Test
    fun mediaLockSerializesAndTimesOut() {
        val inside = AtomicInteger()
        val maxInside = AtomicInteger()
        val pool = Executors.newFixedThreadPool(4)
        repeat(4) {
            pool.execute {
                MediaNativeLock.runAlways(5_000) {
                    val n = inside.incrementAndGet()
                    maxInside.updateAndGet { m -> maxOf(m, n) }
                    Thread.sleep(20)
                    inside.decrementAndGet()
                }
            }
        }
        pool.shutdown()
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        assertEquals(1, maxInside.get())

        // Zámek drží jiné vlákno → tryRun s krátkým limitem vrátí null a blok nespustí.
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = Thread { MediaNativeLock.runAlways(1_000) { held.countDown(); release.await() } }
        holder.start()
        assertTrue(held.await(5, TimeUnit.SECONDS))
        var ran = false
        assertNull(MediaNativeLock.tryRun(50) { ran = true; 1 })
        assertFalse(ran)
        release.countDown()
        holder.join(5_000)
        assertEquals(7, MediaNativeLock.tryRun(1_000) { 7 })
    }

    @Test
    fun mediaLockIsReentrantAndReleasedAfterException() {
        assertEquals(3, MediaNativeLock.runAlways(500) { MediaNativeLock.runAlways(500) { 3 } })
        try {
            MediaNativeLock.runAlways(500) { throw IllegalStateException("x") }
        } catch (_: IllegalStateException) {
        }
        val other = AtomicInteger()
        val t = Thread { other.set(MediaNativeLock.tryRun(500) { 1 } ?: -1) }
        t.start()
        t.join(5_000)
        assertEquals(1, other.get())
    }

    // ---------------------------------------------------------------- CodecFallback

    private val hw = CodecFallback.Info("c2.mtk.avc.encoder", software = false)
    private val sw1 = CodecFallback.Info("c2.android.avc.encoder", software = true)
    private val sw2 = CodecFallback.Info("OMX.google.h264.encoder", software = true)

    @Test
    fun codecOrderDefaultThenSoftware() {
        val order = CodecFallback.order(listOf(hw, sw2, sw1), softwareOnly = false, known = CodecFallback.SW_VIDEO_ENCODERS)
        assertEquals(listOf(null, "c2.android.avc.encoder", "OMX.google.h264.encoder"), order)
    }

    @Test
    fun codecOrderSoftwareOnly() {
        val order = CodecFallback.order(listOf(hw, sw1, sw2), softwareOnly = true, known = CodecFallback.SW_VIDEO_ENCODERS)
        assertEquals(listOf<String?>("c2.android.avc.encoder", "OMX.google.h264.encoder"), order)
        // žádný software v seznamu → výchozí (lepší než nic)
        assertEquals(listOf<String?>(null), CodecFallback.order(listOf(hw), softwareOnly = true, known = CodecFallback.SW_VIDEO_ENCODERS))
        assertEquals(listOf<String?>(null), CodecFallback.order(emptyList(), softwareOnly = false))
    }

    @Test
    fun softwareNames() {
        assertTrue(CodecFallback.isSoftwareName("c2.android.aac.encoder"))
        assertTrue(CodecFallback.isSoftwareName("OMX.google.h264.encoder"))
        assertFalse(CodecFallback.isSoftwareName("c2.mtk.avc.encoder"))
        assertFalse(CodecFallback.isSoftwareName("OMX.MTK.VIDEO.ENCODER.AVC"))
    }

    // ---------------------------------------------------------------- EncoderSizing

    @Test
    fun sizeCandidatesKeepOrderAndNoDuplicates() {
        val c = EncoderSizing.candidates(1920, 1080)
        assertEquals(1920 to 1080, c.first())
        assertEquals(c.size, c.toSet().size)
        assertEquals(1280 to 720, c[c.indexOf(1280 to 720)])
        assertEquals(640 to 360, c.last())
        // aspekt zachován v mezikrocích (1280 → 1280×720)
        assertTrue(c.contains(1280 to 720))
    }

    @Test
    fun sizeCandidatesPortraitFallbacks() {
        val c = EncoderSizing.candidates(1080, 1920)
        assertTrue(c.contains(720 to 1280))
        assertEquals(360 to 640, c.last())
    }

    @Test
    fun chooseSizePrefersWantedThenAlignedThenSmaller() {
        assertEquals(1002 to 566, EncoderSizing.choose(1002, 566) { _, _ -> true })
        // kodér chce násobky 16 → zarovnaná varianta
        val aligned = EncoderSizing.choose(1002, 566) { w, h -> w % 16 == 0 && h % 16 == 0 }
        assertEquals(1008 to 560, aligned)
        // kodér zvládne max 1280 na delší straně
        val small = EncoderSizing.choose(3840, 2160) { w, h -> w <= 1280 && h <= 720 }
        assertEquals(1280 to 720, small)
    }

    @Test
    fun chooseSizeFallsBackTo720pThen360pAndNull() {
        // poměr 21:9 na 640 px (jen 640×360 projde) → po zmenšených variantách dojde na pevné 640×360
        val r = EncoderSizing.choose(2560, 1080) { w, h -> w == 640 && h == 360 }
        assertEquals(640 to 360, r)
        assertNull(EncoderSizing.choose(2560, 1080) { _, _ -> false })
    }

    @Test
    fun chooseSizeTreatsExceptionsAsUnsupported() {
        val r = EncoderSizing.choose(1920, 1080) { w, _ -> if (w == 1920) throw IllegalArgumentException("null caps") else w == 1280 }
        assertEquals(1280 to 720, r)
        assertEquals(listOf(1280 to 720, 640 to 360), EncoderSizing.candidates(0, 0))
    }

    // ---------------------------------------------------------------- ThumbMath

    @Test
    fun thumbSizeRejectsInvalidAndNeverUpscales() {
        assertNull(ThumbMath.scaledSize(0, 100, 256))
        assertNull(ThumbMath.scaledSize(100, -1, 256))
        assertNull(ThumbMath.scaledSize(100, 100, 0))
        assertEquals(256 to 144, ThumbMath.scaledSize(1920, 1080, 256))
        assertEquals(100 to 50, ThumbMath.scaledSize(100, 50, 256))
        assertEquals(1 to 256, ThumbMath.scaledSize(1, 10_000, 256))
    }

    // ---------------------------------------------------------------- TraceStage + SafeMode

    @Test
    fun codecStagesRecognized() {
        assertTrue(TraceStage.isCodecStage("kodér video/avc: vytvoření (výchozí)"))
        assertTrue(TraceStage.isCodecStage("dekodér video/avc: configure/start c2.mtk.avc.decoder"))
        assertTrue(TraceStage.isCodecStage("kodér + dekodér: spuštění"))
        assertTrue(TraceStage.isCodecStage("první snímek (převod, detekce)"))
        assertTrue(TraceStage.isCodecStage("zpracování snímků (0 ms videa)"))
        assertFalse(TraceStage.isCodecStage("setupAudio: start"))
        assertFalse(TraceStage.isCodecStage("zvuk: kodér audio/mp4a-latm: vytvoření (výchozí)"))
        assertFalse(TraceStage.isCodecStage("chooseEncoderSize (1920x1080)"))
    }

    private fun entry(pid: Int, time: Long, stage: String, running: Boolean = true) =
        PipelineTrace.Entry(running, pid, time, "video 1/1", stage)

    @Test
    fun safeModeSoftwareCodecsAfterTwoCodecDeaths() {
        val sm = SafeMode(File(tmp(), "safe_mode.txt"))
        assertFalse(sm.softwareCodecs())
        assertFalse(sm.gpuOff())
        assertTrue(sm.registerDeath(entry(1, 100, "kodér video/avc: vytvoření (výchozí)")))
        assertFalse(sm.softwareCodecs())
        assertTrue(sm.gpuOff())
        // stejná událost se nezapočítá dvakrát
        assertFalse(sm.registerDeath(entry(1, 100, "kodér video/avc: vytvoření (výchozí)")))
        assertEquals(1, sm.state().codecDeaths)
        assertTrue(sm.registerDeath(entry(2, 200, "zpracování snímků (0 ms videa)")))
        assertTrue(sm.softwareCodecs())
        assertTrue(sm.isActive())
    }

    @Test
    fun safeModeNonCodecDeathOnlyDisablesGpu() {
        val sm = SafeMode(File(tmp(), "safe_mode.txt"))
        sm.registerDeath(entry(1, 1, "setupAudio: otevření extraktoru"))
        sm.registerDeath(entry(2, 2, "setupAudio: otevření extraktoru"))
        assertEquals(0, sm.state().codecDeaths)
        assertEquals(2, sm.state().offlineDeaths)
        assertFalse(sm.softwareCodecs())
        assertTrue(sm.gpuOff())
    }

    @Test
    fun safeModeIgnoresFinishedEntries() {
        val sm = SafeMode(File(tmp(), "safe_mode.txt"))
        assertFalse(sm.registerDeath(entry(1, 1, "ok", running = false)))
        assertFalse(sm.isActive())
    }

    @Test
    fun safeModeSuccessResetsCountersButKeepsGpuOffUntilReset() {
        val sm = SafeMode(File(tmp(), "safe_mode.txt"))
        sm.registerDeath(entry(1, 1, "kodér: x"))
        sm.registerDeath(entry(2, 2, "kodér: x"))
        assertTrue(sm.softwareCodecs())
        sm.onJobSucceeded()
        assertFalse(sm.softwareCodecs())
        assertEquals(0, sm.state().offlineDeaths)
        assertTrue(sm.gpuOff())
        sm.reset()
        assertFalse(sm.gpuOff())
        assertFalse(sm.isActive())
        // po resetu se stejná stará událost znovu nepočítá
        assertFalse(sm.registerDeath(entry(2, 2, "kodér: x")))
    }

    @Test
    fun safeModeSurvivesGarbageFile() {
        val f = File(tmp(), "safe_mode.txt")
        f.writeText("tohle\n=\ncodec=abc\n")
        val sm = SafeMode(f)
        assertEquals(0, sm.state().codecDeaths)
        assertNotNull(sm.state())
    }

    @Test
    fun gpuGuardNamedFilesAreIndependentOfPlateGuard() {
        val dir = tmp()
        val plate = PlateGuard(dir, 1)
        val gpu = PlateGuard(dir, 1, "gpu_landmarker")
        gpu.markPending()
        assertFalse(PlateGuard(dir, 2).onStartup())
        assertTrue(PlateGuard(dir, 2, "gpu_landmarker").onStartup())
        assertTrue(PlateGuard(dir, 3, "gpu_landmarker").isDisabled())
        assertFalse(plate.isDisabled())
    }
}
