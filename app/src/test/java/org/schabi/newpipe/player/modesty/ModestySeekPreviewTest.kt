package org.schabi.newpipe.player.modesty

import android.app.Application
import android.graphics.Bitmap
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.CALLS_REAL_METHODS
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.Frameset
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import org.schabi.newpipe.player.mediaitem.StreamInfoTag
import org.schabi.newpipe.player.musicless.MusiclessModels

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ModestySeekPreviewTest {
    private val context = RuntimeEnvironment.getApplication()
    private val engine = mock(ExoPlayer::class.java)
    private val frameset = Frameset(listOf("page"), 64, 64, 2, 1000, 2, 1)
    private val faces = floatArrayOf(.25f, .25f, .375f, .375f, .625f, .625f, .75f, .75f)
    private val colors = IntArray(64 * 64) { 0xff000000.toInt() or it }

    @After
    fun reset() {
        ModestyFilter.prefs(context).edit().clear().commit()
        ModestyFilter.models = null
    }

    @Test
    fun analyzedCropUsesTileTimeAndPreservesEveryPixelOutsideTheBoxes() {
        withTimeline { timeline ->
            // Slider is at 1.8 s, but the storyboard shows the analyzed tile from 1.0 s.
            val result = cover(1800)
            for (y in 0 until 64) {
                for (x in 0 until 64) {
                    if ((x in 14..25 && y in 14..25) || (x in 38..49 && y in 38..49)) continue
                    assertEquals(colors[y * 64 + x], result.getPixel(x, y))
                }
            }
            assertNotEquals(colors[16 * 64 + 16], result.getPixel(16, 16))
            assertEquals(0L, timeline.lastDrawnUs())
            assertSame(FaceTimeline.ALL, Thumbnails.coverAt(timeline, 60_000_000).boxes)
            assertEquals(-1L, timeline.takeWanted())
        }
    }

    @Test
    fun unanalyzedUnboundUnavailableAndFailedChecksMosaicTheWholeCrop() {
        withTimeline { timeline ->
            assertWhole(cover(0))
            assertWhole(cover(1000, Frameset(listOf("old"), 64, 64, 2, 1000, 2, 1)))
            ModestyFilter.models!!.status = MusiclessModels.Status.NOT_DOWNLOADED
            assertWhole(cover(1000))
            ModestyFilter.models!!.status = MusiclessModels.Status.READY
            // Same storyboard information, but a new playback source token, not yet analyzed.
            play(frameset)
            assertWhole(cover(1000))
            assertEquals(0L, timeline.lastDrawnUs())
        }
        assertWhole(checkNotNull(ModestySeekPreview.coverCrop(crop()) { error("timeline check failed") }))
    }

    @Test
    fun frameStyleAndNsfwWindowMosaicTheWholeCrop() {
        withTimeline(style = FaceTimeline.FRAME) { assertWhole(cover(1000)) }
        withTimeline(who = ModestyFilter.OFF, nsfw = true) { timeline ->
            timeline.add(1_200_000, FaceTimeline.NONE, emptyList(), true)
            timeline.add(1_600_000, FaceTimeline.NONE)
            assertWhole(cover(1000))
        }
    }

    @Test
    fun outlineUsesTheTimelineMask() {
        withTimeline(style = FaceTimeline.OUTLINE) { timeline ->
            val person = PersonDetector.Person(floatArrayOf(.25f, .25f, .75f, .75f), booleanArrayOf(true, false, false, false), 2, 2)
            timeline.add(1_100_000, FaceTimeline.NONE, listOf(person), false)
            val result = cover(1000)
            assertNotEquals(colors[30 * 64 + 28], result.getPixel(28, 30))
            assertEquals(colors[44 * 64 + 28], result.getPixel(28, 44))
        }
    }

    @Test
    fun womenAndMenModesLeaveTheSparedTrackUnchanged() {
        for (who in listOf(FaceTimeline.WOMEN, FaceTimeline.MEN)) {
            withTimeline(who = who) { timeline ->
                timeline.restart(0)
                val vote = if (who == FaceTimeline.WOMEN) 1 else -1
                repeat(FaceTimeline.VOTE_CAP) { index ->
                    timeline.vote(timeline.add(1_000_000L + index * 100_000L, faces)[0], vote)
                }
                timeline.cut()
                val result = cover(1000)
                assertEquals(colors[16 * 64 + 16], result.getPixel(16, 16))
                assertNotEquals(colors[40 * 64 + 40], result.getPixel(40, 40))
            }
        }
    }

    @Test
    fun coverOffTransfersTheOriginalToThePresenter() {
        val crop = crop()
        assertSame(crop, ModestySeekPreview.cover(context, crop, null, null, 0))
        crop.recycle()
    }

    private fun withTimeline(
        who: Int = FaceTimeline.EVERYONE,
        style: Int = FaceTimeline.FACE,
        nsfw: Boolean = false,
        test: (FaceTimeline) -> Unit
    ) {
        ModestyFilter.prefs(context).edit().putInt(ModestyFilter.KEY_WHO, who)
            .putInt(ModestyFilter.KEY_STYLE, style).putBoolean(ModestyFilter.KEY_NSFW, nsfw).commit()
        ModestyFilter.models = MusiclessModels(context.cacheDir, "", emptyArray(), emptyArray())
        val source = play(frameset)
        val timeline = FaceTimeline(who, style, nsfw, source).apply { add(1_000_000, faces) }
        // Supply sampled data in place of the live model/decoder worker.
        mockStatic(ModestyFilter::class.java, CALLS_REAL_METHODS).use { filter ->
            filter.`when`<FaceTimeline> { ModestyFilter.activeAnalysisFor(source) }.thenReturn(timeline)
            test(timeline)
        }
    }

    private fun play(frameset: Frameset): String {
        val info = StreamInfo(ServiceList.YouTube.serviceId, "test", "https://example.org/video", "test").apply {
            streamType = StreamType.VIDEO_STREAM
            previewFrames = listOf(frameset)
        }
        val video = VideoStream.Builder().setId("test").setContent(info.url, true).setResolution("360p").setIsVideoOnly(true).build()
        val tag = StreamInfoTag.of(info, listOf(video), 0, emptyList(), -1)
        val item = MediaItem.fromUri(info.url).buildUpon().setTag(tag).build()
        val source = ProgressiveMediaSource.Factory(DefaultDataSource.Factory(context)).createMediaSource(item)
        val boundItem = ModestySource.wrap(source).mediaItem
        `when`(engine.currentMediaItem).thenReturn(boundItem)
        return checkNotNull(ModestySource.id(boundItem))
    }

    private fun crop(): Bitmap = Bitmap.createBitmap(colors, 64, 64, Bitmap.Config.ARGB_8888)

    private fun cover(position: Int, frameset: Frameset = this.frameset): Bitmap {
        val crop = crop()
        return checkNotNull(ModestySeekPreview.cover(context, crop, engine, frameset, position)).also {
            assertNotSame(crop, it)
            assertTrue(crop.isRecycled)
        }
    }

    private fun assertWhole(bitmap: Bitmap) {
        assertNotEquals(colors[0], bitmap.getPixel(0, 0))
        assertEquals(bitmap.getPixel(0, 0), bitmap.getPixel(1, 1))
        assertNotEquals(colors.last(), bitmap.getPixel(63, 63))
    }
}
