package com.example.vision.modesty

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import com.example.data.VisualShieldStrictness
import com.example.vision.AssetOnnxNudeNetDetector
import com.example.vision.NudeNetClass
import com.example.vision.NudeNetDetection
import com.example.vision.SafaaVisualShieldEngine
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Collections

/**
 * Pure JVM-testable cues extracted from NudeNet v3 detections for one frame alongside YuNet face boxes.
 */
data class NudeNetFrameCues(
  val explicitFlagged: Boolean,
  val extraForcedCoverBoxes: FloatArray,
  val perFaceFemaleFaceScore: FloatArray,
  val perFaceMaleFaceScore: FloatArray,
  val perFaceHasFemaleBody: BooleanArray,
)

/**
 * Runs the bundled `assets/nudenet_320n.onnx` YOLOv8n detector directly on a Sawn [Frame]
 * (`Yuv` or `Pixels`) so both [FaceAnalyzer] and [SafaaThumbnailsCensor] corroborate bearded men /
 * sheikhs via `FACE_MALE` and catch profile/turned/body-only women via `FACE_FEMALE` & female body classes.
 */
class NudeNetFrameDetector(context: Context) : AutoCloseable {
  private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
  private val session: OrtSession?
  private val inputName: String
  private val input: FloatBuffer = ByteBuffer
    .allocateDirect(3 * SIDE * SIDE * 4)
    .order(ByteOrder.nativeOrder())
    .asFloatBuffer()
  private var contentW = 0
  private var contentH = 0
  private val outputBuffer = FloatArray(
    AssetOnnxNudeNetDetector.NUM_CHANNELS * AssetOnnxNudeNetDetector.NUM_ANCHORS,
  )

  init {
    val modelFile = copyBundledAssetIfNeeded(context.applicationContext)
    var created: OrtSession? = null
    var name = "images"
    if (modelFile != null) {
      runCatching {
        OrtSession.SessionOptions().use { opts ->
          opts.setIntraOpNumThreads(2)
          opts.setInterOpNumThreads(1)
          opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
          created = env.createSession(modelFile.absolutePath, opts)
          name = created?.inputNames?.firstOrNull() ?: "images"
        }
      }.onFailure { err ->
        Log.w(TAG, "Unable to open bundled NudeNet frame session: ${err.message}")
      }
    }
    session = created
    inputName = name
  }

  val isAvailable: Boolean
    get() = session != null

  fun detect(frame: Frame, minScore: Float = 0.20f): List<NudeNetDetection> {
    val activeSession = session ?: return emptyList()
    val size = YuNet.letterbox(frame, input, SIDE, false, (contentW shl 16) or contentH)
    contentW = size ushr 16
    contentH = size and 0xFFFF
    input.rewind()
    return runCatching {
      OnnxTensor.createTensor(env, input, longArrayOf(1L, 3L, SIDE.toLong(), SIDE.toLong())).use { tensor ->
        activeSession.run(Collections.singletonMap(inputName, tensor)).use { result ->
          val outTensor = result[0] as? OnnxTensor ?: return@use emptyList()
          val shape = outTensor.info.shape
          val channels = shape.getOrNull(1)?.toInt() ?: AssetOnnxNudeNetDetector.NUM_CHANNELS
          val anchors = shape.getOrNull(2)?.toInt() ?: AssetOnnxNudeNetDetector.NUM_ANCHORS
          val fb = outTensor.floatBuffer
          fb.rewind()
          val needed = channels * anchors
          val raw = if (needed == outputBuffer.size) {
            fb.get(outputBuffer)
            outputBuffer
          } else {
            FloatArray(needed).also { fb.get(it) }
          }
          AssetOnnxNudeNetDetector.decodeYoloV8Output(
            flatOutput = raw,
            numChannels = channels,
            numAnchors = anchors,
            srcWidth = frame.width(),
            srcHeight = frame.height(),
            minScore = minScore,
          )
        }
      }
    }.getOrDefault(emptyList())
  }

  override fun close() {
    runCatching { session?.close() }
  }

  companion object {
    private const val TAG = "NudeNetFrameDetector"
    const val SIDE = AssetOnnxNudeNetDetector.INPUT_SIZE

    private fun copyBundledAssetIfNeeded(context: Context): File? = runCatching {
      val dir = File(context.filesDir, "vision_models").apply { mkdirs() }
      val target = File(dir, AssetOnnxNudeNetDetector.DEFAULT_ASSET_MODEL_NAME)
      if (target.exists() && target.length() == AssetOnnxNudeNetDetector.EXPECTED_MODEL_BYTES) {
        return@runCatching target
      }
      val tmp = File(dir, "${AssetOnnxNudeNetDetector.DEFAULT_ASSET_MODEL_NAME}.tmp")
      context.assets.open(AssetOnnxNudeNetDetector.DEFAULT_ASSET_MODEL_NAME).use { input ->
        tmp.outputStream().buffered(64 * 1024).use { output ->
          input.copyTo(output)
        }
      }
      if (target.exists()) target.delete()
      tmp.renameTo(target)
      target.takeIf { it.exists() && it.length() > 1_000_000L }
    }.getOrNull()

    fun maleClearFloorFor(strictness: VisualShieldStrictness): Float = when (strictness) {
      VisualShieldStrictness.BALANCED -> 0.56f
      VisualShieldStrictness.STRICT -> 0.58f
      VisualShieldStrictness.ULTRA -> 0.66f
    }

    fun femaleBlockFloorFor(strictness: VisualShieldStrictness): Float = when (strictness) {
      VisualShieldStrictness.BALANCED -> 0.55f
      VisualShieldStrictness.STRICT -> 0.48f
      VisualShieldStrictness.ULTRA -> 0.40f
    }

    /**
     * Pure JVM-testable cue extractor mapping NudeNet v3 detections onto YuNet face boxes and
     * returning any unmatched female face/body regions that must be forced covered.
     */
    fun evaluateFrameCues(
      yuNetBoxes: FloatArray,
      detections: List<NudeNetDetection>,
      strictness: VisualShieldStrictness,
    ): NudeNetFrameCues {
      val faceCount = yuNetBoxes.size / 4
      val perFaceFemale = FloatArray(faceCount)
      val perFaceMale = FloatArray(faceCount)
      val perFaceFemaleBody = BooleanArray(faceCount)

      if (detections.isEmpty()) {
        return NudeNetFrameCues(
          explicitFlagged = false,
          extraForcedCoverBoxes = FaceTimeline.NONE,
          perFaceFemaleFaceScore = perFaceFemale,
          perFaceMaleFaceScore = perFaceMale,
          perFaceHasFemaleBody = perFaceFemaleBody,
        )
      }

      val t = SafaaVisualShieldEngine.thresholdsFor(strictness)
      var explicitFlagged = false
      val forcedBoxes = ArrayList<Float>(16)

      val maleFaces = detections.filter { it.label == NudeNetClass.FACE_MALE }
      val femaleFaces = detections.filter { it.label == NudeNetClass.FACE_FEMALE }
      val femaleBodies = detections.filter { det ->
        when (det.label) {
          NudeNetClass.FEMALE_BREAST_COVERED -> det.score >= t.femaleBreastCovered
          NudeNetClass.BUTTOCKS_COVERED -> det.score >= t.buttocksCovered
          NudeNetClass.FEMALE_BREAST_EXPOSED,
          NudeNetClass.FEMALE_GENITALIA_EXPOSED,
          NudeNetClass.FEMALE_GENITALIA_COVERED,
          NudeNetClass.BUTTOCKS_EXPOSED,
          NudeNetClass.ANUS_EXPOSED,
          NudeNetClass.ANUS_COVERED,
          NudeNetClass.MALE_GENITALIA_EXPOSED -> det.score >= t.explicit
          NudeNetClass.BELLY_EXPOSED -> det.score >= t.bellyExposed
          else -> false
        }
      }

      for (det in detections) {
        val isExplicit = when (det.label) {
          NudeNetClass.FEMALE_BREAST_EXPOSED,
          NudeNetClass.FEMALE_GENITALIA_EXPOSED,
          NudeNetClass.FEMALE_GENITALIA_COVERED,
          NudeNetClass.BUTTOCKS_EXPOSED,
          NudeNetClass.ANUS_EXPOSED,
          NudeNetClass.ANUS_COVERED,
          NudeNetClass.MALE_GENITALIA_EXPOSED -> det.score >= t.explicit
          NudeNetClass.BELLY_EXPOSED -> det.score >= t.bellyExposed
          else -> false
        }
        if (isExplicit) {
          explicitFlagged = true
        }
      }

      for (i in 0 until faceCount) {
        val fx1 = yuNetBoxes[4 * i]
        val fy1 = yuNetBoxes[4 * i + 1]
        val fx2 = yuNetBoxes[4 * i + 2]
        val fy2 = yuNetBoxes[4 * i + 3]
        val fw = (fx2 - fx1).coerceAtLeast(1e-4f)
        val fh = (fy2 - fy1).coerceAtLeast(1e-4f)
        val fcx = (fx1 + fx2) * 0.5f

        for (mf in maleFaces) {
          val overlap = boxIou(fx1, fy1, fx2, fy2, mf.left, mf.top, mf.right, mf.bottom)
          if (overlap > 0.28f && mf.score > perFaceMale[i]) {
            perFaceMale[i] = mf.score
          }
        }
        for (ff in femaleFaces) {
          val overlap = boxIou(fx1, fy1, fx2, fy2, ff.left, ff.top, ff.right, ff.bottom)
          if (overlap > 0.28f && ff.score > perFaceFemale[i]) {
            perFaceFemale[i] = ff.score
          }
        }
        for (body in femaleBodies) {
          // Body directly below this face within reasonable torso span
          val bcx = (body.left + body.right) * 0.5f
          val torsoBelow = body.top >= fy1 && body.top <= fy2 + fh * 2.2f
          val alignedX = kotlin.math.abs(bcx - fcx) <= maxOf(fw * 1.4f, (body.right - body.left) * 0.6f)
          if (torsoBelow && alignedX) {
            perFaceFemaleBody[i] = true
            break
          }
        }
      }

      // Append any confident female face missed by YuNet (profile / partial / hijab-framed)
      for (ff in femaleFaces) {
        if (ff.score < t.nudenetFemaleFaceDirect) continue
        val contradictedByMale = maleFaces.any { mf ->
          boxIou(ff.left, ff.top, ff.right, ff.bottom, mf.left, mf.top, mf.right, mf.bottom) > 0.35f &&
            mf.score > ff.score * 1.10f
        }
        if (contradictedByMale) continue
        var matchedYuNet = false
        for (i in 0 until faceCount) {
          val overlap = boxIou(
            yuNetBoxes[4 * i], yuNetBoxes[4 * i + 1], yuNetBoxes[4 * i + 2], yuNetBoxes[4 * i + 3],
            ff.left, ff.top, ff.right, ff.bottom,
          )
          if (overlap > 0.28f) {
            matchedYuNet = true
            break
          }
        }
        if (!matchedYuNet) {
          forcedBoxes.add(ff.left)
          forcedBoxes.add(ff.top)
          forcedBoxes.add(ff.right)
          forcedBoxes.add(ff.bottom)
        }
      }

      // Append female body boxes so women turned away or headless are STILL covered
      for (body in femaleBodies) {
        forcedBoxes.add(body.left)
        forcedBoxes.add(body.top)
        forcedBoxes.add(body.right)
        forcedBoxes.add(body.bottom)
      }

      val extraArr = if (forcedBoxes.isEmpty()) FaceTimeline.NONE else forcedBoxes.toFloatArray()
      return NudeNetFrameCues(
        explicitFlagged = explicitFlagged,
        extraForcedCoverBoxes = extraArr,
        perFaceFemaleFaceScore = perFaceFemale,
        perFaceMaleFaceScore = perFaceMale,
        perFaceHasFemaleBody = perFaceFemaleBody,
      )
    }

    private fun boxIou(
      ax1: Float, ay1: Float, ax2: Float, ay2: Float,
      bx1: Float, by1: Float, bx2: Float, by2: Float,
    ): Float {
      val ix = maxOf(0f, minOf(ax2, bx2) - maxOf(ax1, bx1))
      val iy = maxOf(0f, minOf(ay2, by2) - maxOf(ay1, by1))
      val inter = ix * iy
      if (inter <= 0f) return 0f
      val areaA = (ax2 - ax1).coerceAtLeast(0f) * (ay2 - ay1).coerceAtLeast(0f)
      val areaB = (bx2 - bx1).coerceAtLeast(0f) * (by2 - by1).coerceAtLeast(0f)
      val union = areaA + areaB - inter
      return if (union > 0f) inter / union else 0f
    }
  }
}
