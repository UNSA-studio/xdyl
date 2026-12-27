package www.xdyl.hygge.com

internal object PlaybackProgress {
    fun position(progress: Int, durationMs: Int): Int {
        if (durationMs <= 0) return 0
        return (progress.coerceIn(0, 1000).toLong() * durationMs / 1000L).toInt()
    }

    fun fraction(positionMs: Int, durationMs: Int): Int {
        if (durationMs <= 0) return 0
        return (positionMs.coerceIn(0, durationMs).toLong() * 1000L / durationMs).toInt()
    }
}