package org.schabi.newpipe.player.modesty

import android.app.Activity
import android.app.Application
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.view.View
import coil3.imageLoader
import org.schabi.newpipe.local.media.LocalMediaThumbnailLoader
import org.schabi.newpipe.player.musicless.MusiclessModels

/** Reload screens whose existing drawables were loaded under a different picture policy. */
internal class ModestyPictureLifecycle private constructor(private val app: Application) :
    Application.ActivityLifecycleCallbacks,
    SharedPreferences.OnSharedPreferenceChangeListener {
    private var signature = Thumbnails.policy(app).signature
    private var watchingModels = false
    private val drawn = mutableMapOf<Activity, String>()
    private val started = mutableSetOf<Activity>()

    init {
        app.registerActivityLifecycleCallbacks(this)
        ModestyFilter.prefs(app).registerOnSharedPreferenceChangeListener(this)
        watchModels()
    }

    private fun watchModels() {
        if (watchingModels || Build.VERSION.SDK_INT < 24 || !ModestyFilter.isOn(app)) return
        watchingModels = true
        ModestyFilter.models(app).apply {
            addListener { refresh() }
            if (status == MusiclessModels.Status.NOT_DOWNLOADED) start()
        }
    }

    override fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?) {
        watchModels()
        refresh()
    }

    private fun refresh() {
        val current = Thumbnails.policy(app).signature
        if (signature == current) return
        signature = current
        ModestyFeedNotifications.cancelPictures(app)
        app.imageLoader.memoryCache?.clear()
        LocalMediaThumbnailLoader.invalidateCache()
        Thumbnails.settingsChanged(app)
        started.toList().forEach(::reloadIfStale)
    }

    private fun reloadIfStale(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed || drawn[activity] == signature || activity !in drawn) return
        drawn.remove(activity)
        activity.window.decorView.visibility = View.INVISIBLE
        activity.recreate()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        drawn[activity] = signature
    }

    override fun onActivityStarted(activity: Activity) {
        started += activity
        refresh()
        reloadIfStale(activity)
    }

    override fun onActivityStopped(activity: Activity) {
        started -= activity
    }

    override fun onActivityDestroyed(activity: Activity) {
        drawn.remove(activity)
    }

    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    companion object {
        fun install(app: Application) {
            ModestyPictureLifecycle(app)
        }
    }
}
