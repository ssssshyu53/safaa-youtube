package org.schabi.newpipe.player.modesty

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.SampleStream
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.schabi.newpipe.player.musicless.MusiclessSource

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ModestySourceTest {
    private val context = RuntimeEnvironment.getApplication()
    private val factory = ProgressiveMediaSource.Factory(DefaultDataSource.Factory(context))

    @Test
    fun onlyLocalSourcesGetUniqueTokensAndExistingMetadataSurvives() {
        val item = MusiclessSource.mark(MediaItem.fromUri("file:///phone.mp4"), true)
        val first = ModestySource.wrap(factory.createMediaSource(item))
        val second = ModestySource.wrap(factory.createMediaSource(item))
        assertNotNull(ModestySource.id(first.mediaItem))
        assertNotEquals(ModestySource.id(first.mediaItem), ModestySource.id(second.mediaItem))
        org.junit.Assert.assertTrue(MusiclessSource.isVoicesOnly(first.mediaItem))
        val remote = factory.createMediaSource(MediaItem.fromUri("https://example.org/stream"))
        assertSame(remote, ModestySource.wrap(remote))
        assertNull(ModestySource.id(remote.mediaItem))
    }

    @Test
    fun youtubeVodIsBoundButLiveAndOtherSitesAreNot() {
        fun source(
            service: Int,
            type: org.schabi.newpipe.extractor.stream.StreamType,
            delivery: org.schabi.newpipe.extractor.stream.DeliveryMethod = org.schabi.newpipe.extractor.stream.DeliveryMethod.PROGRESSIVE_HTTP
        ): androidx.media3.exoplayer.source.MediaSource {
            val info = org.schabi.newpipe.extractor.stream.StreamInfo(service, "test", "https://example.org/video", "test").apply { streamType = type }
            val video = org.schabi.newpipe.extractor.stream.VideoStream.Builder().setId("test")
                .setContent(info.url, true).setResolution("360p").setIsVideoOnly(true).setDeliveryMethod(delivery).build()
            val tag = org.schabi.newpipe.player.mediaitem.StreamInfoTag.of(info, listOf(video), 0, emptyList(), -1)
            return factory.createMediaSource(MediaItem.fromUri("https://example.org/video").buildUpon().setTag(tag).build())
        }
        val youtube = org.schabi.newpipe.extractor.ServiceList.YouTube.serviceId
        val vod = source(youtube, org.schabi.newpipe.extractor.stream.StreamType.VIDEO_STREAM)
        assertNotNull("VOD metadata must survive source construction", ModestySource.youtubeVod(vod.mediaItem))
        val a = ModestySource.wrap(vod)
        val b = ModestySource.wrap(source(youtube, org.schabi.newpipe.extractor.stream.StreamType.VIDEO_STREAM))
        assertNotNull(ModestySource.id(a.mediaItem))
        assertNotEquals(ModestySource.id(a.mediaItem), ModestySource.id(b.mediaItem))
        org.junit.Assert.assertFalse(a.canUpdateMediaItem(b.mediaItem))
        org.junit.Assert.assertThrows(IllegalStateException::class.java) { a.updateMediaItem(b.mediaItem) }
        val timeline = FaceTimeline(FaceTimeline.EVERYONE, FaceTimeline.FACE, false, ModestySource.id(a.mediaItem))
        org.junit.Assert.assertTrue(timeline.matches(ModestySource.Token(ModestySource.id(a.mediaItem)!!)))
        org.junit.Assert.assertFalse(timeline.matches(ModestySource.Token(ModestySource.id(b.mediaItem)!!)))
        val live = source(youtube, org.schabi.newpipe.extractor.stream.StreamType.LIVE_STREAM)
        assertSame(live, ModestySource.wrap(live))
        assertNull(ModestySource.youtubeVod(live.mediaItem))
        val otf = source(youtube, org.schabi.newpipe.extractor.stream.StreamType.VIDEO_STREAM, org.schabi.newpipe.extractor.stream.DeliveryMethod.DASH)
        assertSame(otf, ModestySource.wrap(otf))
        val other = source(-1, org.schabi.newpipe.extractor.stream.StreamType.VIDEO_STREAM)
        assertSame(other, ModestySource.wrap(other))
    }

    @Test
    fun videoFramesCarrySourceIdentityBeforeApplicationThreadTransitionCallbacks() {
        val delegate = mock(SampleStream::class.java)
        `when`(delegate.readData(any(), any(), anyInt())).thenReturn(C.RESULT_FORMAT_READ)
        val token = ModestySource.Token("local-A")
        val tagged = ModestySource.Stream(delegate, token)
        val holder = FormatHolder()
        holder.format = Format.Builder().setSampleMimeType("video/avc").build()
        tagged.readData(holder, DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL), 0)
        assertSame(token, holder.format!!.customData)
        val local = FaceTimeline(FaceTimeline.EVERYONE, FaceTimeline.FACE, false, "local-A")
        org.junit.Assert.assertTrue(local.matches(holder.format!!.customData))
        // The application thread still owns A's analyzed timeline when stream B starts.
        holder.format = Format.Builder().setSampleMimeType("video/avc").build()
        org.junit.Assert.assertFalse(local.matches(holder.format!!.customData))
        ModestySource.Stream(delegate, ModestySource.Token("local-B"))
            .readData(holder, DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL), 0)
        org.junit.Assert.assertFalse(local.matches(holder.format!!.customData))
    }
}
