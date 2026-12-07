package com.example.data

import com.google.common.truth.Truth.assertThat
import com.squareup.moshi.Moshi
import org.junit.Assert.assertThrows
import org.junit.Test

class OwnSocialDataExportTest {
    private val adapter = Moshi.Builder()
        .build()
        .adapter(OwnSocialDataExport::class.java)

    @Test
    fun jsonRoundTripsTextAndDisclosesTheExactPartialScopeWithoutSensitiveFields() {
        val export = OwnSocialDataExport(
            schemaVersion = OwnSocialDataExport.CURRENT_SCHEMA_VERSION,
            exportedAtEpochMillis = 1_700_000_000_000L,
            profile = OwnSocialDataExportProfile(
                username = "usuario_prueba",
                bio = "Línea uno\n\"Línea dos\"",
                publicProfileEnabled = true
            ),
            publicPosts = listOf(
                OwnSocialDataExportPost(
                    postId = "public_post_${"a".repeat(32)}",
                    text = "Texto propio con comillas: \"hola\"",
                    visibility = PublicPost.PUBLIC_VISIBILITY,
                    createdAtEpochMillis = 1_699_999_000_000L,
                    updatedAtEpochMillis = 1_699_999_100_000L,
                    mediaType = OwnSocialDataExportPost.MEDIA_IMAGE
                )
            ),
            omittedPostReferenceCount = 1
        )

        val json = export.toPrettyJson()
        val parsed = adapter.fromJson(json)

        assertThat(parsed).isEqualTo(export)
        assertThat(json).contains("\"schema_version\": 1")
        assertThat(json).contains("\"complete_account_export\": false")
        assertThat(json).contains("\"importable\": false")
        assertThat(json).contains("\"maximum_public_posts\": 60")
        assertThat(json).contains("\"media_files_included\": false")
        assertThat(json).contains("\"media_type\": \"image\"")
        assertThat(json).contains("\\n")
        assertThat(json).contains("\\\"hola\\\"")
        assertThat(json).doesNotContain("user_id")
        assertThat(json).doesNotContain("email")
        assertThat(json).doesNotContain("groupId")
        assertThat(json).doesNotContain("groupInviteCode")
        assertThat(json).doesNotContain("avatar_url")
        assertThat(json).doesNotContain("image_path")
        assertThat(json).doesNotContain("video_path")
        assertThat(json).doesNotContain("downloadUrl")
    }

    @Test
    fun exportCannotExceedIndexLimitOrClaimToIncludeMediaBytes() {
        val tooManyPosts = (0 until OwnSocialDataExport.MAX_PUBLIC_POSTS + 1).map { index ->
            OwnSocialDataExportPost(
                postId = "public_post_${index.toString().padStart(32, '0')}",
                text = "Publicación propia $index",
                visibility = PublicPost.PUBLIC_VISIBILITY,
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
                mediaType = OwnSocialDataExportPost.MEDIA_NONE
            )
        }

        assertThrows(IllegalArgumentException::class.java) {
            OwnSocialDataExport(
                schemaVersion = OwnSocialDataExport.CURRENT_SCHEMA_VERSION,
                exportedAtEpochMillis = 1_000L,
                profile = null,
                publicPosts = tooManyPosts,
                omittedPostReferenceCount = 0
            )
        }

        assertThrows(IllegalArgumentException::class.java) {
            OwnSocialDataExportPost(
                postId = "public_post_${"b".repeat(32)}",
                text = "Publicación propia",
                visibility = PublicPost.PUBLIC_VISIBILITY,
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
                mediaType = OwnSocialDataExportPost.MEDIA_VIDEO,
                mediaIncluded = true
            )
        }
    }
}
