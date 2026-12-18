package org.schabi.newpipe.player.musicless;

import android.os.Bundle;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Timeline;
import androidx.media3.exoplayer.audio.AudioSink;

/** The flag belongs to a verified media item, not a process-wide playback toggle. */
public final class MusiclessSource {
    private static final String VOICES_ONLY = "musicless.voicesOnly";
    private MusiclessSource() { }

    public static MediaItem mark(MediaItem item, boolean voicesOnly) {
        Bundle extras = item.mediaMetadata.extras == null
                ? new Bundle() : new Bundle(item.mediaMetadata.extras);
        extras.putBoolean(VOICES_ONLY, voicesOnly);
        return item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon()
                .setExtras(extras).build()).build();
    }

    public static boolean isVoicesOnly(MediaItem item) {
        return item != null && item.mediaMetadata.extras != null
                && item.mediaMetadata.extras.getBoolean(VOICES_ONLY, false);
    }

    static boolean isVoicesOnly(AudioSink.AudioSinkConfig config) {
        if (config.mediaPeriodId == null || config.timeline.isEmpty()
                || config.timeline.getIndexOfPeriod(config.mediaPeriodId.periodUid) < 0) return false;
        Timeline.Period period = config.timeline.getPeriodByUid(
                config.mediaPeriodId.periodUid, new Timeline.Period());
        return isVoicesOnly(config.timeline.getWindow(period.windowIndex, new Timeline.Window()).mediaItem);
    }
}
