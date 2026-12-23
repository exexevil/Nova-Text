package com.example.data.sms

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Lightweight encoder for outgoing MMS SendReq PDU payloads containing a compressed JPEG image
 * and optional plain-text caption (minimal binary footprint, no bulky third-party MMS libraries).
 */
object MmsPduBuilder {
    private const val MAX_IMAGE_DIM = 1280
    private const val INITIAL_JPEG_QUALITY = 82
    private const val MIN_JPEG_QUALITY = 45
    const val MAX_IMAGE_BYTES = 300_000

    fun buildBasicImagePdu(
        context: Context,
        recipient: String,
        imageUri: Uri,
        caption: String
    ): ByteArray? {
        val sanitizedRecipient = sanitizeRecipient(recipient) ?: return null
        val compressedImage = compressImageUri(context, imageUri) ?: return null
        val out = ByteArrayOutputStream()

        // X-Mms-Message-Type: m-send-req (0x8C 0x80)
        out.write(0x8C); out.write(0x80)
        // X-Mms-Transaction-ID (0x98)
        out.write(0x98)
        out.write("nova-${System.currentTimeMillis()}".toByteArray(StandardCharsets.US_ASCII))
        out.write(0x00)
        // X-Mms-MMS-Version: 1.2 (0x8D 0x92)
        out.write(0x8D); out.write(0x92)
        // From: insert-address-token (0x89 0x01 0x81)
        out.write(0x89); out.write(0x01); out.write(0x81)
        // To (0x97)
        out.write(0x97)
        out.write("$sanitizedRecipient/TYPE=PLMN".toByteArray(StandardCharsets.US_ASCII))
        out.write(0x00)
        // Content-Type: application/vnd.wap.multipart.mixed (0x84 0xA3)
        out.write(0x84); out.write(0xA3)

        val partsCount = if (caption.isNotBlank()) 2 else 1
        out.write(partsCount)

        if (caption.isNotBlank()) {
            val textBytes = caption.toByteArray(StandardCharsets.UTF_8)
            val ct = "text/plain".toByteArray(StandardCharsets.US_ASCII)
            writeUintVar(out, ct.size + 1)
            writeUintVar(out, textBytes.size)
            out.write(ct); out.write(0x00)
            out.write(textBytes)
        }

        val imgCt = "image/jpeg".toByteArray(StandardCharsets.US_ASCII)
        writeUintVar(out, imgCt.size + 1)
        writeUintVar(out, compressedImage.size)
        out.write(imgCt); out.write(0x00)
        out.write(compressedImage)

        return out.toByteArray()
    }

    internal fun sanitizeRecipient(raw: String): String? {
        val cleaned = raw.trim().filter { it >= ' ' && it != '\r' && it != '\n' }
        if (cleaned.isBlank() || !PhoneNumberHelper.isValidRecipient(cleaned)) return null
        return cleaned
    }

    internal fun compressBitmapToLimit(source: Bitmap, maxBytes: Int = MAX_IMAGE_BYTES): ByteArray? {
        var current = source
        var ownsCurrent = false
        try {
            for (scaleStep in 0..3) {
                var quality = INITIAL_JPEG_QUALITY
                while (quality >= MIN_JPEG_QUALITY) {
                    val baos = ByteArrayOutputStream()
                    if (!current.compress(Bitmap.CompressFormat.JPEG, quality, baos)) {
                        return null
                    }
                    val bytes = baos.toByteArray()
                    if (bytes.size <= maxBytes) {
                        return bytes
                    }
                    quality -= 12
                }
                val nextWidth = (current.width * 0.72f).toInt().coerceAtLeast(160)
                val nextHeight = (current.height * 0.72f).toInt().coerceAtLeast(160)
                if (nextWidth >= current.width && nextHeight >= current.height) break
                val scaled = Bitmap.createScaledBitmap(current, nextWidth, nextHeight, true)
                if (ownsCurrent && current != scaled) current.recycle()
                current = scaled
                ownsCurrent = true
            }
            val finalBaos = ByteArrayOutputStream()
            return if (current.compress(Bitmap.CompressFormat.JPEG, MIN_JPEG_QUALITY, finalBaos)) {
                finalBaos.toByteArray().takeIf { it.size <= maxBytes }
            } else {
                null
            }
        } finally {
            if (ownsCurrent && !current.isRecycled) {
                current.recycle()
            }
        }
    }

    private fun compressImageUri(context: Context, uri: Uri): ByteArray? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return null
            }

            var sample = 1
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxDim / sample > MAX_IMAGE_DIM) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            } ?: return null

            val orientation = runCatching {
                context.contentResolver.openInputStream(uri)?.use {
                    ExifInterface(it).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                } ?: ExifInterface.ORIENTATION_NORMAL
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

            val oriented = applyExifOrientation(decoded, orientation)
            try {
                compressBitmapToLimit(oriented, MAX_IMAGE_BYTES)
            } finally {
                if (!oriented.isRecycled) oriented.recycle()
                if (oriented != decoded && !decoded.isRecycled) decoded.recycle()
            }
        }.getOrNull()
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        return runCatching {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }.getOrDefault(bitmap)
    }

    private fun writeUintVar(out: ByteArrayOutputStream, value: Int) {
        val buf = ByteArray(5)
        var v = value
        var idx = 4
        buf[idx--] = (v and 0x7F).toByte()
        v = v ushr 7
        while (v > 0) {
            buf[idx--] = ((v and 0x7F) or 0x80).toByte()
            v = v ushr 7
        }
        out.write(buf, idx + 1, 4 - idx)
    }
}
