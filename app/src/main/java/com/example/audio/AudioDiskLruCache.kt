package com.example.audio

import java.io.File
import java.security.MessageDigest

/**
 * Thread-safe Disk LRU Cache for processed MDX-Net stereo 16-bit PCM chunks.
 * Defaults to a strict 200 MB ceiling, evicting least-recently-used chunk files automatically
 * so backward seeks and replays are instantaneous without re-running ONNX inference.
 */
class AudioDiskLruCache(
  private val cacheDir: File,
  private val maxBytes: Long = DEFAULT_MAX_BYTES,
) {
  private val lock = Any()

  init {
    if (!cacheDir.exists()) {
      cacheDir.mkdirs()
    }
  }

  fun keyFor(videoId: String, quality: SeparationQuality, chunkIndex: Int): String {
    val raw = "${videoId}_${quality.id}_$chunkIndex"
    val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }.take(24) + "_c$chunkIndex.pcm"
  }

  fun get(key: String): ByteArray? = synchronized(lock) {
    val file = File(cacheDir, key)
    if (!file.exists() || !file.isFile) return null
    // Touch lastModified to maintain true LRU ordering
    file.setLastModified(System.currentTimeMillis())
    runCatching { file.readBytes() }.getOrNull()
  }

  fun contains(key: String): Boolean = synchronized(lock) {
    File(cacheDir, key).exists()
  }

  fun put(key: String, bytes: ByteArray) = synchronized(lock) {
    if (!cacheDir.exists()) cacheDir.mkdirs()
    val tmp = File(cacheDir, "$key.tmp")
    val target = File(cacheDir, key)
    runCatching {
      tmp.writeBytes(bytes)
      if (target.exists()) target.delete()
      tmp.renameTo(target)
      target.setLastModified(System.currentTimeMillis())
      evictIfNeeded()
    }.onFailure {
      tmp.delete()
    }
  }

  fun totalSizeBytes(): Long = synchronized(lock) {
    cacheDir.listFiles()
      ?.filter { it.isFile && !it.name.endsWith(".tmp") }
      ?.sumOf { it.length() }
      ?: 0L
  }

  fun clear(): Long = synchronized(lock) {
    var freed = 0L
    cacheDir.listFiles()?.forEach { file ->
      if (file.isFile) {
        freed += file.length()
        file.delete()
      }
    }
    freed
  }

  private fun evictIfNeeded() {
    val files = cacheDir.listFiles()
      ?.filter { it.isFile && !it.name.endsWith(".tmp") }
      ?.sortedBy { it.lastModified() }
      ?: return

    var currentSize = files.sumOf { it.length() }
    for (file in files) {
      if (currentSize <= maxBytes) break
      val len = file.length()
      if (file.delete()) {
        currentSize -= len
      }
    }
  }

  companion object {
    const val DEFAULT_MAX_BYTES: Long = 200L * 1024L * 1024L // 200 MB
  }
}
