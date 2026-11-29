package com.example.player

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.example.MainActivity
import com.example.SafaaContainer

/**
 * Background Media3 MediaSessionService enabling continuous screen-off audio playback
 * (both Original Audio and live MDX-Net AI Vocals) with lockscreen & notification controls.
 */
class SafaaPlaybackService : MediaSessionService() {

  private var mediaSession: MediaSession? = null

  @OptIn(UnstableApi::class)
  override fun onCreate() {
    super.onCreate()
    val container = SafaaContainer.get(applicationContext)
    val launchIntent = Intent(this, MainActivity::class.java).apply {
      flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    val pendingIntent = PendingIntent.getActivity(
      this,
      0,
      launchIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    mediaSession = MediaSession.Builder(this, container.playbackController.player)
      .setSessionActivity(pendingIntent)
      .build()
  }

  override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
    return mediaSession
  }

  override fun onTaskRemoved(rootIntent: Intent?) {
    val player = mediaSession?.player
    if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
      stopSelf()
    }
  }

  override fun onDestroy() {
    val player = mediaSession?.player
    if (player == null || !player.isPlaying) {
      val container = SafaaContainer.get(applicationContext)
      container.audioPipeline.pauseProcessing()
      container.vocalSeparator.close()
    }
    mediaSession?.run {
      release()
      mediaSession = null
    }
    super.onDestroy()
  }
}
