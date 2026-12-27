package www.xdyl.hygge.com

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** Limits encoded data before allocation and decoded images before bitmap creation. */
internal object MediaLimits {
    const val MAX_IMAGE_BYTES = 16 * 1024 * 1024
    const val MAX_AVATAR_BYTES = 8 * 1024 * 1024

    fun readBounded(input: InputStream, limit: Int = MAX_IMAGE_BYTES): ByteArray {
        require(limit > 0)
        val output = ByteArrayOutputStream(minOf(limit, 8192))
        val buffer = ByteArray(minOf(limit, 8192))
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) {
                val byte = input.read()
                if (byte < 0) break
                if (total == limit) throw IOException("图片文件过大（上限 ${limit / 1024 / 1024} MiB）")
                output.write(byte)
                total++
            } else {
                if (count > limit - total) throw IOException("图片文件过大（上限 ${limit / 1024 / 1024} MiB）")
                output.write(buffer, 0, count)
                total += count
            }
        }
        return output.toByteArray()
    }

    fun copyBounded(input: InputStream, output: java.io.OutputStream, limit: Int = MAX_IMAGE_BYTES): Long {
        require(limit > 0)
        val buffer = ByteArray(minOf(limit, 128 * 1024))
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) {
                val byte = input.read()
                if (byte < 0) break
                if (total == limit.toLong()) throw IOException("文件过大（上限 ${limit / 1024 / 1024} MiB）")
                output.write(byte)
                total++
                continue
            }
            if (count > limit - total) throw IOException("文件过大（上限 ${limit / 1024 / 1024} MiB）")
            output.write(buffer, 0, count)
            total += count
        }
        return total
    }


    fun sampleSize(width: Int, height: Int, maxDimension: Int = 2048): Int {
        require(width > 0 && height > 0 && maxDimension > 0)
        var sample = 1
        while ((width.toLong() + sample - 1) / sample > maxDimension ||
            (height.toLong() + sample - 1) / sample > maxDimension) {
            check(sample <= Int.MAX_VALUE / 2) { "Invalid image dimensions" }
            sample *= 2
        }
        return sample
    }
}
