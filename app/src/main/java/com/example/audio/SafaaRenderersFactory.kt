package com.example.audio

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink

/**
 * Custom Media3 [DefaultRenderersFactory] wiring Sawn's on-device Spleeter ONNX vocal isolation
 * pipeline via [MusiclessAudioSink] + [MusiclessAudioProcessor]. Items tagged via [MusiclessSource.mark]
 * run real-time music removal; other items run zero-overhead passthrough.
 */
@OptIn(UnstableApi::class)
class SafaaRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
  init {
    setEnableDecoderFallback(true)
  }

  override fun buildAudioSink(
    context: Context,
    enableFloatOutput: Boolean,
    enableAudioOutputPlaybackParams: Boolean,
  ): AudioSink {
    val baseSink = DefaultAudioSink.Builder(context)
      .setEnableFloatOutput(false)
      .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
      .build()
    return MusiclessAudioSink(baseSink, MusiclessAudioProcessor(context))
  }
}
