package org.schabi.newpipe.player.musicless

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.InterruptedIOException
import org.schabi.newpipe.R
import org.schabi.newpipe.local.media.LocalMediaItem

/** HTTP download missions cannot read content URIs; share their exporter, not their fetcher. */
class MusiclessPhoneService : Service() {
    @Volatile private var cancelled = false
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(title: String, progress: Int = -1) = NotificationCompat.Builder(this, getString(R.string.notification_channel_id))
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle(title)
        .setContentText(getString(if (progress < 0) R.string.musicless_preparing else R.string.musicless_removing))
        .setProgress(100, progress.coerceAtLeast(0), progress < 0)
        .setOngoing(true)
        .addAction(0, getString(R.string.cancel), PendingIntent.getService(this, 0, Intent(this, MusiclessPhoneService::class.java).setAction(CANCEL), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        .build()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCEL) {
            cancelled = true
            if (worker == null) stopSelf()
            return START_NOT_STICKY
        }
        if (!MusiclessPrefs.isSupported()) {
            stopSelf()
            return START_NOT_STICKY
        }
        val source = intent?.data
        if (worker != null || source == null) {
            if (worker == null) {
                stopSelf()
            } else {
                Toast.makeText(this, R.string.download_already_running, Toast.LENGTH_LONG).show()
            }
            return START_NOT_STICKY
        }
        val title = intent.getStringExtra(TITLE).orEmpty()
        startForeground(NOTIFICATION, notification(title))
        cancelled = false
        worker = Thread({
            try {
                // Finish retiring any interrupted copy before starting another job.
                MusiclessPhoneExport.recover(this)
                contentResolver.openAssetFileDescriptor(source, "r").use {
                    if (it == null) throw java.io.IOException("Read access lost")
                    MusiclessPhoneExport.save(this, it.createInputStream(), title, intent.getBooleanExtra(AUDIO, false), intent.getBooleanExtra(SKIP, false), {
                        if (cancelled) throw InterruptedIOException("Phone export cancelled")
                    }, { progress ->
                        android.os.Handler(mainLooper).post {
                            if (!cancelled) NotificationManagerCompat.from(this).notify(NOTIFICATION, notification(title, progress))
                        }
                    })
                }
                android.os.Handler(mainLooper).post { Toast.makeText(this, R.string.musicless_saved, Toast.LENGTH_LONG).show() }
            } catch (error: Exception) {
                Log.e("Musicless", "Phone file export failed", error)
                if (!cancelled) android.os.Handler(mainLooper).post { Toast.makeText(this, R.string.musicless_failed, Toast.LENGTH_LONG).show() }
            } finally {
                android.os.Handler(mainLooper).post {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    worker = null
                    stopSelf()
                }
            }
        }, "musicless-phone-export").apply { start() }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        cancelled = true
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        cancelled = true
        super.onDestroy()
    }

    companion object {
        private const val CANCEL = "cancel"
        private const val TITLE = "title"
        private const val AUDIO = "audio"
        private const val SKIP = "skip"
        private const val NOTIFICATION = 19377

        @JvmStatic
        fun show(context: Context, item: LocalMediaItem) {
            if (!MusiclessPrefs.isSupported()) return
            if (item.isVideo) {
                start(context, item, false)
            } else {
                MaterialAlertDialogBuilder(context).setTitle(item.title)
                    .setItems(arrayOf(context.getString(R.string.musicless_save), context.getString(R.string.musicless_save_silence))) { _, which -> start(context, item, which == 1) }
                    .setNegativeButton(R.string.cancel, null).show()
            }
        }

        private fun start(context: Context, item: LocalMediaItem, skip: Boolean) {
            if (android.os.Build.VERSION.SDK_INT < 29 && context is android.app.Activity) {
                val key = context.getString(if (item.isAudio) R.string.download_path_audio_key else R.string.download_path_video_key)
                val folder = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).getString(key, null)
                if ((folder.isNullOrEmpty() || Uri.parse(folder).scheme == "file") &&
                    !org.schabi.newpipe.util.PermissionHelper.checkWriteStoragePermissions(context, 19378)
                ) {
                    return
                }
            }
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, MusiclessPhoneService::class.java)
                        .setData(Uri.parse(item.contentUri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        .putExtra(TITLE, item.title).putExtra(AUDIO, item.isAudio).putExtra(SKIP, skip)
                )
            } catch (error: Exception) {
                Log.e("Musicless", "Cannot open phone file", error)
                Toast.makeText(context, R.string.musicless_read_failed, Toast.LENGTH_LONG).show()
            }
        }
    }
}
