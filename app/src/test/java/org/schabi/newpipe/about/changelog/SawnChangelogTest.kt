package org.schabi.newpipe.about.changelog

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.schabi.newpipe.R

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class SawnChangelogTest {
    @Test
    @Config(qualifiers = "ar")
    fun arabicNoticeIncludesAllReleasesAfterTheLegacyUpstreamCode() {
        val catalog = ChangelogCatalog.parse(readLocalizedAsset())
        val notice = requireNotNull(catalog.notice("1.62.0-sawn.1", 1062000))
        assertEquals("1.62.0-sawn.1", notice.version)
        assertEquals(106200001, notice.code)
        assertTrue(notice.html.contains("السحب بين التبويبات صار يتبع اتجاه شريط التبويبات بالعربية"))
        assertTrue(notice.html.contains("إصلاح بعض الأخطاء"))
        assertFalse(notice.html.contains("Swiping between tabs"))
        assertNull(catalog.notice(notice.version, notice.code))
    }

    @Test
    @Config(qualifiers = "en")
    fun englishNoticeExcludesPreviouslySeenReleases() {
        val catalog = ChangelogCatalog.parse(readLocalizedAsset())
        val notice = requireNotNull(catalog.notice("1.62.0-sawn.1", 106000002))
        assertTrue(notice.html.contains("Swiping between tabs"))
        assertFalse(notice.html.contains("إصلاح بعض الأخطاء"))
    }

    private fun readLocalizedAsset(): String {
        val context = RuntimeEnvironment.getApplication()
        return context.assets.open(context.getString(R.string.sawn_changelog_asset)).bufferedReader().use { it.readText() }
    }
}
