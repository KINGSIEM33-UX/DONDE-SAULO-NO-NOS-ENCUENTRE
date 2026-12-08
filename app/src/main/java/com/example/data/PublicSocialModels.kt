package com.example.data

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import java.net.URI
import java.util.Locale

@IgnoreExtraProperties
data class PublicProfile(
    @DocumentId val id: String = "",
    val schemaVersion: Long = CURRENT_SCHEMA_VERSION,
    val userId: String = "",
    val username: String = "",
    val usernameLower: String = "",
    val bio: String = "",
    val avatarUrl: String = "",
    val discoverable: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun belongsTo(userId: String): Boolean =
        userId.isNotBlank() && id == userId && this.userId == userId &&
            schemaVersion == CURRENT_SCHEMA_VERSION && discoverable

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1L
        const val MAX_USERNAME_LENGTH = 60
        const val MAX_BIO_LENGTH = 300
        const val MAX_AVATAR_URL_LENGTH = 500

        fun fromPrivateProfile(
            privateProfile: UserProfile,
            userId: String,
            createdAt: Any = FieldValue.serverTimestamp()
        ): Map<String, Any> {
            val cleanUserId = userId.trim()
            require(isValidSocialId(cleanUserId)) { "La cuenta no es válida" }
            val cleanUsername = privateProfile.username.trim().take(MAX_USERNAME_LENGTH).ifBlank { "Usuario" }
            require(isValidPublicHandle(cleanUsername)) {
                "El nombre público debe tener entre 2 y 60 letras, números, puntos, guiones o guiones bajos"
            }
            val cleanAvatar = sanitizePublicAvatarUrl(privateProfile.avatarUrl)
            return mapOf(
                "schemaVersion" to CURRENT_SCHEMA_VERSION,
                "userId" to cleanUserId,
                "username" to cleanUsername,
                "usernameLower" to cleanUsername.lowercase(Locale.ROOT),
                "bio" to privateProfile.bio.trim().take(MAX_BIO_LENGTH),
                "avatarUrl" to cleanAvatar,
                "discoverable" to true,
                "createdAt" to createdAt,
                "updatedAt" to FieldValue.serverTimestamp()
            )
        }

        fun sanitizePublicAvatarUrl(value: String): String {
            val clean = value.trim()
            if (clean.isBlank() || clean.length > MAX_AVATAR_URL_LENGTH) return ""
            val uri = runCatching { URI(clean) }.getOrNull() ?: return ""
            if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank() ||
                uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null
            ) return ""
            return clean.replaceFirst(Regex("^https://", RegexOption.IGNORE_CASE), "https://")
        }
    }
}

@IgnoreExtraProperties
data class PublicProfileHandle(
    @DocumentId val id: String = "",
    val schemaVersion: Long = CURRENT_SCHEMA_VERSION,
    val usernameLower: String = "",
    val userId: String = ""
) {
    fun belongsTo(usernameLower: String, userId: String): Boolean =
        this.id == usernameLower && this.usernameLower == usernameLower &&
            this.userId == userId && schemaVersion == CURRENT_SCHEMA_VERSION &&
            isValidPublicHandle(usernameLower) && isValidSocialId(userId)

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1L

        fun toCreateMap(profile: PublicProfile): Map<String, Any> =
            toCreateMap(profile.usernameLower, profile.userId)

        fun toCreateMap(usernameLower: String, userId: String): Map<String, Any> {
            require(isValidPublicHandle(usernameLower) && isValidSocialId(userId)) {
                "El perfil público no es válido para el índice de búsqueda"
            }
            return mapOf(
                "schemaVersion" to CURRENT_SCHEMA_VERSION,
                "usernameLower" to usernameLower,
                "userId" to userId
            )
        }
    }
}

@IgnoreExtraProperties
data class FollowingEntry(
    @DocumentId val id: String = "",
    val followerId: String = "",
    val followedId: String = "",
    val followedUsername: String = "",
    val followedAvatarUrl: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
) {
    fun belongsTo(followerId: String, followedId: String): Boolean =
        followerId.isNotBlank() && followedId.isNotBlank() &&
            this.followerId == followerId && this.followedId == followedId &&
            id == followedId && followerId != followedId

    fun toCreateMap(authenticatedUserId: String, profile: PublicProfile): Map<String, Any> {
        val follower = authenticatedUserId.trim()
        val followed = profile.userId.trim()
        require(isValidSocialId(follower)) { "La cuenta que sigue no es válida" }
        require(profile.belongsTo(followed) && isValidSocialId(followed)) {
            "Sólo se pueden seguir perfiles públicos disponibles"
        }
        require(follower != followed) { "No puedes seguir tu propia cuenta" }
        return mapOf(
            "followerId" to follower,
            "followedId" to followed,
            "followedUsername" to profile.username.trim().take(PublicProfile.MAX_USERNAME_LENGTH).ifBlank { "Usuario" },
            "followedAvatarUrl" to PublicProfile.sanitizePublicAvatarUrl(profile.avatarUrl),
            "createdAt" to FieldValue.serverTimestamp()
        )
    }
}

data class PublicFeedPreferences(
    val viewerId: String,
    val mutedAuthorIds: Set<String>
) {
    companion object {
        const val DOCUMENT_ID = "public"
        const val CURRENT_SCHEMA_VERSION = 1L
        const val MAX_MUTED_PUBLIC_AUTHORS = 20
        private val STORED_FIELDS = setOf("schemaVersion", "viewerId", "mutedAuthorIds", "updatedAt")

        fun fromStoredFields(
            documentId: String,
            viewerId: String,
            fields: Map<String, Any?>
        ): PublicFeedPreferences {
            val cleanViewerId = viewerId.trim()
            require(documentId == DOCUMENT_ID && isValidSocialId(cleanViewerId)) {
                "Las preferencias del feed público no son válidas"
            }
            require(fields.keys == STORED_FIELDS) { "Las preferencias del feed público tienen campos no válidos" }
            require(fields["schemaVersion"] == CURRENT_SCHEMA_VERSION) {
                "La versión de las preferencias del feed público no es válida"
            }
            require(fields["viewerId"] == cleanViewerId) { "Las preferencias no pertenecen a esta cuenta" }
            require(fields["updatedAt"] is Timestamp) { "La fecha de preferencias no es válida" }

            val rawMutedIds = fields["mutedAuthorIds"] as? List<*>
                ?: error("La lista de cuentas silenciadas no es válida")
            require(rawMutedIds.size <= MAX_MUTED_PUBLIC_AUTHORS) {
                "La lista de cuentas silenciadas supera el límite permitido"
            }
            val mutedIds = rawMutedIds.filterIsInstance<String>()
            require(mutedIds.size == rawMutedIds.size && mutedIds.all {
                isValidSocialId(it) && it != cleanViewerId
            }) { "La lista de cuentas silenciadas contiene IDs no válidos" }
            require(mutedIds.distinct().size == mutedIds.size) {
                "La lista de cuentas silenciadas contiene duplicados"
            }
            return PublicFeedPreferences(cleanViewerId, mutedIds.toSet())
        }

        fun toWriteMap(viewerId: String, mutedAuthorIds: Set<String>): Map<String, Any> {
            val cleanViewerId = viewerId.trim()
            val cleanMutedIds = mutedAuthorIds.map { it.trim() }.toSet()
            require(isValidSocialId(cleanViewerId) && cleanMutedIds.size <= MAX_MUTED_PUBLIC_AUTHORS &&
                cleanMutedIds.all { isValidSocialId(it) && it != cleanViewerId }) {
                "Las preferencias del feed público no son válidas"
            }
            return mapOf(
                "schemaVersion" to CURRENT_SCHEMA_VERSION,
                "viewerId" to cleanViewerId,
                "mutedAuthorIds" to cleanMutedIds.sorted(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
        }
    }
}

@IgnoreExtraProperties
data class PublicPost(
    @DocumentId val id: String = "",
    val schemaVersion: Long = CURRENT_SCHEMA_VERSION,
    val authorId: String = "",
    val authorName: String = "",
    val authorAvatarUrl: String = "",
    val text: String = "",
    val imagePath: String = "",
    val videoPath: String = "",
    val videoDurationMillis: Long = 0L,
    val visibility: String = PUBLIC_VISIBILITY,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun isValidPublicPost(): Boolean =
        isValidPublicPostId(id) && schemaVersion == CURRENT_SCHEMA_VERSION &&
            isValidSocialId(authorId) && authorName.isNotBlank() && authorName.length <= PublicProfile.MAX_USERNAME_LENGTH &&
            authorAvatarUrl.length <= PublicProfile.MAX_AVATAR_URL_LENGTH &&
            (authorAvatarUrl.isBlank() || PublicProfile.sanitizePublicAvatarUrl(authorAvatarUrl) == authorAvatarUrl) &&
            text.length <= MAX_TEXT_LENGTH && (text.isNotBlank() || imagePath.isNotBlank() || videoPath.isNotBlank()) &&
            !(imagePath.isNotBlank() && videoPath.isNotBlank()) &&
            (imagePath.isBlank() || imagePath == imageStoragePath(authorId, id)) &&
            ((videoPath.isBlank() && videoDurationMillis == 0L) ||
                (videoPath == videoStoragePath(authorId, id) &&
                    videoDurationMillis in MIN_VIDEO_DURATION_MILLIS..MAX_VIDEO_DURATION_MILLIS)) &&
            visibility == PUBLIC_VISIBILITY

    fun toCreateMap(
        authenticatedUserId: String,
        publicProfile: PublicProfile,
        content: String,
        postImagePath: String = "",
        postVideoPath: String = "",
        postVideoDurationMillis: Long = 0L
    ): Map<String, Any> {
        val uid = authenticatedUserId.trim()
        val cleanText = content.trim()
        val cleanImagePath = postImagePath.trim()
        val cleanVideoPath = postVideoPath.trim()
        require(isValidSocialId(uid) && publicProfile.belongsTo(uid)) {
            "Activa tu perfil público antes de publicar"
        }
        require(cleanText.length <= MAX_TEXT_LENGTH &&
            (cleanText.isNotBlank() || cleanImagePath.isNotBlank() || cleanVideoPath.isNotBlank())) {
            "Escribe un texto o añade una foto o vídeo; el texto no puede superar $MAX_TEXT_LENGTH caracteres"
        }
        require(cleanImagePath.isBlank() ||
            (isValidPublicPostId(id) && cleanImagePath == imageStoragePath(uid, id))
        ) { "La ruta de imagen de la publicación no es válida" }
        require((cleanVideoPath.isBlank() && postVideoDurationMillis == 0L) ||
            (isValidPublicPostId(id) && cleanVideoPath == videoStoragePath(uid, id) &&
                postVideoDurationMillis in MIN_VIDEO_DURATION_MILLIS..MAX_VIDEO_DURATION_MILLIS)
        ) { "La ruta o duración del vídeo de la publicación no es válida" }
        require(cleanImagePath.isBlank() || cleanVideoPath.isBlank()) {
            "Una publicación solo puede incluir una foto o un vídeo"
        }
        val payload = mutableMapOf<String, Any>(
            "schemaVersion" to CURRENT_SCHEMA_VERSION,
            "authorId" to uid,
            "authorName" to publicProfile.username.trim().take(PublicProfile.MAX_USERNAME_LENGTH).ifBlank { "Usuario" },
            "authorAvatarUrl" to PublicProfile.sanitizePublicAvatarUrl(publicProfile.avatarUrl),
            "text" to cleanText,
            "visibility" to PUBLIC_VISIBILITY,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        if (cleanImagePath.isNotBlank()) payload["imagePath"] = cleanImagePath
        if (cleanVideoPath.isNotBlank()) {
            payload["videoPath"] = cleanVideoPath
            payload["videoDurationMillis"] = postVideoDurationMillis
        }
        return payload
    }

    fun toEditUpdateMap(content: String, allowBlank: Boolean = false): Map<String, Any> {
        val cleanText = content.trim()
        require((cleanText.isNotBlank() || allowBlank) && cleanText.length <= MAX_TEXT_LENGTH) {
            "Escribe un texto de hasta $MAX_TEXT_LENGTH caracteres"
        }
        return mapOf(
            "text" to cleanText,
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1L
        const val PUBLIC_VISIBILITY = "PUBLIC"
        const val MAX_TEXT_LENGTH = 2000
        const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
        const val MAX_VIDEO_BYTES = 50L * 1024 * 1024
        const val MIN_VIDEO_DURATION_MILLIS = 1_000L
        const val MAX_VIDEO_DURATION_MILLIS = 60_000L
        const val MAX_VIDEO_SIDE_PIXELS = 3_840
        const val MAX_VIDEO_TOTAL_PIXELS = 8_294_400L
        const val PUBLIC_POST_VIDEO_CONTENT_TYPE = "video/mp4"
        val ALLOWED_IMAGE_CONTENT_TYPES = setOf("image/jpeg", "image/png", "image/webp")

        fun imageStoragePath(authorId: String, postId: String): String {
            require(isValidSocialId(authorId) && isValidPublicPostId(postId)) {
                "La ruta de imagen de la publicación no es válida"
            }
            return "public-posts/$authorId/$postId/image"
        }

        fun videoStoragePath(authorId: String, postId: String): String {
            require(isValidSocialId(authorId) && isValidPublicPostId(postId)) {
                "La ruta de vídeo de la publicación no es válida"
            }
            return "public-posts/$authorId/$postId/video"
        }
    }
}

@IgnoreExtraProperties
data class PublicStoryShare(
    @DocumentId val id: String = "",
    val schemaVersion: Long = CURRENT_SCHEMA_VERSION,
    val authorId: String = "",
    val authorName: String = "",
    val authorAvatarUrl: String = "",
    val postId: String = "",
    val storyText: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    val mediaId: String = "",
    val mediaType: String = "",
    val mediaPath: String = "",
    val videoDurationMillis: Long = 0L
) {
    val isTextStory: Boolean
        get() = schemaVersion == TEXT_SCHEMA_VERSION

    val isMediaStory: Boolean
        get() = schemaVersion == MEDIA_SCHEMA_VERSION

    val isPostStory: Boolean
        get() = schemaVersion == CURRENT_SCHEMA_VERSION

    val expiresAt: Timestamp?
        get() = createdAt?.let { Timestamp(it.seconds + DURATION_MILLIS / 1000, it.nanoseconds) }

    fun belongsTo(expectedAuthorId: String): Boolean {
        val uid = expectedAuthorId.trim()
        if (!isValidSocialId(uid) || id != uid || authorId != uid) return false
        val created = createdAt?.toDate()?.time ?: return false
        val expires = expiresAt?.toDate()?.time ?: return false
        val duration = expires - created
        val contentIsValid = when (schemaVersion) {
            CURRENT_SCHEMA_VERSION -> isValidPublicPostId(postId) && storyText.isEmpty() &&
                mediaId.isEmpty() && mediaType.isEmpty() && mediaPath.isEmpty() && videoDurationMillis == 0L
            TEXT_SCHEMA_VERSION -> postId.isEmpty() && storyText.isNotBlank() &&
                storyText == storyText.trim() && storyText.length <= MAX_TEXT_LENGTH &&
                mediaId.isEmpty() && mediaType.isEmpty() && mediaPath.isEmpty() && videoDurationMillis == 0L
            MEDIA_SCHEMA_VERSION -> postId.isEmpty() && storyText.isEmpty() &&
                isValidPublicStoryMediaId(mediaId) && mediaType in MEDIA_TYPES &&
                mediaPath == mediaStoragePath(uid, mediaId, mediaType) &&
                if (mediaType == IMAGE_MEDIA_TYPE) videoDurationMillis == 0L
                else videoDurationMillis in PublicPost.MIN_VIDEO_DURATION_MILLIS..PublicPost.MAX_VIDEO_DURATION_MILLIS
            else -> false
        }
        return contentIsValid &&
            authorName.isNotBlank() && authorName.length <= PublicProfile.MAX_USERNAME_LENGTH &&
            authorAvatarUrl.length <= PublicProfile.MAX_AVATAR_URL_LENGTH &&
            (authorAvatarUrl.isBlank() || PublicProfile.sanitizePublicAvatarUrl(authorAvatarUrl) == authorAvatarUrl) &&
            duration == DURATION_MILLIS
    }

    fun isActiveAt(nowMillis: Long = System.currentTimeMillis()): Boolean =
        belongsTo(authorId) && (expiresAt?.toDate()?.time ?: Long.MIN_VALUE) > nowMillis

    companion object {
        const val COLLECTION = "public_story_shares"
        const val CURRENT_SCHEMA_VERSION = 1L
        const val TEXT_SCHEMA_VERSION = 2L
        const val MEDIA_SCHEMA_VERSION = 3L
        const val IMAGE_MEDIA_TYPE = "IMAGE"
        const val VIDEO_MEDIA_TYPE = "VIDEO"
        const val MAX_TEXT_LENGTH = 500
        const val DURATION_MILLIS = 24L * 60 * 60 * 1000
        private val MEDIA_TYPES = setOf(IMAGE_MEDIA_TYPE, VIDEO_MEDIA_TYPE)
        private val POST_STORED_FIELDS = setOf(
            "schemaVersion", "authorId", "authorName", "authorAvatarUrl", "postId", "createdAt"
        )
        private val TEXT_STORED_FIELDS = setOf(
            "schemaVersion", "authorId", "authorName", "authorAvatarUrl", "text", "createdAt"
        )
        private val MEDIA_STORED_FIELDS = setOf(
            "schemaVersion", "authorId", "authorName", "authorAvatarUrl", "mediaId", "mediaType",
            "mediaPath", "videoDurationMillis", "createdAt"
        )

        fun isValidPublicStoryMediaId(mediaId: String): Boolean =
            mediaId.matches(Regex("^public_story_[a-f0-9]{32}$"))

        fun mediaStoragePath(authorId: String, mediaId: String, mediaType: String): String {
            require(isValidSocialId(authorId) && isValidPublicStoryMediaId(mediaId) && mediaType in MEDIA_TYPES) {
                "La ruta del medio de la historia no es válida"
            }
            val assetName = if (mediaType == IMAGE_MEDIA_TYPE) "image" else "video"
            return "public-stories/$authorId/$mediaId/$assetName"
        }

        fun fromStoredFields(documentId: String, fields: Map<String, Any?>): PublicStoryShare {
            val version = fields["schemaVersion"] as? Long
                ?: throw IllegalArgumentException("La versión de la historia pública no es válida")
            val share = when (version) {
                CURRENT_SCHEMA_VERSION -> {
                    require(fields.keys == POST_STORED_FIELDS) {
                        "La historia pública contiene campos no válidos"
                    }
                    PublicStoryShare(
                        id = documentId,
                        schemaVersion = version,
                        authorId = fields["authorId"] as? String ?: error("El autor de la historia no es válido"),
                        authorName = fields["authorName"] as? String ?: error("El nombre de la historia no es válido"),
                        authorAvatarUrl = fields["authorAvatarUrl"] as? String
                            ?: error("El avatar de la historia no es válido"),
                        postId = fields["postId"] as? String
                            ?: error("La publicación de la historia no es válida"),
                        createdAt = fields["createdAt"] as? Timestamp
                            ?: error("La fecha de la historia no es válida")
                    )
                }
                TEXT_SCHEMA_VERSION -> {
                    require(fields.keys == TEXT_STORED_FIELDS) {
                        "La historia pública contiene campos no válidos"
                    }
                    PublicStoryShare(
                        id = documentId,
                        schemaVersion = version,
                        authorId = fields["authorId"] as? String ?: error("El autor de la historia no es válido"),
                        authorName = fields["authorName"] as? String ?: error("El nombre de la historia no es válido"),
                        authorAvatarUrl = fields["authorAvatarUrl"] as? String
                            ?: error("El avatar de la historia no es válido"),
                        storyText = fields["text"] as? String
                            ?: error("El texto de la historia no es válido"),
                        createdAt = fields["createdAt"] as? Timestamp
                            ?: error("La fecha de la historia no es válida")
                    )
                }
                MEDIA_SCHEMA_VERSION -> {
                    require(fields.keys == MEDIA_STORED_FIELDS) {
                        "La historia multimedia contiene campos no válidos"
                    }
                    PublicStoryShare(
                        id = documentId,
                        schemaVersion = version,
                        authorId = fields["authorId"] as? String ?: error("El autor de la historia no es válido"),
                        authorName = fields["authorName"] as? String ?: error("El nombre de la historia no es válido"),
                        authorAvatarUrl = fields["authorAvatarUrl"] as? String
                            ?: error("El avatar de la historia no es válido"),
                        mediaId = fields["mediaId"] as? String ?: error("El medio de la historia no es válido"),
                        mediaType = fields["mediaType"] as? String ?: error("El tipo de medio no es válido"),
                        mediaPath = fields["mediaPath"] as? String ?: error("La ruta del medio no es válida"),
                        videoDurationMillis = fields["videoDurationMillis"] as? Long
                            ?: error("La duración del vídeo no es válida"),
                        createdAt = fields["createdAt"] as? Timestamp
                            ?: error("La fecha de la historia no es válida")
                    )
                }
                else -> throw IllegalArgumentException("La versión de la historia pública no es válida")
            }
            require(share.belongsTo(documentId)) { "La historia pública no coincide con su autor o ruta" }
            return share
        }

        fun toCreateMap(
            authenticatedUserId: String,
            post: PublicPost
        ): Map<String, Any> {
            val uid = authenticatedUserId.trim()
            require(isValidSocialId(uid) && post.isValidPublicPost() && post.authorId == uid) {
                "Solo puedes compartir una publicación pública propia como historia"
            }
            return mapOf(
                "schemaVersion" to CURRENT_SCHEMA_VERSION,
                "authorId" to uid,
                "authorName" to post.authorName,
                "authorAvatarUrl" to post.authorAvatarUrl,
                "postId" to post.id,
                "createdAt" to FieldValue.serverTimestamp()
            )
        }

        fun toTextCreateMap(
            authenticatedUserId: String,
            profile: PublicProfile,
            text: String
        ): Map<String, Any> {
            val uid = authenticatedUserId.trim()
            val cleanText = text.trim()
            val cleanAvatar = PublicProfile.sanitizePublicAvatarUrl(profile.avatarUrl)
            require(isValidSocialId(uid) && profile.belongsTo(uid) &&
                isValidPublicHandle(profile.username) && cleanAvatar == profile.avatarUrl
            ) {
                "Activa un perfil público válido para crear una historia"
            }
            require(cleanText.isNotBlank() && cleanText.length <= MAX_TEXT_LENGTH) {
                "La historia debe tener entre 1 y $MAX_TEXT_LENGTH caracteres"
            }
            return mapOf(
                "schemaVersion" to TEXT_SCHEMA_VERSION,
                "authorId" to uid,
                "authorName" to profile.username,
                "authorAvatarUrl" to profile.avatarUrl,
                "text" to cleanText,
                "createdAt" to FieldValue.serverTimestamp()
            )
        }

        fun toImageCreateMap(
            authenticatedUserId: String,
            profile: PublicProfile,
            mediaId: String
        ): Map<String, Any> = toMediaCreateMap(
            authenticatedUserId, profile, mediaId, IMAGE_MEDIA_TYPE, videoDurationMillis = 0L
        )

        fun toVideoCreateMap(
            authenticatedUserId: String,
            profile: PublicProfile,
            mediaId: String,
            videoDurationMillis: Long
        ): Map<String, Any> = toMediaCreateMap(
            authenticatedUserId, profile, mediaId, VIDEO_MEDIA_TYPE, videoDurationMillis
        )

        private fun toMediaCreateMap(
            authenticatedUserId: String,
            profile: PublicProfile,
            mediaId: String,
            mediaType: String,
            videoDurationMillis: Long
        ): Map<String, Any> {
            val uid = authenticatedUserId.trim()
            val cleanAvatar = PublicProfile.sanitizePublicAvatarUrl(profile.avatarUrl)
            require(isValidSocialId(uid) && profile.belongsTo(uid) &&
                isValidPublicHandle(profile.username) && cleanAvatar == profile.avatarUrl
            ) {
                "Activa un perfil público válido para crear una historia"
            }
            val mediaPath = mediaStoragePath(uid, mediaId, mediaType)
            require(if (mediaType == IMAGE_MEDIA_TYPE) videoDurationMillis == 0L
                else videoDurationMillis in PublicPost.MIN_VIDEO_DURATION_MILLIS..PublicPost.MAX_VIDEO_DURATION_MILLIS
            ) { "La duración del medio de la historia no es válida" }
            return mapOf(
                "schemaVersion" to MEDIA_SCHEMA_VERSION,
                "authorId" to uid,
                "authorName" to profile.username,
                "authorAvatarUrl" to profile.avatarUrl,
                "mediaId" to mediaId,
                "mediaType" to mediaType,
                "mediaPath" to mediaPath,
                "videoDurationMillis" to videoDurationMillis,
                "createdAt" to FieldValue.serverTimestamp()
            )
        }
    }
}

@IgnoreExtraProperties
data class PublicPostLike(
    @DocumentId val id: String = "",
    val schemaVersion: Long = CURRENT_SCHEMA_VERSION,
    val userId: String = "",
    val postId: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun matchesOwnerAndPost(expectedUserId: String, expectedPostId: String): Boolean {
        val cleanUserId = expectedUserId.trim()
        val cleanPostId = expectedPostId.trim()
        return isValidSocialId(cleanUserId) && isValidPublicPostId(cleanPostId) &&
            schemaVersion == CURRENT_SCHEMA_VERSION &&
            id == cleanUserId && userId == cleanUserId && postId == cleanPostId
    }

    fun toCreateMap(authenticatedUserId: String, postId: String): Map<String, Any> {
        val uid = authenticatedUserId.trim()
        val cleanPostId = postId.trim()
        require(isValidSocialId(uid)) { "La cuenta autenticada no es válida" }
        require(isValidPublicPostId(cleanPostId)) { "La publicación pública no es válida" }
        return mapOf(
            "schemaVersion" to CURRENT_SCHEMA_VERSION,
            "userId" to uid,
            "postId" to cleanPostId,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1L
    }
}

@IgnoreExtraProperties
data class PublicPostComment(
    @DocumentId val id: String = "",
    val schemaVersion: Long = CURRENT_SCHEMA_VERSION,
    val postId: String = "",
    val parentCommentId: String = "",
    val authorId: String = "",
    val authorName: String = "",
    val authorAvatarUrl: String = "",
    val text: String = "",
    val isDeleted: Boolean = false,
    val removedBy: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun belongsToConversation(expectedPostId: String, expectedParentCommentId: String): Boolean {
        val cleanPostId = expectedPostId.trim()
        val cleanParentId = expectedParentCommentId.trim()
        return isValidPublicPostCommentId(id) && schemaVersion == CURRENT_SCHEMA_VERSION &&
            isValidPublicPostId(cleanPostId) && postId == cleanPostId &&
            (cleanParentId.isEmpty() || isValidPublicPostCommentId(cleanParentId)) &&
            parentCommentId == cleanParentId && isValidSocialId(authorId) &&
            isValidPublicHandle(authorName) && authorAvatarUrl.length <= PublicProfile.MAX_AVATAR_URL_LENGTH &&
            (authorAvatarUrl.isBlank() || PublicProfile.sanitizePublicAvatarUrl(authorAvatarUrl) == authorAvatarUrl) &&
            (removedBy.isBlank() || (isDeleted && isValidSocialId(removedBy))) &&
            (if (isDeleted) text.isEmpty() else
                text.isNotBlank() && text.length <= PublicPostCommentsPaging.MAX_TEXT_LENGTH)
    }

    fun toCreateMap(
        authenticatedUserId: String,
        publicProfile: PublicProfile,
        expectedPostId: String,
        replyToCommentId: String = "",
        commentText: String
    ): Map<String, Any> {
        val uid = authenticatedUserId.trim()
        val cleanPostId = expectedPostId.trim()
        val cleanParentId = replyToCommentId.trim()
        val cleanText = commentText.trim()
        require(isValidSocialId(uid) && publicProfile.belongsTo(uid) &&
            isValidPublicHandle(publicProfile.username) &&
            publicProfile.usernameLower == publicProfile.username.lowercase(Locale.ROOT) &&
            PublicProfile.sanitizePublicAvatarUrl(publicProfile.avatarUrl) == publicProfile.avatarUrl
        ) { "Activa un perfil público válido para comentar" }
        require(isValidPublicPostId(cleanPostId)) { "La publicación pública no es válida" }
        require(cleanParentId.isEmpty() || isValidPublicPostCommentId(cleanParentId)) {
            "El comentario al que respondes no es válido"
        }
        require(cleanText.isNotBlank() && cleanText.length <= PublicPostCommentsPaging.MAX_TEXT_LENGTH) {
            "El comentario debe tener entre 1 y ${PublicPostCommentsPaging.MAX_TEXT_LENGTH} caracteres"
        }
        return mapOf(
            "schemaVersion" to CURRENT_SCHEMA_VERSION,
            "postId" to cleanPostId,
            "parentCommentId" to cleanParentId,
            "authorId" to uid,
            "authorName" to publicProfile.username,
            "authorAvatarUrl" to publicProfile.avatarUrl,
            "text" to cleanText,
            "isDeleted" to false,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1L
    }
}

/**
 * Public, text-free cursor metadata for a comment. Conversation queries list only these
 * rows; each comment body is fetched separately so Rules can deny a blocked author without
 * making the entire comments query fail or exposing that author's text in a list response.
 */
data class PublicPostCommentIndex(
    val schemaVersion: Long = CURRENT_SCHEMA_VERSION,
    val postId: String = "",
    val parentCommentId: String = "",
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
) {
    fun belongsToConversation(
        documentId: String,
        expectedPostId: String,
        expectedParentCommentId: String
    ): Boolean {
        val cleanPostId = expectedPostId.trim()
        val cleanParentId = expectedParentCommentId.trim()
        return isValidPublicPostCommentId(documentId) &&
            schemaVersion == CURRENT_SCHEMA_VERSION &&
            isValidPublicPostId(cleanPostId) && postId == cleanPostId &&
            (cleanParentId.isEmpty() || isValidPublicPostCommentId(cleanParentId)) &&
            parentCommentId == cleanParentId && createdAt != null && updatedAt != null &&
            updatedAt >= createdAt
    }

    fun matches(comment: PublicPostComment): Boolean =
        postId == comment.postId && parentCommentId == comment.parentCommentId &&
            createdAt == comment.createdAt && updatedAt == comment.updatedAt

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1L

        fun toCreateMap(postId: String, parentCommentId: String): Map<String, Any> = mapOf(
            "schemaVersion" to CURRENT_SCHEMA_VERSION,
            "postId" to postId,
            "parentCommentId" to parentCommentId,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }
}

internal fun parsePublicPostCommentIndex(
    documentId: String,
    expectedPostId: String,
    expectedParentCommentId: String,
    fields: Map<String, Any?>
): PublicPostCommentIndex? {
    if (fields.keys != PUBLIC_POST_COMMENT_INDEX_FIELDS) return null
    val index = PublicPostCommentIndex(
        schemaVersion = fields["schemaVersion"] as? Long ?: return null,
        postId = fields["postId"] as? String ?: return null,
        parentCommentId = fields["parentCommentId"] as? String ?: return null,
        createdAt = fields["createdAt"] as? Timestamp ?: return null,
        updatedAt = fields["updatedAt"] as? Timestamp ?: return null
    )
    return index.takeIf { it.belongsToConversation(documentId, expectedPostId, expectedParentCommentId) }
}

private val PUBLIC_POST_COMMENT_INDEX_FIELDS = setOf(
    "schemaVersion", "postId", "parentCommentId", "createdAt", "updatedAt"
)

internal fun parsePublicPostComment(
    documentId: String,
    expectedPostId: String,
    expectedParentCommentId: String,
    fields: Map<String, Any?>
): PublicPostComment? {
    if (fields.keys != PUBLIC_POST_COMMENT_FIELDS && fields.keys != PUBLIC_POST_COMMENT_FIELDS_WITH_REMOVED_BY) return null
    val comment = PublicPostComment(
        id = documentId,
        schemaVersion = fields["schemaVersion"] as? Long ?: return null,
        postId = fields["postId"] as? String ?: return null,
        parentCommentId = fields["parentCommentId"] as? String ?: return null,
        authorId = fields["authorId"] as? String ?: return null,
        authorName = fields["authorName"] as? String ?: return null,
        authorAvatarUrl = fields["authorAvatarUrl"] as? String ?: return null,
        text = fields["text"] as? String ?: return null,
        isDeleted = fields["isDeleted"] as? Boolean ?: return null,
        removedBy = if ("removedBy" in fields) fields["removedBy"] as? String ?: return null else "",
        createdAt = fields["createdAt"] as? Timestamp ?: return null,
        updatedAt = fields["updatedAt"] as? Timestamp ?: return null
    )
    return comment.takeIf {
        it.belongsToConversation(expectedPostId, expectedParentCommentId) &&
            it.updatedAt != null && it.createdAt != null && it.updatedAt >= it.createdAt
    }
}

private val PUBLIC_POST_COMMENT_FIELDS = setOf(
    "schemaVersion", "postId", "parentCommentId", "authorId", "authorName", "authorAvatarUrl",
    "text", "isDeleted", "createdAt", "updatedAt"
)

private val PUBLIC_POST_COMMENT_FIELDS_WITH_REMOVED_BY = PUBLIC_POST_COMMENT_FIELDS + "removedBy"

internal fun isValidPublicPostCommentId(value: String): Boolean =
    value.matches(Regex("^public_comment_[a-f0-9]{32}$"))

class PublicPostCommentCursor internal constructor(
    internal val userId: String,
    internal val postId: String,
    internal val parentCommentId: String,
    internal val pageSize: Int,
    internal val lastDocument: DocumentSnapshot
)

data class PublicPostCommentsPage(
    val comments: List<PublicPostComment>,
    val nextCursor: PublicPostCommentCursor?,
    val hasMore: Boolean
)

internal fun mergePublicPostCommentPages(
    recentComments: List<PublicPostComment>,
    olderComments: List<PublicPostComment>
): List<PublicPostComment> {
    val uniqueById = linkedMapOf<String, PublicPostComment>()
    (olderComments + recentComments).forEach { comment ->
        if (comment.id.isNotBlank()) uniqueById[comment.id] = comment
    }
    return uniqueById.values.sortedWith(
        compareByDescending<PublicPostComment> { it.createdAt?.seconds ?: Long.MIN_VALUE }
            .thenByDescending { it.createdAt?.nanoseconds ?: 0 }
            .thenByDescending { it.id }
    )
}

internal fun visiblePublicPostComments(
    comments: List<PublicPostComment>,
    blockedAuthorIds: Set<String>
): List<PublicPostComment> = comments.filterNot { it.authorId in blockedAuthorIds }

enum class PublicPostCommentsStatus { LOADING, READY, ERROR }

data class PublicPostCommentsState(
    val status: PublicPostCommentsStatus = PublicPostCommentsStatus.LOADING,
    val parentComment: PublicPostComment? = null,
    val comments: List<PublicPostComment> = emptyList(),
    val nextCursor: PublicPostCommentCursor? = null,
    val hasMore: Boolean = false,
    val isLoadingMore: Boolean = false,
    val isPublishing: Boolean = false,
    val deletingCommentIds: Set<String> = emptySet(),
    val draft: String = "",
    val editingCommentId: String? = null,
    val editingDraft: String = "",
    val isSavingEdit: Boolean = false,
    val message: String? = null,
    val publishSuccessToken: Long = 0L
)

object PublicPostCommentsPaging {
    const val PAGE_SIZE = 20
    const val MAX_QUERY_SIZE = PAGE_SIZE + 1
    const val MAX_TEXT_LENGTH = 1000
}

data class FollowedAccount(
    val userId: String,
    val username: String,
    val avatarUrl: String,
    val isProfileAvailable: Boolean
)

@IgnoreExtraProperties
data class PublicFeedIndex(
    @DocumentId val id: String = "",
    val authorId: String = "",
    val postIds: List<String> = emptyList(),
    @ServerTimestamp val updatedAt: Timestamp? = null,
    val accessGeneration: Long? = null
) {
    fun belongsTo(authorId: String): Boolean =
        id == authorId && this.authorId == authorId && isValidSocialId(authorId) &&
            postIds.size <= MAX_POST_IDS && postIds.all(::isValidPublicPostId) &&
            postIds.distinct().size == postIds.size &&
            (accessGeneration == null || accessGeneration >= 0L)

    companion object {
        const val MAX_POST_IDS = 60
        private val STORED_FIELDS = setOf("authorId", "postIds", "updatedAt")
        private val OPTIONAL_STORED_FIELDS = setOf("accessGeneration")

        fun fromStoredFields(id: String, authorId: String, fields: Map<String, Any?>): PublicFeedIndex {
            require(fields.keys.containsAll(STORED_FIELDS) &&
                fields.keys.all { it in STORED_FIELDS || it in OPTIONAL_STORED_FIELDS }
            ) { "El índice del feed público tiene campos no válidos" }
            val rawPostIds = fields["postIds"] as? List<*>
                ?: error("La lista de publicaciones del feed no es válida")
            require(rawPostIds.size <= MAX_POST_IDS) { "El índice del feed público supera el límite permitido" }
            val postIds = rawPostIds.filterIsInstance<String>()
            require(postIds.size == rawPostIds.size) { "La lista del feed contiene IDs no válidos" }
            val storedAuthorId = fields["authorId"] as? String
                ?: error("El autor del índice del feed no es válido")
            val updatedAt = fields["updatedAt"] as? Timestamp
                ?: error("La fecha del índice del feed público no es válida")
            val accessGeneration = if ("accessGeneration" in fields) {
                val storedGeneration = fields["accessGeneration"] as? Long
                require(storedGeneration != null && storedGeneration >= 0L) {
                    "La versión de acceso del feed público no es válida"
                }
                storedGeneration
            } else null
            val index = PublicFeedIndex(id, storedAuthorId, postIds, updatedAt, accessGeneration)
            require(index.belongsTo(authorId)) { "El índice del feed público no es válido" }
            return index
        }

        fun toCreateMap(
            authorId: String,
            postIds: List<String>,
            accessGeneration: Long? = null
        ): Map<String, Any> {
            val uniquePostIds = postIds.distinct()
            require(isValidSocialId(authorId) && uniquePostIds.size <= MAX_POST_IDS &&
                postIds.all(::isValidPublicPostId) &&
                (accessGeneration == null || accessGeneration >= 0L)
            ) {
                "El índice del feed público no es válido"
            }
            val fields = mutableMapOf<String, Any>(
                "authorId" to authorId,
                "postIds" to uniquePostIds,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            accessGeneration?.let { fields["accessGeneration"] = it }
            return fields
        }
    }
}

enum class PublicFeedStatus { SIGNED_OUT, LOADING, READY, EMPTY, ERROR }

enum class PublicFeedPreferencesStatus { SIGNED_OUT, LOADING, READY, ERROR }

data class PublicFeedPreferencesState(
    val status: PublicFeedPreferencesStatus = PublicFeedPreferencesStatus.SIGNED_OUT,
    val mutedAuthorIds: Set<String> = emptySet(),
    val busyAuthorIds: Set<String> = emptySet(),
    val message: String? = null
)

data class PublicFeedState(
    val status: PublicFeedStatus = PublicFeedStatus.SIGNED_OUT,
    val posts: List<PublicPost> = emptyList(),
    val message: String? = null,
    val isPublishing: Boolean = false,
    val deletingPostIds: Set<String> = emptySet(),
    val actionMessage: String? = null,
    val publishSuccessToken: Long = 0L,
    val hasMore: Boolean = false,
    val hasNewerPosts: Boolean = false
)

enum class PublicStorySharesStatus { SIGNED_OUT, LOADING, READY, ERROR }

data class PublicStorySharesState(
    val status: PublicStorySharesStatus = PublicStorySharesStatus.SIGNED_OUT,
    val shares: List<PublicStoryShare> = emptyList(),
    val isSharing: Boolean = false,
    val isRemoving: Boolean = false,
    val message: String? = null,
    val actionMessage: String? = null
)

object PublicFollowingFeedPaging {
    const val PAGE_SIZE = 20
    const val MAX_SNAPSHOT_POSTS = PublicFeedIndex.MAX_POST_IDS
}

internal fun effectivePublicFeedAuthors(
    viewerId: String,
    followedIds: List<String>,
    mutedAuthorIds: Set<String>,
    blockedAuthorIds: Set<String> = emptySet()
): List<String> {
    val cleanViewerId = viewerId.trim()
    require(isValidSocialId(cleanViewerId)) { "La cuenta no es válida" }
    val hiddenIds = (mutedAuthorIds + blockedAuthorIds)
        .filter { it != cleanViewerId && isValidSocialId(it) }
        .toSet()
    val followedAuthors = followedIds.map(String::trim)
        .filter { isValidSocialId(it) && it != cleanViewerId && it !in hiddenIds }
    return (followedAuthors + cleanViewerId).distinct()
}

internal val publicPostNewestFirstComparator: Comparator<PublicPost> =
    compareByDescending<PublicPost> { it.createdAt?.seconds ?: Long.MIN_VALUE }
        .thenByDescending { it.createdAt?.nanoseconds ?: -1 }
        .thenByDescending { it.id }

data class PublicPostEditState(
    val postId: String? = null,
    val originalText: String = "",
    val draft: String = "",
    val allowBlankText: Boolean = false,
    val isSaving: Boolean = false,
    val message: String? = null,
    val sessionGeneration: Long = 0L
) {
    val isOpen: Boolean get() = postId != null
}

data class PublicProfileSearchState(
    val query: String = "",
    val profiles: List<PublicProfile> = emptyList(),
    val isSearching: Boolean = false,
    val message: String? = null,
    val busyUserIds: Set<String> = emptySet()
)

enum class PublicProfileDetailStatus { CLOSED, LOADING, READY, EMPTY, ERROR }

data class PublicProfileDetailState(
    val targetUserId: String? = null,
    val focusedPostId: String? = null,
    val status: PublicProfileDetailStatus = PublicProfileDetailStatus.CLOSED,
    val profile: PublicProfile? = null,
    val posts: List<PublicPost> = emptyList(),
    val notice: String? = null,
    val message: String? = null,
    val actionMessage: String? = null
)

private fun isValidSocialId(value: String): Boolean =
    value.matches(Regex("^[a-zA-Z0-9_\\-]{1,128}$"))

internal fun isValidPublicPostId(value: String): Boolean =
    value.matches(Regex("^public_post_[a-f0-9]{32}$"))

private fun isValidPublicHandle(value: String): Boolean =
    value.matches(Regex("^[a-zA-Z0-9_.-]{2,60}$"))

data class PublicAccountBlock(
    val blockerId: String,
    val blockedUserId: String,
    val blockedUsername: String,
    val blockedAvatarUrl: String,
    val createdAt: Timestamp?,
    val isMalformed: Boolean = false,
    val isPending: Boolean = false
) {
    fun belongsTo(blockerId: String, blockedUserId: String): Boolean {
        val cleanBlockerId = blockerId.trim()
        val cleanBlockedUserId = blockedUserId.trim()
        return !isMalformed && isValidSocialId(cleanBlockerId) && isValidSocialId(cleanBlockedUserId) &&
            cleanBlockerId != cleanBlockedUserId && this.blockerId == cleanBlockerId &&
            this.blockedUserId == cleanBlockedUserId && isValidPublicHandle(this.blockedUsername) &&
            this.blockedAvatarUrl.length <= PublicProfile.MAX_AVATAR_URL_LENGTH &&
            (this.blockedAvatarUrl.isBlank() ||
                PublicProfile.sanitizePublicAvatarUrl(this.blockedAvatarUrl) == this.blockedAvatarUrl) &&
            createdAt != null
    }

    val safeDisplayName: String
        get() = if (isMalformed) "Registro no válido" else blockedUsername

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1L
        const val MAX_BLOCKED_PUBLIC_ACCOUNTS = 200
        private val STORED_FIELDS = setOf(
            "schemaVersion", "blockerId", "blockedUserId", "blockedUsername", "blockedAvatarUrl", "createdAt"
        )

        fun fromStoredFields(
            documentId: String,
            blockerId: String,
            fields: Map<String, Any?>
        ): PublicAccountBlock {
            val cleanBlockerId = blockerId.trim()
            require(isValidSocialId(cleanBlockerId) && isValidSocialId(documentId) && documentId != cleanBlockerId) {
                "La cuenta bloqueada no es válida"
            }
            require(fields.keys == STORED_FIELDS) { "El registro de bloqueo contiene campos no válidos" }
            require(fields["schemaVersion"] == CURRENT_SCHEMA_VERSION) {
                "La versión del registro de bloqueo no es válida"
            }
            val storedBlockerId = fields["blockerId"] as? String
                ?: error("El propietario del bloqueo no es válido")
            val storedBlockedUserId = fields["blockedUserId"] as? String
                ?: error("La cuenta bloqueada no es válida")
            val username = fields["blockedUsername"] as? String
                ?: error("El nombre de la cuenta bloqueada no es válido")
            val avatarUrl = fields["blockedAvatarUrl"] as? String
                ?: error("El avatar de la cuenta bloqueada no es válido")
            val createdAt = fields["createdAt"] as? Timestamp
                ?: error("La fecha del bloqueo no es válida")
            val block = PublicAccountBlock(
                blockerId = storedBlockerId,
                blockedUserId = storedBlockedUserId,
                blockedUsername = username,
                blockedAvatarUrl = avatarUrl,
                createdAt = createdAt
            )
            require(block.belongsTo(cleanBlockerId, documentId)) {
                "El registro de bloqueo no coincide con su propietario o ruta"
            }
            return block
        }

        fun toCreateMap(
            blockerId: String,
            blockedUserId: String,
            blockedUsername: String,
            blockedAvatarUrl: String
        ): Map<String, Any> {
            val cleanBlockerId = blockerId.trim()
            val cleanBlockedUserId = blockedUserId.trim()
            val username = blockedUsername.trim().take(PublicProfile.MAX_USERNAME_LENGTH).ifBlank { "Usuario" }
            val avatarUrl = PublicProfile.sanitizePublicAvatarUrl(blockedAvatarUrl)
            require(isValidSocialId(cleanBlockerId) && isValidSocialId(cleanBlockedUserId) &&
                cleanBlockerId != cleanBlockedUserId && isValidPublicHandle(username)) {
                "El registro de bloqueo no es válido"
            }
            return mapOf(
                "schemaVersion" to CURRENT_SCHEMA_VERSION,
                "blockerId" to cleanBlockerId,
                "blockedUserId" to cleanBlockedUserId,
                "blockedUsername" to username,
                "blockedAvatarUrl" to avatarUrl,
                "createdAt" to FieldValue.serverTimestamp()
            )
        }

        fun malformedPlaceholder(blockerId: String, blockedUserId: String): PublicAccountBlock =
            PublicAccountBlock(
                blockerId = blockerId,
                blockedUserId = blockedUserId,
                blockedUsername = "",
                blockedAvatarUrl = "",
                createdAt = null,
                isMalformed = true
            )

        fun pending(blockerId: String, blockedUserId: String, username: String, avatarUrl: String): PublicAccountBlock =
            PublicAccountBlock(
                blockerId = blockerId,
                blockedUserId = blockedUserId,
                blockedUsername = username.trim().take(PublicProfile.MAX_USERNAME_LENGTH).ifBlank { "Usuario" },
                blockedAvatarUrl = PublicProfile.sanitizePublicAvatarUrl(avatarUrl),
                createdAt = null,
                isPending = true
            )
    }
}

data class PublicAccountBlocksSnapshot(
    val blockerId: String,
    val blocks: List<PublicAccountBlock>
) {
    val isOverflow: Boolean
        get() = blocks.size > PublicAccountBlock.MAX_BLOCKED_PUBLIC_ACCOUNTS

    val hasMalformedRecords: Boolean
        get() = blocks.any { it.isMalformed }
}

enum class PublicAccountBlocksStatus { SIGNED_OUT, LOADING, READY, ERROR }

data class PublicAccountBlocksState(
    val status: PublicAccountBlocksStatus = PublicAccountBlocksStatus.SIGNED_OUT,
    val blocks: List<PublicAccountBlock> = emptyList(),
    val busyUserIds: Set<String> = emptySet(),
    val message: String? = null
) {
    val blockedUserIds: Set<String>
        get() = blocks.mapNotNull { block ->
            block.blockedUserId.takeIf { isValidSocialId(it) && it != block.blockerId }
        }.toSet()
}
