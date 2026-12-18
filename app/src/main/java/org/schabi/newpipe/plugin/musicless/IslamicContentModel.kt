package org.schabi.newpipe.plugin.musicless

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.plugin.PluginRepository
import org.schabi.newpipe.plugin.PluginManager
import org.schabi.newpipe.plugin.PluginUpdateCoordinator
import org.schabi.newpipe.profiles.ProfileManager
import org.schabi.newpipe.util.ServiceVisibility

internal class IslamicContentModel @JvmOverloads constructor(
    private val app: Application,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val fetch: () -> List<PluginRepository.Entry> = {
        PluginManager.fetchRepository(MusiclessPluginCatalog.REPOSITORY).plugins
    },
    private val install: (String, PluginRepository.Entry) -> Unit = { profile, entry ->
        PluginManager.install(app, MusiclessPluginCatalog.REPOSITORY, entry)
        ServiceVisibility.onPluginInstalled(app, profile, entry.pluginId)
    },
    private val onInstalled: () -> Unit = { PluginUpdateCoordinator.initialize(app) }
) : AndroidViewModel(app) {
    data class Progress(val current: Int, val total: Int)
    data class BatchResult(val installed: Int, val failed: List<String>) {
        val needsRestart: Boolean get() = installed > 0
    }

    data class State(
        val options: List<MusiclessPluginCatalog.Choice>? = null,
        val loading: Boolean = false,
        val dismissed: Boolean = false,
        val progress: Progress? = null,
        val result: BatchResult? = null
    )

    private val preferences = PreferenceManager.getDefaultSharedPreferences(app)
    private val mutableState = MutableStateFlow(State(dismissed = preferences.getBoolean(HIDDEN_KEY, false)))
    val state = mutableState.asStateFlow()
    private val selected = mutableSetOf<String>()
    val hasSelection get() = selected.isNotEmpty()

    fun shouldShow(empty: Boolean): Boolean = empty && PluginManager.isPlatformSupported() &&
        PluginManager.canManage(app) && !state.value.dismissed && state.value.options?.isEmpty() != true

    fun load() {
        if (!shouldShow(true) || state.value.loading || state.value.options != null) return
        mutableState.update { it.copy(loading = true) }
        viewModelScope.launch {
            val choices = withContext(io) {
                try {
                    val installed = PluginManager.getInstalled(app).map { it.pluginId }.toSet()
                    MusiclessPluginCatalog.starterChoices(fetch(), installed)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Could not load the starter catalog", e)
                    null
                }
            }
            mutableState.update { it.copy(options = choices, loading = false) }
        }
    }

    fun dismiss() {
        if (state.value.progress != null) return
        preferences.edit().putBoolean(HIDDEN_KEY, true).apply()
        mutableState.update { it.copy(dismissed = true) }
    }

    fun isSelected(id: String): Boolean = id in selected

    fun select(id: String, checked: Boolean) {
        if (state.value.progress != null || state.value.options.orEmpty().none { it.entry.pluginId == id }) return
        if (checked) selected.add(id) else selected.remove(id)
    }

    fun installSelected() {
        if (!shouldShow(true) || state.value.progress != null || state.value.result != null) return
        val options = state.value.options.orEmpty()
        val batch = options.filter { isSelected(it.entry.pluginId) }
        if (batch.isEmpty()) return
        val profile = ProfileManager.getActiveProfileId(app)
        mutableState.update { it.copy(progress = Progress(1, batch.size)) }
        viewModelScope.launch {
            val failed = withContext(io) {
                batch.filterIndexed { index, choice ->
                    mutableState.update { it.copy(progress = Progress(index + 1, batch.size)) }
                    try {
                        if (!PluginManager.isEnabled(app) && index == 0) PluginManager.setEnabled(app, true)
                        install(profile, choice.entry)
                        false
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Could not install ${choice.entry.pluginId}", e)
                        true
                    }
                }
            }
            val succeeded = batch - failed.toSet()
            selected.removeAll(succeeded.map { it.entry.pluginId }.toSet())
            mutableState.update {
                it.copy(
                    options = options - succeeded.toSet(),
                    progress = null,
                    result = BatchResult(succeeded.size, failed.map { choice -> choice.entry.name })
                )
            }
            if (succeeded.isNotEmpty()) {
                if (failed.isEmpty()) dismiss()
                onInstalled()
            }
        }
    }

    fun takeResult(): BatchResult? = state.value.result.also {
        mutableState.update { current -> current.copy(result = null) }
    }

    private companion object {
        const val TAG = "IslamicContent"
        const val HIDDEN_KEY = "musicless_islamic_content_hidden"
    }
}
