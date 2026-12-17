package com.example

import com.example.data.VideoQualityOption
import com.example.vision.modesty.DashIndex
import com.example.vision.modesty.FaceTimeline
import com.example.vision.modesty.GenderVoter
import com.example.vision.modesty.NsfwDetector
import com.example.vision.modesty.PersonDetector
import com.example.vision.modesty.SafaaModestyManager
import com.example.vision.modesty.SafaaThumbnailsCensor
import com.example.vision.modesty.YuNet
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SawnModestyEngineTest {

  private fun box(type: String, body: ByteArray): ByteArray =
    ByteBuffer.allocate(8 + body.length)
      .putInt(8 + body.length)
      .put(type.toByteArray())
      .put(body)
      .array()

  private fun syntheticDashHead(chunks: Int, firstOffset: Long = 0L): ByteArray {
    val timescale = 1000
    val sidx = ByteBuffer.allocate(24 + 12 * chunks)
    sidx.putInt(0)
      .putInt(1)
      .putInt(timescale)
      .putInt(0)
      .putInt(firstOffset.toInt())
      .putShort(0)
      .putShort(chunks.toShort())
    for (i in 0 until chunks) {
      sidx.putInt(1000 * (i + 1))
        .putInt(5 * timescale)
        .putInt(0x90000000.toInt())
    }
    val out = ByteArrayOutputStream()
    out.write(box("ftyp", ByteArray(16)))
    out.write(box("moov", ByteArray(92)))
    out.write(box("sidx", sidx.array()))
    return out.toByteArray()
  }

  @Test
  fun dashIndex_parsesChunkOffsetsAndClipRuns() {
    val head = syntheticDashHead(10, 16L)
    val index = DashIndex.parse(head)
    assertEquals(124, index.headerBytes)
    assertEquals(50_000_000L, index.durationUs())

    val run = index.run(12_000_000L, 21_000_000L)
    assertEquals(10_000_000L, run.originUs)
    assertEquals(head.size + 16L + 1000L + 2000L, run.offset)
    assertEquals(3000L + 4000L + 5000L, run.length)
    assertEquals(25_000_000L, run.endUs)
  }

  @Test
  fun faceTimeline_requiresFiveAgreeingMaleVotesAndFailsClosed() {
    val timeline = FaceTimeline(FaceTimeline.WOMEN, FaceTimeline.BODY, false)
    val box = floatArrayOf(0.3f, 0.2f, 0.5f, 0.5f)
    val person = listOf(PersonDetector.Person(floatArrayOf(0.2f, 0.15f, 0.6f, 0.9f), booleanArrayOf(true), 1, 1))

    // Unanalyzed timestamp must cover entire frame fail-closed
    assertSame(FaceTimeline.ALL, timeline.boxesAt(0L))

    // Votes 1..4 remain covered until VOTE_CAP (5) agreeing male votes accumulate
    for (step in 0 until 4) {
      val t = step * 100_000L
      val ids = timeline.add(t, box, person, false)
      timeline.vote(ids[0], +1) // male
      assertTrue("Expected track still covered on vote ${step + 1}", timeline.boxesAt(t).isNotEmpty())
    }

    // 5th agreeing male vote clears both face and body
    val t5 = 400_000L
    val ids5 = timeline.add(t5, box, person, false)
    timeline.vote(ids5[0], +1)
    assertEquals(0, timeline.boxesAt(t5).size)

    // Any female vote contests the track immediately -> covered again!
    val t6 = 500_000L
    val ids6 = timeline.add(t6, box, person, false)
    timeline.vote(ids6[0], -1)
    assertTrue("Contested track must stay covered", timeline.boxesAt(t6).isNotEmpty())

    // Cut resets tracks so a newcomer at the same coordinates starts from 0 votes
    timeline.cut()
    val t7 = 600_000L
    val ids7 = timeline.add(t7, box, person, false)
    timeline.vote(ids7[0], +1)
    assertTrue("New track after cut must start covered", timeline.boxesAt(t7).isNotEmpty())
  }

  @Test
  fun faceTimeline_nsfwCoversWindowBeforeAndAfter() {
    val timeline = FaceTimeline(FaceTimeline.WOMEN, FaceTimeline.FACE, true)
    timeline.add(0L, floatArrayOf(), emptyList(), false)
    timeline.add(500_000L, floatArrayOf(), emptyList(), false)
    timeline.add(1_500_000L, floatArrayOf(), emptyList(), true)
    timeline.add(3_500_000L, floatArrayOf(), emptyList(), false)

    // 1.1s is within 500ms before the 1.5s flagged frame -> full cover!
    assertSame(FaceTimeline.ALL, timeline.boxesAt(1_100_000L))
    // 2.5s is within 1.5s after the 1.5s flagged frame -> full cover!
    assertSame(FaceTimeline.ALL, timeline.boxesAt(2_500_000L))
    // 0.2s is well before -> clear!
    assertEquals(0, timeline.boxesAt(200_000L).size)
  }

  @Test
  fun genderVoterAndNsfwAndPixelateWorkDeterministically() {
    assertEquals(+1, GenderVoter.decide(-2.5f, 2.5f, GenderVoter.VIDEO_FLOOR))
    assertEquals(-1, GenderVoter.decide(2.5f, -2.5f, GenderVoter.VIDEO_FLOOR))
    assertEquals(0, GenderVoter.decide(0.2f, 0.4f, GenderVoter.VIDEO_FLOOR))

    assertTrue(NsfwDetector.fires(floatArrayOf(0.02f, 0.05f, 0.1f, 0.7f, 0.13f), 50))
    assertFalse(NsfwDetector.fires(floatArrayOf(0.05f, 0.02f, 0.90f, 0.01f, 0.02f), 50))

    val cls = arrayOf(floatArrayOf(0.9f), FloatArray(0), FloatArray(0))
    val obj = arrayOf(floatArrayOf(0.9f), FloatArray(0), FloatArray(0))
    val box = arrayOf(floatArrayOf(1f, 1f, 0f, 0f), FloatArray(0), FloatArray(0))
    val decoded = YuNet.decode(cls, obj, box)
    assertEquals(1, decoded.size)

    // Pixelating safe pixels leaves outside region intact
    val px = IntArray(4 * 4) { i -> 0x100000 + i }
    val copy = px.clone()
    SafaaThumbnailsCensor.pixelate(px, 4, 4, SafaaThumbnailsCensor.Cover(floatArrayOf(), null))
    assertArrayEquals(copy, px)
  }

  @Test
  fun modestyManager_prefers360pIndexedAvcVideoOnlyDashOption() {
    val opts = listOf(
      VideoQualityOption("720p", 720, "https://example.com/720.mp4", "video/mp4", true, 30, "avc1.4d401f", 1800L),
      VideoQualityOption("360p vp9", 360, "https://example.com/360.webm", "video/webm", true, 30, "vp09.00.21", 900L),
      VideoQualityOption("360p", 360, "https://example.com/360.mp4", "video/mp4", true, 30, "avc1.4d401e", 1400L),
      VideoQualityOption("240p noidx", 240, "https://example.com/240.mp4", "video/mp4", true, 30, "avc1.4d4015", 0L),
    )
    val selected = SafaaModestyManager.selectBestDashAnalysisOption(opts)
    assertEquals("https://example.com/360.mp4", selected?.url)
  }
}
