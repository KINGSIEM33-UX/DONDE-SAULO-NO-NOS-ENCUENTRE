package com.example.data

import android.content.ContentResolver
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/** A validated, bounded MP4 selected by the user and ready for a Storage upload. */
data class PublicPostVideoPayload internal constructor(
    val uri: Uri,
    val contentType: String,
    val sizeBytes: Long,
    val durationMillis: Long,
    val width: Int,
    val height: Int
) {
    init {
        require(contentType == PublicPost.PUBLIC_POST_VIDEO_CONTENT_TYPE)
        require(sizeBytes in 1..PublicPost.MAX_VIDEO_BYTES)
        require(durationMillis in PublicPost.MIN_VIDEO_DURATION_MILLIS..PublicPost.MAX_VIDEO_DURATION_MILLIS)
        require(width in 1..PublicPost.MAX_VIDEO_SIDE_PIXELS && height in 1..PublicPost.MAX_VIDEO_SIDE_PIXELS)
        require(width.toLong() * height.toLong() <= PublicPost.MAX_VIDEO_TOTAL_PIXELS)
    }

    companion object {
        suspend fun readFrom(contentResolver: ContentResolver, uri: Uri): PublicPostVideoPayload =
            withContext(Dispatchers.IO) {
                val contentType = contentResolver.getType(uri)
                    ?.lowercase(Locale.ROOT)
                    ?.takeIf { it == PublicPost.PUBLIC_POST_VIDEO_CONTENT_TYPE }
                    ?: error("El vídeo debe estar en formato MP4")

                val sizeBytes = readSize(contentResolver, uri)
                require(sizeBytes in 1..PublicPost.MAX_VIDEO_BYTES) {
                    "El vídeo no puede superar 50 MB"
                }
                require(hasMp4Signature(contentResolver, uri)) {
                    "El archivo no coincide con el formato MP4 declarado"
                }

                val descriptor = contentResolver.openFileDescriptor(uri, "r")
                    ?: error("No se pudo abrir el vídeo seleccionado")
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(descriptor.fileDescriptor)
                    val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull()
                        ?: error("No se pudo leer la duración del vídeo")
                    val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                        ?.toIntOrNull()
                        ?: error("No se pudo leer el tamaño del vídeo")
                    val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                        ?.toIntOrNull()
                        ?: error("No se pudo leer el tamaño del vídeo")
                    PublicPostVideoPayload(uri, contentType, sizeBytes, duration, width, height)
                } catch (error: Exception) {
                    throw IllegalArgumentException(
                        error.message?.takeIf { it.isNotBlank() } ?: "El archivo no es un vídeo MP4 válido",
                        error
                    )
                } finally {
                    runCatching { descriptor.close() }
                    runCatching { retriever.release() }
                }
            }

        private fun readSize(contentResolver: ContentResolver, uri: Uri): Long {
            val reportedSize = contentResolver.query(
                uri,
                arrayOf(OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0).takeIf { it > 0L } else null
            }
            if (reportedSize != null) return reportedSize

            val descriptorSize = contentResolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                descriptor.length.takeIf { it > 0L }
            }
            if (descriptorSize != null) return descriptorSize

            var total = 0L
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            contentResolver.openInputStream(uri)?.use { input ->
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= PublicPost.MAX_VIDEO_BYTES) {
                        "El vídeo no puede superar 50 MB"
                    }
                }
            } ?: error("No se pudo leer el vídeo seleccionado")
            return total
        }

        private fun hasMp4Signature(contentResolver: ContentResolver, uri: Uri): Boolean {
            val header = ByteArray(12)
            val bytesRead = contentResolver.openInputStream(uri)?.use { input ->
                var offset = 0
                while (offset < header.size) {
                    val count = input.read(header, offset, header.size - offset)
                    if (count < 0) break
                    offset += count
                }
                offset
            } ?: error("No se pudo leer el vídeo seleccionado")
            return bytesRead == header.size && hasMp4FileTypeBox(header)
        }
    }
}

internal fun hasMp4FileTypeBox(header: ByteArray): Boolean =
    header.size >= 12 && String(header, 4, 4, Charsets.US_ASCII) == "ftyp"
