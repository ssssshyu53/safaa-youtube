package com.example.audio;

import android.os.Bundle;
import androidx.annotation.Nullable;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Timeline;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.audio.AudioSink;

/** Per-MediaItem marker specifying whether Spleeter ONNX real-time separation should run on audio. */
@UnstableApi
public final class MusiclessSource {
    private static final String SEPARATE_ON_DEVICE = "safaa.onDeviceSeparate";

    private MusiclessSource() { }

    public static MediaItem mark(MediaItem item, boolean separateOnDevice) {
        Bundle extras = item.mediaMetadata.extras == null
                ? new Bundle() : new Bundle(item.mediaMetadata.extras);
        extras.putBoolean(SEPARATE_ON_DEVICE, separateOnDevice);
        return item.buildUpon()
                .setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build())
                .build();
    }

    public static boolean isSeparateOnDevice(@Nullable MediaItem item) {
        return item != null
                && item.mediaMetadata.extras != null
                && item.mediaMetadata.extras.getBoolean(SEPARATE_ON_DEVICE, false);
    }

    static boolean isSeparateOnDevice(AudioSink.AudioSinkConfig config) {
        if (config.mediaPeriodId == null
                || config.timeline.isEmpty()
                || config.timeline.getIndexOfPeriod(config.mediaPeriodId.periodUid) < 0) {
            return false;
        }
        Timeline.Period period = config.timeline.getPeriodByUid(
                config.mediaPeriodId.periodUid, new Timeline.Period());
        return isSeparateOnDevice(
                config.timeline.getWindow(period.windowIndex, new Timeline.Window()).mediaItem);
    }
}
