package org.schabi.newpipe.player.modesty

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.schabi.newpipe.player.musicless.MusiclessModels

@RunWith(AndroidJUnit4::class)
class ModestyPicturesTest {
    @Test
    fun explicitMemoryKeyCannotReuseAnUncoveredPicture() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext.applicationContext
        val models = ModestyFilter.models(context)
        val previousStatus = models.status
        val prefs = ModestyFilter.prefs(context)
        val previousWho = ModestyFilter.who(context)
        val previousNsfw = ModestyFilter.nsfw(context)
        val source = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        for (y in 0 until source.height) {
            for (x in 0 until source.width) source.setPixel(x, y, (0xff000000 or (x.toLong() shl 8) or y.toLong()).toInt())
        }
        val bytes = ByteArrayOutputStream().also { source.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        // Same explicit key before and after toggling, even without the cache-clear listener.
        val loader = context.imageLoader.newBuilder()
            .memoryCache(coil3.memory.MemoryCache.Builder().maxSizeBytes(4 * 1024 * 1024).build())
            .build()
        suspend fun load(request: ImageRequest): SuccessResult = loader.execute(request) as SuccessResult
        val request = ImageRequest.Builder(context).data(bytes).allowHardware(false)
            .memoryCacheKey("picture-test").diskCachePolicy(CachePolicy.DISABLED).build()
        try {
            instrumentation.runOnMainSync {
                prefs.edit().putInt(ModestyFilter.KEY_WHO, ModestyFilter.OFF)
                    .putBoolean(ModestyFilter.KEY_NSFW, false).commit()
                models.status = MusiclessModels.Status.FAILED
            }
            val original = load(request)
            assertTrue(original.image.toBitmap().sameAs(source))
            instrumentation.runOnMainSync {
                prefs.edit().putInt(ModestyFilter.KEY_WHO, FaceTimeline.EVERYONE).commit()
            }
            val fallback = load(request)
            val covered = fallback.image.toBitmap()
            assertFalse(covered.sameAs(source))
            assertEquals(covered.getPixel(0, 0), covered.getPixel(10, 10))
            assertNotEquals(original.memoryCacheKey, fallback.memoryCacheKey)
            assertTrue(load(request).image.toBitmap().sameAs(covered))
            suspend fun measure(label: String, sample: ImageRequest) {
                val uncached = sample.newBuilder().memoryCachePolicy(CachePolicy.DISABLED).build()
                val samples = List(12) {
                    val start = SystemClock.elapsedRealtimeNanos()
                    load(uncached)
                    (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
                }
                Log.i("ModestyPicturesTest", "$label ms: $samples")
            }
            measure("320x180 PNG decode + whole-picture fallback", request)
            if (previousStatus == MusiclessModels.Status.READY) {
                instrumentation.runOnMainSync { models.status = previousStatus }
                val analyzed = load(request)
                assertNotEquals(fallback.memoryCacheKey, analyzed.memoryCacheKey)
                val portrait = File(context.cacheDir, "picture-test-ready.png")
                val sample = if (portrait.isFile) request.newBuilder().data(portrait).build() else request
                measure("PNG decode + ready face analysis", sample)
            }
        } finally {
            loader.shutdown()
            instrumentation.runOnMainSync {
                models.status = previousStatus
                prefs.edit().putInt(ModestyFilter.KEY_WHO, previousWho)
                    .putBoolean(ModestyFilter.KEY_NSFW, previousNsfw).commit()
            }
        }
    }
}
