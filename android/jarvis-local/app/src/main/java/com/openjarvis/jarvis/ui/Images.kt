package com.openjarvis.jarvis.ui

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.Base64
import com.openjarvis.jarvis.core.Picture
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/** A shared picture, shrunk for Claude (long side up to 1568 px, JPEG) plus a small copy for the chat. */
object Images {
    /** Above this Claude shrinks the image itself: sending more only costs more. */
    const val MAX_EDGE = 1568
    private const val THUMB_EDGE = 480

    class Shrunk(val picture: Picture, val thumb: Bitmap)

    fun load(resolver: ContentResolver, uri: Uri): Shrunk {
        val decoded = if (Build.VERSION.SDK_INT >= 28) {
            // ImageDecoder also turns photos the right way up (EXIF).
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                val scale = MAX_EDGE.toDouble() / max(w, h)
                if (scale < 1) decoder.setTargetSize((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_EDGE) sample *= 2
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        } ?: error("imagem ilegível")

        val fitted = opaque(fit(decoded, MAX_EDGE))
        val jpeg = ByteArrayOutputStream().use { out ->
            fitted.compress(Bitmap.CompressFormat.JPEG, 85, out)
            out.toByteArray()
        }
        val thumb = fit(fitted, THUMB_EDGE)
        if (fitted !== decoded) decoded.recycle()
        if (thumb !== fitted) fitted.recycle()
        return Shrunk(Picture(Base64.encodeToString(jpeg, Base64.NO_WRAP), "image/jpeg"), thumb)
    }

    private fun fit(b: Bitmap, edge: Int): Bitmap {
        val scale = edge.toDouble() / max(b.width, b.height)
        if (scale >= 1) return b
        return Bitmap.createScaledBitmap(b, (b.width * scale).roundToInt().coerceAtLeast(1), (b.height * scale).roundToInt().coerceAtLeast(1), true)
    }

    /** JPEG has no transparency: put see-through pictures on white instead of black. */
    private fun opaque(b: Bitmap): Bitmap {
        if (!b.hasAlpha()) return b
        val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawColor(Color.WHITE)
            drawBitmap(b, 0f, 0f, null)
        }
        return out
    }
}
