package com.example.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executor
import org.junit.Assert.assertTrue
import org.junit.Test

class MusiclessAudioProcessorRegressionTest {

  @Test
  fun musiclessAudioProcessor_handlesFullSpleeterWindowRampWithoutArrayIndexOutOfBounds() {
    val passThroughWorker = object : MusiclessAudioProcessor.Worker() {
      override fun infer(block: FloatArray): FloatArray = block.copyOf()
    }
    val processor = MusiclessAudioProcessor(passThroughWorker, Executor(Runnable::run))
    val format = AudioFormat(MusiclessDsp.RATE, 2, C.ENCODING_PCM_16BIT)
    processor.configure(format)
    processor.flush()

    assertTrue(MusiclessAudioProcessor.MAX_INPUT_FRAMES >= MusiclessDsp.WINDOW)
    assertTrue(MusiclessAudioProcessor.MAX_INPUT_FRAMES >= MdxNetDsp.CHUNK_FRAMES)

    // Feed 600,000 stereo frames (~13.6s): spans FIRST_WINDOW (65,536), Window 2 (131,072),
    // Window 3 (262,144 — previously crashed at index 522,240), and Window 4 (524,288).
    val chunkFrames = 4096
    val totalInputFrames = 600_000
    val chunkBytes = chunkFrames * 4
    val inputBuffer = ByteBuffer.allocateDirect(chunkBytes).order(ByteOrder.nativeOrder())
    var fedFrames = 0
    var outputBytes = 0L

    while (fedFrames < totalInputFrames) {
      val framesNow = minOf(chunkFrames, totalInputFrames - fedFrames)
      inputBuffer.clear()
      for (i in 0 until framesNow) {
        val sample = (((fedFrames + i) % 100) * 120).toShort()
        inputBuffer.putShort(sample)
        inputBuffer.putShort(sample)
      }
      inputBuffer.flip()
      processor.queueInput(inputBuffer)
      val out = processor.getOutput()
      outputBytes += out.remaining()
      out.position(out.limit())
      fedFrames += framesNow
    }

    processor.queueEndOfStream()
    var safetyDrain = 0
    while (!processor.isEnded && safetyDrain++ < 64) {
      val tail = processor.getOutput()
      outputBytes += tail.remaining()
      tail.position(tail.limit())
    }

    assertTrue("Expected processed PCM bytes across full window ramp", outputBytes > 0L)
    processor.reset()
  }
}
