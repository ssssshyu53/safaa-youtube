package org.schabi.newpipe.player.musicless

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import java.util.UUID
import org.schabi.newpipe.streams.io.StoredDirectoryHelper
import org.schabi.newpipe.streams.io.StoredFileHelper

/** Pending missions reference a private file; its parent URI records the eventual destination. */
object MusiclessDownloadDestination {
    private fun root(context: Context) = File(context.noBackupFilesDir, "musicless-downloads")

    @JvmStatic
    @Throws(IOException::class)
    fun stage(context: Context, directory: StoredDirectoryHelper, name: String): StoredFileHelper {
        require(name.isNotEmpty() && name == File(name).name && name !in listOf(".", ".."))
        val work = File(root(context), UUID.randomUUID().toString())
        if (!work.mkdirs()) throw IOException("Cannot create private download staging")
        val file = File(work, name)
        if (!file.createNewFile()) throw IOException("Cannot create private download file")
        return StoredFileHelper(context, directory.uri, Uri.fromFile(file), directory.tag)
    }

    fun isPrivate(context: Context, storage: StoredFileHelper?): Boolean {
        if (storage == null || storage.isInvalid || !storage.isDirect) return false
        return File(requireNotNull(storage.uri.path)).parentFile?.parentFile == root(context)
    }

    @JvmStatic
    fun canWrite(mission: us.shandian.giga.get.DownloadMission): Boolean = !MusiclessDownload.isMusicless(mission.psAlgorithm) || mission.psState == 2 || isPrivate(org.schabi.newpipe.App.instance, mission.storage)

    internal fun publish(context: Context, stage: StoredFileHelper, output: File, audio: Boolean, checkCancelled: () -> Unit): StoredFileHelper {
        check(isPrivate(context, stage))
        val directory = StoredDirectoryHelper(context, requireNotNull(stage.parentUri), stage.tag)
        if (!directory.mkdirs()) throw IOException("Cannot create destination folder")
        fun copy(write: (ByteArray, Int, Int) -> Unit) {
            output.inputStream().use { source ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    checkCancelled()
                    val count = source.read(buffer)
                    if (count < 0) break
                    write(buffer, 0, count)
                }
            }
        }
        checkCancelled()
        if (directory.isDirect) {
            for (file in MusiclessPhoneExport.candidates(directory.uri, stage.name)) {
                val stream = try {
                    java.nio.file.Files.newOutputStream(file.toPath(), java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)
                } catch (_: java.nio.file.FileAlreadyExistsException) {
                    continue
                }
                stream.use { copy(it::write) }
                return StoredFileHelper(context, directory.uri, Uri.fromFile(file), directory.tag)
            }
            throw IOException("Too many saved copies")
        }
        return MusiclessPhoneExport.createCopy(context, directory, stage.name, if (audio) "audio/mp4" else "video/mp4").also { result ->
            result.stream.use { copy(it::write) }
        }
    }
}
