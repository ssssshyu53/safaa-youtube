package org.schabi.newpipe.player.modesty

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.media3.exoplayer.ExoPlayer
import org.schabi.newpipe.extractor.stream.Frameset

/** Covers an owned storyboard crop without running or steering the playback analyzer. */
object ModestySeekPreview {
    private val whole = Thumbnails.Cover(FaceTimeline.ALL)

    @JvmStatic
    fun cover(context: Context, crop: Bitmap?, engine: ExoPlayer?, frameset: Frameset?, positionMs: Int): Bitmap? {
        if (crop == null || !ModestyFilter.isOn(context)) return crop
        return coverCrop(crop) {
            val policy = Thumbnails.policy(context)
            if (!policy.ready || frameset == null) return@coverCrop whole
            val item = engine?.currentMediaItem
            // Metadata and ExoPlayer can transition separately. Never apply the new item's boxes to an old crop.
            if (ModestySource.youtubeVod(item)?.previewFrames?.contains(frameset) != true) return@coverCrop whole
            val source = ModestySource.id(item) ?: return@coverCrop whole
            val timeline = ModestyFilter.activeAnalysisFor(source) ?: return@coverCrop whole
            if (!timeline.matchesPolicy(policy.who, policy.style, policy.nsfw)) return@coverCrop whole
            coverAt(timeline, frameset, positionMs)
        }
    }

    internal fun coverAt(timeline: FaceTimeline, frameset: Frameset, positionMs: Int): Thumbnails.Cover {
        // Scrubbing between tiles still shows the earlier tile, not a frame at the slider position.
        val interval = frameset.durationPerFrame
        val index = (positionMs.coerceAtLeast(0) / interval).coerceAtMost(frameset.totalCount - 1)
        val cover = Thumbnails.coverAt(timeline, index.toLong() * interval * 1000)
        return if (cover.boxes.size / 4 > CensorRenderer.MAX_BOXES) whole else cover
    }

    internal fun coverCrop(crop: Bitmap, decide: () -> Thumbnails.Cover): Bitmap? = try {
        Thumbnails.mosaic(crop, decide())
    } catch (error: Exception) {
        Log.w("Modesty", "Seek preview check failed; covering the whole preview", error)
        try {
            Thumbnails.mosaic(crop, whole)
        } catch (fallbackError: Exception) {
            Log.w("Modesty", "Could not cover seek preview", fallbackError)
            null
        }
    } finally {
        crop.recycle()
    }
}
