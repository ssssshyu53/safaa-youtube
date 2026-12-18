package org.schabi.newpipe.player.modesty;

import android.content.Context;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Spinner;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.AppCompatSpinner;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroup;

import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.radiobutton.MaterialRadioButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.schabi.newpipe.R;
import org.schabi.newpipe.player.musicless.MusiclessModels;
import org.schabi.newpipe.util.DeviceUtils;

/** The same three Cover options in Video & Audio settings and the player action. */
public final class ModestySettingsHooks {
    private ModestySettingsHooks() { }

    static String[] whoLabels(Context c) {
        return new String[] {c.getString(R.string.modesty_off), c.getString(R.string.modesty_everyone),
                c.getString(R.string.modesty_women), c.getString(R.string.modesty_men)};
    }

    static String[] styleLabels(Context c) {
        return new String[] {c.getString(R.string.modesty_style_face), c.getString(R.string.modesty_style_body),
                c.getString(R.string.modesty_style_outline), c.getString(R.string.modesty_style_frame)};
    }

    private static void chooseWho(Context c, Runnable changed) {
        new MaterialAlertDialogBuilder(c).setTitle(R.string.modesty_people)
                .setSingleChoiceItems(whoLabels(c), ModestyFilter.who(c), (dialog, which) -> {
                    ModestyFilter.setWho(c, which);
                    changed.run();
                    dialog.dismiss();
                }).setNegativeButton(R.string.cancel, null).show();
    }

    private static void chooseStyle(Context c, Runnable changed) {
        new MaterialAlertDialogBuilder(c).setTitle(R.string.modesty_style)
                .setSingleChoiceItems(styleLabels(c), ModestyFilter.style(c), (dialog, which) -> {
                    ModestyFilter.setStyle(c, which);
                    changed.run();
                    dialog.dismiss();
                }).setNegativeButton(R.string.cancel, null).show();
    }

    private static String modelSummary(Context c) {
        if (android.os.Build.VERSION.SDK_INT < 24) return c.getString(R.string.modesty_requires_android7);
        MusiclessModels m = ModestyFilter.models(c);
        switch (m.status) {
            case DOWNLOADING: return c.getString(R.string.modesty_downloading, m.progress);
            case FAILED: return c.getString(R.string.modesty_retry) + ": " + m.error;
            default: return c.getString(R.string.modesty_summary);
        }
    }

    public static void bind(PreferenceFragmentCompat fragment) {
        Context c = fragment.requireContext();
        Preference remove = fragment.findPreference(c.getString(R.string.remove_music_key));
        PreferenceGroup parent = remove.getParent();
        int order = remove.getOrder();
        for (int i = 0; i < parent.getPreferenceCount(); i++) {
            Preference p = parent.getPreference(i);
            if (p.getOrder() > order) p.setOrder(p.getOrder() + 3);
        }
        Preference[] rows = new Preference[3];
        String[] keys = {ModestyFilter.KEY_WHO, ModestyFilter.KEY_STYLE, ModestyFilter.KEY_NSFW};
        int[] titles = {R.string.modesty_people, R.string.modesty_style, R.string.modesty_nsfw};
        for (int i = 0; i < rows.length; i++) {
            rows[i] = new Preference(c);
            rows[i].setKey(keys[i]);
            rows[i].setTitle(titles[i]);
            rows[i].setIconSpaceReserved(false);
            rows[i].setOrder(order + i + 1);
            parent.addPreference(rows[i]);
        }
        Runnable refresh = () -> {
            rows[0].setSummary(whoLabels(c)[ModestyFilter.who(c)] + " · " + modelSummary(c));
            rows[1].setSummary(styleLabels(c)[ModestyFilter.style(c)]);
            rows[2].setSummary(c.getString(ModestyFilter.nsfw(c) ? R.string.modesty_on : R.string.modesty_off));
        };
        rows[0].setOnPreferenceClickListener(p -> {
            if (ModestyFilter.models(c).status == MusiclessModels.Status.FAILED) ModestyFilter.models(c).start();
            chooseWho(c, refresh);
            return true;
        });
        rows[1].setOnPreferenceClickListener(p -> { chooseStyle(c, refresh); return true; });
        rows[2].setOnPreferenceClickListener(p -> {
            ModestyFilter.setNsfw(c, !ModestyFilter.nsfw(c));
            refresh.run();
            return true;
        });
        MusiclessModels.Listener listener = refresh::run;
        fragment.getLifecycle().addObserver(new DefaultLifecycleObserver() {
            @Override public void onStart(@NonNull LifecycleOwner owner) {
                ModestyFilter.models(c).addListener(listener);
                refresh.run();
            }
            @Override public void onStop(@NonNull LifecycleOwner owner) {
                ModestyFilter.models(c).removeListener(listener);
            }
        });
        refresh.run();
    }

    public static AlertDialog showPlaybackDialog(final Context context) {
        final MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(context);
        final Context c = builder.getContext();
        final LinearLayout rows = new LinearLayout(c);
        rows.setOrientation(LinearLayout.VERTICAL);
        final int inset = DeviceUtils.dpToPx(24, c);
        rows.setPaddingRelative(inset, 0, inset, 0);
        final int minHeight = DeviceUtils.dpToPx(48, c);

        final RadioGroup who = new RadioGroup(c);
        for (final String label : whoLabels(c)) {
            final MaterialRadioButton option = new MaterialRadioButton(c);
            option.setId(View.generateViewId());
            option.setText(label);
            option.setMinHeight(minHeight);
            who.addView(option);
        }
        who.check(who.getChildAt(ModestyFilter.who(c)).getId());
        rows.addView(who);

        final AppCompatSpinner style = new AppCompatSpinner(c, Spinner.MODE_DIALOG);
        style.setPrompt(c.getString(R.string.modesty_style));
        style.setContentDescription(style.getPrompt());
        style.setAdapter(new ArrayAdapter<>(c, android.R.layout.simple_spinner_dropdown_item,
                styleLabels(c)));
        style.setSelection(ModestyFilter.style(c));
        style.setMinimumHeight(minHeight);
        rows.addView(style);

        final MaterialCheckBox nsfw = new MaterialCheckBox(c);
        nsfw.setText(R.string.modesty_nsfw);
        nsfw.setChecked(ModestyFilter.nsfw(c));
        nsfw.setMinHeight(minHeight);
        rows.addView(nsfw);

        final ScrollView scroll = new ScrollView(c);
        scroll.addView(rows);
        final AlertDialog dialog = builder.setTitle(R.string.modesty_people).setView(scroll)
                .setPositiveButton(R.string.ok, (d, which) -> ModestyFilter.setPlaybackOptions(c,
                        who.indexOfChild(who.findViewById(who.getCheckedRadioButtonId())),
                        style.getSelectedItemPosition(), nsfw.isChecked()))
                .setNegativeButton(R.string.cancel, null).show();
        who.findViewById(who.getCheckedRadioButtonId()).requestFocus();
        return dialog;
    }
}
