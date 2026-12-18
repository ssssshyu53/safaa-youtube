package org.schabi.newpipe.settings;

import android.os.Bundle;

import java.util.Set;

import org.schabi.newpipe.MainActivity;
import org.schabi.newpipe.R;

public class MainSettingsFragment extends BasePreferenceFragment {
    public static final boolean DEBUG = MainActivity.DEBUG;
    private static final Set<String> HIDDEN_BLOAT_FRAGMENTS = Set.of(
            ProfilesSettingsFragment.class.getName(),
            LocalMediaSettingsFragment.class.getName(),
            PluginSettingsFragment.class.getName(),
            DeviceSyncSettingsFragment.class.getName(),
            LearningSettingsFragment.class.getName(),
            TvRemoteSettingsFragment.class.getName(),
            ProxySettingsFragment.class.getName());
    private ExpandableSettingsGroups groups;
    private androidx.preference.Preference newSettings;

    @Override
    public void onCreatePreferences(final Bundle savedInstanceState, final String rootKey) {
        addPreferencesFromResourceRegistry();

        // Hide debug preferences in RELEASE build variant
        if (!DEBUG) {
            getPreferenceScreen().removePreference(
                    requirePreference(R.string.debug_pref_screen_key));
        }
        for (int i = getPreferenceScreen().getPreferenceCount() - 1; i >= 0; i--) {
            final androidx.preference.Preference pref = getPreferenceScreen().getPreference(i);
            final String fragment = pref.getFragment();
            if (fragment != null && HIDDEN_BLOAT_FRAGMENTS.contains(fragment)) {
                getPreferenceScreen().removePreference(pref);
            }
        }
        groups = new ExpandableSettingsGroups(getPreferenceScreen());
        newSettings = NewSettingsTracker.addOverview(getPreferenceScreen());
    }

    @Override
    public void onResume() {
        super.onResume();
        NewSettingsTracker.updateOverview(newSettings);
    }

    public void expandForDestination(final String destination) {
        if (groups != null) {
            groups.expandFor(destination);
        }
    }

}
