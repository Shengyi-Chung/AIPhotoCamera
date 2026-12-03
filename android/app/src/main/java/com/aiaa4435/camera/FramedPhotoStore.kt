package com.aiaa4435.camera

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import com.aiaa4435.camera.detect.ColorSamples
import com.aiaa4435.camera.detect.FramingProposal
import com.aiaa4435.camera.detect.JpegOrientation
import com.aiaa4435.camera.detect.SubjectPatch
import kotlin.math.abs
import kotlin.math.ceil

internal class FramedPhotoStore(private val resolver: ContentResolver) {
    /** Called after the full original has already been written. Invalid crops produce no gallery item. */
    fun saveCopy(
        original: Uri, name: String, proposal: FramingProposal, patch: SubjectPatch, viewAspect: Float
    ): Uri? {
        val orientation = orientation(original) ?: return null
        val preview = decodeSmall(original, orientation, 480) ?: return null
        try {
            if (abs(preview.width.toFloat() / preview.height / viewAspect - 1f) > 0.04f) return null
            val pixels = IntArray(preview.width * preview.height)
            preview.getPixels(pixels, 0, preview.width, 0, 0, preview.width, preview.height)
            val gray = ByteArray(pixels.size)
            val u = ByteArray(pixels.size)
            val v = ByteArray(pixels.size)
            for (i in pixels.indices) {
                val p = pixels[i]
                val red = p shr 16 and 255
                val green = p shr 8 and 255
                val blue = p and 255
                gray[i] = ((77 * red + 150 * green + 29 * blue) shr 8).toByte()
                u[i] = (128 + ((-43 * red - 85 * green + 128 * blue) shr 8)).coerceIn(0, 255).toByte()
                v[i] = (128 + ((128 * red - 107 * green - 21 * blue) shr 8)).coerceIn(0, 255).toByte()
            }
            val subject = proposal.subject
            val colors = ColorSamples(gray, preview.width, preview.height, u, v)
            val observed = patch.find(colors, subject, radius = 0.055f)
            if (observed == null || !proposal.matchesCapturedSubject(observed)) return null
        } finally {
            preview.recycle()
        }

        val encoded = orientation.encodedCrop(proposal.crop)
        val crop = resolver.openInputStream(original)?.use { stream ->
            @Suppress("DEPRECATION")
            val decoder = BitmapRegionDecoder.newInstance(stream, false) ?: return null
            try {
                val rect = Rect(
                    (encoded.left * decoder.width).toInt().coerceIn(0, decoder.width - 1),
                    (encoded.top * decoder.height).toInt().coerceIn(0, decoder.height - 1),
                    ceil(encoded.right * decoder.width).toInt().coerceIn(1, decoder.width),
                    ceil(encoded.bottom * decoder.height).toInt().coerceIn(1, decoder.height)
                )
                var sample = 1
                while (rect.width().toLong() * rect.height() / sample / sample > 8_000_000) sample *= 2
                decoder.decodeRegion(rect, BitmapFactory.Options().apply { inSampleSize = sample })
            } finally {
                decoder.recycle()
            }
        } ?: return null
        val upright = orient(crop, orientation)
        try {
            return publish(upright, name)
        } finally {
            upright.recycle()
        }
    }

    fun thumbnail(uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { resolver.loadThumbnail(uri, Size(192, 192), null) }.getOrNull()?.let { return it }
        }
        return decodeSmall(uri, orientation(uri) ?: JpegOrientation.NORMAL, 240)
    }

    fun captureSummary(uri: Uri): String? = resolver.openInputStream(uri)?.use { input ->
        val exif = ExifInterface(input)
        val width = exif.getAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION)
            ?: exif.getAttribute(ExifInterface.TAG_IMAGE_WIDTH)
        val height = exif.getAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION)
            ?: exif.getAttribute(ExifInterface.TAG_IMAGE_LENGTH)
        listOfNotNull(
            if (width != null && height != null) "${width}×${height}" else null,
            exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)?.let { "快门 ${it}s" },
            exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.let { "ISO $it" },
            exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH)?.let { "焦距 ${it}mm" }
        ).joinToString(" · ").takeIf { it.isNotEmpty() }
    }

    private fun orientation(uri: Uri): JpegOrientation? = resolver.openInputStream(uri)?.use {
        val exif = ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        JpegOrientation.fromExif(exif)
    }

    private fun decodeSmall(uri: Uri, orientation: JpegOrientation, limit: Int): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        val side = maxOf(options.outWidth, options.outHeight)
        if (side <= 0) return null
        var sample = 1
        while (side / sample > limit) sample *= 2
        options.inJustDecodeBounds = false
        options.inSampleSize = sample
        val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        return bitmap?.let { orient(it, orientation) }
    }

    private fun orient(source: Bitmap, orientation: JpegOrientation): Bitmap {
        if (orientation == JpegOrientation.NORMAL) return source
        val transform = Matrix().apply {
            when (orientation) {
                JpegOrientation.NORMAL -> Unit
                JpegOrientation.FLIP_HORIZONTAL -> setScale(-1f, 1f)
                JpegOrientation.ROTATE_180 -> setRotate(180f)
                JpegOrientation.FLIP_VERTICAL -> setScale(1f, -1f)
                JpegOrientation.TRANSPOSE -> setValues(floatArrayOf(0f, 1f, 0f, 1f, 0f, 0f, 0f, 0f, 1f))
                JpegOrientation.ROTATE_90 -> setRotate(90f)
                JpegOrientation.TRANSVERSE -> setValues(floatArrayOf(0f, -1f, 0f, -1f, 0f, 0f, 0f, 0f, 1f))
                JpegOrientation.ROTATE_270 -> setRotate(270f)
            }
        }
        return try {
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, transform, false)
        } finally {
            source.recycle()
        }
    }

    private fun publish(bitmap: Bitmap, name: String): Uri? {
        val pending = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (pending) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AIPhoto")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        var complete = false
        try {
            val written = resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            if (written != true) return null
            if (pending) {
                val details = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                if (resolver.update(uri, details, null, null) != 1) return null
            }
            complete = true
            return uri
        } finally {
            if (!complete) runCatching { resolver.delete(uri, null, null) }
        }
    }
}
