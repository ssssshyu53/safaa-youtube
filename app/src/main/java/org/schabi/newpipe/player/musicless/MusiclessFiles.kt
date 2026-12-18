package org.schabi.newpipe.player.musicless

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import java.io.File
import java.io.IOException
import java.io.ObjectOutputStream
import org.schabi.newpipe.App
import org.schabi.newpipe.download.OfflinePlaybackMetadata
import org.schabi.newpipe.streams.io.StoredFileHelper
import us.shandian.giga.get.DownloadMission
import us.shandian.giga.postprocessing.MusiclessPostprocessing

/** SAF providers may permit writing but not deletion: scrub before releasing their grant. */
object MusiclessFiles {
    private val cleaning = java.util.concurrent.CopyOnWriteArrayList<StoredFileHelper>()

    @JvmStatic
    fun isCleaning(storage: StoredFileHelper?): Boolean = storage != null && cleaning.any { it.equals(storage) }

    @JvmStatic
    fun reserve(storage: StoredFileHelper) {
        synchronized(cleaning) {
            if (!isCleaning(storage)) cleaning.add(storage)
        }
    }

    private fun release(storage: StoredFileHelper) {
        // Desugared removeIf uses an iterator that CopyOnWriteArrayList cannot remove from.
        cleaning.removeAll(cleaning.filter { it.equals(storage) })
    }

    @JvmStatic
    fun recordCancellation(mission: DownloadMission): Boolean {
        val path = mission.metadata ?: return true
        val file = AtomicFile(path)
        val output = try {
            file.startWrite()
        } catch (error: Exception) {
            Log.e("Musicless", "Cannot record download cancellation", error)
            return false
        }
        return try {
            ObjectOutputStream(output).apply {
                writeObject(mission)
                flush()
            }
            file.finishWrite(output)
            true
        } catch (error: Exception) {
            file.failWrite(output)
            Log.e("Musicless", "Cannot record download cancellation", error)
            false
        }
    }

    /** Returns true once a cancelled mission has been completely retired. */
    @JvmStatic
    fun recoverCancellation(mission: DownloadMission, record: File): Boolean {
        if (!MusiclessDownload.wasCancelled(mission.psAlgorithm)) return false
        try {
            mission.deleteFileOnCancel = (mission.psAlgorithm as MusiclessPostprocessing).deleteFileOnCancel
            eraseCancelled(mission)
            mission.psAlgorithm.cleanupTemporalDir()
            if (!retireRecord(record)) throw MusiclessSeparationException(IOException("Cannot retire cancelled mission record"))
            return true
        } catch (error: Exception) {
            mission.storage?.takeUnless { it.isInvalid }?.let(::reserve)
            mission.errObject = error
            mission.errCode = DownloadMission.ERROR_POSTPROCESSING
            mission.psState = 0
            mission.enqueued = false
            return false
        }
    }

    @JvmStatic
    fun restoreCancellationRecords(directory: File) {
        val sidecar = Regex("([0-9]+)\\.(?:bak|new)")
        directory.listFiles()?.forEach { path ->
            val name = sidecar.matchEntire(path.name)?.groupValues?.get(1) ?: return@forEach
            try {
                AtomicFile(File(directory, name)).openRead().close()
            } catch (error: Exception) {
                Log.e("Musicless", "Cannot restore cancellation record $path", error)
            }
        }
    }

    @JvmStatic
    fun retireRecord(path: File): Boolean {
        AtomicFile(path).delete()
        val files = listOf(path, File(path.path + ".bak"), File(path.path + ".new"))
        files.forEach { it.delete() }
        return files.none { it.exists() }
    }

    private val session = java.util.UUID.randomUUID().toString()

    internal fun workDirectory(root: File): File = File(root, "musicless-$session-${java.util.UUID.randomUUID()}")

    /** Scan only previous sessions, even when a new export starts before the worker. */
    @JvmStatic
    fun cleanOrphans(context: Context): Thread = Thread({
        val id = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
        val owned = Regex("musicless-$id(-$id)?")
        try {
            val roots = listOfNotNull(context.getExternalFilesDir(null), context.filesDir, context.cacheDir, context.getDir("muxing_tmp", Context.MODE_PRIVATE)).distinct()
            roots.forEach { root ->
                root.listFiles()?.filter { it.isDirectory && owned.matches(it.name) && !it.name.startsWith("musicless-$session-") }?.forEach {
                    if (!it.deleteRecursively()) Log.w("Musicless", "Cannot remove orphaned working directory $it")
                }
            }
            MusiclessPhoneExport.recover(context)
        } catch (error: Exception) {
            Log.e("Musicless", "Cannot finish export recovery", error)
        }
    }, "musicless-recovery").apply { start() }

    @JvmStatic
    fun discard(storage: StoredFileHelper) {
        var truncated = false
        var failure: Exception? = null
        try {
            storage.truncate()
            truncated = storage.length() == 0L
        } catch (error: Exception) {
            failure = error
        }
        try {
            if (storage.delete() || truncated) return
        } catch (error: Exception) {
            if (truncated) return
            failure = error
        }
        throw MusiclessSeparationException(IOException("Cannot erase unprocessed download", failure))
    }

    fun discardPrivate(context: Context, storage: StoredFileHelper?) {
        if (MusiclessDownloadDestination.isPrivate(context, storage)) discard(requireNotNull(storage))
    }

    @JvmStatic
    fun eraseCancelled(mission: DownloadMission) {
        val storage = mission.storage ?: throw IOException("Download storage unavailable")
        if (storage.isInvalid) throw IOException("Download storage unavailable")
        if (!MusiclessDownloadDestination.isPrivate(App.instance, storage)) return
        val metadata = mission.offlineMetadata
        if (mission.deleteFileOnCancel) {
            discard(mission.storage)
        } else if (mission.psState == 2 && metadata?.voicesOnly == true) {
            // Artwork may have changed the identity; publish only after the last writer exits.
            try {
                OfflinePlaybackMetadata.save(App.instance, mission.storage.uri.toString(), mission.storage.name.orEmpty(), metadata)
                metadata.saved = true
            } catch (error: Exception) {
                throw MusiclessSeparationException(error)
            }
        } else {
            mission.storage.truncate()
            if (mission.storage.length() != 0L) throw MusiclessSeparationException(IOException("Cannot truncate unprocessed download"))
        }
    }

    @JvmStatic
    fun cancel(mission: DownloadMission, initializer: Thread?, workers: Array<Thread>, removeRecord: java.util.concurrent.Callable<Boolean>): Boolean {
        val storage = mission.storage
        reserve(storage)
        val threads = listOfNotNull(initializer) + workers
        if (threads.any { it.isAlive }) {
            val truncated = try {
                if (mission.psState != 2 && MusiclessDownloadDestination.isPrivate(App.instance, storage)) storage.truncate()
                true
            } catch (error: Exception) {
                Log.e("Musicless", "Cannot truncate cancelled download", error)
                false
            }
            // Keep SAF grants and ownership until the last writer exits and cleanup finishes.
            Thread({
                try {
                    threads.forEach { it.join() }
                    eraseCancelled(mission)
                    if (removeRecord.call()) {
                        release(storage)
                    } else {
                        Log.w("Musicless", "Cannot remove cancelled mission record; destination remains reserved")
                    }
                } catch (error: Exception) {
                    Log.e("Musicless", "Cannot clean cancelled download", error)
                }
            }, "musicless-download-cleanup").start()
            return truncated
        }
        return try {
            eraseCancelled(mission)
            val retired = removeRecord.call()
            if (retired) release(storage)
            retired
        } catch (error: Exception) {
            Log.e("Musicless", "Cannot clean cancelled download", error)
            false
        }
    }
}
