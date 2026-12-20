package com.example.data

import com.example.BuildConfig
import java.nio.charset.StandardCharsets

/**
 * Obfuscated backend configuration holder (XOR + Base64) hardened against R8/ProGuard renaming.
 *
 * Security model:
 * - No Hugging Face, Telegram, or Kaggle credentials ever exist inside the APK.
 * - The public Cloudflare Worker endpoint is stored XOR + Base64 obfuscated.
 * - The API access key (`SAFAA_API_KEY`) is injected at build time via `BuildConfig`
 *   (AI Studio Secrets Panel / CI secrets) and can optionally be overridden at runtime via the
 *   hidden 7-tap Developer Options dialog in Settings — never hardcoded as a literal in source.
 */
object SafaaSecureConfig {

  private const val PLACEHOLDER_API_KEY = "YOUR_SAFAA_API_KEY_HERE"

  // Repeating XOR mask kept under ProGuard rules
  private val XOR_MASK = byteArrayOf(0x5A, 0x3C, 0x6F)

  // XOR + Base64 obfuscated default Cloudflare Worker HTTPS endpoint
  private const val OBFUSCATED_WORKER_BASE_URL =
    "MkgbKk9VdRMcO1oOOxEOKlVBOE4GPVQbKlUXP1AcOExBLVMdMVkdKRILP0o="

  private const val B64_ALPHABET =
    "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

  private val B64_DECODE_TABLE: IntArray = IntArray(128) { -1 }.apply {
    for (i in B64_ALPHABET.indices) {
      this[B64_ALPHABET[i].code] = i
    }
  }

  /** Returns the decoded default Cloudflare Worker HTTPS base URL. */
  fun defaultWorkerBaseUrl(): String {
    val decoded = runCatching { decodeXorBase64(OBFUSCATED_WORKER_BASE_URL) }.getOrNull().orEmpty().trim()
    val validDecoded = CloudVocalRepository.normalizeValidHttpsBaseUrl(decoded)
    if (validDecoded != null) return validDecoded
    return CloudVocalRepository.normalizeValidHttpsBaseUrl(BuildConfig.SAFAA_API_URL)
      ?: "https://safaa-api.brightpixelsbp.workers.dev"
  }

  /**
   * Returns the build-time injected `SAFAA_API_KEY` from `BuildConfig` (configured via Secrets Panel / CI),
   * treating empty or template placeholder values as unset.
   */
  fun defaultApiKey(): String {
    val raw = BuildConfig.SAFAA_API_KEY.trim()
    return if (raw.equals(PLACEHOLDER_API_KEY, ignoreCase = true)) "" else raw
  }

  fun resolveWorkerBaseUrl(developerOverride: String?): String {
    val cleanOverride = developerOverride?.trim().orEmpty()
    if (cleanOverride.isNotBlank()) {
      CloudVocalRepository.normalizeValidHttpsBaseUrl(cleanOverride)?.let { return it }
    }
    return defaultWorkerBaseUrl()
  }

  fun resolveApiKey(developerOverride: String?): String {
    val cleanOverride = developerOverride?.trim().orEmpty()
    if (cleanOverride.isNotBlank()) return cleanOverride
    return defaultApiKey()
  }

  /** Encodes [plainText] using multi-byte XOR followed by pure-Kotlin Base64 (JVM + Android safe). */
  fun encodeXorBase64(plainText: String, mask: ByteArray = XOR_MASK): String {
    val rawBytes = plainText.toByteArray(StandardCharsets.UTF_8)
    val xored = ByteArray(rawBytes.size) { index ->
      (rawBytes[index].toInt() xor mask[index % mask.size].toInt()).toByte()
    }
    return base64Encode(xored)
  }

  /** Decodes a Base64 + XOR obfuscated payload back to UTF-8 text. */
  fun decodeXorBase64(encoded: String, mask: ByteArray = XOR_MASK): String {
    val xored = base64Decode(encoded)
    val restored = ByteArray(xored.size) { index ->
      (xored[index].toInt() xor mask[index % mask.size].toInt()).toByte()
    }
    return String(restored, StandardCharsets.UTF_8)
  }

  private fun base64Encode(input: ByteArray): String {
    if (input.isEmpty()) return ""
    val sb = StringBuilder(((input.size + 2) / 3) * 4)
    var i = 0
    while (i < input.size) {
      val b0 = input[i].toInt() and 0xFF
      val hasB1 = i + 1 < input.size
      val hasB2 = i + 2 < input.size
      val b1 = if (hasB1) input[i + 1].toInt() and 0xFF else 0
      val b2 = if (hasB2) input[i + 2].toInt() and 0xFF else 0

      sb.append(B64_ALPHABET[(b0 shr 2) and 0x3F])
      sb.append(B64_ALPHABET[((b0 and 0x03) shl 4) or ((b1 shr 4) and 0x0F)])
      sb.append(if (hasB1) B64_ALPHABET[((b1 and 0x0F) shl 2) or ((b2 shr 6) and 0x03)] else '=')
      sb.append(if (hasB2) B64_ALPHABET[b2 and 0x3F] else '=')
      i += 3
    }
    return sb.toString()
  }

  private fun base64Decode(input: String): ByteArray {
    val cleaned = input.filter { !it.isWhitespace() }
    if (cleaned.isEmpty()) return ByteArray(0)
    val out = ArrayList<Byte>((cleaned.length * 3) / 4)
    var i = 0
    while (i + 3 < cleaned.length) {
      val c0 = decodeChar(cleaned[i])
      val c1 = decodeChar(cleaned[i + 1])
      val ch2 = cleaned[i + 2]
      val ch3 = cleaned[i + 3]
      val c2 = if (ch2 == '=') 0 else decodeChar(ch2)
      val c3 = if (ch3 == '=') 0 else decodeChar(ch3)

      out.add(((c0 shl 2) or (c1 shr 4)).toByte())
      if (ch2 != '=') {
        out.add((((c1 and 0x0F) shl 4) or (c2 shr 2)).toByte())
      }
      if (ch3 != '=') {
        out.add((((c2 and 0x03) shl 6) or c3).toByte())
      }
      i += 4
    }
    return out.toByteArray()
  }

  private fun decodeChar(ch: Char): Int {
    val code = ch.code
    require(code in 0..127 && B64_DECODE_TABLE[code] >= 0) {
      "Invalid Base64 character: $ch"
    }
    return B64_DECODE_TABLE[code]
  }
}
