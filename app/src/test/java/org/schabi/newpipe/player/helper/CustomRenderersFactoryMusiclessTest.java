package org.schabi.newpipe.player.helper;

import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.preference.PreferenceManager;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.schabi.newpipe.R;
import org.schabi.newpipe.player.musicless.MusiclessAudioSink;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = android.app.Application.class)
public class CustomRenderersFactoryMusiclessTest {
    @Test
    @Config(sdk = 23)
    public void android6KeepsPlainSinkEvenWithImportedPreference() {
        final Context context = RuntimeEnvironment.getApplication();
        PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putBoolean(context.getString(R.string.remove_music_key), true).commit();
        final AudioSink sink = new CustomRenderersFactory(context)
                .buildAudioSink(context, false, false);
        assertTrue(sink instanceof DefaultAudioSink);
        sink.release();
    }

    @Test
    public void wrapsOnlyWhenPreferenceIsOn() {
        final Context context = RuntimeEnvironment.getApplication();
        final CustomRenderersFactory factory = new CustomRenderersFactory(context);
        for (final boolean enabled : new boolean[] {false, true, false}) {
            PreferenceManager.getDefaultSharedPreferences(context).edit()
                    .putBoolean(context.getString(R.string.remove_music_key), enabled).commit();
            final AudioSink sink = factory.buildAudioSink(context, true, false);
            assertTrue(enabled ? sink instanceof MusiclessAudioSink
                    : sink instanceof DefaultAudioSink);
            sink.release();
        }
    }
}
