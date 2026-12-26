package com.kurd.vpn

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.common.GlobalHistogramBinarizer

/**
 * v6.8.7 (akma): QR from gallery. Pick an image, decode the QR in
 * it with ZXing core (Apache-2.0, bundled), return its text so the
 * caller can add it as a config. Null = no QR found / unreadable
 * image; callers say so honestly, never invent a config.
 */
object QrScan {
    fun decode(ctx: Context, uri: Uri): String? {
        val bmp = try {
            ctx.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it)
            }
        } catch (_: Throwable) { null } ?: return null
        // Downscale huge screenshots so decoding stays fast/light.
        val maxSide = 1600
        val scale = maxOf(bmp.width, bmp.height).toFloat() / maxSide
        val img = if (scale > 1f) {
            android.graphics.Bitmap.createScaledBitmap(
                bmp, (bmp.width / scale).toInt().coerceAtLeast(1),
                (bmp.height / scale).toInt().coerceAtLeast(1), true)
        } else bmp
        val pixels = IntArray(img.width * img.height)
        img.getPixels(pixels, 0, img.width, 0, 0, img.width, img.height)
        val source = RGBLuminanceSource(img.width, img.height, pixels)
        val hints = mapOf(
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.CHARACTER_SET to "UTF-8",
        )
        for (binarizer in listOf(
            HybridBinarizer(source), GlobalHistogramBinarizer(source))) {
            try {
                val result = MultiFormatReader().decode(
                    BinaryBitmap(binarizer), hints)
                val text = result.text?.trim().orEmpty()
                if (text.isNotBlank()) return text
            } catch (_: Throwable) { /* try next binarizer */ }
        }
        // Inverted QR (white on black) fallback.
        try {
            val inv = source.invert()
            val result = MultiFormatReader().decode(
                BinaryBitmap(HybridBinarizer(inv)), hints)
            val text = result.text?.trim().orEmpty()
            if (text.isNotBlank()) return text
        } catch (_: Throwable) { }
        return null
    }
}
