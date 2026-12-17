package com.example

import com.example.audio.MdxNetDsp
import com.example.audio.MusiclessAudioProcessor
import com.example.data.InnerTubeFallbackExtractor
import com.example.data.LocalVocalModel
import com.example.download.SafaaDownloadManager
import com.example.update.SafaaUpdateManager
import com.example.update.SafaaUpdateState
import com.example.vision.modesty.SafaaModelStores
import com.example.vision.modesty.VerifiedModelStore
import java.io.File
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafaaV8UpgradesTest {

  @Test
  fun mdxNetDsp_fft6144_forwardInverseRoundtripIsExact() {
    val re = DoubleArray(MdxNetDsp.FFT) { i ->
      0.6 * sin(2.0 * PI * 7.0 * i / MdxNetDsp.FFT) +
        0.35 * cos(2.0 * PI * 31.0 * i / MdxNetDsp.FFT)
    }
    val im = DoubleArray(MdxNetDsp.FFT) { i ->
      -0.4 * cos(2.0 * PI * 13.0 * i / MdxNetDsp.FFT) +
        0.2 * sin(2.0 * PI * 53.0 * i / MdxNetDsp.FFT)
    }
    val origRe = re.copyOf()
    val origIm = im.copyOf()

    // Positional Java args only
    MdxNetDsp.fft6144(re, im, false)
    MdxNetDsp.fft6144(re, im, true)

    var maxErr = 0.0
    for (i in 0 until MdxNetDsp.FFT) {
      val errR = abs(re[i] - origRe[i])
      val errI = abs(im[i] - origIm[i])
      if (errR > maxErr) maxErr = errR
      if (errI > maxErr) maxErr = errI
    }
    assertTrue("Mixed-radix 6144 FFT roundtrip error too high: $maxErr", maxErr < 1e-8)
  }

  @Test
  fun mdxNetDsp_stftAndInverseOverlapAddReconstructStereoSine() {
    val dsp = MdxNetDsp()
    val stereo = FloatArray(MdxNetDsp.CHUNK_FRAMES * 2)
    for (i in 0 until MdxNetDsp.CHUNK_FRAMES) {
      val phase = 2.0 * PI * 440.0 * i / MdxNetDsp.RATE
      stereo[i * 2] = (0.7 * sin(phase)).toFloat()
      stereo[i * 2 + 1] = (-0.5 * cos(phase)).toFloat()
    }

    val tensor = dsp.stftToTensor(stereo)
    assertEquals(4 * MdxNetDsp.DIM_F * MdxNetDsp.DIM_T, tensor.size)

    val reconstructed = dsp.tensorToStereo(tensor, 1.0f)
    assertEquals(MdxNetDsp.CHUNK_FRAMES * 2, reconstructed.size)

    var maxErr = 0f
    // Check steady-state interior frames away from reflection padding boundaries
    for (frame in 10_000 until (MdxNetDsp.CHUNK_FRAMES - 10_000)) {
      val errL = abs(reconstructed[frame * 2] - stereo[frame * 2])
      val errR = abs(reconstructed[frame * 2 + 1] - stereo[frame * 2 + 1])
      if (errL > maxErr) maxErr = errL
      if (errR > maxErr) maxErr = errR
    }
    assertTrue("STFT -> ISTFT interior reconstruction error too large: $maxErr", maxErr < 5e-3f)
  }

  @Test
  fun innerTubeBrowse_parsesLockupViewModelShortsLockupAndContinuation() {
    val sampleJson = """
      {
        "contents": {
          "twoColumnBrowseResultsRenderer": {
            "tabs": [{
              "tabRenderer": {
                "content": {
                  "richGridRenderer": {
                    "contents": [
                      {
                        "richItemRenderer": {
                          "content": {
                            "lockupViewModel": {
                              "contentId": "dQw4w9WgXcQ",
                              "contentType": "LOCKUP_CONTENT_TYPE_VIDEO",
                              "contentImage": {
                                "thumbnailViewModel": {
                                  "image": { "sources": [{ "url": "https://i.ytimg.com/vi/dQw4w9WgXcQ/hq720.jpg", "width": 720 }] },
                                  "overlays": [{
                                    "thumbnailOverlayBadgeViewModel": {
                                      "thumbnailBadges": [{ "thumbnailBadgeViewModel": { "text": "12:34" } }]
                                    }
                                  }]
                                }
                              },
                              "metadata": {
                                "lockupMetadataViewModel": {
                                  "title": { "content": "شرح التفسير العلمي الحديث" },
                                  "metadata": {
                                    "contentMetadataViewModel": {
                                      "metadataRows": [
                                        {
                                          "metadataParts": [{
                                            "text": {
                                              "content": "قناة البيان",
                                              "commandRuns": [{
                                                "onTap": { "innertubeCommand": { "browseEndpoint": { "browseId": "UC1234567890123456789012", "canonicalBaseUrl": "/@bayan" } } }
                                              }]
                                            }
                                          }]
                                        },
                                        {
                                          "metadataParts": [{ "text": { "content": "250K views" } }]
                                        }
                                      ]
                                    }
                                  }
                                }
                              }
                            }
                          }
                        }
                      },
                      {
                        "richItemRenderer": {
                          "content": {
                            "shortsLockupViewModel": {
                              "entityId": "shorts-shelf-item-AbCdEfGhI12",
                              "onTap": {
                                "innertubeCommand": { "reelWatchEndpoint": { "videoId": "AbCdEfGhI12" } }
                              },
                              "overlayMetadata": {
                                "primaryText": { "content": "مقطع شورت سريع #shorts" },
                                "secondaryText": { "content": "1.5M views" }
                              },
                              "thumbnail": { "sources": [{ "url": "https://i.ytimg.com/vi/AbCdEfGhI12/oar2.jpg", "width": 405 }] }
                            }
                          }
                        }
                      },
                      {
                        "continuationItemRenderer": {
                          "continuationEndpoint": {
                            "continuationCommand": { "token": "NEXT_CONT_TOKEN_800" }
                          }
                        }
                      }
                    ]
                  }
                }
              }
            }]
          }
        }
      }
    """.trimIndent()

    val page = InnerTubeFallbackExtractor.parseInnerTubeBrowseResponse(
      rawJson = sampleJson,
      isPersonalized = true,
    )
    assertTrue(page.isPersonalized)
    assertEquals("NEXT_CONT_TOKEN_800", page.continuationToken)
    assertEquals(1, page.videos.size)
    assertEquals("dQw4w9WgXcQ", page.videos[0].videoId)
    assertEquals("قناة البيان", page.videos[0].uploaderName)
    assertEquals("https://www.youtube.com/@bayan", page.videos[0].channelUrl)
    assertEquals(754L, page.videos[0].durationSeconds)
    assertEquals(250_000L, page.videos[0].viewCount)

    assertEquals(1, page.shorts.size)
    assertEquals("AbCdEfGhI12", page.shorts[0].videoId)
    assertTrue(page.shorts[0].isShort)
    assertEquals(1_500_000L, page.shorts[0].viewCount)
  }

  @Test
  fun innerTubeSapisidHash_isDeterministicSha1() {
    val cookies = "PREF=f6=80000; SAPISID=test_sapi_token_123; SID=abc"
    val auth1 = InnerTubeFallbackExtractor.computeSapisidHashHeader(
      cookieHeader = cookies,
      origin = "https://www.youtube.com",
      timestampSec = 1_700_000_000L,
    )
    val auth2 = InnerTubeFallbackExtractor.computeSapisidHashHeader(
      cookieHeader = cookies,
      origin = "https://www.youtube.com",
      timestampSec = 1_700_000_000L,
    )
    assertNotNull(auth1)
    assertTrue(auth1!!.startsWith("SAPISIDHASH 1700000000_"))
    assertEquals(auth1, auth2)
    assertTrue(InnerTubeFallbackExtractor.hasSignedInSessionCookie(cookies))
    assertFalse(InnerTubeFallbackExtractor.hasSignedInSessionCookie("PREF=f6=80000"))
  }

  @Test
  fun updateManager_parsesVersionJsonAndRedirectTagsSafely() {
    val validJson = """
      {
        "tag_name": "v8.0.0-25",
        "version_name": "8.0.0",
        "apk_url": "https://github.com/ssssshyu53/safaa-youtube/releases/download/v8.0.0-25/app-release.apk",
        "apk_size": 70123456,
        "sha256": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        "notes": "تحديث صفاء 8.0"
      }
    """.trimIndent()
    val info = SafaaUpdateManager.parseVersionJson(validJson)
    assertNotNull(info)
    assertEquals("v8.0.0-25", info!!.tagName)
    assertEquals("8.0.0", info.displayVersion)
    assertEquals(70123456L, info.apkSizeBytes)

    // Untrusted external URL must be rejected
    val evilJson = """
      {
        "tag_name": "v9.0.0-1",
        "apk_url": "https://evil.example.com/app-release.apk"
      }
    """.trimIndent()
    assertNull(SafaaUpdateManager.parseVersionJson(evilJson))

    assertEquals(
      "v8.0.0-23",
      SafaaUpdateManager.extractTagFromLatestRedirectUrl(
        "https://github.com/ssssshyu53/safaa-youtube/releases/tag/v8.0.0-23"
      ),
    )

    assertTrue(SafaaUpdateManager.compareReleaseVersions("v8.0.0-23", "7.0.0", 22) > 0)
    assertTrue(SafaaUpdateManager.compareReleaseVersions("v8.0.0-24", "8.0.0", 23) > 0)
    assertEquals(0, SafaaUpdateManager.compareReleaseVersions("v8.0.0-23", "8.0.0", 23))

    val err = SafaaUpdateState.Error(message = "offline", mandatory = true)
    assertFalse("Check errors default to non-blocking", err.isBlocking)

    val releaseWithNamedApk = """
      {
        "tag_name": "v8.1.0-26",
        "name": "Safaa v8.1.0",
        "assets": [
          {
            "name": "Safaa-debug.apk",
            "size": 124000000,
            "browser_download_url": "https://github.com/ssssshyu53/safaa-youtube/releases/download/v8.1.0-26/Safaa-debug.apk"
          },
          {
            "name": "Safaa.apk",
            "size": 68500000,
            "digest": "sha256:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
            "browser_download_url": "https://github.com/ssssshyu53/safaa-youtube/releases/download/v8.1.0-26/Safaa.apk"
          }
        ]
      }
    """.trimIndent()
    val parsedRel = SafaaUpdateManager.parseReleaseJson(releaseWithNamedApk)
    assertNotNull(parsedRel)
    assertEquals(
      "https://github.com/ssssshyu53/safaa-youtube/releases/download/v8.1.0-26/Safaa.apk",
      parsedRel!!.apkUrl,
    )
    assertEquals(
      "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
      parsedRel.expectedSha256,
    )
  }

  @Test
  fun mdxModelStore_usesRawOnnxSha256AndTwoOfficialMirrors() {
    assertEquals(listOf("UVR_MDXNET_1_9703.onnx"), SafaaModelStores.MDX_NAMES)
    assertEquals(
      listOf("229ad3bb96a037e89d8ed86732d6d3675856e6a07c3e3f02896eac01ec7ee4be"),
      SafaaModelStores.MDX_HASHES,
    )
    assertTrue(SafaaModelStores.MDX_PRIMARY_URL.contains("TRvlvr/model_repo"))
    assertEquals(1, SafaaModelStores.MDX_FALLBACK_URLS.size)
    assertTrue(SafaaModelStores.MDX_FALLBACK_URLS[0].contains("huggingface.co/seanghay/uvr_models"))

    val tempDir = createTempDirectory("mdx_test").toFile()
    try {
      val dummyBytes = byteArrayOf(1, 2, 3, 4, 5)
      val digest = MessageDigest.getInstance("SHA-256").digest(dummyBytes)
        .joinToString("") { "%02x".format(it) }
      File(tempDir, "$digest-UVR_MDXNET_1_9703.onnx").writeBytes(dummyBytes)

      val store = VerifiedModelStore(
        context = null,
        directory = tempDir,
        baseUrl = SafaaModelStores.MDX_PRIMARY_URL,
        names = SafaaModelStores.MDX_NAMES,
        hashes = listOf(digest),
        label = "MDX",
        isGzipped = false,
        fallbackBaseUrls = SafaaModelStores.MDX_FALLBACK_URLS,
      )
      assertFalse(store.isGzipped)
      assertEquals(1, store.fallbackBaseUrls.size)
      assertEquals(VerifiedModelStore.Status.READY, store.status)
      assertTrue(LocalVocalModel.MDX_NET_HQ.name == "MDX_NET_HQ")
    } finally {
      tempDir.deleteRecursively()
    }
  }

  @Test
  fun mdxWienerMask_zerosOutSilenceBiasHumAndPreservesVocalBins() {
    val size = 4 * MdxNetDsp.DIM_F * MdxNetDsp.DIM_T
    val inTensor = FloatArray(size)
    // Simulate neural idle buzz/noise (+/- 3.5f) emitted by ONNX on pure silence
    val outTensor = FloatArray(size) { i -> if (i % 2 == 0) 3.2f else -2.7f }

    // Put real speech energy on bin 61 at frame 10 (Left channel)
    val planeSize = MdxNetDsp.DIM_F * MdxNetDsp.DIM_T
    val vocalOffset = 61 * MdxNetDsp.DIM_T + 10
    inTensor[vocalOffset] = 12.0f
    inTensor[planeSize + vocalOffset] = 4.0f
    outTensor[vocalOffset] = 11.8f
    outTensor[planeSize + vocalOffset] = 3.9f

    // Positional Java args only
    MusiclessAudioProcessor.applyMdxWienerMask(inTensor, outTensor, 2.6f)

    // Any silent input bin (< 0.05) must become exact 0f even when ONNX emitted large bias
    assertEquals(0f, outTensor[0], 0f)
    assertEquals(0f, outTensor[planeSize], 0f)
    assertEquals(0f, outTensor[2 * planeSize + 100], 0f)
    // Strong vocal bin must retain > 95% amplitude with input phase intact
    assertTrue("Expected preserved vocal magnitude", outTensor[vocalOffset] > 11.4f)
    assertTrue("Expected preserved vocal imag magnitude", outTensor[planeSize + vocalOffset] > 3.8f)

    // Verify smooth Wiener curve preserves monotonic suppression strength
    val quietVocal = MusiclessAudioProcessor.computeSeparationMask(1e-5f, 0f, 2.6f)
    assertTrue(quietVocal > 0.95f)
    val balanced = MusiclessAudioProcessor.computeSeparationMask(1.0f, 3.0f, 2.0f)
    val strong = MusiclessAudioProcessor.computeSeparationMask(1.0f, 3.0f, 2.6f)
    val max = MusiclessAudioProcessor.computeSeparationMask(1.0f, 3.0f, 3.2f)
    assertTrue(max < strong && strong < balanced)
  }

  @Test
  fun downloadManager_extractsClenFromVideoplaybackUrlsForParallelChunking() {
    val ytUrl = "https://rr3---sn-ab5s.googlevideo.com/videoplayback?expire=1700000000&clen=48291044&itag=140"
    assertEquals(48_291_044L, SafaaDownloadManager.extractContentLengthFromUrl(ytUrl))
    assertEquals(-1L, SafaaDownloadManager.extractContentLengthFromUrl("https://example.com/no-clen"))
    assertEquals(-1L, SafaaDownloadManager.extractContentLengthFromUrl(null))
  }

  @Test
  fun playbackController_sanitizesRawJvmExceptionsAndMapsHttpErrors() {
    val arrayBugMsg = com.example.player.PlaybackController.sanitizePlaybackErrorMessage(
      httpCode = null,
      rawMessage = "length=522240; index=522240",
    )
    assertFalse(arrayBugMsg.contains("522240"))
    assertTrue(arrayBugMsg.contains("تعذّر"))

    val stackMsg = com.example.player.PlaybackController.sanitizePlaybackErrorMessage(
      httpCode = null,
      rawMessage = "java.lang.ArrayIndexOutOfBoundsException: length=522240; index=522240",
    )
    assertFalse(stackMsg.contains("Exception"))

    val http403 = com.example.player.PlaybackController.sanitizePlaybackErrorMessage(
      httpCode = 403,
      rawMessage = "Response code: 403",
    )
    assertTrue(http403.contains("إعادة المحاولة"))
  }
}
