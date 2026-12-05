package moe.feng.wheelplay.projection.desktop

/** Immutable snapshot shared by one layout's video output and input mapping. */
internal data class DesktopDisplayConfig(
    val width: Int = 1280,
    val height: Int = 720,
    val dpi: Int = 160,
) {
    init {
        require(width in MIN_SIZE..MAX_SIZE && height in MIN_SIZE..MAX_SIZE &&
            width.toLong() * height <= MAX_PIXELS && dpi in MIN_DPI..MAX_DPI) {
            "Unsupported virtual display size or density"
        }
    }

    companion object {
        const val MIN_SIZE = 320
        const val MAX_SIZE = 3840
        const val MAX_PIXELS = 8_294_400L
        const val BASE_DPI = 160
        const val MIN_DPI = 72
        const val MAX_DPI = 640

        fun dpiForScale(scale: Double): Int {
            require(scale.isFinite() && scale > 0)
            return kotlin.math.round(BASE_DPI * scale.coerceIn(MIN_DPI.toDouble() / BASE_DPI,
                MAX_DPI.toDouble() / BASE_DPI)).toInt().coerceIn(MIN_DPI, MAX_DPI)
        }

        /** Browser viewport is already validated; preserve its aspect within desktop allocation limits. */
        fun forViewport(width: Int, height: Int, dpi: Int): DesktopDisplayConfig {
            require(width >= MIN_SIZE && height >= MIN_SIZE)
            val scale = minOf(1.0, MAX_SIZE.toDouble() / maxOf(width, height),
                kotlin.math.sqrt(MAX_PIXELS.toDouble() / (width.toDouble() * height)))
            fun even(value: Int) = (kotlin.math.floor(value * scale / 2).toInt() * 2).coerceAtLeast(MIN_SIZE)
            return DesktopDisplayConfig(even(width), even(height), dpi)
        }
    }
}
