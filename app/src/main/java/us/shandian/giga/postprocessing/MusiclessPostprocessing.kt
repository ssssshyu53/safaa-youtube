package us.shandian.giga.postprocessing

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import org.schabi.newpipe.player.musicless.MusiclessDownload
import org.schabi.newpipe.player.musicless.MusiclessFiles
import org.schabi.newpipe.player.musicless.MusiclessSeparationException
import org.schabi.newpipe.streams.io.SharpStream
import us.shandian.giga.get.DownloadMission

/** Serialization/algorithm bridge; fork implementation lives outside the downloader. */
internal class MusiclessPostprocessing : Postprocessing(false, true, MusiclessDownload.ALGORITHM) {
    val skipSilence: Boolean get() = getArgumentAt(0, "") in listOf(MusiclessDownload.SILENCE, MusiclessDownload.MUSIC_AND_SILENCE)
    val removeMusic: Boolean get() = getArgumentAt(0, "") != MusiclessDownload.SILENCE
    var cancelled = false
    var deleteFileOnCancel = false
    private var workDirectory: File? = null

    override fun setTemporalDir(directory: File) {
        workDirectory = MusiclessFiles.workDirectory(directory)
        // Report a creation failure from run(), where it becomes a mission error.
        workDirectory!!.mkdirs()
        super.setTemporalDir(workDirectory!!)
    }

    override fun cleanupTemporalDir() {
        workDirectory?.let { if (it.exists() && !it.deleteRecursively()) android.util.Log.w("Musicless", "Cannot remove working directory $it") }
        super.cleanupTemporalDir()
    }

    override fun run(target: DownloadMission) {
        var processing = false
        try {
            val offset = if (skipSilence) 1 else 0
            val name = getArgumentAt(offset, "")
            val arguments = mutableListOf<String>()
            var index = offset + 1
            while (true) arguments.add(getArgumentAt(index++, null) ?: break)
            val inner = if (name.isEmpty()) null else getAlgorithm(name, arguments.toTypedArray(), streamInfo)
            val output = temporalFile ?: throw IOException("Missing musicless temporary file")
            workDirectory?.let { if (!it.isDirectory && !it.mkdirs()) throw IOException("Cannot create musicless working directory") }
            processing = true
            MusiclessDownload.process(target, output, inner, sourceAudioBitrate = MusiclessDownload.streamAudioBitrate(streamInfo, target.urls, target.recoveryInfo), removeMusic = removeMusic, skipSilence = skipSilence)
        } catch (error: Exception) {
            if (!processing) {
                if (!target.deleted) MusiclessFiles.discardPrivate(org.schabi.newpipe.App.instance, target.storage)
            }
            if (error is InterruptedIOException || error is MusiclessSeparationException) throw error
            throw MusiclessSeparationException(error, removeMusic)
        } finally {
            cleanupTemporalDir()
        }
    }

    override fun process(out: SharpStream?, vararg sources: SharpStream?): Int = error("Use run")
}
