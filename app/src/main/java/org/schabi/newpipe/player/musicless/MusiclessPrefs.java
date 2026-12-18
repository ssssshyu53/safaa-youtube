package org.schabi.newpipe.player.musicless;

import android.content.Context;
import androidx.preference.PreferenceManager;
import org.schabi.newpipe.R;

/** The sink belongs to the engine; changing this preference requires an engine restart. */
public final class MusiclessPrefs {
    // Voice preparation holds can freeze the audio clock beyond Media3's default 10 seconds.
    public static final int STUCK_PLAYING_TIMEOUT_MS = 30_000;

    private MusiclessPrefs() { }

    public static boolean isSupported() {
        return android.os.Build.VERSION.SDK_INT >= 24; // ORT requires API 24.
    }

    public static boolean isOn(Context context) {
        return isSupported() && PreferenceManager.getDefaultSharedPreferences(context.getApplicationContext())
                .getBoolean(context.getString(R.string.remove_music_key), false);
    }

    public static void setOn(Context context, boolean on) {
        PreferenceManager.getDefaultSharedPreferences(context.getApplicationContext()).edit()
                .putBoolean(context.getString(R.string.remove_music_key), on).apply();
        if (on) MusiclessModels.get(context).start();
    }
}
