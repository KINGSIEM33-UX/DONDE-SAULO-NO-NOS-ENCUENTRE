package com.example.data

import android.content.ContentResolver
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.Locale

/** A bounded, validated image payload ready for the public-post Storage upload. */
data class PublicPostImagePayload(
    val contentType: String,
    val bytes: ByteArray
) {
    init {
        require(contentType in PublicPost.ALLOWED_IMAGE_CONTENT_TYPES)
        require(bytes.isNotEmpty() && bytes.size <= PublicPost.MAX_IMAGE_BYTES)
    }

    companion object {
        private const val MAX_IMAGE_SIDE_PIXELS = 8_000
        private const val MAX_IMAGE_TOTAL_PIXELS = 40_000_000L

        suspend fun readFrom(contentResolver: ContentResolver, uri: Uri): PublicPostImagePayload =
            withContext(Dispatchers.IO) {
                val contentType = contentResolver.getType(uri)
                    ?.lowercase(Locale.ROOT)
                    ?.takeIf { it in PublicPost.ALLOWED_IMAGE_CONTENT_TYPES }
                    ?: error("El formato debe ser JPEG, PNG o WebP")

                val bytes = contentResolver.openInputStream(uri)?.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var totalBytes = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        totalBytes += count
                        require(totalBytes <= PublicPost.MAX_IMAGE_BYTES) {
                            "La imagen no puede superar 8 MB"
                        }
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                } ?: error("No se pudo leer la imagen seleccionada")

                require(bytes.isNotEmpty()) { "La imagen está vacía" }
                require(matchesImageSignature(contentType, bytes)) {
                    "El archivo no coincide con su formato declarado"
                }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                require(bounds.outWidth in 1..MAX_IMAGE_SIDE_PIXELS &&
                    bounds.outHeight in 1..MAX_IMAGE_SIDE_PIXELS &&
                    bounds.outWidth.toLong() * bounds.outHeight.toLong() <= MAX_IMAGE_TOTAL_PIXELS
                ) { "Las dimensiones de la imagen no son válidas o son demasiado grandes" }

                PublicPostImagePayload(contentType, bytes)
            }

        private fun matchesImageSignature(contentType: String, bytes: ByteArray): Boolean = when (contentType) {
            "image/jpeg" -> bytes.size >= 3 &&
                bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
            "image/png" -> bytes.size >= 8 &&
                bytes.copyOfRange(0, 8).contentEquals(byteArrayOf(
                    0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
                ))
            "image/webp" -> bytes.size >= 12 &&
                bytes.copyOfRange(0, 4).decodeToString() == "RIFF" &&
                bytes.copyOfRange(8, 12).decodeToString() == "WEBP"
            else -> false
        }
    }
}
