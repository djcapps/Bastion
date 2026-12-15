package com.bastion.app.ui.screens

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PairQrTest {
    private val scanner = PairQr()
    private val invite = "bastion://pair?name=Test&cert=" + "a".repeat(64) + "&token=synthetic"
    private val size = 320
    private fun code(text: String) = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)

    @Test fun cameraHandlesRotationOffsetAndPaddingWithoutTrailingRowPadding() {
        val qr = code(invite)
        val stride = size + 24
        val start = 11
        val buffer = ByteBuffer.allocateDirect(start + (size - 1) * stride + size)
        for (y in 0 until size) for (x in 0 until size) {
            buffer.put(start + y * stride + x, (if (qr[y, size - 1 - x]) 0 else 255).toByte())
        }
        buffer.position(start)
        assertEquals(invite, scanner.frame(buffer, size, size, stride))
        assertNull(scanner.frame(buffer, size, size, stride))
        buffer.position(start)
        assertNull(scanner.frame(buffer, size, size, size - 1))
        assertEquals(invite, scanner.frame(buffer, size, size, stride))
    }

    @Test fun unrelatedAndBlankImagesDoNotPreventNextInvitation() {
        fun image(text: String): String? {
            val qr = code(text)
            return scanner.image(size, size, IntArray(size * size) {
                if (qr[it % size, it / size]) 0xff000000.toInt() else -1
            })
        }
        assertNull(scanner.image(size, size, IntArray(size * size)))
        assertNull(image("https://example.org"))
        assertNull(image("bastion://pair-unknown?token=test"))
        assertEquals(invite, image(invite))
    }
}
