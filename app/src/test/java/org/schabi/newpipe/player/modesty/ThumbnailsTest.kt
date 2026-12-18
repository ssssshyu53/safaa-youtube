package org.schabi.newpipe.player.modesty

import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ThumbnailsTest {
    private val ready = Thumbnails.Policy(FaceTimeline.EVERYONE, FaceTimeline.FACE, false, true)

    @Test
    fun signaturesSeparateSettingsAndReadiness() {
        val variants = listOf(
            ready,
            ready.copy(ready = false),
            ready.copy(who = FaceTimeline.WOMEN),
            ready.copy(style = FaceTimeline.FRAME),
            ready.copy(nsfw = true),
            ready.copy(who = ModestyFilter.OFF)
        )
        assertEquals(variants.size, variants.map { it.signature }.toSet().size)
    }

    @Test
    fun offPassesThroughAndUnavailableOrFailedChecksCoverWhole() {
        assertFalse(Thumbnails.decide(ready.copy(who = ModestyFilter.OFF)) { error("No analysis while off") }.needed)
        assertSame(FaceTimeline.ALL, Thumbnails.decide(ready.copy(ready = false)) { error("No models yet") }.boxes)
        for (error in listOf(TimeoutException(), RejectedExecutionException(), ExecutionException(IllegalStateException()))) {
            assertSame(FaceTimeline.ALL, Thumbnails.decide(ready) { throw error }.boxes)
        }
        val clear = Thumbnails.Cover(FaceTimeline.NONE)
        assertSame(clear, Thumbnails.decide(ready) { clear })
    }

    @Test
    fun picturesPixelateOnlyWhatIsCovered() {
        val input = IntArray(64 * 64) { it }
        val pixels = input.clone()
        val mask = ByteArray(64 * 64).apply { this[16 * 64 + 16] = 1 }
        Thumbnails.pixelate(pixels, 64, 64, Thumbnails.Cover(floatArrayOf(.5f, .5f, 1f, 1f), mask))
        assertNotEquals(input[48 * 64 + 48], pixels[48 * 64 + 48])
        assertNotEquals(input[16 * 64 + 16], pixels[16 * 64 + 16])
        assertEquals(input[0], pixels[0])
        Thumbnails.pixelate(pixels, 64, 64, Thumbnails.Cover(FaceTimeline.ALL))
        assertNotEquals(input[0], pixels[0])
    }

    @Test
    fun singleSampleKeepsUnsureFacesAndSparesConfirmedOthers() {
        val faces = floatArrayOf(.1f, .1f, .2f, .2f, .7f, .7f, .8f, .8f)
        val timeline = FaceTimeline.forStill(FaceTimeline.WOMEN, FaceTimeline.FACE, false)
        val cover = Thumbnails.singleSample(timeline, faces, emptyList(), false) {
            GenderVoter.decide(0f, if (it == 0) 3f else 2f, GenderVoter.PICTURE_FLOOR)
        }
        assertEquals(4, cover.boxes.size)
        check(cover.boxes[0] > .5f)
        assertEquals(0, GenderVoter.decide(0f, 1.6f, GenderVoter.PICTURE_FLOOR))
    }

    @Test
    fun stillNsfwKeepsTheActualSampleAndDoesNotWaitForFutureFrames() {
        for (flagged in listOf(false, true)) {
            val timeline = FaceTimeline.forStill(ModestyFilter.OFF, FaceTimeline.FACE, true)
            val cover = Thumbnails.singleSample(timeline, FaceTimeline.NONE, emptyList(), flagged) { error("No faces") }
            assertSame(if (flagged) FaceTimeline.ALL else FaceTimeline.NONE, cover.boxes)
        }
    }
}
