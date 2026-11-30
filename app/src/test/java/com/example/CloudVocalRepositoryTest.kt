package com.example

import com.example.data.AudioStreamCandidate
import com.example.data.CloudVocalRepository
import com.example.data.InnerTubeFallbackExtractor
import com.example.data.NewPipeRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudVocalRepositoryTest {

  private val baseUrl = "https://safaa-api.brightpixelsbp.workers.dev"

  @Test
  fun parseWorkerResponse_handlesCachedReadyStatus() {
    val json = """
      {
        "cached": true,
        "status": "ready",
        "streamUrl": "https://safaa-api.brightpixelsbp.workers.dev/hls/dQw4w9WgXcQ/index.m3u8"
      }
    """.trimIndent()

    val parsed = CloudVocalRepository.parseWorkerResponse(json, baseUrl)
    assertNotNull(parsed)
    assertTrue(parsed!!.cached)
    assertTrue(parsed.isReady)
    assertFalse(parsed.isProcessing)
    assertFalse(parsed.isFailed)
    assertEquals(
      "https://safaa-api.brightpixelsbp.workers.dev/hls/dQw4w9WgXcQ/index.m3u8",
      parsed.streamUrl,
    )
  }

  @Test
  fun parseWorkerResponse_resolvesRelativeHlsStreamUrlAgainstWorkerBaseUrl() {
    val json = """
      {
        "cached": false,
        "status": "ready",
        "streamUrl": "/hls/dQw4w9WgXcQ/index.m3u8"
      }
    """.trimIndent()

    val parsed = CloudVocalRepository.parseWorkerResponse(json, "$baseUrl/")
    assertNotNull(parsed)
    assertTrue(parsed!!.isReady)
    assertEquals(
      "https://safaa-api.brightpixelsbp.workers.dev/hls/dQw4w9WgXcQ/index.m3u8",
      parsed.streamUrl,
    )
  }

  @Test
  fun parseWorkerResponse_handlesProcessingAndQueued202States() {
    val processingJson = """{"cached":false,"status":"processing","progress":42}"""
    val processing = CloudVocalRepository.parseWorkerResponse(processingJson, baseUrl)
    assertNotNull(processing)
    assertTrue(processing!!.isProcessing)
    assertFalse(processing.isReady)
    assertEquals(42, processing.progressPercent)

    val queuedJson = """{"status":"queued"}"""
    val queued = CloudVocalRepository.parseWorkerResponse(queuedJson, baseUrl)
    assertNotNull(queued)
    assertTrue(queued!!.isProcessing)
  }

  @Test
  fun parseWorkerResponse_handlesErrorAndRejectsNonHttpsStreamUrls() {
    val errorJson = """{"status":"failed","error":"ZeroGPU quota exceeded"}"""
    val error = CloudVocalRepository.parseWorkerResponse(errorJson, baseUrl)
    assertNotNull(error)
    assertTrue(error!!.isFailed)
    assertEquals("ZeroGPU quota exceeded", error.errorMessage)

    val insecureHttpJson = """{"status":"ready","streamUrl":"http://evil.example/audio.m3u8"}"""
    val insecure = CloudVocalRepository.parseWorkerResponse(insecureHttpJson, baseUrl)
    assertNotNull(insecure)
    assertNull("Non-HTTPS streamUrl must be rejected", insecure!!.streamUrl)
    assertFalse("Ready without safe HTTPS URL must not be treated as ready", insecure.isReady)

    val jsSchemeJson = """{"status":"ready","streamUrl":"javascript:alert(1)"}"""
    val jsParsed = CloudVocalRepository.parseWorkerResponse(jsSchemeJson, baseUrl)
    assertNull(jsParsed?.streamUrl)
  }

  @Test
  fun baseUrlAndOriginChecks_enforceHttpsAndScopeApiKeyHeader() {
    assertEquals(baseUrl, CloudVocalRepository.normalizeValidHttpsBaseUrl("$baseUrl/"))
    assertNull(CloudVocalRepository.normalizeValidHttpsBaseUrl("http://safaa-api.workers.dev"))
    assertNull(CloudVocalRepository.normalizeValidHttpsBaseUrl("https://localhost:8787"))
    assertNull(CloudVocalRepository.normalizeValidHttpsBaseUrl("ftp://safaa-api.workers.dev"))

    assertTrue(
      CloudVocalRepository.isSameOriginHost(
        streamUrl = "https://safaa-api.brightpixelsbp.workers.dev/hls/abc/index.m3u8",
        workerBaseUrl = baseUrl,
      )
    )
    assertFalse(
      CloudVocalRepository.isSameOriginHost(
        streamUrl = "https://cdn.other-domain.example/hls/abc/index.m3u8",
        workerBaseUrl = baseUrl,
      )
    )
  }

  @Test
  fun lightestUploadAudioSelector_prefers48To70KbpsAndRespects44MbGuard() {
    val candidates = listOf(
      AudioStreamCandidate(
        url = "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=251",
        bitrateKbps = 160,
        mimeType = "audio/webm",
        contentLengthBytes = 12L * 1024 * 1024,
      ),
      AudioStreamCandidate(
        url = "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=140",
        bitrateKbps = 128,
        mimeType = "audio/mp4",
        contentLengthBytes = 9L * 1024 * 1024,
      ),
      AudioStreamCandidate(
        url = "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=249",
        bitrateKbps = 52,
        mimeType = "audio/webm",
        contentLengthBytes = 4L * 1024 * 1024,
      ),
      AudioStreamCandidate(
        url = "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=139",
        bitrateKbps = 48,
        mimeType = "audio/mp4",
        contentLengthBytes = 3L * 1024 * 1024,
      ),
    )

    val picked = NewPipeRepository.selectLightestAudioCandidate(candidates)
    assertNotNull(picked)
    assertTrue("Expected 48-70kbps M4A/Opus track to be chosen", picked!!.bitrateKbps in 40..75)
    assertEquals(48, picked.bitrateKbps)
    assertTrue(picked.contentLengthBytes < CloudVocalRepository.MAX_UPLOAD_BYTES)

    // Fallback when no 48-70k stream exists -> picks <= 128k
    val noLowBitrate = candidates.filter { it.bitrateKbps >= 128 }
    val fallbackPicked = NewPipeRepository.selectLightestAudioCandidate(noLowBitrate)
    assertEquals(128, fallbackPicked?.bitrateKbps)
  }

  @Test
  fun innerTubeParser_selectsHighQualityPlaybackAudioAndLightestUploadAudio() {
    val json = """
      {
        "playabilityStatus": { "status": "OK" },
        "videoDetails": {
          "videoId": "dQw4w9WgXcQ",
          "title": "Dual Audio Quality Test",
          "author": "Test Channel",
          "lengthSeconds": "240"
        },
        "streamingData": {
          "adaptiveFormats": [
            {
              "url": "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=136&mime=video%2Fmp4",
              "mimeType": "video/mp4; codecs=\"avc1.4d401f\"",
              "height": 720,
              "fps": 30,
              "bitrate": 1500000
            },
            {
              "url": "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=140&mime=audio%2Fmp4",
              "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
              "averageBitrate": 128000,
              "contentLength": "3840000"
            },
            {
              "url": "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=139&mime=audio%2Fmp4",
              "mimeType": "audio/mp4; codecs=\"mp4a.40.5\"",
              "averageBitrate": 48000,
              "contentLength": "1440000"
            }
          ]
        }
      }
    """.trimIndent()

    val bundle = InnerTubeFallbackExtractor.parsePlayerResponseJson(
      rawJson = json,
      expectedVideoId = "dQw4w9WgXcQ",
    )
    assertNotNull(bundle)
    assertTrue("Playback audio should remain high quality (itag=140)", bundle!!.audioStreamUrl.contains("itag=140"))
    assertEquals(128, bundle.audioBitrateKbps)
    assertTrue("Upload audio should choose lightest 48k track (itag=139)", bundle.uploadAudioUrl.contains("itag=139"))
    assertEquals(48, bundle.uploadAudioBitrateKbps)
    assertEquals(1_440_000L, bundle.uploadAudioSizeBytes)
  }
}
