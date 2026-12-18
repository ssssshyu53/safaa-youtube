package org.schabi.newpipe.plugin.musicless

import android.app.Application
import android.os.Looper
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.schabi.newpipe.extractor.plugin.PluginException
import org.schabi.newpipe.extractor.plugin.PluginRepository
import org.schabi.newpipe.plugin.PluginManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class IslamicContentTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test
    fun `catalog is built-in and the publisher is pinned before the first install`() {
        assertEquals(listOf(PluginManager.BUILTIN_REPOSITORY, URL), PluginManager.getRepositories(app))
        assertEquals(KEY, PluginManager.trustedPublisher(app, id("faqieh")))
        assertEquals(KEY, PluginManager.trustedPublisher(app, id("shawared")))
        PluginManager.removeRepository(app, URL)
        assertTrue(URL in PluginManager.getRepositories(app))
        PluginManager.setEnabled(app, true)
        val impostor = catalog("mp3quran", key = OTHER_KEY).single()
        // Preflight rejects before opening the network or saving a TOFU pin.
        assertTrue(assertThrows(PluginException::class.java) { PluginManager.install(app, URL, impostor) }.message.orEmpty().contains("publisher", true))
        val unrelated = catalog("future", key = OTHER_KEY, idPrefix = "org.example.").single()
        assertTrue(assertThrows(PluginException::class.java) { PluginManager.install(app, URL, unrelated) }.message.orEmpty().contains("publisher", true))
        assertTrue(PluginManager.getInstalled(app).isEmpty())
    }

    @Test
    fun `starter list is opt-in and skips excluded, unknown, missing and installed entries`() {
        val entries = catalog("mp3quran", "binbaz", "faqieh", "shawared", "unknown")
        assertEquals(listOf(id("mp3quran"), id("binbaz"), id("faqieh")), ids(MusiclessPluginCatalog.starterChoices(entries, emptySet())))
        assertEquals(listOf(id("binbaz"), id("faqieh")), ids(MusiclessPluginCatalog.starterChoices(entries, setOf(id("mp3quran")))))
        assertTrue(MusiclessPluginCatalog.starterChoices(catalog("mp3quran", key = OTHER_KEY), emptySet()).isEmpty())
    }

    @Test
    fun `card requires empty subscriptions and dismissal survives recreation`() {
        val model = model()
        assertFalse(model.shouldShow(empty = false))
        assertTrue(model.shouldShow(empty = true))
        model.dismiss()
        assertFalse(model.shouldShow(empty = true))
        assertFalse(model().shouldShow(empty = true))
    }

    @Test
    @Config(sdk = [23])
    fun `card is unavailable below Android 7`() {
        val model = model()
        assertFalse(model.shouldShow(empty = true))
        model.load()
        assertNull(model.state.value.options)
    }

    @Test
    fun `selection never installs until tapped and two successes produce one restart result`() {
        val attempts = mutableListOf<String>()
        val model = model { attempts.add(it.name) }
        model.load()
        idle()
        assertFalse(model.hasSelection)
        assertFalse(PluginManager.isEnabled(app))
        model.installSelected()
        model.select(id("mp3quran"), true)
        model.select(id("binbaz"), true)
        idle()
        assertTrue(attempts.isEmpty())
        model.installSelected()
        idle()
        assertEquals(listOf("mp3quran", "binbaz"), attempts)
        assertEquals(2, model.state.value.result?.installed)
        assertTrue(model.takeResult()!!.needsRestart)
        assertNull(model.takeResult())
        assertFalse(model().shouldShow(empty = true))
    }

    @Test
    fun `one failure does not stop the rest and only one restart result is delivered`() {
        val attempts = mutableListOf<String>()
        val model = model {
            attempts.add(it.name)
            if (it.name == "mp3quran") throw IOException("offline")
        }
        model.load()
        idle()
        model.select(id("mp3quran"), true)
        model.select(id("binbaz"), true)
        model.installSelected()
        idle()
        assertEquals(listOf("mp3quran", "binbaz"), attempts)
        assertEquals(IslamicContentModel.BatchResult(1, listOf("mp3quran")), model.state.value.result)
        assertTrue(model.takeResult()!!.needsRestart)
        assertNull(model.takeResult())
        assertEquals(listOf(id("mp3quran")), ids(model.state.value.options.orEmpty()))
    }

    private fun model(install: (PluginRepository.Entry) -> Unit = {}) = IslamicContentModel(
        app,
        Dispatchers.Unconfined,
        { catalog("mp3quran", "binbaz") },
        { _, entry -> install(entry) },
        onInstalled = {}
    )

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun ids(choices: List<MusiclessPluginCatalog.Choice>) = choices.map { it.entry.pluginId }

    private fun id(name: String) = "io.github.yshalsager.wizestream.$name"

    private fun catalog(vararg names: String, key: String = KEY, idPrefix: String = id("")): List<PluginRepository.Entry> {
        val entries = names.joinToString(",") {
            """{"pluginId":"$idPrefix$it","name":"$it","versionCode":1,"apiVersion":"2.0","host":"wizestream",
                "package":"$it.ppp","sha256":"${"a".repeat(64)}","signature":"not-used","publicKey":"$key"}"""
        }
        return PluginRepository.parse(URL, """{"formatVersion":1,"name":"Musicless","plugins":[$entries]}""").plugins
    }

    private companion object {
        const val URL = "https://github.com/yshalsager/WizeStream-plugins/releases/latest/download/index.json"
        const val KEY = "O+NuG0X/y4NLHwsC3XNyQZiMp74t9+RxW0uJDmC+/C0="
        const val OTHER_KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
    }
}
