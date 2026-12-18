package org.schabi.newpipe.player.modesty

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.annotation.MainThread
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.size.Size
import coil3.toBitmap

/** Bitmap assets used by native drawing code, outside the usual Coil view requests. */
internal class ModestyPictureAsset(private val context: Context, private val source: () -> Bitmap) {
    private var signature: String? = null
    private var result: Bitmap? = null
    private var pending: coil3.request.Disposable? = null

    @MainThread
    fun bitmap(refresh: () -> Unit): Bitmap? {
        val policy = Thumbnails.policy(context)
        if (signature != policy.signature) {
            pending?.dispose()
            signature = policy.signature
            result = null
            if (policy.enabled) {
                pending = context.imageLoader.enqueue(
                    ImageRequest.Builder(context).data(source()).size(Size.ORIGINAL)
                        .target(onSuccess = {
                            if (signature == policy.signature) {
                                result = it.toBitmap()
                                refresh()
                            }
                        }).build()
                )
            }
        }
        return if (policy.enabled) result else source()
    }

    companion object {
        fun drawable(context: Context, source: Bitmap): Drawable {
            if (!ModestyFilter.isOn(context)) return BitmapDrawable(context.resources, source)
            val asset = ModestyPictureAsset(context) { source }
            return object : Drawable() {
                private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                private var tint: ColorStateList? = null
                private var tintMode = PorterDuff.Mode.SRC_IN
                private var tintFilter: ColorFilter? = null
                private var explicitFilter: ColorFilter? = null

                override fun draw(canvas: Canvas) {
                    paint.colorFilter = explicitFilter ?: tintFilter
                    asset.bitmap(::invalidateSelf)?.let { canvas.drawBitmap(it, null, bounds, paint) }
                }

                override fun setTintList(tint: ColorStateList?) {
                    this.tint = tint
                    onStateChange(state)
                }

                override fun setTintMode(tintMode: PorterDuff.Mode?) {
                    this.tintMode = tintMode ?: PorterDuff.Mode.SRC_IN
                    onStateChange(state)
                }

                override fun isStateful() = tint?.isStateful == true

                override fun onStateChange(state: IntArray): Boolean {
                    tintFilter = tint?.let { PorterDuffColorFilter(it.getColorForState(state, it.defaultColor), tintMode) }
                    invalidateSelf()
                    return true
                }
                override fun getIntrinsicWidth() = source.getScaledWidth(context.resources.displayMetrics)
                override fun getIntrinsicHeight() = source.getScaledHeight(context.resources.displayMetrics)
                override fun setAlpha(alpha: Int) {
                    paint.alpha = alpha
                    invalidateSelf()
                }
                override fun setColorFilter(colorFilter: ColorFilter?) {
                    explicitFilter = colorFilter
                    invalidateSelf()
                }

                @Deprecated("Deprecated in Android")
                override fun getOpacity() = PixelFormat.TRANSLUCENT
            }
        }
    }
}
