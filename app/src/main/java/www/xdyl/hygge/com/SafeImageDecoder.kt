package www.xdyl.hygge.com

import android.graphics.Bitmap
import android.graphics.BitmapFactory

internal object SafeImageDecoder {
    private fun bounds(data: ByteArray): BitmapFactory.Options? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, options)
        return options.takeIf { it.outWidth > 0 && it.outHeight > 0 }
    }

    fun dimensionsWithin(data: ByteArray, maxDimension: Int): Boolean {
        val size = bounds(data) ?: return false
        return size.outWidth <= maxDimension && size.outHeight <= maxDimension
    }

    fun bitmap(data: ByteArray, maxDimension: Int = 2048): Bitmap? {
        val size = bounds(data) ?: return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = MediaLimits.sampleSize(size.outWidth, size.outHeight, maxDimension)
        }
        return BitmapFactory.decodeByteArray(data, 0, data.size, options)
    }
}
