package com.bastion.app.ui.screens

import com.google.zxing.BinaryBitmap
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.nio.ByteBuffer

/** One instance per camera executor. Consume only the Y plane, including row padding. */
internal class PairQr {
    private val reader = QRCodeReader()
    private var pixels = ByteArray(0)

    fun frame(bytes: ByteBuffer, width: Int, height: Int, stride: Int): String? {
        if (width < 1 || height < 1 || stride < width) return null
        val count = stride * (height - 1) + width
        if (bytes.remaining() < count) return null
        if (pixels.size < count) pixels = ByteArray(count)
        bytes.get(pixels, 0, count)
        return decode(PlanarYUVLuminanceSource(pixels, stride, height, 0, 0, width, height, false))
    }

    fun image(width: Int, height: Int, colors: IntArray) = decode(RGBLuminanceSource(width, height, colors))

    private fun decode(source: LuminanceSource): String? = try {
        reader.decode(BinaryBitmap(HybridBinarizer(source))).text.takeIf {
            it.length <= 8192 && it.startsWith("bastion://pair?")
        }
    } catch (_: ReaderException) {
        null // Normal while framing a code.
    } finally {
        reader.reset()
    }
}
