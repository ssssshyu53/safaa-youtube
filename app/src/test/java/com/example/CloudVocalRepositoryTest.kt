package com.example

import com.example.data.AudioStreamCandidate
import com.example.data.CloudVocalRepository
import com.example.data.InnerTubeFallbackExtractor
import com.example.data.NewPipeRepository
import com.example.data.SafaaSecureConfig
import com.example.data.VideoQualityOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudVocalRepositoryTest {

  private val baseUrl = "https://safaa-api.brightpixelsbp.workers.dev"

  @Test
  fun secureConfig_decodesObfuscatedWorkerBaseUrlAndRoundTripsXorBase64() {
    assertEquals(baseUrl, SafaaSecureConfig.defaultWorkerBaseUrl())

    val sample = "https://custom-worker.example.dev/v2"
    val encoded = SafaaSecureConfig.encodeXorBase64(sample)
    assertFalse("Encoded payload must not contain plain host", encoded.contains("custom-worker"))
    assertEquals(sample, SafaaSecureConfig.decodeXorBase64(encoded))
  }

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
    assertFalse(parsed.needClientUpload)
    assertEquals(
      "https://safaa-api.brightpixelsbp.workers.dev/hls/dQw4w9WgXcQ/index.m3u8",
      parsed.streamUrl,
    )
  }

  @Test
  fun parseWorkerResponse_handlesNeedClientUpload422FallbackFlag() {
    val json = """{"status":"error","needClientUpload":true,"message":"youtube blocked server IP"}"""
    val parsed = CloudVocalRepository.parseWorkerResponse(json, baseUrl)
    assertNotNull(parsed)
    assertTrue(parsed!!.needClientUpload)

    val snakeCase = """{"need_client_upload":true}"""
    val parsedSnake = CloudVocalRepository.parseWorkerResponse(snakeCase, baseUrl)
    assertNotNull(parsedSnake)
    assertTrue(parsedSnake!!.needClientUpload)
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
    assertFalse(processing.isQueued)
    assertFalse(processing.isReady)
    assertEquals(42, processing.progressPercent)

    val queuedJson = """{"status":"queued"}"""
    val queued = CloudVocalRepository.parseWorkerResponse(queuedJson, baseUrl)
    assertNotNull(queued)
    assertTrue(queued!!.isProcessing)
    assertTrue(queued.isQueued)
  }

  @Test
  fun processEndpointAndPrefetchHelpers_handleLongFlagAndDeduplication() {
    assertFalse(CloudVocalRepository.isLongVideoDuration(10L * 60L * 1000L))
    assertTrue(CloudVocalRepository.isLongVideoDuration(16L * 60L * 1000L))

    assertEquals(
      "$baseUrl/process?videoId=dQw4w9WgXcQ",
      CloudVocalRepository.buildProcessEndpointUrl(baseUrl, "dQw4w9WgXcQ", isLongVideo = false),
    )
    assertEquals(
      "$baseUrl/process?videoId=dQw4w9WgXcQ&long=1",
      CloudVocalRepository.buildProcessEndpointUrl(baseUrl, "dQw4w9WgXcQ", isLongVideo = true),
    )

    val seen = mutableSetOf<String>()
    val firstBatch = CloudVocalRepository.filterFreshPrefetchIds(
      candidateIds = listOf("dQw4w9WgXcQ", "9bZkp7q19f0", "invalid", "dQw4w9WgXcQ"),
      seenIds = seen,
    )
    assertEquals(listOf("dQw4w9WgXcQ", "9bZkp7q19f0"), firstBatch)
    assertEquals("""{"videoIds":["dQw4w9WgXcQ","9bZkp7q19f0"]}""", CloudVocalRepository.buildPrefetchJsonBody(firstBatch))

    // Second call with same IDs returns empty (deduplicated)
    val secondBatch = CloudVocalRepository.filterFreshPrefetchIds(
      candidateIds = listOf("dQw4w9WgXcQ", "9bZkp7q19f0"),
      seenIds = seen,
    )
    assertTrue(secondBatch.isEmpty())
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
  fun shortsUrlDetectionAndPreferredH264QualitySelection() {
    assertTrue(NewPipeRepository.isShortsUrl("https://www.youtube.com/shorts/dQw4w9WgXcQ"))
    assertTrue(NewPipeRepository.isShortsUrl("https://m.youtube.com/shorts/dQw4w9WgXcQ?feature=share"))
    assertFalse(NewPipeRepository.isShortsUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))

    assertEquals(
      "https://www.youtube.com/shorts/dQw4w9WgXcQ",
      NewPipeRepository.normalizePreservingShorts("https://m.youtube.com/shorts/dQw4w9WgXcQ?feature=share"),
    )
    assertEquals(
      "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
      NewPipeRepository.normalizePreservingShorts("https://youtu.be/dQw4w9WgXcQ"),
    )

    val options = listOf(
      VideoQualityOption("720p", 720, "https://example.com/720_av1", "video/mp4", true, 30, "av01.0.05M.08"),
      VideoQualityOption("720p", 720, "https://example.com/720_avc", "video/mp4", true, 30, "avc1.4d401f"),
      VideoQualityOption("480p", 480, "https://example.com/480_avc", "video/mp4", true, 30, "avc1.4d401e"),
      VideoQualityOption("360p", 360, "https://example.com/360_avc", "video/mp4", true, 30, "avc1.42001e"),
    )
    assertEquals("https://example.com/720_avc", NewPipeRepository.selectVideoForPreferredHeight(options, 0).url)
    assertEquals("https://example.com/480_avc", NewPipeRepository.selectVideoForPreferredHeight(options, 480).url)
    assertEquals("https://example.com/360_avc", NewPipeRepository.selectVideoForPreferredHeight(options, 360).url)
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
