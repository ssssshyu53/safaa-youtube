package org.schabi.newpipe.player.modesty

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import org.schabi.newpipe.R

/** Serializes policy refresh with the final handoff of bitmaps to Android. */
object ModestyFeedNotifications {
    @Synchronized
    fun post(context: Context, notification: Notification, publish: () -> Unit) {
        if (!ModestyFilter.isOn(context) || !hasPicture(notification)) publish()
    }

    @Synchronized
    fun cancelPictures(context: Context) {
        if (!ModestyFilter.isOn(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.activeNotifications.filter {
            (Build.VERSION.SDK_INT < 26 || it.notification.channelId == context.getString(R.string.streams_notification_channel_id)) &&
                hasPicture(it.notification)
        }.forEach { manager.cancel(it.tag, it.id) }
    }

    private fun hasPicture(notification: Notification): Boolean = notification.getLargeIcon() != null || notification.extras.containsKey(Notification.EXTRA_PICTURE)
}
