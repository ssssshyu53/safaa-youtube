package org.schabi.newpipe.player.modesty

import android.content.Context
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import java.util.UUID
import java.util.WeakHashMap
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.player.helper.PlayerHelper
import org.schabi.newpipe.player.mediaitem.MediaItemTag

/** Tags analyzable decoded formats and their media item with the same source identity. */
class ModestySource private constructor(source: MediaSource, private val token: Token) : WrappingMediaSource(source) {
    class Token(val id: String)

    private val original = source.mediaItem

    override fun canUpdateMediaItem(mediaItem: MediaItem): Boolean = sameInput(mediaItem) && super.canUpdateMediaItem(mediaItem)

    private fun sameInput(mediaItem: MediaItem): Boolean = mediaItem.localConfiguration?.uri == original.localConfiguration?.uri && youtubeVod(mediaItem) === youtubeVod(original)

    init {
        updateMediaItem(source.mediaItem)
    }

    override fun updateMediaItem(mediaItem: MediaItem) {
        check(sameInput(mediaItem))
        val extras = mediaItem.mediaMetadata.extras?.let(::Bundle) ?: Bundle()
        extras.putString(KEY, token.id)
        super.updateMediaItem(mediaItem.buildUpon().setMediaMetadata(mediaItem.mediaMetadata.buildUpon().setExtras(extras).build()).build())
    }

    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod = Period(super.createPeriod(id, allocator, startPositionUs), token)

    override fun releasePeriod(mediaPeriod: MediaPeriod) = super.releasePeriod((mediaPeriod as Period).delegate)

    private class Period(val delegate: MediaPeriod, private val token: Token) : MediaPeriod by delegate {
        override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
            delegate.prepare(
                object : MediaPeriod.Callback {
                    override fun onPrepared(mediaPeriod: MediaPeriod) = callback.onPrepared(this@Period)
                    override fun onContinueLoadingRequested(source: MediaPeriod) = callback.onContinueLoadingRequested(this@Period)
                },
                positionUs
            )
        }

        override fun selectTracks(
            selections: Array<out ExoTrackSelection?>,
            mayRetainStreamFlags: BooleanArray,
            streams: Array<SampleStream?>,
            streamResetFlags: BooleanArray,
            positionUs: Long
        ): Long {
            val previous = streams.copyOf()
            for (i in streams.indices) streams[i] = (streams[i] as? Stream)?.delegate ?: streams[i]
            val result = delegate.selectTracks(selections, mayRetainStreamFlags, streams, streamResetFlags, positionUs)
            for (i in streams.indices) {
                val stream = streams[i] ?: continue
                val old = previous[i] as? Stream
                streams[i] = if (old?.delegate === stream) old else Stream(stream, token)
            }
            return result
        }
    }

    internal class Stream(val delegate: SampleStream, private val token: Token) : SampleStream by delegate {
        override fun readData(formatHolder: FormatHolder, buffer: DecoderInputBuffer, readFlags: Int): Int {
            val result = delegate.readData(formatHolder, buffer, readFlags)
            if (result == C.RESULT_FORMAT_READ) {
                val format = formatHolder.format!!
                if (MimeTypes.isVideo(format.sampleMimeType)) formatHolder.format = format.buildUpon().setCustomData(token).build()
            }
            return result
        }
    }

    companion object {
        private const val KEY = "modesty.source"

        // Bundle metadata carries only the id; the source token owns the weak key.
        private val versions = WeakHashMap<String, LocalVideoVersion>()

        @JvmStatic
        internal fun local(context: Context, item: MediaItem, fallback: ProgressiveMediaSource.Factory): MediaSource {
            val uri = item.localConfiguration?.uri
            if (!ModestyFilter.isLocal(uri) || !ModestyFilter.isOn(context) || android.os.Build.VERSION.SDK_INT < 24) {
                return wrap(fallback.createMediaSource(item))
            }
            val token = Token(UUID.randomUUID().toString())
            val version = LocalVideoVersion()
            synchronized(versions) { versions[token.id] = version }
            val source = ProgressiveMediaSource.Factory { LocalVideoDataSource(context, version) }
                .setContinueLoadingCheckIntervalBytes(PlayerHelper.getProgressiveLoadIntervalBytes(context))
                .createMediaSource(item)
            return ModestySource(source, token)
        }

        @JvmStatic
        @JvmName("version")
        internal fun version(sourceId: String): LocalVideoVersion? = synchronized(versions) { versions[sourceId] }

        @JvmStatic
        fun wrap(source: MediaSource): MediaSource = if (ModestyFilter.isLocal(source.mediaItem.localConfiguration?.uri) || youtubeVod(source.mediaItem) != null) {
            ModestySource(source, Token(UUID.randomUUID().toString()))
        } else {
            source
        }

        @JvmStatic
        fun youtubeVod(item: MediaItem?): StreamInfo? {
            val tag = MediaItemTag.from(item).orElse(null) ?: return null
            val quality = tag.maybeQuality.orElse(null) ?: return null
            if (!quality.isAdaptive && quality.selectedVideoStream?.deliveryMethod != DeliveryMethod.PROGRESSIVE_HTTP) return null
            return tag.maybeStreamInfo.orElse(null)?.takeIf {
                it.serviceId == ServiceList.YouTube.serviceId && it.streamType == StreamType.VIDEO_STREAM
            }
        }

        @JvmStatic
        fun id(item: MediaItem?): String? = item?.mediaMetadata?.extras?.getString(KEY)
    }
}
