package org.schabi.newpipe.util.musicless

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.preference.PreferenceManager
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.schabi.newpipe.util.Localization

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class HijriDatesTest {
    private val context = RuntimeEnvironment.getApplication()

    @After
    fun resetLanguage() {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
    }

    @Test
    fun englishUsesUmmAlQuraDates() {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("en"))
        assertEquals("1 Ramadan 1445 AH — Mar 11, 2024", format("2024-03-11", "Mar 11, 2024"))
        assertEquals("1 Shawwal 1445 AH — Apr 10, 2024", format("2024-04-10", "Apr 10, 2024"))
        assertEquals("1 Muharram 1446 AH — Jul 7, 2024", format("2024-07-07", "Jul 7, 2024"))
    }

    @Test
    fun arabicUsesArabicMonthDigitsAndEra() {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("ar"))
        assertEquals("١ رمضان ١٤٤٥ هـ — 11 مارس 2024", format("2024-03-11", "11 مارس 2024"))
    }

    @Test
    fun uploadDateUsesTheSameLocalDayForBothCalendars() {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("en-US"))
        val originalZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
        try {
            val timestamp = OffsetDateTime.parse("2024-04-10T01:00:00Z")
            assertEquals("30 Ramadan 1445 AH — Apr 9, 2024", Localization.formatDate(context, timestamp))
            PreferenceManager.getDefaultSharedPreferences(context).edit().putBoolean(HijriDates.KEY, false).apply()
            assertEquals("Apr 9, 2024", Localization.formatDate(context, timestamp))
        } finally {
            TimeZone.setDefault(originalZone)
        }
    }

    @Test
    @Config(sdk = [23])
    fun api23KeepsGregorianOnly() {
        assertEquals("Mar 11, 2024", format("2024-03-11", "Mar 11, 2024"))
    }

    private fun format(date: String, gregorian: String): String = HijriDates.withHijri(context, LocalDate.parse(date), gregorian)
}
