package org.schabi.newpipe.extractor.services.youtube.invidious

import com.grack.nanojson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test
import org.schabi.newpipe.extractor.stream.VideoStream

class InvidiousIndexedVideoTest {
    private fun stream(json: String) = InvidiousMetadata.indexedVideo(
        VideoStream.Builder().setId("134").setContent("https://example.org/videoplayback", true)
            .setIsVideoOnly(true).setResolution("360p"),
        JsonParser.`object`().from(json)
    ).build()

    @Test
    fun keepsExactMetadataFromTheInstance() {
        val result = stream("""{"type":"video/mp4; codecs=\"avc1.640028\"","size":"640x360","init":"0-740","index":"741-2296"}""")
        assertEquals("avc1.640028", result.codec)
        assertEquals(640, result.width)
        assertEquals(360, result.height)
        assertEquals(0, result.initStart)
        assertEquals(740, result.initEnd)
        assertEquals(741, result.indexStart)
        assertEquals(2296, result.indexEnd)
    }

    @Test
    fun doesNotGuessMissingOrMalformedMetadata() {
        for (index in listOf("", "741", "bad-2296", "741-2", "0-999999999999", "1-2-3", "-1-12")) {
            val result = stream("""{"type":"video/mp4","index":"$index","size":"badx-1"}""")
            assertEquals(0, result.indexEnd)
            assertEquals(0, result.height)
            assertEquals("", result.codec)
        }
        assertEquals(0, stream("{}").indexEnd)
    }
}
