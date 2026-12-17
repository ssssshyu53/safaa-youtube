package com.example

import com.example.audio.MusiclessDownloadGate
import com.example.audio.MusiclessDsp
import com.example.audio.MusiclessLead
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
