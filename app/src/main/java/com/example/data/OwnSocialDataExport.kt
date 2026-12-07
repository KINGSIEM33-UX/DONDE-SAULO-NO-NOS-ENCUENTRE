package com.example.data

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi

@JsonClass(generateAdapter = true)
data class OwnSocialDataExport(
    @Json(name = "schema_version") val schemaVersion: Int,
    @Json(name = "exported_at_epoch_millis") val exportedAtEpochMillis: Long,
    @Json(name = "profile") val profile: OwnSocialDataExportProfile?,
    @Json(name = "public_posts") val publicPosts: List<OwnSocialDataExportPost>,
    @Json(name = "omitted_post_reference_count") val omittedPostReferenceCount: Int,
    @Json(name = "scope") val scope: OwnSocialDataExportScope = OwnSocialDataExportScope()
) {
    init {
        require(schemaVersion == CURRENT_SCHEMA_VERSION)
        require(exportedAtEpochMillis >= 0L)
        require(publicPosts.size <= MAX_PUBLIC_POSTS)
        require(omittedPostReferenceCount >= 0)
    }

    fun toPrettyJson(): String = ownSocialDataExportJsonAdapter.toJson(this)

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val MAX_PUBLIC_POSTS = 60
    }
}

@JsonClass(generateAdapter = true)
data class OwnSocialDataExportProfile(
    @Json(name = "username") val username: String,
    @Json(name = "bio") val bio: String,
    @Json(name = "public_profile_enabled") val publicProfileEnabled: Boolean
) {
    init {
        require(username.length <= PublicProfile.MAX_USERNAME_LENGTH)
        require(bio.length <= PublicProfile.MAX_BIO_LENGTH)
    }
}

@JsonClass(generateAdapter = true)
data class OwnSocialDataExportPost(
    @Json(name = "post_id") val postId: String,
    @Json(name = "text") val text: String,
    @Json(name = "visibility") val visibility: String,
    @Json(name = "created_at_epoch_millis") val createdAtEpochMillis: Long,
    @Json(name = "updated_at_epoch_millis") val updatedAtEpochMillis: Long,
    @Json(name = "media_type") val mediaType: String,
    @Json(name = "media_included") val mediaIncluded: Boolean = false
) {
    init {
        require(isValidPublicPostId(postId))
        require(text.length <= PublicPost.MAX_TEXT_LENGTH)
        require(visibility == PublicPost.PUBLIC_VISIBILITY)
        require(createdAtEpochMillis >= 0L && updatedAtEpochMillis >= createdAtEpochMillis)
        require(mediaType in setOf(MEDIA_NONE, MEDIA_IMAGE, MEDIA_VIDEO))
        require(!mediaIncluded)
    }

    companion object {
        const val MEDIA_NONE = "none"
        const val MEDIA_IMAGE = "image"
        const val MEDIA_VIDEO = "video"
    }
}

@JsonClass(generateAdapter = true)
data class OwnSocialDataExportScope(
    @Json(name = "included") val included: List<String> = listOf(
        "Tu nombre de usuario social y biografía.",
        "El estado de visibilidad de tu perfil público.",
        "El texto y las fechas de tus publicaciones públicas propias que conserva el índice del feed."
    ),
    @Json(name = "excluded") val excluded: List<String> = listOf(
        "Publicaciones anteriores al límite del índice, si las hubiera.",
        "Fotos, vídeos, URLs de descarga y rutas de almacenamiento.",
        "Mensajes directos, contenido de grupos y datos de otras personas.",
        "Comentarios, respuestas, likes, guardados, seguidores, bloqueos, silencios y denuncias.",
        "Correo, identificadores de cuenta, datos bíblicos y almacenamiento local del dispositivo."
    ),
    @Json(name = "maximum_public_posts") val maximumPublicPosts: Int = OwnSocialDataExport.MAX_PUBLIC_POSTS,
    @Json(name = "media_files_included") val mediaFilesIncluded: Boolean = false,
    @Json(name = "complete_account_export") val completeAccountExport: Boolean = false,
    @Json(name = "importable") val importable: Boolean = false,
    @Json(name = "history_limit_note") val historyLimitNote: String =
        "El índice del feed conserva como máximo las 60 publicaciones más recientes; este archivo no garantiza el historial completo."
)

private val ownSocialDataExportJsonAdapter = Moshi.Builder()
    .build()
    .adapter(OwnSocialDataExport::class.java)
    .indent("  ")
    .serializeNulls()
