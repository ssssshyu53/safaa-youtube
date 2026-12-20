package com.example.vision.modesty

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import android.util.LruCache
import androidx.annotation.WorkerThread
import com.example.data.VisualShieldCoverStyle
import com.example.data.VisualShieldMode
import com.example.data.VisualShieldStrictness
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Surgical on-device still-image censor powered by Sawn's ensemble (`YuNet` + `GenderVoter(0.90)` +
 * `YOLO11n-seg` + `NsfwDetector`). Pixelates ONLY women's bodies/outlines/faces (or the full
 * frame on NSFW/timeout) while keeping men and safe backgrounds crystal clear.
 */
object SafaaThumbnailsCensor {
  private const val GRID = CensorRenderer.MASK_W
  private const val TIMEOUT_MS = 750L
  private const val CACHE_SIZE = 256

  private val coverCache = LruCache<String, Cover>(CACHE_SIZE)

  private val worker = ThreadPoolExecutor(
    1,
    1,
    0L,
    TimeUnit.MILLISECONDS,
    ArrayBlockingQueue(4),
  ) { task ->
    Thread(task, "Safaa-ModestyPictures").apply { priority = Thread.NORM_PRIORITY - 1 }
  }

  @Volatile private var faces: YuNet? = null
  @Volatile private var gender: GenderVoter? = null
  @Volatile private var people: PersonDetector? = null
  @Volatile private var indecent: NsfwDetector? = null
  @Volatile private var nudeNet: NudeNetFrameDetector? = null

  fun clearCache() {
    synchronized(coverCache) {
      coverCache.evictAll()
    }
  }

  data class Policy(
    val who: Int,
    val style: Int,
    val nsfw: Boolean,
    val nsfwStrictness: Int,
    val ready: Boolean,
    val strictnessLevel: VisualShieldStrictness = VisualShieldStrictness.STRICT,
  ) {
    val enabled: Boolean get() = who != 0 || nsfw
    val signature: String
      get() = if (enabled) "sawn:$who:$style:$nsfw:$nsfwStrictness:${strictnessLevel.id}:$ready" else "off"
  }

  data class Cover(
    val boxes: FloatArray,
    val mask: ByteArray? = null,
  ) {
    val needed: Boolean
      get() = boxes === FaceTimeline.ALL || boxes.isNotEmpty() || mask != null
  }

  fun policyFor(
    context: Context,
    mode: VisualShieldMode,
    coverStyle: VisualShieldCoverStyle,
    strictness: VisualShieldStrictness,
    nsfwEnabled: Boolean,
  ): Policy {
    val who = when (mode) {
      VisualShieldMode.WOMEN_ONLY -> FaceTimeline.WOMEN
      VisualShieldMode.ALL_FACES -> FaceTimeline.EVERYONE
      VisualShieldMode.MANUAL_ONLY -> 0
    }
    val style = when (coverStyle) {
      VisualShieldCoverStyle.OUTLINE -> FaceTimeline.OUTLINE
      VisualShieldCoverStyle.BODY -> FaceTimeline.BODY
      VisualShieldCoverStyle.FACE -> FaceTimeline.FACE
      VisualShieldCoverStyle.FRAME -> FaceTimeline.FRAME
    }
    val nsfw = nsfwEnabled && mode != VisualShieldMode.MANUAL_ONLY
    val ready = (who != 0 || nsfw) && SafaaModelStores.modesty(context).isReady
    return Policy(
      who = who,
      style = style,
      nsfw = nsfw,
      nsfwStrictness = SafaaModestyManager.mapNsfwStrictness(strictness),
      ready = ready,
      strictnessLevel = strictness,
    )
  }

  /** Evaluates a still bitmap without modifying pixels (used by WebView batch scanner). */
  @WorkerThread
  fun shouldBlockStill(
    context: Context,
    bitmap: Bitmap,
    mode: VisualShieldMode,
    coverStyle: VisualShieldCoverStyle,
    strictness: VisualShieldStrictness,
    nsfwEnabled: Boolean,
  ): Boolean {
    val policy = policyFor(context, mode, coverStyle, strictness, nsfwEnabled)
    if (!policy.enabled || !policy.ready) return false
    val readable = ensureReadableArgb8888(bitmap)
    val frame = Pixels(readable)
    val cover = decide(policy) { analyzeWithinBudget(context.applicationContext, policy, frame) }
    return cover.needed
  }

  /** Returns a surgically pixelated copy of [bitmap] according to [policy], caching decisions when [cacheKey] is provided. */
  @JvmOverloads
  @WorkerThread
  fun cover(
    context: Context,
    bitmap: Bitmap,
    policy: Policy,
    cacheKey: String? = null,
  ): Bitmap {
    if (!policy.enabled) return bitmap
    val readable = ensureReadableArgb8888(bitmap)
    val frame = Pixels(readable)
    val fullKey = if (!cacheKey.isNullOrBlank() && policy.ready) "${policy.signature}|$cacheKey" else null
    val cached = fullKey?.let { synchronized(coverCache) { coverCache.get(it) } }
    val cover = cached ?: decide(policy) { analyzeWithinBudget(context.applicationContext, policy, frame) }.also { result ->
      // Cache only definitive results when the models are ready (never cache loading/timeout fallbacks permanently).
      if (fullKey != null && policy.ready && result.boxes !== FaceTimeline.ALL) {
        synchronized(coverCache) { coverCache.put(fullKey, result) }
      }
    }
    if (!cover.needed) return readable
    val pixels = if (policy.ready && cover.boxes === FaceTimeline.ALL) frame.pixels.clone() else frame.pixels
    return mosaic(readable, pixels, cover)
  }

  private fun ensureReadableArgb8888(bitmap: Bitmap): Bitmap {
    return if (Build.VERSION.SDK_INT >= 26 && bitmap.config == Bitmap.Config.HARDWARE) {
      checkNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false))
    } else if (bitmap.config != Bitmap.Config.ARGB_8888) {
      bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap
    } else {
      bitmap
    }
  }

  internal fun decide(policy: Policy, analyze: () -> Cover): Cover {
    if (!policy.enabled) return Cover(FaceTimeline.NONE)
    if (!policy.ready) return Cover(FaceTimeline.ALL)
    return try {
      analyze()
    } catch (_: TimeoutException) {
      Cover(FaceTimeline.ALL)
    } catch (_: RejectedExecutionException) {
      Cover(FaceTimeline.ALL)
    } catch (e: ExecutionException) {
      Log.w("Modesty", "Picture check failed; covering full picture", e.cause)
      Cover(FaceTimeline.ALL)
    }
  }

  private fun analyzeWithinBudget(context: Context, policy: Policy, frame: Frame): Cover {
    val task = FutureTask {
      analyze(context, policy, frame)
    }
    worker.execute(task)
    return try {
      task.get(TIMEOUT_MS, TimeUnit.MILLISECONDS)
    } finally {
      task.cancel(false)
      worker.remove(task)
    }
  }

  private fun analyze(context: Context, policy: Policy, frame: Frame): Cover {
    val timeline = FaceTimeline.forStill(policy.who, policy.style, policy.nsfw)
    val boxes = if (timeline.wantsFaces()) {
      (faces ?: YuNet(context).also { faces = it }).detect(frame, YuNet.ENSEMBLE_SCORE)
    } else {
      FaceTimeline.NONE
    }
    val persons = if (timeline.wantsPeople()) {
      (people ?: PersonDetector(context).also { people = it }).detect(frame)
    } else {
      emptyList()
    }
    var flagged = timeline.wantsNsfw() &&
      (indecent ?: NsfwDetector(context).also { indecent = it }).fires(frame, policy.nsfwStrictness)
    val nnDetector = if (timeline.wantsFaces() || timeline.wantsNsfw()) {
      nudeNet ?: runCatching { NudeNetFrameDetector(context) }.getOrNull()?.also { nudeNet = it }
    } else {
      null
    }
    val cues = if (nnDetector != null && nnDetector.isAvailable) {
      val nnDets = nnDetector.detect(frame, 0.20f)
      NudeNetFrameDetector.evaluateFrameCues(boxes, nnDets, policy.strictnessLevel)
    } else {
      null
    }
    if (timeline.wantsNsfw() && cues?.explicitFlagged == true) {
      flagged = true
    }
    val forcedBoxes = cues?.extraForcedCoverBoxes ?: FaceTimeline.NONE
    val maleClear = NudeNetFrameDetector.maleClearFloorFor(policy.strictnessLevel)
    val femaleBlock = NudeNetFrameDetector.femaleBlockFloorFor(policy.strictnessLevel)
    val ids = timeline.add(0L, boxes, persons, flagged, forcedBoxes)
    ids.forEachIndexed { index, id ->
      if (timeline.wantsVote(id)) {
        val pFemale = (gender ?: GenderVoter(context).also { gender = it })
          .predictFemaleProbability(frame, boxes, 4 * index)
        val nnFem = cues?.perFaceFemaleFaceScore?.getOrNull(index) ?: 0f
        val nnMale = cues?.perFaceMaleFaceScore?.getOrNull(index) ?: 0f
        val femBody = cues?.perFaceHasFemaleBody?.getOrNull(index) ?: false
        timeline.vote(
          id,
          GenderVoter.decideEnsemble(pFemale, nnFem, nnMale, femBody, maleClear, femaleBlock),
        )
      }
    }
    return coverAt(timeline, 0L)
  }

  internal fun singleSample(
    timeline: FaceTimeline,
    faces: FloatArray,
    people: List<PersonDetector.Person>,
    flagged: Boolean,
    vote: (Int) -> Int,
  ): Cover {
    timeline.add(0L, faces, people, flagged).forEachIndexed { index, id ->
      if (timeline.wantsVote(id)) {
        timeline.vote(id, vote(4 * index))
      }
    }
    return coverAt(timeline, 0L)
  }

  fun coverAt(timeline: FaceTimeline, timeUs: Long): Cover {
    val mask = if (timeline.usesMask()) ByteArray(GRID * GRID) else null
    val boxes = timeline.coversAt(timeUs, mask, GRID, GRID, false)
    return Cover(
      boxes = boxes,
      mask = mask?.takeIf { boxes !== FaceTimeline.ALL && it.any { cell -> cell != 0.toByte() } },
    )
  }

  fun closeAll() {
    worker.execute {
      for (model in listOf(faces, gender, people, indecent, nudeNet)) {
        runCatching { model?.close() }
      }
      faces = null
      gender = null
      people = null
      indecent = null
      nudeNet = null
    }
  }

  fun mosaic(bitmap: Bitmap, cover: Cover): Bitmap = mosaic(bitmap, Pixels(bitmap).pixels, cover)

  private fun mosaic(bitmap: Bitmap, pixels: IntArray, cover: Cover): Bitmap {
    if (cover.needed) {
      pixelate(pixels, bitmap.width, bitmap.height, cover)
    }
    return Bitmap.createBitmap(pixels, bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888).apply {
      density = bitmap.density
    }
  }

  fun pixelate(pixels: IntArray, w: Int, h: Int, cover: Cover) {
    if (w <= 0 || h <= 0 || pixels.size < w * h) return
    val whole = cover.boxes === FaceTimeline.ALL
    val block = maxOf(2, maxOf(w, h) / if (whole) 12 else 24)
    for (top in 0 until h step block) {
      for (left in 0 until w step block) {
        val cx = minOf(w - 1, left + block / 2)
        val cy = minOf(h - 1, top + block / 2)
        val color = pixels[cy * w + cx]
        for (y in top until minOf(h, top + block)) {
          for (x in left until minOf(w, left + block)) {
            if (whole || covered(x, y, w, h, cover)) {
              pixels[y * w + x] = color
            }
          }
        }
      }
    }
  }

  private fun covered(x: Int, y: Int, w: Int, h: Int, cover: Cover): Boolean {
    val fx = (x + 0.5f) / w
    val fy = (y + 0.5f) / h
    val boxes = cover.boxes
    var i = 0
    while (i + 3 < boxes.size) {
      if (fx >= boxes[i] && fx <= boxes[i + 2] && fy >= boxes[i + 1] && fy <= boxes[i + 3]) {
        return true
      }
      i += 4
    }
    val gx = (fx * GRID).toInt().coerceIn(0, GRID - 1)
    val gy = (fy * GRID).toInt().coerceIn(0, GRID - 1)
    return cover.mask?.get(gy * GRID + gx)?.toInt()?.let { it != 0 } ?: false
  }

  private class Pixels(bitmap: Bitmap) : Frame {
    private val width = bitmap.width
    private val height = bitmap.height
    val pixels = IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }

    override fun width(): Int = width
    override fun height(): Int = height
    override fun rgb(x: Int, y: Int): Int =
      pixels[y.coerceIn(0, height - 1) * width + x.coerceIn(0, width - 1)] and 0xffffff
  }
}
