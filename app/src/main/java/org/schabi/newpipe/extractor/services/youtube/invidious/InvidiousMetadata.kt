package org.schabi.newpipe.extractor.services.youtube.invidious

import com.grack.nanojson.JsonObject
import org.jsoup.Jsoup
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.stream.Description
import org.schabi.newpipe.extractor.stream.VideoStream

internal object InvidiousMetadata {
    /** Preserve the optional indexed-video metadata instead of guessing it from the itag. */
    @JvmStatic
    fun indexedVideo(builder: VideoStream.Builder, format: JsonObject): VideoStream.Builder {
        val codec = format.getString("type", "").substringAfter("codecs=\"", "").substringBefore('"').substringBefore(',').trim()
        val size = format.getString("size", "").split('x')
        builder.setCodec(codec).setWidth(size.getOrNull(0)?.toIntOrNull()?.takeIf { it > 0 } ?: 0)
            .setHeight(size.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 } ?: 0)
        range(format.getString("init", ""))?.let { builder.setInitStart(it.first).setInitEnd(it.second) }
        range(format.getString("index", ""))?.let { builder.setIndexStart(it.first).setIndexEnd(it.second) }
        return builder
    }

    private fun range(value: String): Pair<Int, Int>? {
        val parts = value.split('-')
        if (parts.size != 2) return null
        val start = parts[0].toIntOrNull() ?: return null
        val end = parts[1].toIntOrNull() ?: return null
        return if (start >= 0 && end > start) start to end else null
    }

    @JvmStatic
    fun description(video: JsonObject): Description {
        val plain = video.getString("description", "")
        if (plain.isNotBlank()) return Description(plain, Description.PLAIN_TEXT)
        // Parse locally into text: instance HTML must never load embedded images or other resources.
        val document = Jsoup.parseBodyFragment(video.getString("descriptionHtml", ""))
        document.select("script, style, iframe, object, embed").remove()
        document.select("p, div, li").before("\n").append("\n")
        return Description(document.body().wholeText().trim(), Description.PLAIN_TEXT)
    }

    @JvmStatic
    fun commentAvatars(comment: JsonObject, api: InvidiousApi): List<Image> {
        val images = api.images(comment.getArray("authorThumbnails"))
        if (images.isNotEmpty()) return images
        val url = api.image(comment.getString("authorThumbnail", ""))
        return if (url.isEmpty()) emptyList() else listOf(Image(url, -1, -1, Image.ResolutionLevel.UNKNOWN))
    }
}
