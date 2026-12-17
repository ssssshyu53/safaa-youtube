package com.example.vision.modesty

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator

/**
 * Wraps a video [MediaSource] and stamps decoded video `Format.customData` with [Token] so
 * [CensorRenderer] reliably binds every rendered frame to the matching [FaceTimeline].
 */
@OptIn(UnstableApi::class)
class ModestySource(
  source: MediaSource,
  private val token: Token,
) : WrappingMediaSource(source) {

  class Token(val id: String)

  override fun createPeriod(
    id: MediaSource.MediaPeriodId,
    allocator: Allocator,
    startPositionUs: Long,
  ): MediaPeriod = Period(super.createPeriod(id, allocator, startPositionUs), token)

  override fun releasePeriod(mediaPeriod: MediaPeriod) =
    super.releasePeriod((mediaPeriod as Period).delegate)

  private class Period(
    val delegate: MediaPeriod,
    private val token: Token,
  ) : MediaPeriod by delegate {
    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
      delegate.prepare(
        object : MediaPeriod.Callback {
          override fun onPrepared(mediaPeriod: MediaPeriod) = callback.onPrepared(this@Period)
          override fun onContinueLoadingRequested(source: MediaPeriod) =
            callback.onContinueLoadingRequested(this@Period)
        },
        positionUs,
      )
    }

    override fun selectTracks(
      selections: Array<out ExoTrackSelection?>,
      mayRetainStreamFlags: BooleanArray,
      streams: Array<SampleStream?>,
      streamResetFlags: BooleanArray,
      positionUs: Long,
    ): Long {
      val previous = streams.copyOf()
      for (i in streams.indices) {
        streams[i] = (streams[i] as? Stream)?.delegate ?: streams[i]
      }
      val result = delegate.selectTracks(
        selections,
        mayRetainStreamFlags,
        streams,
        streamResetFlags,
        positionUs,
      )
      for (i in streams.indices) {
        val stream = streams[i] ?: continue
        val old = previous[i] as? Stream
        streams[i] = if (old?.delegate === stream) old else Stream(stream, token)
      }
      return result
    }
  }

  internal class Stream(
    val delegate: SampleStream,
    private val token: Token,
  ) : SampleStream by delegate {
    override fun readData(
      formatHolder: FormatHolder,
      buffer: DecoderInputBuffer,
      readFlags: Int,
    ): Int {
      val result = delegate.readData(formatHolder, buffer, readFlags)
      if (result == C.RESULT_FORMAT_READ) {
        val format = formatHolder.format
        if (format != null && MimeTypes.isVideo(format.sampleMimeType)) {
          formatHolder.format = format.buildUpon().setCustomData(token).build()
        }
      }
      return result
    }
  }
}
