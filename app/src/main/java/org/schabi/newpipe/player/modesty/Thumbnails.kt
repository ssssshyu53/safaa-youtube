package org.schabi.newpipe.player.modesty

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import androidx.annotation.WorkerThread
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.schabi.newpipe.player.musicless.MusiclessModels

/** One still = one sample. The video timeline decides what to cover, not the image loader. */
internal object Thumbnails {
    private const val GRID = CensorRenderer.MASK_W
    private const val TIMEOUT_MS = 750L
    private val worker = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(4)) { task ->
        Thread(task, "modesty-pictures").apply { priority = Thread.NORM_PRIORITY - 1 }
    }

    // These sessions are independent of playback and only accessed on the picture worker.
    private var faces: YuNet? = null
    private var gender: GenderVoter? = null
    private var people: PersonDetector? = null
    private var indecent: NsfwDetector? = null

    data class Policy(val who: Int, val style: Int, val nsfw: Boolean, val ready: Boolean) {
        val enabled get() = who != ModestyFilter.OFF || nsfw
        val signature get() = if (enabled) "cover:$who:$style:$nsfw:$ready" else "off"
    }

    fun policy(context: Context): Policy {
        val who = ModestyFilter.who(context)
        val nsfw = ModestyFilter.nsfw(context)
        val ready = (who != ModestyFilter.OFF || nsfw) && Build.VERSION.SDK_INT >= 24 &&
            ModestyFilter.models(context).status == MusiclessModels.Status.READY
        return Policy(who, ModestyFilter.style(context), nsfw, ready)
    }

    data class Cover(val boxes: FloatArray, val mask: ByteArray? = null) {
        val needed get() = boxes === FaceTimeline.ALL || boxes.isNotEmpty() || mask != null
    }

    @WorkerThread
    fun cover(context: Context, bitmap: Bitmap, policy: Policy): Bitmap {
        if (!policy.enabled) return bitmap
        val readable = if (Build.VERSION.SDK_INT >= 26 && bitmap.config == Bitmap.Config.HARDWARE) {
            checkNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false))
        } else {
            bitmap
        }
        val frame = Pixels(readable)
        val cover = decide(policy) { analyzeWithinBudget(context.applicationContext, policy, frame) }
        if (!cover.needed) return readable
        // A timed-out inference may still be reading the input; never write into it.
        val pixels = if (policy.ready && cover.boxes === FaceTimeline.ALL) frame.pixels.clone() else frame.pixels
        return mosaic(bitmap, pixels, cover)
    }

    fun mosaic(bitmap: Bitmap, cover: Cover): Bitmap = mosaic(bitmap, Pixels(bitmap).pixels, cover)

    private fun mosaic(bitmap: Bitmap, pixels: IntArray, cover: Cover): Bitmap {
        if (cover.needed) pixelate(pixels, bitmap.width, bitmap.height, cover)
        return Bitmap.createBitmap(pixels, bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888).apply {
            density = bitmap.density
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
            Log.w("Modesty", "Picture check failed; covering the whole picture", e.cause)
            Cover(FaceTimeline.ALL)
        }
    }

    private fun analyzeWithinBudget(context: Context, policy: Policy, frame: Frame): Cover {
        val task = FutureTask {
            try {
                analyze(context, policy, frame)
            } finally {
                releaseIfOff(context)
            }
        }
        worker.execute(task)
        try {
            return task.get(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } finally {
            // Native inference may still finish after a timeout. It only reads the input array.
            task.cancel(false)
            worker.remove(task)
        }
    }

    private fun analyze(context: Context, policy: Policy, frame: Frame): Cover {
        val timeline = FaceTimeline.forStill(policy.who, policy.style, policy.nsfw)
        val boxes = if (timeline.wantsFaces()) {
            (faces ?: YuNet(context).also { faces = it }).detect(frame)
        } else {
            FaceTimeline.NONE
        }
        val persons = if (timeline.wantsPeople()) {
            (people ?: PersonDetector(context).also { people = it }).detect(frame)
        } else {
            emptyList()
        }
        val flagged = timeline.wantsNsfw() && (indecent ?: NsfwDetector(context).also { indecent = it }).fires(frame)
        return singleSample(timeline, boxes, persons, flagged) { offset ->
            (gender ?: GenderVoter(context).also { gender = it }).vote(frame, boxes, offset, GenderVoter.PICTURE_FLOOR)
        }
    }

    internal fun singleSample(
        timeline: FaceTimeline,
        faces: FloatArray,
        people: List<PersonDetector.Person>,
        flagged: Boolean,
        vote: (Int) -> Int
    ): Cover {
        timeline.add(0, faces, people, flagged).forEachIndexed { index, id ->
            if (timeline.wantsVote(id)) timeline.vote(id, vote(4 * index))
        }
        return coverAt(timeline, 0)
    }

    fun coverAt(timeline: FaceTimeline, timeUs: Long): Cover {
        val mask = if (timeline.usesMask()) ByteArray(GRID * GRID) else null
        val boxes = timeline.coversAt(timeUs, mask, GRID, GRID, false)
        return Cover(boxes, mask?.takeIf { boxes !== FaceTimeline.ALL && it.any { cell -> cell != 0.toByte() } })
    }

    fun settingsChanged(context: Context) {
        if (ModestyFilter.isOn(context)) return
        // If the queue is full, the active check will release the sessions itself.
        try {
            worker.execute { releaseIfOff(context) }
        } catch (_: RejectedExecutionException) {
            // Bounded queue; the running check handles release.
        }
    }

    private fun releaseIfOff(context: Context) {
        if (ModestyFilter.isOn(context)) return
        for (model in listOf(faces, gender, people, indecent)) {
            runCatching { model?.close() }.onFailure { Log.w("Modesty", "Closing picture model", it) }
        }
        faces = null
        gender = null
        people = null
        indecent = null
    }

    internal fun pixelate(pixels: IntArray, w: Int, h: Int, cover: Cover) {
        val whole = cover.boxes === FaceTimeline.ALL
        val block = maxOf(2, maxOf(w, h) / if (whole) 12 else 24)
        for (top in 0 until h step block) {
            for (left in 0 until w step block) {
                val cx = minOf(w - 1, left + block / 2)
                val cy = minOf(h - 1, top + block / 2)
                val color = pixels[cy * w + cx]
                for (y in top until minOf(h, top + block)) {
                    for (x in left until minOf(w, left + block)) {
                        if (whole || covered(x, y, w, h, cover)) pixels[y * w + x] = color
                    }
                }
            }
        }
    }

    private fun covered(x: Int, y: Int, w: Int, h: Int, cover: Cover): Boolean {
        val fx = (x + 0.5f) / w
        val fy = (y + 0.5f) / h
        val boxes = cover.boxes
        for (i in boxes.indices step 4) {
            if (fx >= boxes[i] && fx <= boxes[i + 2] && fy >= boxes[i + 1] && fy <= boxes[i + 3]) return true
        }
        return cover.mask?.get((fy * GRID).toInt() * GRID + (fx * GRID).toInt())?.toInt()?.let { it != 0 } ?: false
    }

    private class Pixels(bitmap: Bitmap) : Frame {
        private val width = bitmap.width
        private val height = bitmap.height
        val pixels = IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }

        override fun width() = width
        override fun height() = height
        override fun rgb(x: Int, y: Int) = pixels[y.coerceIn(0, height - 1) * width + x.coerceIn(0, width - 1)] and 0xffffff
    }
}
