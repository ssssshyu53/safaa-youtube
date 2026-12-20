package com.example.data

import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

enum class SponsorCategory(
  val apiKey: String,
  val arabicLabel: String,
  val colorHex: Long,
) {
  SPONSOR("sponsor", "إعلان راعي", 0xFF00E5A3),
  SELF_PROMO("selfpromo", "ترويج ذاتي", 0xFFFFB547),
  INTERACTION("interaction", "تذكير تفاعل", 0xFFA78BFA);

  companion object {
    fun fromApiKey(key: String): SponsorCategory? =
      entries.firstOrNull { it.apiKey.equals(key, ignoreCase = true) }
  }
}

data class SponsorSegment(
  val uuid: String,
  val category: SponsorCategory,
  val startMs: Long,
  val endMs: Long,
) {
  val durationMs: Long
    get() = (endMs - startMs).coerceAtLeast(0L)
}

@Serializable
private data class SponsorBlockVideoEntry(
  val videoID: String = "",
  val segments: List<SponsorBlockRawSegment> = emptyList(),
)

@Serializable
private data class SponsorBlockRawSegment(
  val segment: List<Double> = emptyList(),
  val UUID: String = "",
  val category: String = "",
  val actionType: String = "skip",
)

/**
 * Privacy-preserving SponsorBlock client using k-anonymity SHA-256 4-char prefix lookups:
 * `GET https://sponsor.ajay.app/api/skipSegments/{sha256Prefix}?categories=[...]`
 */
class SponsorBlockManager(
  private val client: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(10, TimeUnit.SECONDS)
    .build(),
) {

  suspend fun fetchSegments(
    videoId: String,
    enabledCategories: Set<SponsorCategory>,
  ): List<SponsorSegment> = withContext(Dispatchers.IO) {
    if (videoId.isBlank() || enabledCategories.isEmpty()) return@withContext emptyList()
    val prefix = computeSha256Prefix(videoId)
    val categoriesJson = enabledCategories.joinToString(
      prefix = "[",
      postfix = "]",
      separator = ",",
    ) { "\"${it.apiKey}\"" }
    val encodedCategories = URLEncoder.encode(categoriesJson, "UTF-8")
    val url = "$BASE_URL/$prefix?categories=$encodedCategories"

    runCatching {
      val req = Request.Builder()
        .url(url)
        .header("User-Agent", "SafaaAndroid/1.0")
        .get()
        .build()

      client.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) {
          // 404 simply means no SponsorBlock segments exist for this video hash prefix
          return@use emptyList()
        }
        val body = resp.body?.string().orEmpty()
        parseSkipSegmentsJson(body, videoId, enabledCategories)
      }
    }.getOrDefault(emptyList())
  }

  companion object {
    const val BASE_URL = "https://sponsor.ajay.app/api/skipSegments"
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Computes lowercase SHA-256 hex digest of [videoId] and returns the first [prefixLength] chars
     * (default 4 chars per SponsorBlock privacy API spec).
     */
    fun computeSha256Prefix(videoId: String, prefixLength: Int = 4): String {
      require(prefixLength in 4..64) { "SponsorBlock hash prefix length must be in 4..64" }
      val digest = MessageDigest.getInstance("SHA-256")
        .digest(videoId.toByteArray(Charsets.UTF_8))
      val hex = digest.joinToString("") { "%02x".format(it) }
      return hex.substring(0, prefixLength)
    }

    /**
     * Parses SponsorBlock hash-prefix JSON array response, filtering strictly to [targetVideoId],
     * [enabledCategories], and valid skip segments sorted chronologically by [SponsorSegment.startMs].
     */
    fun parseSkipSegmentsJson(
      rawJson: String,
      targetVideoId: String,
      enabledCategories: Set<SponsorCategory> = SponsorCategory.entries.toSet(),
    ): List<SponsorSegment> {
      if (rawJson.isBlank()) return emptyList()
      val entries = runCatching {
        json.decodeFromString<List<SponsorBlockVideoEntry>>(rawJson)
      }.getOrNull() ?: return emptyList()

      val matchedVideo = entries.firstOrNull { it.videoID == targetVideoId } ?: return emptyList()
      return matchedVideo.segments
        .asSequence()
        .filter { it.actionType.equals("skip", ignoreCase = true) || it.actionType.isBlank() }
        .mapNotNull { raw ->
          if (raw.segment.size < 2) return@mapNotNull null
          val category = SponsorCategory.fromApiKey(raw.category) ?: return@mapNotNull null
          if (category !in enabledCategories) return@mapNotNull null
          val startMs = (raw.segment[0] * 1000.0).toLong().coerceAtLeast(0L)
          val endMs = (raw.segment[1] * 1000.0).toLong()
          if (endMs <= startMs) return@mapNotNull null
          SponsorSegment(
            uuid = raw.UUID.ifBlank { "${category.apiKey}_${startMs}_$endMs" },
            category = category,
            startMs = startMs,
            endMs = endMs,
          )
        }
        .sortedBy { it.startMs }
        .toList()
    }
  }
}
