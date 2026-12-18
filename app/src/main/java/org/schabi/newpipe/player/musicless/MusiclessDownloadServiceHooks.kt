package org.schabi.newpipe.player.musicless

import android.content.Context
import android.content.Intent
import android.widget.Toast
import org.schabi.newpipe.R
import org.schabi.newpipe.download.artwork.DownloadArtworkRequest
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.streams.io.StoredFileHelper
import us.shandian.giga.get.DownloadMission
import us.shandian.giga.get.HlsDownloadMission
import us.shandian.giga.postprocessing.Postprocessing

internal object MusiclessDownloadServiceHooks {
    @JvmStatic
    fun createMission(context: Context, intent: Intent, urls: Array<String>, storage: StoredFileHelper, kind: Char, psName: String?, psArgs: Array<String>?, info: StreamInfo): DownloadMission? {
        if (MusiclessFiles.isCleaning(storage)) {
            Toast.makeText(context, R.string.download_already_running, Toast.LENGTH_LONG).show()
            return null
        }
        val algorithm = MusiclessDownload.select(intent.getBooleanExtra(MusiclessDownload.EXTRA, false), kind, psName, psArgs, info)
        val mission = if (Postprocessing.ALGORITHM_HLS_TO_MP4 == psName) {
            HlsDownloadMission(urls, storage, kind, requireNotNull(algorithm))
        } else {
            DownloadMission(urls, storage, kind, algorithm)
        }
        if (!MusiclessDownloadDestination.canWrite(mission)) return null
        if (!MusiclessDownload.isMusicless(algorithm)) {
            mission.artworkRequest = DownloadArtworkRequest.create(context, kind, storage.name, info)
        }
        return mission
    }
}
