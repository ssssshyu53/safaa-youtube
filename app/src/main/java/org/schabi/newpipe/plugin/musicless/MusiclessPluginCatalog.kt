package org.schabi.newpipe.plugin.musicless

import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.plugin.PluginRepository
import org.schabi.newpipe.plugin.PluginInstallPolicy
import org.schabi.newpipe.plugin.PluginManager
import org.schabi.newpipe.plugin.PluginUpdateSources

internal object MusiclessPluginCatalog {
    const val REPOSITORY = "https://github.com/yshalsager/WizeStream-plugins/releases/latest/download/index.json"
    const val PUBLISHER_KEY = "O+NuG0X/y4NLHwsC3XNyQZiMp74t9+RxW0uJDmC+/C0="
    private const val ID_PREFIX = "io.github.yshalsager.wizestream."

    private val starterPlugins = listOf(
        "mp3quran" to R.string.islamic_content_mp3quran,
        "tilawatalharamain" to R.string.islamic_content_tilawatalharamain,
        "quranicaudio" to R.string.islamic_content_quranicaudio,
        "quranpedia" to R.string.islamic_content_quranpedia,
        "albadr" to R.string.islamic_content_albadr,
        "binbaz" to R.string.islamic_content_binbaz,
        "binothaimeen" to R.string.islamic_content_binothaimeen,
        "drosq8" to R.string.islamic_content_drosq8,
        "kalelm" to R.string.islamic_content_kalelm,
        "salehaf" to R.string.islamic_content_salehaf,
        "shkhudheir" to R.string.islamic_content_shkhudheir,
        "sunnahwadeha" to R.string.islamic_content_sunnahwadeha,
        "faqieh" to R.string.islamic_content_faqieh
    )

    fun publisherPin(pluginId: String): String? = PUBLISHER_KEY.takeIf { pluginId.startsWith(ID_PREFIX) }

    fun checkPublisher(source: String, pluginId: String, publicKey: String) {
        val pin = publisherPin(pluginId) ?: PUBLISHER_KEY.takeIf {
            !PluginManager.isLocalRepository(source) && PluginUpdateSources.normalizeCatalog(source) == REPOSITORY
        }
        PluginInstallPolicy.checkPublisher(pin, publicKey)
    }

    fun starterChoices(entries: List<PluginRepository.Entry>, installedIds: Set<String>): List<Choice> {
        val available = entries.filter { it.publicKey == PUBLISHER_KEY && !it.isNsfw }.associateBy { it.pluginId }
        return starterPlugins.mapNotNull { (id, label) ->
            available[ID_PREFIX + id]?.takeUnless { it.pluginId in installedIds }?.let { Choice(it, label) }
        }
    }

    data class Choice(val entry: PluginRepository.Entry, val label: Int)
}
