package com.example.web

/**
 * Clean mobile browser User-Agent profiles with Android WebView markers (`; wv`, `Version/4.0`)
 * completely absent to prevent Google Sign-In `403 disallowed_useragent` errors.
 */
enum class WebViewUserAgentMode(
  val id: String,
  val userAgentString: String,
  val arabicShortLabel: String,
) {
  CHROME_MOBILE(
    id = "chrome_mobile",
    userAgentString =
      "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.200 Mobile Safari/537.36",
    arabicShortLabel = "Chrome Mobile",
  ),
  FIREFOX_ANDROID(
    id = "firefox_android",
    userAgentString =
      "Mozilla/5.0 (Android 14; Mobile; rv:133.0) Gecko/133.0 Firefox/133.0",
    arabicShortLabel = "Firefox Android",
  );

  fun toggled(): WebViewUserAgentMode =
    if (this == CHROME_MOBILE) FIREFOX_ANDROID else CHROME_MOBILE

  companion object {
    fun fromId(id: String?): WebViewUserAgentMode =
      entries.firstOrNull { it.id == id } ?: CHROME_MOBILE

    /** Strips Android WebView identifiers (`; wv`, `Version/x.y`) from any raw User-Agent string. */
    fun sanitizeWebViewMarkers(rawUserAgent: String): String {
      return rawUserAgent
        .replace(Regex(";\\s*wv\\b", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s*Version/\\d+(?:\\.\\d+)*", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s{2,}"), " ")
        .trim()
    }
  }
}
