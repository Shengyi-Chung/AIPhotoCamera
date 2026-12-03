package com.aiaa4435.camera.detect

/** EXIF orientations 1 through 8, mapped before decoding just the requested pixel region. */
internal enum class JpegOrientation(val exifValue: Int) {
    NORMAL(1),
    FLIP_HORIZONTAL(2),
    ROTATE_180(3),
    FLIP_VERTICAL(4),
    TRANSPOSE(5),
    ROTATE_90(6),
    TRANSVERSE(7),
    ROTATE_270(8);

    fun encodedCrop(upright: PreviewMapping.Visible): PreviewMapping.Visible {
        val a = toEncoded(upright.left, upright.top)
        val b = toEncoded(upright.right, upright.bottom)
        return PreviewMapping.Visible(minOf(a.first, b.first), minOf(a.second, b.second),
            maxOf(a.first, b.first), maxOf(a.second, b.second))
    }

    private fun toEncoded(x: Float, y: Float): Pair<Float, Float> = when (this) {
        NORMAL -> x to y
        FLIP_HORIZONTAL -> (1f - x) to y
        ROTATE_180 -> (1f - x) to (1f - y)
        FLIP_VERTICAL -> x to (1f - y)
        TRANSPOSE -> y to x
        ROTATE_90 -> y to (1f - x)
        TRANSVERSE -> (1f - y) to (1f - x)
        ROTATE_270 -> (1f - y) to x
    }

    companion object {
        fun fromExif(exif: Int): JpegOrientation = entries.firstOrNull { it.exifValue == exif } ?: NORMAL
    }
}
