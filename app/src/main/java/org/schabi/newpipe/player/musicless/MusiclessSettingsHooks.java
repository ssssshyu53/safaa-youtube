package org.schabi.newpipe.player.musicless;

import android.content.Context;
import android.os.Build;
import androidx.preference.Preference;
import org.schabi.newpipe.R;

/** Wiring for the Remove music settings preference. */
public final class MusiclessSettingsHooks {
    private final Context context;
    private final MusiclessModels.Listener listener;

    public MusiclessSettingsHooks(Context context, Preference preference) {
        this.context = context;
        listener = () -> preference.setSummary(MusiclessModels.get(context).summary(context));
        preference.setEnabled(Build.VERSION.SDK_INT >= 24);
        preference.setOnPreferenceChangeListener((pref, value) -> {
            if (Boolean.TRUE.equals(value)) MusiclessModels.get(context).start();
            return true;
        });
    }

    public void attach() {
        MusiclessModels.get(context).addListener(listener);
        listener.changed();
    }

    public void detach() {
        MusiclessModels.get(context).removeListener(listener);
    }
}
