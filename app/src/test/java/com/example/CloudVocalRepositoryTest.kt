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
      "$baseUrl/process?videoId=dQw4w9WgXcQ&durationSec=180",
      CloudVocalRepository.buildProcessEndpointUrl(baseUrl, "dQw4w9WgXcQ", durationSec = 180L, isLongVideo = false),
    )
    assertEquals(
      "$baseUrl/process?videoId=dQw4w9WgXcQ&durationSec=1200&long=1",
      CloudVocalRepository.buildProcessEndpointUrl(baseUrl, "dQw4w9WgXcQ", durationSec = 1200L, isLongVideo = true),
    )
  }

  @Test
  fun v4BackendSync_parsesProgressStageAndComputesAdaptivePollIntervals() {
    val stageJson = """{"status":"processing","progress_stage":"separating"}"""
    val parsed = CloudVocalRepository.parseWorkerResponse(stageJson, baseUrl)
    assertNotNull(parsed)
    assertTrue(parsed!!.isProcessing)
    assertEquals("separating", parsed.progressStage)
    assertTrue(CloudVocalRepository.formatProgressStageArabic("downloading", isQueuedMode = false).contains("تحميل"))
    assertTrue(CloudVocalRepository.formatProgressStageArabic("separating", isQueuedMode = false).contains("عزل"))
    assertTrue(CloudVocalRepository.formatProgressStageArabic("uploading", isQueuedMode = false).contains("تجهيز"))
    assertTrue(CloudVocalRepository.formatProgressStageArabic("queued", isQueuedMode = true).contains("طابور"))

    // Smart adaptive polling: 4s for first 60s, then 8s thereafter
    assertEquals(4_000L, CloudVocalRepository.computeSmartPollIntervalMs(0L))
    assertEquals(4_000L, CloudVocalRepository.computeSmartPollIntervalMs(59_999L))
    assertEquals(8_000L, CloudVocalRepository.computeSmartPollIntervalMs(60_000L))
    assertEquals(8_000L, CloudVocalRepository.computeSmartPollIntervalMs(300_000L))
  }

  @Test
  fun safaaVisualShield_honestModesFaceBoundsCooldownAndChannelWhitelist() {
    // 1. Default VisualShieldMode is WOMEN_ONLY (HaramBlur Dual ONNX) with STRICT strictness
    val defaultSettings = com.example.data.AppSettings()
    assertEquals(com.example.data.VisualShieldMode.WOMEN_ONLY, defaultSettings.visualShieldMode)
    assertEquals(com.example.data.VisualShieldStrictness.STRICT, defaultSettings.visualShieldStrictness)
    assertTrue(defaultSettings.isAutoVisualShieldActive)

    // 2. Honest mode decision: MANUAL_ONLY never auto-blurs; ALL_FACES blurs ONLY when real face detected
    assertFalse(
      com.example.vision.SafaaVisualShieldEngine.evaluateVisualModeDecision(
        mode = com.example.data.VisualShieldMode.MANUAL_ONLY,
        hasRealFace = true,
      )
    )
    assertFalse(
      com.example.vision.SafaaVisualShieldEngine.evaluateVisualModeDecision(
        mode = com.example.data.VisualShieldMode.ALL_FACES,
        hasRealFace = false,
      )
    )
    assertTrue(
      com.example.vision.SafaaVisualShieldEngine.evaluateVisualModeDecision(
        mode = com.example.data.VisualShieldMode.ALL_FACES,
        hasRealFace = true,
      )
    )

    // 3. Reliable face bounds filter (rejects tiny noise, accepts clear faces)
    assertFalse(
      com.example.vision.SafaaVisualShieldEngine.isReliableFaceBounds(
        boxWidth = 10,
        boxHeight = 10,
        imageWidth = 320,
        imageHeight = 180,
      )
    )
    assertTrue(
      com.example.vision.SafaaVisualShieldEngine.isReliableFaceBounds(
        boxWidth = 48,
        boxHeight = 52,
        imageWidth = 320,
        imageHeight = 180,
      )
    )

    // 4. Cooldown / Hysteresis (1.5s BALANCED, 2.0s default STRICT/ULTRA)
    assertTrue(
      com.example.vision.SafaaVisualShieldEngine.shouldKeepBlurActive(
        detectedNow = true,
        lastDetectedAtMs = 0L,
        nowMs = 1_000L,
      )
    )
    assertTrue(
      com.example.vision.SafaaVisualShieldEngine.shouldKeepBlurActive(
        detectedNow = false,
        lastDetectedAtMs = 1_000L,
        nowMs = 2_400L,
      )
    )
    assertFalse(
      com.example.vision.SafaaVisualShieldEngine.shouldKeepBlurActive(
        detectedNow = false,
        lastDetectedAtMs = 1_000L,
        nowMs = 2_600L,
        cooldownMs = com.example.vision.SafaaVisualShieldEngine.BALANCED_COOLDOWN_MS,
      )
    )
    assertFalse(
      com.example.vision.SafaaVisualShieldEngine.shouldKeepBlurActive(
        detectedNow = false,
        lastDetectedAtMs = 1_000L,
        nowMs = 3_100L,
      )
    )

    // 5. Honest GenderModelEngine (softmax helper + unavailable engine returns false/null, zero heuristics)
    val pFemaleHigh = com.example.vision.AssetOnnxGenderModelEngine.softmaxFemaleProbability(
      maleLogit = -1.0f,
      femaleLogit = 3.0f,
    )
    assertTrue("Expected high female probability (> 0.95)", pFemaleHigh > 0.95f)
    val pFemaleLow = com.example.vision.AssetOnnxGenderModelEngine.softmaxFemaleProbability(
      maleLogit = 3.0f,
      femaleLogit = -1.0f,
    )
    assertTrue("Expected low female probability (< 0.05)", pFemaleLow < 0.05f)
    assertFalse(com.example.vision.UnavailableGenderModelEngine.isModelAvailable)

    // 6. Channel Whitelist case-insensitive matching
    val settings = com.example.data.AppSettings(
      whitelistedChannels = setOf("الشيخ عثمان الخميس", "@QuranRecitations"),
    )
    assertTrue(settings.isChannelWhitelisted("الشيخ عثمان الخميس"))
    assertTrue(settings.isChannelWhitelisted("quranrecitations"))
    assertFalse(settings.isChannelWhitelisted("Random Music Channel"))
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
  fun lightestUploadAudioSelector_prioritizesOpus249Then250ThenUnder96Kbps() {
    val candidates = listOf(
      AudioStreamCandidate(
        url = "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=136",
        bitrateKbps = 50,
        mimeType = "video/mp4",
        contentLengthBytes = 2L * 1024 * 1024,
      ),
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
        url = "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=250",
        bitrateKbps = 70,
        mimeType = "audio/webm",
        contentLengthBytes = 5L * 1024 * 1024,
      ),
      AudioStreamCandidate(
        url = "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=249",
        bitrateKbps = 50,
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

    // 1. Strict priority: itag 249 (Opus ~50kbps) over itag 139 M4A & 250
    val picked249 = NewPipeRepository.selectLightestAudioCandidate(candidates)
    assertNotNull(picked249)
    assertEquals(249, picked249!!.itag)
    assertEquals("audio/webm", picked249.mimeType)
    assertTrue(picked249.contentLengthBytes < CloudVocalRepository.DIRECT_MULTIPART_MAX_BYTES)

    // 2. Next priority when 249 is absent: itag 250 (Opus ~70kbps)
    val without249 = candidates.filterNot { it.itag == 249 }
    val picked250 = NewPipeRepository.selectLightestAudioCandidate(without249)
    assertNotNull(picked250)
    assertEquals(250, picked250!!.itag)

    // 3. When neither 249 nor 250 exists: lightest audio/webm or audio/mp4 < 96kbps (ignores video/mp4 & 128k/160k)
    val without249And250 = without249.filterNot { it.itag == 250 }
    val pickedLight = NewPipeRepository.selectLightestAudioCandidate(without249And250)
    assertNotNull(pickedLight)
    assertEquals(139, pickedLight!!.itag)
    assertEquals(48, pickedLight.bitrateKbps)

    // 4. Fallback when only >= 128k pure audio exists
    val onlyHeavy = candidates.filter { it.mimeType.startsWith("audio/") && it.bitrateKbps >= 128 }
    val fallbackPicked = NewPipeRepository.selectLightestAudioCandidate(onlyHeavy)
    assertEquals(128, fallbackPicked?.bitrateKbps)
  }

  @Test
  fun innerTubeParser_selectsHighQualityPlaybackAudioAndOpus249UploadAudio() {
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
              "itag": 136,
              "url": "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=136&mime=video%2Fmp4",
              "mimeType": "video/mp4; codecs=\"avc1.4d401f\"",
              "height": 720,
              "fps": 30,
              "bitrate": 1500000
            },
            {
              "itag": 140,
              "url": "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=140&mime=audio%2Fmp4",
              "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
              "averageBitrate": 128000,
              "contentLength": "3840000"
            },
            {
              "itag": 249,
              "url": "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=249&mime=audio%2Fwebm",
              "mimeType": "audio/webm; codecs=\"opus\"",
              "averageBitrate": 50000,
              "contentLength": "1500000"
            },
            {
              "itag": 139,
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
    assertTrue("Upload audio should choose Opus itag=249", bundle.uploadAudioUrl.contains("itag=249"))
    assertEquals("audio/webm", bundle.uploadAudioMimeType)
    assertEquals(50, bundle.uploadAudioBitrateKbps)
    assertEquals(1_500_000L, bundle.uploadAudioSizeBytes)
  }

  @Test
  fun directMultipartUploadThresholdAndDataSaverPrefetchRules() {
    // < 8 MB pure audio -> direct multipart POST /process without waiting for 422
    assertTrue(
      CloudVocalRepository.shouldUseDirectMultipartUpload(
        estimatedSizeBytes = 350L * 1024L, // ~350 KB Short
        isHlsAudio = false,
      )
    )
    assertTrue(
      CloudVocalRepository.shouldUseDirectMultipartUpload(
        estimatedSizeBytes = 7L * 1024L * 1024L, // ~18 min @ 50kbps Opus
        isHlsAudio = false,
      )
    )
    // >= 8 MB -> server-first Kaggle path
    assertFalse(
      CloudVocalRepository.shouldUseDirectMultipartUpload(
        estimatedSizeBytes = CloudVocalRepository.DIRECT_MULTIPART_MAX_BYTES,
        isHlsAudio = false,
      )
    )
    // HLS or video MIME -> never direct-upload
    assertFalse(
      CloudVocalRepository.shouldUseDirectMultipartUpload(
        estimatedSizeBytes = 400L * 1024L,
        isHlsAudio = true,
      )
    )
    assertFalse(
      CloudVocalRepository.shouldUseDirectMultipartUpload(
        estimatedSizeBytes = 400L * 1024L,
        isHlsAudio = false,
        isVideoMime = true,
      )
    )

    // Data Saver ("توفير الباقة") skips prefetch ONLY when enabled AND on metered cellular data
    assertTrue(CloudVocalRepository.shouldSkipPrefetchForDataSaver(dataSaverEnabled = true, isMeteredNetwork = true))
    assertFalse(CloudVocalRepository.shouldSkipPrefetchForDataSaver(dataSaverEnabled = true, isMeteredNetwork = false))
    assertFalse(CloudVocalRepository.shouldSkipPrefetchForDataSaver(dataSaverEnabled = false, isMeteredNetwork = true))

    // Filename extensions for multipart uploads
    assertEquals("dQw4w9WgXcQ.webm", CloudVocalRepository.resolveUploadFileName("dQw4w9WgXcQ", "audio/webm"))
    assertEquals("dQw4w9WgXcQ.m4a", CloudVocalRepository.resolveUploadFileName("dQw4w9WgXcQ", "audio/mp4"))

    // Estimated audio size fallback when contentLength (-1L) is unknown
    val unknownLenBundle = com.example.data.ExtractedStreamBundle(
      videoId = "dQw4w9WgXcQ",
      canonicalUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
      title = "Long Video",
      uploaderName = "Channel",
      thumbnailUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
      durationMs = 3_600_000L, // 60 minutes
      videoOptions = listOf(VideoQualityOption("720p", 720, "https://example.com/v.mp4", "video/mp4", true, 30)),
      selectedVideo = VideoQualityOption("720p", 720, "https://example.com/v.mp4", "video/mp4", true, 30),
      audioStreamUrl = "https://example.com/a.webm",
      audioBitrateKbps = 50,
      audioMimeType = "audio/webm",
      uploadAudioSizeBytes = -1L,
    )
    assertEquals(22_500_000L, CloudVocalRepository.estimateAudioSizeBytes(unknownLenBundle))
  }

  @Test
  fun chunkedRangeDownloadHelpers_split1MbRangesDetectStallsAndFormat3StageArabicProgress() {
    // 1. 1 MB inclusive Range splitting
    val chunk = 1024L * 1024L
    val ranges = CloudVocalRepository.buildByteRanges(totalBytes = 2L * chunk + 500_000L, chunkSizeBytes = chunk)
    assertEquals(3, ranges.size)
    assertEquals(0L..(chunk - 1L), ranges[0])
    assertEquals(chunk..(2L * chunk - 1L), ranges[1])
    assertEquals((2L * chunk)..(2L * chunk + 499_999L), ranges[2])

    // 2. Content-Range total size parser
    assertEquals(6_291_456L, CloudVocalRepository.parseTotalLengthFromContentRange("bytes 0-0/6291456"))
    assertEquals(-1L, CloudVocalRepository.parseTotalLengthFromContentRange("bytes 0-0/*"))
    assertEquals(-1L, CloudVocalRepository.parseTotalLengthFromContentRange(null))

    // 3. 10-second < 40 KB/s stall watchdog
    assertFalse("Under 10s must not trigger stall yet", CloudVocalRepository.isDownloadStalled(9_000L, 10_000L))
    assertTrue("8 KB/s for 10s must trigger stall failover", CloudVocalRepository.isDownloadStalled(10_000L, 80L * 1024L))
    assertFalse("500 KB/s for 10s is healthy", CloudVocalRepository.isDownloadStalled(10_000L, 5_000L * 1024L))

    // 4. 3-stage Arabic progress strings with MB & speed
    val dlText = CloudVocalRepository.formatDownloadProgressArabic(
      downloadedBytes = 2L * 1024L * 1024L,
      totalBytes = 5L * 1024L * 1024L,
      speedBytesPerSec = 650L * 1024L,
    )
    assertEquals("جاري تنزيل الصوت: 2.0 / 5.0 MB (السرعة 650 KB/s)", dlText)

    val upText = CloudVocalRepository.formatUploadProgressArabic(
      uploadedBytes = 3L * 1024L * 1024L,
      totalBytes = 5L * 1024L * 1024L,
    )
    assertEquals("جاري الرفع للسيرفر: 3.0 / 5.0 MB", upText)

    // 5. Ordered unthrottled upload audio candidate prioritization (itag 249 -> 250 -> <96k)
    val playerJson = """
      {
        "videoDetails": { "videoId": "dQw4w9WgXcQ", "lengthSeconds": "200" },
        "streamingData": {
          "adaptiveFormats": [
            { "itag": 140, "url": "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=140", "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "averageBitrate": 128000, "contentLength": "3200000" },
            { "itag": 250, "url": "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=250", "mimeType": "audio/webm; codecs=\"opus\"", "averageBitrate": 70000, "contentLength": "1750000" },
            { "itag": 249, "url": "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=249", "mimeType": "audio/webm; codecs=\"opus\"", "averageBitrate": 50000, "contentLength": "1250000" }
          ]
        }
      }
    """.trimIndent()
    val ordered = InnerTubeFallbackExtractor.parseOrderedUploadAudioCandidates(
      rawJson = playerJson,
      expectedVideoId = "dQw4w9WgXcQ",
      userAgent = "com.google.android.apps.youtube.vr.oculus/1.56.21",
      clientName = "ANDROID_VR",
    )
    assertEquals(3, ordered.size)
    assertEquals(249, ordered[0].itag)
    assertEquals(250, ordered[1].itag)
    assertEquals(140, ordered[2].itag)
    assertEquals("ANDROID_VR", ordered[0].clientName)
  }

  @Test
  fun innerTubeSearchParser_parsesVideosShortsDurationsAndArabicViewCounts() {
    val searchJson = """
      {
        "contents": {
          "twoColumnSearchResultsRenderer": {
            "primaryContents": {
              "sectionListRenderer": {
                "contents": [
                  {
                    "itemSectionRenderer": {
                      "contents": [
                        {
                          "videoRenderer": {
                            "videoId": "dQw4w9WgXcQ",
                            "title": { "runs": [ { "text": "شرح صحيح البخاري — درس مميز" } ] },
                            "ownerText": { "runs": [ { "text": "قناة العلم" } ] },
                            "lengthText": { "simpleText": "12:34" },
                            "viewCountText": { "simpleText": "1.5M views" },
                            "thumbnail": { "thumbnails": [ { "url": "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg" } ] }
                          }
                        },
                        {
                          "reelItemRenderer": {
                            "videoId": "abc123XYZ90",
                            "headline": { "simpleText": "مقطع ريلز مفيد #shorts" },
                            "viewCountText": { "simpleText": "250K views" }
                          }
                        }
                      ]
                    }
                  }
                ]
              }
            }
          }
        }
      }
    """.trimIndent()

    val results = InnerTubeFallbackExtractor.parseInnerTubeSearchResponse(searchJson)
    assertEquals(2, results.size)
    assertEquals("dQw4w9WgXcQ", results[0].videoId)
    assertEquals("شرح صحيح البخاري — درس مميز", results[0].title)
    assertEquals("قناة العلم", results[0].uploaderName)
    assertEquals(754L, results[0].durationSeconds)
    assertEquals(1_500_000L, results[0].viewCount)
    assertFalse(results[0].isShort)

    assertEquals("abc123XYZ90", results[1].videoId)
    assertTrue(results[1].isShort)
    assertEquals(250_000L, results[1].viewCount)

    assertEquals(3_665L, InnerTubeFallbackExtractor.parseDurationTextToSeconds("1:01:05"))
    assertEquals(1_200_000L, InnerTubeFallbackExtractor.parseViewCountText("1.2 مليون مشاهدة"))
    assertEquals(45_000L, InnerTubeFallbackExtractor.parseViewCountText("45 ألف مشاهدة"))
  }
}
