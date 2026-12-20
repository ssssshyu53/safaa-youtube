package com.example

import com.example.audio.MusiclessDownloadGate
import com.example.audio.MusiclessDsp
import com.example.audio.MusiclessLead
import com.example.data.isCoroutineCancellation
import java.io.File
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.services.youtube.ItagItem
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator

class SawnMusiclessEngineTest {

  @Test
  fun musiclessDsp_reconstructsStereoSineWithUnityMask() {
    val dsp = MusiclessDsp(MusiclessDsp.FRAMES)
    val totalFrames = MusiclessDsp.WINDOW
    val stereo = FloatArray(totalFrames * 2)
    for (i in 0 until totalFrames) {
      val phase = 2.0 * PI * 440.0 * i / MusiclessDsp.RATE
      stereo[i * 2] = (0.4 * sin(phase)).toFloat()
      stereo[i * 2 + 1] = (0.25 * sin(phase + 0.5)).toFloat()
    }

    val analysis = dsp.analyze(stereo)
    val spec = analysis[0]
    val magnitude = analysis[1]
    val unityMask = FloatArray(magnitude.size) { 1.0f }
    val reconstructed = dsp.synthesize(spec, unityMask)

    // Compare interior region away from boundary tapering
    val startSample = MusiclessDsp.OVERLAP
    val endSample = totalFrames - MusiclessDsp.OVERLAP
    var errSq = 0.0
    var refSq = 0.0
    for (i in startSample until endSample) {
      val diffL = reconstructed[i * 2] - stereo[i * 2]
      val diffR = reconstructed[i * 2 + 1] - stereo[i * 2 + 1]
      errSq += diffL * diffL + diffR * diffR
      refSq += stereo[i * 2] * stereo[i * 2] + stereo[i * 2 + 1] * stereo[i * 2 + 1]
    }
    val relativeRmsError = sqrt(errSq / refSq)
    assertTrue("Expected near-lossless reconstruction (< 0.02), got $relativeRmsError", relativeRmsError < 0.02)
  }

  @Test
  fun musiclessLead_enforcesStartupAndResumeHysteresis() {
    val lead = MusiclessLead()

    // Before 1s ready buffer -> stays holding
    lead.update(500_000L, true, false, 1f)
    assertTrue(lead.holding)

    // Reaching 1s startup buffer -> releases hold
    lead.update(1_100_000L, true, false, 1f)
    assertFalse(lead.holding)

    // Dropping below 100ms * speed -> enters underrun hold
    lead.update(80_000L, true, false, 1f)
    assertTrue(lead.holding)

    // Underrun hysteresis requires 2.5s before resuming
    lead.update(1_500_000L, true, false, 1f)
    assertTrue(lead.holding)

    lead.update(2_600_000L, true, false, 1f)
    assertFalse(lead.holding)

    // Stream finishing always releases hold immediately
    lead.update(10_000L, false, true, 1f)
    assertFalse(lead.holding)
  }

  @Test
  fun musiclessDownloadGate_preservesIntendedPlayStateAcrossHolds() {
    val gate = MusiclessDownloadGate()

    // Models missing & user wanted playback -> forces actual play = false while keeping intent
    assertFalse(gate.update(true, true))
    assertTrue(gate.isBlocked)
    assertTrue(gate.playIntent(false))

    // User pauses explicitly while waiting -> intent flips to false
    assertFalse(gate.request(false))
    assertFalse(gate.playIntent(false))

    // User resumes while waiting -> actual play still false while blocked, intent true
    assertFalse(gate.request(true))
    assertTrue(gate.playIntent(false))

    // Models ready -> automatically resumes because intent was true
    assertTrue(gate.update(false, false))
    assertFalse(gate.isBlocked)
  }

  @Test
  fun integratedSawnDashManifestCreator_generatesValidMpdForVideoAndAudioItags() {
    val videoItag = ItagItem.getItag(136).apply {
      setCodec("avc1.4d401f")
      setWidth(1280)
      setHeight(720)
      setFps(30)
      setBitrate(1_200_000)
      setInitStart(0)
      setInitEnd(739)
      setIndexStart(740)
      setIndexEnd(1_500)
      setContentLength(10_000_000L)
      setApproxDurationMs(120_000L)
    }
    val videoMpd = YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(
      "https://rr1---sn-test.googlevideo.com/videoplayback?itag=136&mime=video/mp4",
      videoItag,
      120L,
    )
    assertTrue("Expected valid DASH MPD root", videoMpd.contains("<MPD"))
    assertTrue("Expected video init range", videoMpd.contains("0-739"))
    assertTrue("Expected video index range", videoMpd.contains("740-1500"))

    val audioItag = ItagItem.getItag(140).apply {
      setCodec("mp4a.40.2")
      setAudioChannels(2)
      setSampleRate(44100)
      setBitrate(128_000)
      setInitStart(0)
      setInitEnd(631)
      setIndexStart(632)
      setIndexEnd(1_020)
      setContentLength(2_000_000L)
      setApproxDurationMs(120_000L)
    }
    val audioMpd = YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(
      "https://rr1---sn-test.googlevideo.com/videoplayback?itag=140&mime=audio/mp4",
      audioItag,
      120L,
    )
    assertTrue("Expected valid audio DASH MPD root", audioMpd.contains("<MPD"))
    assertTrue("Expected audio index range", audioMpd.contains("632-1020"))
  }

  @Test
  fun coroutineCancellationHelper_detectsWrappedStandaloneCancellation() {
    val wrapped = IllegalStateException(
      "StandaloneCoroutine was cancelled",
      CancellationException("StandaloneCoroutine was cancelled"),
    )
    assertTrue(wrapped.isCoroutineCancellation())
    assertTrue(IllegalStateException("Job was cancelled").isCoroutineCancellation())
    assertFalse(IllegalStateException("HTTP 403 Forbidden").isCoroutineCancellation())
  }

  @Test
  fun bundledYuNetModel_existsWithVerifiedSha256() {
    val candidates = listOf(
      File("src/main/assets/yunet.onnx"),
      File("app/src/main/assets/yunet.onnx"),
    )
    val yunet = candidates.firstOrNull { it.exists() } ?: candidates.first()
    assertTrue("Expected yunet.onnx bundled in assets", yunet.exists())
    val digest = MessageDigest.getInstance("SHA-256")
    yunet.inputStream().use { input ->
      val buf = ByteArray(64 * 1024)
      while (true) {
        val n = input.read(buf)
        if (n <= 0) break
        digest.update(buf, 0, n)
      }
    }
    val hex = digest.digest().joinToString("") { "%02x".format(it) }
    assertEquals("8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4", hex)
  }
}
