package org.schabi.newpipe.util.musicless;

import android.content.Context;
import android.icu.text.SimpleDateFormat;
import android.icu.util.IslamicCalendar;
import android.icu.util.TimeZone;
import android.icu.util.ULocale;
import android.os.Build;

import androidx.annotation.RequiresApi;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceManager;
import androidx.preference.SwitchPreferenceCompat;

import org.schabi.newpipe.R;
import org.schabi.newpipe.util.Localization;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Date;

public final class HijriDates {
    static final String KEY = "musicless_show_hijri_date";
    private static final boolean DEFAULT = true;

    private HijriDates() {
    }

    public static void bind(final PreferenceFragmentCompat fragment) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return;
        }
        final SwitchPreferenceCompat preference =
                new SwitchPreferenceCompat(fragment.requireContext());
        preference.setKey(KEY);
        preference.setTitle(R.string.musicless_show_hijri_date);
        preference.setDefaultValue(DEFAULT);
        fragment.getPreferenceScreen().addPreference(preference);
    }

    public static boolean isEnabled(final Context context) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
                && PreferenceManager.getDefaultSharedPreferences(context).getBoolean(KEY, DEFAULT);
    }

    public static String withHijri(final Context context, final long epochMillis,
                                  final String gregorian) {
        return withHijri(context, Instant.ofEpochMilli(epochMillis)
                .atZone(ZoneId.systemDefault()).toLocalDate(), gregorian);
    }

    public static String withHijri(final Context context, final LocalDate date,
                                  final String gregorian) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || !isEnabled(context)) {
            return gregorian;
        }
        return formatHijri(date) + " — " + gregorian;
    }

    @RequiresApi(Build.VERSION_CODES.N)
    private static String formatHijri(final LocalDate date) {
        final ULocale locale = ULocale.forLocale(Localization.getAppLocale())
                .setKeywordValue("calendar", "islamic-umalqura");
        // The caller already resolved the civil day. Don't shift it across a time zone boundary.
        final IslamicCalendar calendar = new IslamicCalendar(TimeZone.getTimeZone("UTC"), locale);
        calendar.setCalculationType(IslamicCalendar.CalculationType.ISLAMIC_UMALQURA);
        final SimpleDateFormat formatter = new SimpleDateFormat("d MMMM y G", locale);
        formatter.setCalendar(calendar);
        return formatter.format(Date.from(date.atStartOfDay().toInstant(ZoneOffset.UTC)));
    }
}
