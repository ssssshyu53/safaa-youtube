package org.schabi.newpipe.player.modesty

import android.graphics.Bitmap
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.SuccessResult
import coil3.request.allowConversionToBitmap
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.request.transformations
import coil3.size.Size
import coil3.transform.Transformation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

internal object ModestyImageInterceptor : Interceptor {
    private val pictures = Dispatchers.Default.limitedParallelism(2)

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val policy = Thumbnails.policy(request.context)
        val result = if (policy.enabled) {
            val cover = object : Transformation() {
                override val cacheKey = policy.signature

                override suspend fun transform(input: Bitmap, size: Size): Bitmap = runInterruptible(pictures) { Thumbnails.cover(request.context, input, policy) }
            }
            // Run before Coil's memory lookup. Transformations run before the decoded result is cached.
            // Key extras also partition explicit keys from CoilHelper; disk keys still name source bytes.
            val covered = request.newBuilder()
                .allowHardware(false)
                .allowConversionToBitmap(true)
                .crossfade(false)
                .memoryCacheKeyExtra("wizestream-modesty", policy.signature)
                .transformations(request.transformations + cover)
                .build()
            chain.withRequest(covered).proceed()
        } else {
            chain.proceed()
        }
        if (result is SuccessResult && policy.signature != Thumbnails.policy(request.context).signature) {
            return ErrorResult(null, request, IllegalStateException("Picture policy changed while loading"))
        }
        return result
    }
}
