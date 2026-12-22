package com.example.data.sms

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Lightweight encoder for outgoing MMS SendReq PDU payloads containing a compressed JPEG image
 * and optional plain-text caption (minimal binary footprint, no bulky third-party MMS libraries).
 */
object MmsPduBuilder {
    private const val MAX_IMAGE_DIM = 1280
    private const val JPEG_QUALITY = 80

    fun buildBasicImagePdu(
        context: Context,
        recipient: String,
        imageUri: Uri,
        caption: String
    ): ByteArray? {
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
        out.write("$recipient/TYPE=PLMN".toByteArray(StandardCharsets.US_ASCII))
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

    private fun compressImageUri(context: Context, uri: Uri): ByteArray? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            var sample = 1
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxDim / sample > MAX_IMAGE_DIM) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bitmap = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            } ?: return null

            val baos = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, baos)
            bitmap.recycle()
            baos.toByteArray()
        }.getOrNull()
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
