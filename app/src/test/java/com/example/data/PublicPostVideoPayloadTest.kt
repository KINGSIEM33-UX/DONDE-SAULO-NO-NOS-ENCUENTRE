package com.example.data

import android.net.Uri
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class PublicPostVideoPayloadTest {
    private val uri = Uri.parse("content://test/video.mp4")

    @Test
    fun payloadAcceptsTheConfiguredUpperBounds() {
        val payload = PublicPostVideoPayload(
            uri = uri,
            contentType = PublicPost.PUBLIC_POST_VIDEO_CONTENT_TYPE,
            sizeBytes = PublicPost.MAX_VIDEO_BYTES,
            durationMillis = PublicPost.MAX_VIDEO_DURATION_MILLIS,
            width = 3_840,
            height = 2_160
        )

        assertThat(payload.sizeBytes).isEqualTo(PublicPost.MAX_VIDEO_BYTES)
        assertThat(payload.durationMillis).isEqualTo(PublicPost.MAX_VIDEO_DURATION_MILLIS)
    }

    @Test
    fun payloadRejectsInvalidTypeSizeDurationAndDimensions() {
        val valid = PublicPostVideoPayload(
            uri = uri,
            contentType = PublicPost.PUBLIC_POST_VIDEO_CONTENT_TYPE,
            sizeBytes = 1,
            durationMillis = PublicPost.MIN_VIDEO_DURATION_MILLIS,
            width = 1,
            height = 1
        )

        assertThrows(IllegalArgumentException::class.java) { valid.copy(contentType = "video/quicktime") }
        assertThrows(IllegalArgumentException::class.java) {
            valid.copy(sizeBytes = PublicPost.MAX_VIDEO_BYTES + 1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            valid.copy(durationMillis = PublicPost.MIN_VIDEO_DURATION_MILLIS - 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            valid.copy(durationMillis = PublicPost.MAX_VIDEO_DURATION_MILLIS + 1)
        }
        assertThrows(IllegalArgumentException::class.java) { valid.copy(width = 3_841) }
        assertThrows(IllegalArgumentException::class.java) { valid.copy(width = 3_840, height = 2_161) }
    }

    @Test
    fun fileTypeBoxSignatureMustBePresentAtTheExpectedOffset() {
        val validMp4Header = byteArrayOf(
            0x00, 0x00, 0x00, 0x18, 'f'.code.toByte(), 't'.code.toByte(),
            'y'.code.toByte(), 'p'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte()
        )

        assertThat(hasMp4FileTypeBox(validMp4Header)).isTrue()
        assertThat(hasMp4FileTypeBox(validMp4Header.copyOf().also { it[4] = 'm'.code.toByte() })).isFalse()
        assertThat(hasMp4FileTypeBox(validMp4Header.copyOf(8))).isFalse()
    }
}
