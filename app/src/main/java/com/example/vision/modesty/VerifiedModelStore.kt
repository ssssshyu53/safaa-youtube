package com.example.vision.modesty

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ModelStoreState(
  val status: VerifiedModelStore.Status = VerifiedModelStore.Status.NOT_DOWNLOADED,
  val progressPercent: Int = 0,
  val error: String? = null,
)

/**
 * Verified, resumable ONNX model store stored inside `noBackupFilesDir` (following Sawn's
 * `MusiclessModels` architecture). Supports optional asset pre-seeding (e.g. `genderage.onnx`)
 * and strict SHA-256 verification before atomic publish.
 */
class VerifiedModelStore(
  private val context: Context?,
  private val directory: File,
  private val baseUrl: String,
  private val names: List<String>,
  private val hashes: List<String>,
  private val label: String,
  private val seedAssets: Map<String, String> = emptyMap(),
  internal val isGzipped: Boolean = true,
  internal val fallbackBaseUrls: List<String> = emptyList(),
) {
  enum class Status {
    NOT_DOWNLOADED,
    DOWNLOADING,
    READY,
    FAILED,
  }

  fun interface Listener {
    fun changed()
  }

  private val listeners = CopyOnWriteArrayList<Listener>()
  private val mainHandler = runCatching { Handler(Looper.getMainLooper()) }.getOrNull()
  private val lock = Object()

  @Volatile
  var status: Status = Status.NOT_DOWNLOADED
    private set

  @Volatile
  var progress: Int = 0
    private set

  @Volatile
  var error: String? = null
    private set

  private var running: Boolean = false

  private val _stateFlow = MutableStateFlow(ModelStoreState())
  val stateFlow: StateFlow<ModelStoreState> = _stateFlow.asStateFlow()

  val isReady: Boolean
    get() = status == Status.READY

  init {
    require(names.size == hashes.size) { "Model names and hashes count mismatch" }
    seedFromBundledAssetsIfNeeded()
    val allPresent = names.indices.all { modelFile(it).isFile }
    if (allPresent) {
      status = Status.READY
      progress = 100
      _stateFlow.value = ModelStoreState(status = Status.READY, progressPercent = 100, error = null)
    }
  }

  fun addListener(listener: Listener) {
    listeners.addIfAbsent(listener)
  }

  fun removeListener(listener: Listener) {
    listeners.remove(listener)
  }

  fun start() {
    synchronized(lock) {
      if (running || status == Status.READY) return
      if (seedFromBundledAssetsIfNeeded() && names.indices.all { modelFile(it).isFile }) {
        progress = 100
        error = null
        publishLocked(Status.READY)
        return
      }
      if (baseUrl.isBlank()) {
        error = "$label غير مهيأ للتحميل في هذا الإصدار"
        publishLocked(Status.FAILED)
        return
      }
      running = true
      error = null
      progress = 0
      publishLocked(Status.DOWNLOADING)
    }
    DOWNLOAD_EXECUTOR.execute { downloadInternal() }
  }

  fun retry() {
    synchronized(lock) {
      if (running) return
      error = null
      if (status == Status.FAILED) {
        status = Status.NOT_DOWNLOADED
        _stateFlow.value = ModelStoreState(status = Status.NOT_DOWNLOADED, progressPercent = 0, error = null)
      }
    }
    start()
  }

  @Throws(IOException::class, InterruptedException::class)
  fun awaitReady() {
    start()
    synchronized(lock) {
      while (status == Status.DOWNLOADING) {
        lock.wait()
      }
      if (status != Status.READY) {
        throw IOException(error ?: "تعذّر تجهيز نماذج $label")
      }
    }
  }

  fun path(index: Int): String = modelFile(index).absolutePath

  fun pathByName(name: String): String {
    val idx = names.indexOf(name)
    require(idx >= 0) { "Unknown model name: $name" }
    return path(idx)
  }

  fun totalDiskBytes(): Long = synchronized(lock) {
    if (!directory.exists()) return 0L
    directory.listFiles()?.sumOf { it.length() } ?: 0L
  }

  fun deleteAllModels(): Long = synchronized(lock) {
    val freed = totalDiskBytes()
    directory.listFiles()?.forEach { runCatching { it.delete() } }
    progress = 0
    error = null
    publishLocked(Status.NOT_DOWNLOADED)
    freed
  }

  internal fun downloadInternal() {
    try {
      if (baseUrl.isBlank()) throw IOException("$label غير مهيأ للتحميل")
      if (!directory.isDirectory && !directory.mkdirs()) {
        throw IOException("تعذّر إنشاء مجلد النماذج")
      }
      seedFromBundledAssetsIfNeeded()
      for (i in names.indices) {
        if (!modelFile(i).isFile) {
          fetchSingle(i)
        }
      }
      synchronized(lock) {
        progress = 100
        error = null
        publishLocked(Status.READY)
      }
    } catch (failure: Exception) {
      synchronized(lock) {
        error = "$label: ${failure.message ?: "فشل التحميل"}"
        publishLocked(Status.FAILED)
      }
    } finally {
      synchronized(lock) {
        running = false
        lock.notifyAll()
      }
    }
  }

  private fun seedFromBundledAssetsIfNeeded(): Boolean {
    val appCtx = context?.applicationContext ?: return false
    if (seedAssets.isEmpty()) return false
    var seededAny = false
    for (i in names.indices) {
      val target = modelFile(i)
      if (target.isFile) continue
      val assetPath = seedAssets[names[i]] ?: continue
      if (!directory.isDirectory && !directory.mkdirs()) continue
      val temp = File(directory, "${names[i]}.seed")
      val ok = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        appCtx.assets.open(assetPath).use { input ->
          FileOutputStream(temp).use { output ->
            val buf = ByteArray(65536)
            while (true) {
              val read = input.read(buf)
              if (read == -1) break
              digest.update(buf, 0, read)
              output.write(buf, 0, read)
            }
            output.fd.sync()
          }
        }
        val hex = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xFF) }
        if (hex == hashes[i] && temp.renameTo(target)) {
          seededAny = true
          true
        } else {
          false
        }
      }.getOrDefault(false)
      if (!ok) {
        runCatching { temp.delete() }
      }
    }
    return seededAny
  }

  private fun fetchSingle(index: Int) {
    val mirrors = (listOf(baseUrl) + fallbackBaseUrls)
      .map { it.trimEnd('/') }
      .filter { it.isNotBlank() }
      .distinct()
    var lastError: Exception? = null
    for ((mirrorIdx, mirrorUrl) in mirrors.withIndex()) {
      try {
        fetchSingleFromMirror(index, mirrorUrl)
        return
      } catch (err: Exception) {
        lastError = err
        if (mirrorIdx < mirrors.lastIndex) {
          File(directory, "${names[index]}.part").delete()
        }
      }
    }
    throw lastError ?: IOException("تعذّر تحميل ${names[index]}")
  }

  private fun fetchSingleFromMirror(index: Int, mirrorBaseUrl: String) {
    val name = names[index]
    val partial = File(directory, "$name.part")
    var offset = if (partial.isFile) partial.length() else 0L
    val suffix = if (isGzipped) "$name.gz" else name
    val url = "$mirrorBaseUrl/$suffix"

    val connection = openWithRedirects(url, offset)
    try {
      val code = connection.responseCode
      if (code == 416 && offset > 0L) {
        // Complete bytes were already written before an interrupted exit.
      } else {
        if (code != 200 && code != 206) {
          throw IOException("HTTP $code أثناء تحميل $name")
        }
        val contentRange = connection.getHeaderField("Content-Range")
        if (code == 206 && (contentRange == null || !contentRange.startsWith("bytes $offset-"))) {
          throw IOException("استجابة استئناف غير صالحة ($contentRange)")
        }
        val append = code == 206 && offset > 0L
        if (!append) offset = 0L
        val length = connection.contentLengthLong
        val total = if (length < 0L) -1L else length + offset
        connection.inputStream.use { input ->
          FileOutputStream(partial, append).use { output ->
            val buffer = ByteArray(65536)
            while (true) {
              val count = input.read(buffer)
              if (count == -1) break
              offset += count
              if (offset > MAX_DOWNLOAD_BYTES) {
                throw IOException("حجم النموذج يتجاوز الحد الآمن")
              }
              output.write(buffer, 0, count)
              val computed = if (total > 0L) {
                ((index * 100L + offset * 100L / total) / names.size).toInt().coerceIn(0, 99)
              } else {
                ((index * 100) / names.size).coerceIn(0, 99)
              }
              synchronized(lock) {
                if (computed != progress) {
                  progress = computed
                  publishLocked(Status.DOWNLOADING)
                }
              }
            }
            output.fd.sync()
          }
        }
      }
    } finally {
      connection.disconnect()
    }

    val unpacked = File(directory, "$name.unpack")
    try {
      val digest = MessageDigest.getInstance("SHA-256")
      if (isGzipped) {
        GZIPInputStream(FileInputStream(partial)).use { gzipIn ->
          FileOutputStream(unpacked).use { output ->
            val buffer = ByteArray(65536)
            var size = 0L
            while (true) {
              val count = gzipIn.read(buffer)
              if (count == -1) break
              size += count
              if (size > MAX_DOWNLOAD_BYTES) {
                throw IOException("حجم الملف بعد فك الضغط كبير جداً")
              }
              digest.update(buffer, 0, count)
              output.write(buffer, 0, count)
            }
            output.fd.sync()
          }
        }
      } else {
        FileInputStream(partial).use { rawIn ->
          val buffer = ByteArray(65536)
          while (true) {
            val count = rawIn.read(buffer)
            if (count == -1) break
            digest.update(buffer, 0, count)
          }
        }
      }
      val actualHash = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xFF) }
      if (actualHash != hashes[index]) {
        throw IOException("فشل التحقق من سلامة الملف ($name)")
      }
      val target = modelFile(index)
      if (target.exists()) target.delete()
      val readySource = if (isGzipped) unpacked else partial
      if (!readySource.renameTo(target)) {
        throw IOException("تعذّر حفظ النموذج ($name)")
      }
      partial.delete()
    } catch (failure: Exception) {
      partial.delete()
      throw failure
    } finally {
      unpacked.delete()
    }
  }

  private fun openWithRedirects(initialUrl: String, offset: Long): HttpURLConnection {
    var currentUrl = initialUrl
    for (hop in 0 until 6) {
      val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = 20_000
        readTimeout = 30_000
        setRequestProperty("Accept-Encoding", "identity")
        if (offset > 0L) {
          setRequestProperty("Range", "bytes=$offset-")
        }
      }
      val code = conn.responseCode
      if (code in setOf(301, 302, 303, 307, 308)) {
        val location = conn.getHeaderField("Location")
        conn.disconnect()
        if (location.isNullOrBlank()) throw IOException("تحويل فارغ من الخادم")
        currentUrl = URL(URL(currentUrl), location).toString()
        continue
      }
      return conn
    }
    throw IOException("تحويلات HTTP متكررة أثناء تحميل النماذج")
  }

  private fun modelFile(index: Int): File = File(directory, "${hashes[index]}-${names[index]}")

  private fun publishLocked(nextStatus: Status) {
    status = nextStatus
    _stateFlow.value = ModelStoreState(
      status = nextStatus,
      progressPercent = if (nextStatus == Status.READY) 100 else progress,
      error = error,
    )
    lock.notifyAll()
    for (listener in listeners) {
      if (mainHandler != null) {
        mainHandler.post {
          if (listeners.contains(listener)) {
            listener.changed()
          }
        }
      } else {
        listener.changed()
      }
    }
  }

  companion object {
    private const val MAX_DOWNLOAD_BYTES = 120_000_000L
    private val DOWNLOAD_EXECUTOR = Executors.newSingleThreadExecutor { r ->
      Thread(r, "Safaa-ModelDownload")
    }
  }
}

object SafaaModelStores {
  const val MODEL_BASE_URL =
    "https://github.com/yshalsager/newtube-musicless/releases/download/musicless-models-v1"

  internal const val MDX_PRIMARY_URL =
    "https://github.com/TRvlvr/model_repo/releases/download/all_public_uvr_models"
  internal val MDX_FALLBACK_URLS = listOf(
    "https://huggingface.co/seanghay/uvr_models/resolve/main",
  )

  private val MUSICLESS_NAMES = listOf("vocals.onnx", "accompaniment.onnx")
  private val MUSICLESS_HASHES = listOf(
    "f6fce89a06c9a98846e1b38e45dcd79ade2c256c3ce11119b33474da726be552",
    "5e3f3048bf2936658a9ab3a9742b2e24765a06cc6c6c7de638aa93ea86330a45",
  )

  internal val MDX_NAMES = listOf("UVR_MDXNET_1_9703.onnx")
  internal val MDX_HASHES = listOf(
    "229ad3bb96a037e89d8ed86732d6d3675856e6a07c3e3f02896eac01ec7ee4be",
  )

  private val MODESTY_NAMES = listOf(
    "yunet.onnx",
    "genderage.onnx",
    "yolo11n-seg.onnx",
    "nsfw_mnv2_140_int8.onnx",
  )
  private val MODESTY_HASHES = listOf(
    "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4",
    "4fde69b1c810857b88c64a335084f1c3fe8f01246c9a191b48c7bb756d6652fb",
    "8689867958005c6e8a0362524f1bcfb8029f0e5e5b16ef83d37e66eea4513b68",
    "6070dd6da875025b4c8df960a3a46dff583fb2bf8a499e214f98a8984674bba9",
  )

  @Volatile
  private var musiclessInstance: VerifiedModelStore? = null

  @Volatile
  private var mdxNetInstance: VerifiedModelStore? = null

  @Volatile
  private var modestyInstance: VerifiedModelStore? = null

  @JvmStatic
  fun mdxNet(context: Context): VerifiedModelStore {
    return mdxNetInstance ?: synchronized(this) {
      mdxNetInstance ?: VerifiedModelStore(
        context = context.applicationContext,
        directory = File(context.applicationContext.noBackupFilesDir, "mdxnet"),
        baseUrl = MDX_PRIMARY_URL,
        names = MDX_NAMES,
        hashes = MDX_HASHES,
        label = "ملف عزل الموسيقى الاحترافي",
        isGzipped = false,
        fallbackBaseUrls = MDX_FALLBACK_URLS,
      ).also { mdxNetInstance = it }
    }
  }

  @JvmStatic
  fun musicless(context: Context): VerifiedModelStore {
    return musiclessInstance ?: synchronized(this) {
      musiclessInstance ?: VerifiedModelStore(
        context = context.applicationContext,
        directory = File(context.applicationContext.noBackupFilesDir, "musicless"),
        baseUrl = MODEL_BASE_URL,
        names = MUSICLESS_NAMES,
        hashes = MUSICLESS_HASHES,
        label = "نماذج عزل الموسيقى",
      ).also { musiclessInstance = it }
    }
  }

  @JvmStatic
  fun modesty(context: Context): VerifiedModelStore {
    return modestyInstance ?: synchronized(this) {
      modestyInstance ?: VerifiedModelStore(
        context = context.applicationContext,
        directory = File(context.applicationContext.noBackupFilesDir, "modesty"),
        baseUrl = MODEL_BASE_URL,
        names = MODESTY_NAMES,
        hashes = MODESTY_HASHES,
        label = "ملفات الحجب البصري",
        seedAssets = mapOf(
          "yunet.onnx" to "yunet.onnx",
          "genderage.onnx" to "genderage.onnx",
        ),
      ).also { modestyInstance = it }
    }
  }
}
