package org.schabi.newpipe.about

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class MusiclessLicenseTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun textLicensesPreserveArabicAndEscapeHtml() {
        fun license(filename: String) = getFormattedLicense(context, License("Musicless", "MIT", "musicless/$filename"))
        assertTrue(license("LICENSE-Musicless").contains("الكتب المُيسّرة"))
        val notices = license("ThirdPartyNotices-ONNXRuntime.txt")
        assertTrue(notices.contains("<pre>"))
        assertTrue(notices.contains("&lt;wenzel.jakob@epfl.ch&gt;"))
        assertFalse(notices.contains("<wenzel.jakob@epfl.ch>"))
        for (filename in listOf("LICENSE-ONNXRuntime", "LICENSE-Spleeter", "NOTICE.txt")) {
            assertTrue(license(filename).contains("</pre></body></html>"))
        }
    }

    @Test
    fun existingHtmlLicensesAreNotWrappedAsPlainText() {
        val html = getFormattedLicense(context, StandardLicenses.MIT)
        assertTrue(html.contains("<style>"))
        assertFalse(html.contains("<body><pre>"))
    }
}
