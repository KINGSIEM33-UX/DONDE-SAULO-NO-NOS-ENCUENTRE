package com.example.data

import com.google.common.truth.Truth.assertThat
import com.google.firebase.Timestamp
import org.junit.Assert.assertThrows
import org.junit.Test

class PublicSocialModelsTest {
    private val validPostId = "public_post_" + "a".repeat(32)
    private val privateProfile = UserProfile(
        userId = "alice_123",
        username = "  Alice  ",
        bio = "  A short public bio.  ",
        avatarUrl = "https://cdn.example/avatar.jpg?token=public",
        curiosities = listOf("private interest"),
        groupId = "group_private_123",
        groupInviteCode = "INV-PRIVATE-SECRET",
        groupName = "Private group",
        gamesHighScore = 999L
    )

    @Test
    fun publicProjectionContainsOnlyAnAllowlistedSanitizedSubset() {
        val projection = PublicProfile.fromPrivateProfile(privateProfile, "alice_123")

        assertThat(projection.keys).containsExactly(
            "schemaVersion", "userId", "username", "usernameLower", "bio", "avatarUrl",
            "discoverable", "createdAt", "updatedAt"
        )
        assertThat(projection["userId"]).isEqualTo("alice_123")
        assertThat(projection["username"]).isEqualTo("Alice")
        assertThat(projection["usernameLower"]).isEqualTo("alice")
        assertThat(projection["bio"]).isEqualTo("A short public bio.")
        assertThat(projection["avatarUrl"]).isEqualTo("")
        assertThat(projection).doesNotContainKey("groupId")
        assertThat(projection).doesNotContainKey("groupInviteCode")
        assertThat(projection).doesNotContainKey("groupName")
        assertThat(projection).doesNotContainKey("curiosities")
        assertThat(projection).doesNotContainKey("gamesHighScore")
    }

    @Test
    fun localAndInsecureAvatarAddressesAreNotCopiedToPublicProjection() {
        assertThat(PublicProfile.sanitizePublicAvatarUrl("content://private/local.jpg")).isEmpty()
        assertThat(PublicProfile.sanitizePublicAvatarUrl("file:///private/avatar.jpg")).isEmpty()
        assertThat(PublicProfile.sanitizePublicAvatarUrl("/data/user/0/avatar.jpg")).isEmpty()
        assertThat(PublicProfile.sanitizePublicAvatarUrl("http://cdn.example/avatar.jpg")).isEmpty()
        assertThat(PublicProfile.sanitizePublicAvatarUrl("  https://cdn.example/avatar.jpg  "))
            .isEqualTo("https://cdn.example/avatar.jpg")
        assertThat(PublicProfile.sanitizePublicAvatarUrl("https://cdn.example/avatar.jpg?token=secret")).isEmpty()
        assertThat(PublicProfile.sanitizePublicAvatarUrl("https://cdn.example/avatar.jpg#secret")).isEmpty()
        assertThat(PublicProfile.sanitizePublicAvatarUrl("https://user:secret@cdn.example/avatar.jpg")).isEmpty()
        assertThat(PublicProfile().discoverable).isFalse()
    }

    @Test
    fun followingEdgeRequiresAValidPublicTargetAndNeverAllowsSelfFollow() {
        val publicProfile = PublicProfile(
            id = "bob_456",
            userId = "bob_456",
            username = "Bob",
            discoverable = true
        )
        val edge = FollowingEntry().toCreateMap("alice_123", publicProfile)

        assertThat(edge.keys).containsExactly(
            "followerId", "followedId", "followedUsername", "followedAvatarUrl", "createdAt"
        )
        assertThat(edge["followerId"]).isEqualTo("alice_123")
        assertThat(edge["followedId"]).isEqualTo("bob_456")
        assertThat(edge).doesNotContainKey("groupId")
        assertThrows(IllegalArgumentException::class.java) {
            FollowingEntry().toCreateMap("alice_123", publicProfile.copy(discoverable = false))
        }
        assertThrows(IllegalArgumentException::class.java) {
            FollowingEntry().toCreateMap("alice_123", publicProfile.copy(id = "someone_else"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            FollowingEntry().toCreateMap("alice_123", publicProfile.copy(userId = "alice_123", id = "alice_123"))
        }
    }

    @Test
    fun publicHandleAndFeedIndexUseSafeDirectReadPayloads() {
        val profile = PublicProfile(
            id = "alice_123",
            userId = "alice_123",
            username = "Alice",
            usernameLower = "alice",
            discoverable = true
        )
        val handle = PublicProfileHandle(id = "alice", usernameLower = "alice", userId = "alice_123")
        val handlePayload = PublicProfileHandle.toCreateMap(profile)
        val feedIndex = PublicFeedIndex(id = "alice_123", authorId = "alice_123", postIds = listOf(validPostId))
        val feedPayload = PublicFeedIndex.toCreateMap("alice_123", listOf(validPostId))

        assertThat(handlePayload.keys).containsExactly("schemaVersion", "usernameLower", "userId")
        assertThat(handle.belongsTo("alice", "alice_123")).isTrue()
        assertThat(handle.copy(id = "alice_123").belongsTo("alice", "alice_123")).isFalse()
        assertThat(feedPayload.keys).containsExactly("authorId", "postIds", "updatedAt")
        assertThat(feedPayload["postIds"]).isEqualTo(listOf(validPostId))
        val versionedFeedPayload = PublicFeedIndex.toCreateMap("alice_123", listOf(validPostId), accessGeneration = 7L)
        assertThat(versionedFeedPayload["accessGeneration"]).isEqualTo(7L)
        assertThat(feedIndex.belongsTo("alice_123")).isTrue()
        assertThat(feedIndex.copy(accessGeneration = -1L).belongsTo("alice_123")).isFalse()
        assertThat(feedIndex.copy(postIds = listOf("bad/post")).belongsTo("alice_123")).isFalse()
        assertThat(feedIndex.copy(postIds = listOf("group_post_private")).belongsTo("alice_123")).isFalse()
        assertThat(feedIndex.copy(postIds = listOf(validPostId, validPostId)).belongsTo("alice_123")).isFalse()
        assertThat(PublicFeedIndex.toCreateMap("alice_123", listOf(validPostId, validPostId))["postIds"])
            .isEqualTo(listOf(validPostId))
        val oversized = (0 until PublicFeedIndex.MAX_POST_IDS + 1).map {
            "public_post_" + it.toString(16).padStart(32, '0')
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicFeedIndex.toCreateMap("alice_123", oversized)
        }
    }

    @Test
    fun malformedStoredFeedIndexIdsFailValidationInsteadOfBecomingEmpty() {
        val validFields = mapOf(
            "authorId" to "alice_123",
            "postIds" to listOf(validPostId),
            "updatedAt" to Timestamp(1, 0)
        )

        assertThat(PublicFeedIndex.fromStoredFields("alice_123", "alice_123", validFields).postIds)
            .containsExactly(validPostId)
        assertThat(
            PublicFeedIndex.fromStoredFields(
                "alice_123",
                "alice_123",
                validFields + ("accessGeneration" to 4L)
            ).accessGeneration
        ).isEqualTo(4L)
        assertThrows(IllegalArgumentException::class.java) {
            PublicFeedIndex.fromStoredFields(
                "alice_123",
                "alice_123",
                validFields + ("postIds" to listOf("group_post_private_123"))
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicFeedIndex.fromStoredFields(
                "alice_123",
                "alice_123",
                validFields + ("postIds" to listOf(validPostId, validPostId))
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicFeedIndex.fromStoredFields(
                "alice_123",
                "alice_123",
                validFields + ("authorId" to "bob_456")
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicFeedIndex.fromStoredFields(
                "alice_123",
                "alice_123",
                validFields + ("postIds" to listOf(validPostId, 42))
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicFeedIndex.fromStoredFields(
                "alice_123",
                "alice_123",
                validFields + ("accessGeneration" to -1L)
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicFeedIndex.fromStoredFields(
                "alice_123",
                "alice_123",
                validFields + ("accessGeneration" to "not-an-integer")
            )
        }
    }

    @Test
    fun publicHandleRejectsUnsupportedPrivateUsernameCharacters() {
        assertThrows(IllegalArgumentException::class.java) {
            PublicProfile.fromPrivateProfile(privateProfile.copy(username = "Alice Smith"), "alice_123")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicProfile.fromPrivateProfile(privateProfile.copy(username = "a/b"), "alice_123")
        }
    }

    @Test
    fun publicPostPayloadIsIndependentFromPrivateGroupAndRequiresContent() {
        val publicProfile = PublicProfile(
            id = "alice_123",
            userId = "alice_123",
            username = "Alice",
            avatarUrl = "https://cdn.example/avatar.jpg",
            discoverable = true
        )
        val post = PublicPost().toCreateMap("alice_123", publicProfile, "  Hello Adora  ")

        assertThat(post.keys).containsExactly(
            "schemaVersion", "authorId", "authorName", "authorAvatarUrl", "text", "visibility",
            "createdAt", "updatedAt"
        )
        assertThat(post["text"]).isEqualTo("Hello Adora")
        assertThat(post["visibility"]).isEqualTo(PublicPost.PUBLIC_VISIBILITY)
        assertThat(post).doesNotContainKey("groupId")
        assertThat(post).doesNotContainKey("groupGenerationId")
        assertThat(post).doesNotContainKey("groupInviteCode")
        assertThrows(IllegalArgumentException::class.java) {
            PublicPost().toCreateMap("alice_123", publicProfile, "   ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicPost().toCreateMap("alice_123", publicProfile, "x".repeat(PublicPost.MAX_TEXT_LENGTH + 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicPost().toCreateMap("alice_123", publicProfile.copy(discoverable = false), "Hello")
        }
    }

    @Test
    fun publicImagePostUsesAnOwnerBoundPathAndKeepsTextPostCompatibility() {
        val profile = PublicProfile(
            id = "alice_123",
            userId = "alice_123",
            username = "Alice",
            discoverable = true
        )
        val imagePath = PublicPost.imageStoragePath("alice_123", validPostId)
        val imagePayload = PublicPost(id = validPostId).toCreateMap(
            "alice_123",
            profile,
            "  ",
            imagePath
        )

        assertThat(imagePayload["text"]).isEqualTo("")
        assertThat(imagePayload["imagePath"]).isEqualTo(imagePath)
        assertThat(imagePayload.keys).contains("imagePath")
        assertThat(PublicPost(
            id = validPostId,
            authorId = "alice_123",
            authorName = "Alice",
            imagePath = imagePath
        ).isValidPublicPost()).isTrue()
        assertThat(PublicPost(
            id = validPostId,
            authorId = "alice_123",
            authorName = "Alice",
            imagePath = "public-posts/bob_456/$validPostId/image"
        ).isValidPublicPost()).isFalse()
        assertThat(PublicPost(
            id = validPostId,
            authorId = "alice_123",
            authorName = "Alice"
        ).isValidPublicPost()).isFalse()
        assertThrows(IllegalArgumentException::class.java) {
            PublicPost().toCreateMap("alice_123", profile, " ")
        }
    }

    @Test
    fun publicVideoPostUsesOwnerBoundMp4PathAndRequiresValidDuration() {
        val profile = PublicProfile(
            id = "alice_123",
            userId = "alice_123",
            username = "Alice",
            discoverable = true
        )
        val videoPath = PublicPost.videoStoragePath("alice_123", validPostId)
        val payload = PublicPost(id = validPostId).toCreateMap(
            "alice_123",
            profile,
            "  ",
            postVideoPath = videoPath,
            postVideoDurationMillis = PublicPost.MIN_VIDEO_DURATION_MILLIS
        )

        assertThat(payload.keys).containsExactly(
            "schemaVersion", "authorId", "authorName", "authorAvatarUrl", "text", "visibility",
            "createdAt", "updatedAt", "videoPath", "videoDurationMillis"
        )
        assertThat(payload["videoPath"]).isEqualTo(videoPath)
        assertThat(payload["videoDurationMillis"]).isEqualTo(PublicPost.MIN_VIDEO_DURATION_MILLIS)
        assertThat(PublicPost(
            id = validPostId,
            authorId = "alice_123",
            authorName = "Alice",
            videoPath = videoPath,
            videoDurationMillis = PublicPost.MAX_VIDEO_DURATION_MILLIS
        ).isValidPublicPost()).isTrue()
        assertThat(PublicPost(
            id = validPostId,
            authorId = "alice_123",
            authorName = "Alice",
            videoPath = "public-posts/bob_456/$validPostId/video",
            videoDurationMillis = 1000L
        ).isValidPublicPost()).isFalse()
        assertThat(PublicPost(
            id = validPostId,
            authorId = "alice_123",
            authorName = "Alice",
            videoPath = videoPath,
            videoDurationMillis = PublicPost.MAX_VIDEO_DURATION_MILLIS + 1
        ).isValidPublicPost()).isFalse()
        assertThrows(IllegalArgumentException::class.java) {
            PublicPost(id = validPostId).toCreateMap(
                "alice_123", profile, "", postVideoPath = videoPath, postVideoDurationMillis = 0L
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicPost(id = validPostId).toCreateMap(
                "alice_123", profile, "", postVideoPath = videoPath,
                postVideoDurationMillis = 1000L,
                postImagePath = PublicPost.imageStoragePath("alice_123", validPostId)
            )
        }
    }

    @Test
    fun publicPostEditPayloadChangesOnlyTextAndServerTimestamp() {
        val payload = PublicPost().toEditUpdateMap("  Texto corregido  ")

        assertThat(payload.keys).containsExactly("text", "updatedAt")
        assertThat(payload["text"]).isEqualTo("Texto corregido")
        assertThat(payload["updatedAt"]).isInstanceOf(com.google.firebase.firestore.FieldValue::class.java)
        assertThat(PublicPost().toEditUpdateMap("  ", allowBlank = true)["text"]).isEqualTo("")
        assertThat(isValidPublicPostId(validPostId)).isTrue()
        assertThat(isValidPublicPostId("group_post_private")).isFalse()
        assertThat(isValidPublicPostId("public_post_${"A".repeat(32)}")).isFalse()
        assertThrows(IllegalArgumentException::class.java) { PublicPost().toEditUpdateMap(" \n ") }
        assertThrows(IllegalArgumentException::class.java) {
            PublicPost().toEditUpdateMap("x".repeat(PublicPost.MAX_TEXT_LENGTH + 1))
        }
    }

    @Test
    fun publicPostValidatorRejectsGroupFieldsAndInvalidVisibility() {
        val base = PublicPost(
            id = validPostId,
            authorId = "alice_123",
            authorName = "Alice",
            text = "Hello",
            visibility = PublicPost.PUBLIC_VISIBILITY
        )
        assertThat(base.isValidPublicPost()).isTrue()
        assertThat(base.copy(visibility = "PRIVATE").isValidPublicPost()).isFalse()
        assertThat(base.copy(authorId = "bad/id").isValidPublicPost()).isFalse()
        assertThat(base.copy(text = " ").isValidPublicPost()).isFalse()
        assertThat(base.copy(id = "group_post_private").isValidPublicPost()).isFalse()
        assertThat(base.copy(authorAvatarUrl = "content://local/avatar").isValidPublicPost()).isFalse()
        assertThat(base.copy(authorAvatarUrl = "https://cdn.example/avatar.jpg?token=secret").isValidPublicPost()).isFalse()
        assertThat(base.copy(authorAvatarUrl = "https://user:secret@cdn.example/avatar.jpg").isValidPublicPost()).isFalse()
    }

    @Test
    fun followingFeedOrderingUsesTimestampNanosecondsThenStablePostId() {
        val sameTimeA = PublicPost(id = "public_post_${"a".repeat(32)}", createdAt = Timestamp(50, 7))
        val sameTimeB = PublicPost(id = "public_post_${"b".repeat(32)}", createdAt = Timestamp(50, 7))
        val laterNanos = PublicPost(id = "public_post_${"c".repeat(32)}", createdAt = Timestamp(50, 8))
        val laterSecond = PublicPost(id = "public_post_${"d".repeat(32)}", createdAt = Timestamp(51, 0))

        val ordered = listOf(sameTimeA, laterNanos, sameTimeB, laterSecond)
            .sortedWith(publicPostNewestFirstComparator)

        assertThat(ordered.map { it.id }).containsExactly(
            laterSecond.id, laterNanos.id, sameTimeB.id, sameTimeA.id
        ).inOrder()
        assertThat(PublicFollowingFeedPaging.PAGE_SIZE).isEqualTo(20)
        assertThat(PublicFollowingFeedPaging.MAX_SNAPSHOT_POSTS).isEqualTo(60)
    }

    @Test
    fun publicFeedPreferencesHaveAnExactPrivatePayloadAndRoundTrip() {
        val payload = PublicFeedPreferences.toWriteMap("alice_123", setOf("carol_789", "bob_456"))

        assertThat(payload.keys).containsExactly("schemaVersion", "viewerId", "mutedAuthorIds", "updatedAt")
        assertThat(payload["schemaVersion"]).isEqualTo(PublicFeedPreferences.CURRENT_SCHEMA_VERSION)
        assertThat(payload["viewerId"]).isEqualTo("alice_123")
        assertThat(payload["mutedAuthorIds"]).isEqualTo(listOf("bob_456", "carol_789"))
        assertThat(payload["updatedAt"]).isInstanceOf(com.google.firebase.firestore.FieldValue::class.java)

        val stored = payload + ("updatedAt" to Timestamp(10, 0))
        val parsed = PublicFeedPreferences.fromStoredFields("public", "alice_123", stored)
        assertThat(parsed.viewerId).isEqualTo("alice_123")
        assertThat(parsed.mutedAuthorIds).containsExactly("bob_456", "carol_789")
        assertThat(PublicFeedPreferences.fromStoredFields(
            "public",
            "alice_123",
            PublicFeedPreferences.toWriteMap("alice_123", emptySet()) + ("updatedAt" to Timestamp(11, 0))
        ).mutedAuthorIds).isEmpty()
    }

    @Test
    fun publicFeedPreferencesRejectMalformedOwnerIdsListsAndTimestamps() {
        val valid = mapOf(
            "schemaVersion" to PublicFeedPreferences.CURRENT_SCHEMA_VERSION,
            "viewerId" to "alice_123",
            "mutedAuthorIds" to listOf("bob_456"),
            "updatedAt" to Timestamp(10, 0)
        )

        assertThrows(IllegalArgumentException::class.java) {
            PublicFeedPreferences.fromStoredFields("wrong", "alice_123", valid)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicFeedPreferences.fromStoredFields("public", "alice_123", valid + ("extra" to true))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicFeedPreferences.fromStoredFields("public", "alice_123", valid + ("viewerId" to "bob_456"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicFeedPreferences.fromStoredFields("public", "alice_123", valid + ("schemaVersion" to 1.5))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicFeedPreferences.fromStoredFields("public", "alice_123", valid + ("updatedAt" to "not-a-timestamp"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicFeedPreferences.fromStoredFields("public", "alice_123", valid + ("mutedAuthorIds" to listOf("bob_456", "bob_456")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicFeedPreferences.fromStoredFields("public", "alice_123", valid + ("mutedAuthorIds" to listOf("alice_123")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicFeedPreferences.fromStoredFields("public", "alice_123", valid + ("mutedAuthorIds" to listOf("bad/id")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicFeedPreferences.fromStoredFields("public", "alice_123", valid + ("mutedAuthorIds" to listOf("bob_456", 42)))
        }
        val maximumAllowedIds = (0 until PublicFeedPreferences.MAX_MUTED_PUBLIC_AUTHORS)
            .map { "author_${it.toString().padStart(3, '0')}" }
        val maximumPayload = PublicFeedPreferences.toWriteMap("alice_123", maximumAllowedIds.toSet())
        assertThat(PublicFeedPreferences.fromStoredFields(
            "public",
            "alice_123",
            maximumPayload + ("updatedAt" to Timestamp(12, 0))
        ).mutedAuthorIds).hasSize(PublicFeedPreferences.MAX_MUTED_PUBLIC_AUTHORS)
        val oversized = (0..PublicFeedPreferences.MAX_MUTED_PUBLIC_AUTHORS)
            .map { "author_${it.toString().padStart(3, '0')}" }
        assertThrows(IllegalArgumentException::class.java) {
            PublicFeedPreferences.fromStoredFields("public", "alice_123", valid + ("mutedAuthorIds" to oversized))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicFeedPreferences.toWriteMap("alice_123", oversized.toSet())
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicFeedPreferences.toWriteMap("alice_123", setOf("alice_123"))
        }
    }

    @Test
    fun effectiveFollowingFeedAuthorsExcludeMutedAccountsButAlwaysIncludeViewer() {
        val authors = effectivePublicFeedAuthors(
            viewerId = "alice_123",
            followedIds = listOf("bob_456", "carol_789", "bob_456", "alice_123", "bad/id"),
            mutedAuthorIds = setOf("bob_456", "alice_123", "bad/id")
        )

        assertThat(authors).containsExactly("carol_789", "alice_123").inOrder()
        assertThat(effectivePublicFeedAuthors("alice_123", emptyList(), emptySet()))
            .containsExactly("alice_123")
        assertThrows(IllegalArgumentException::class.java) {
            PublicFeedPreferences.toWriteMap("alice_123", setOf("alice_123"))
        }
    }

    @Test
    fun publicStorySharePayloadIsOwnerBoundAndExpiresAfterAboutOneDay() {
        val createdAt = Timestamp(1_700_000_000, 123_000_000)
        val post = PublicPost(
            id = validPostId,
            authorId = "alice_123",
            authorName = "alice",
            text = "Una publicación pública",
            createdAt = createdAt
        )
        val payload = PublicStoryShare.toCreateMap("alice_123", post)

        assertThat(payload.keys).containsExactly(
            "schemaVersion", "authorId", "authorName", "authorAvatarUrl", "postId", "createdAt"
        )
        assertThat(payload["authorId"]).isEqualTo("alice_123")
        assertThat(payload["postId"]).isEqualTo(validPostId)
        assertThat(payload["createdAt"]).isInstanceOf(com.google.firebase.firestore.FieldValue::class.java)
        val stored = payload + ("createdAt" to createdAt)
        val share = PublicStoryShare.fromStoredFields("alice_123", stored)
        val expiresAt = checkNotNull(share.expiresAt)
        assertThat(expiresAt.seconds - createdAt.seconds).isEqualTo(PublicStoryShare.DURATION_MILLIS / 1000)
        assertThat(expiresAt.nanoseconds).isEqualTo(createdAt.nanoseconds)
        assertThat(share.belongsTo("alice_123")).isTrue()
        assertThat(share.isActiveAt(expiresAt.toDate().time - 1)).isTrue()
        assertThat(share.isActiveAt(expiresAt.toDate().time)).isFalse()
        assertThat(share.isActiveAt(expiresAt.toDate().time + 1)).isFalse()
        val unicodeAuthorPost = post.copy(authorName = "É")
        val unicodeAuthorPayload = PublicStoryShare.toCreateMap("alice_123", unicodeAuthorPost)
        val unicodeAuthorShare = PublicStoryShare.fromStoredFields(
            "alice_123", unicodeAuthorPayload + ("createdAt" to createdAt)
        )
        assertThat(unicodeAuthorShare.authorName).isEqualTo("É")
        assertThat(unicodeAuthorShare.belongsTo("alice_123")).isTrue()
        assertThrows(IllegalArgumentException::class.java) {
            PublicStoryShare.fromStoredFields("bob_456", stored)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicStoryShare.fromStoredFields("alice_123", stored + ("privateData" to "must not exist"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicStoryShare.fromStoredFields("alice_123", stored + ("schemaVersion" to 1.25))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicStoryShare.toCreateMap("bob_456", post)
        }
    }

    @Test
    fun standaloneTextStoryIsVersionedBoundedAndUsesServerExpiry() {
        val createdAt = Timestamp(1_700_000_000, 123_000_000)
        val profile = PublicProfile(
            id = "alice_123",
            userId = "alice_123",
            username = "alice",
            usernameLower = "alice",
            discoverable = true
        )
        val payload = PublicStoryShare.toTextCreateMap("alice_123", profile, "  Hola desde mi historia\n ")

        assertThat(payload.keys).containsExactly(
            "schemaVersion", "authorId", "authorName", "authorAvatarUrl", "text", "createdAt"
        )
        assertThat(payload["schemaVersion"]).isEqualTo(PublicStoryShare.TEXT_SCHEMA_VERSION)
        assertThat(payload["authorId"]).isEqualTo("alice_123")
        assertThat(payload["authorName"]).isEqualTo("alice")
        assertThat(payload["text"]).isEqualTo("Hola desde mi historia")
        assertThat(payload["createdAt"]).isInstanceOf(com.google.firebase.firestore.FieldValue::class.java)

        val story = PublicStoryShare.fromStoredFields("alice_123", payload + ("createdAt" to createdAt))
        val expiresAt = checkNotNull(story.expiresAt)
        assertThat(story.isTextStory).isTrue()
        assertThat(story.postId).isEmpty()
        assertThat(story.storyText).isEqualTo("Hola desde mi historia")
        assertThat(story.belongsTo("alice_123")).isTrue()
        assertThat(expiresAt.seconds - createdAt.seconds).isEqualTo(PublicStoryShare.DURATION_MILLIS / 1000)
        assertThat(story.isActiveAt(expiresAt.toDate().time - 1)).isTrue()
        assertThat(story.isActiveAt(expiresAt.toDate().time)).isFalse()

        assertThrows(IllegalArgumentException::class.java) {
            PublicStoryShare.toTextCreateMap("alice_123", profile, "   ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicStoryShare.toTextCreateMap(
                "alice_123", profile, "x".repeat(PublicStoryShare.MAX_TEXT_LENGTH + 1)
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicStoryShare.toTextCreateMap("bob_456", profile, "No soy Alice")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicStoryShare.fromStoredFields("alice_123", payload + ("postId" to validPostId) +
                ("createdAt" to createdAt))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicStoryShare.fromStoredFields(
                "alice_123",
                payload + ("text" to " Hola desde mi historia") + ("createdAt" to createdAt)
            )
        }
    }

    @Test
    fun standaloneMediaStoryIsOwnerBoundVersionedAndStrictlyValidated() {
        val createdAt = Timestamp(1_700_000_000, 123_000_000)
        val profile = PublicProfile(
            id = "alice_123",
            userId = "alice_123",
            username = "alice",
            usernameLower = "alice",
            discoverable = true
        )
        val imageId = "public_story_${"a".repeat(32)}"
        val imagePayload = PublicStoryShare.toImageCreateMap("alice_123", profile, imageId)
        assertThat(imagePayload.keys).containsExactly(
            "schemaVersion", "authorId", "authorName", "authorAvatarUrl", "mediaId", "mediaType",
            "mediaPath", "videoDurationMillis", "createdAt"
        )
        assertThat(imagePayload["schemaVersion"]).isEqualTo(PublicStoryShare.MEDIA_SCHEMA_VERSION)
        assertThat(imagePayload["mediaType"]).isEqualTo(PublicStoryShare.IMAGE_MEDIA_TYPE)
        assertThat(imagePayload["mediaPath"]).isEqualTo(
            "public-stories/alice_123/$imageId/image"
        )
        val imageStory = PublicStoryShare.fromStoredFields(
            "alice_123", imagePayload + ("createdAt" to createdAt)
        )
        assertThat(imageStory.isMediaStory).isTrue()
        assertThat(imageStory.isPostStory).isFalse()
        assertThat(imageStory.isTextStory).isFalse()
        assertThat(imageStory.belongsTo("alice_123")).isTrue()
        assertThat(imageStory.belongsTo("bad/uid")).isFalse()
        assertThat(imageStory.expiresAt?.seconds!! - createdAt.seconds)
            .isEqualTo(PublicStoryShare.DURATION_MILLIS / 1000)

        val videoId = "public_story_${"b".repeat(32)}"
        val videoPayload = PublicStoryShare.toVideoCreateMap("alice_123", profile, videoId, 5_000L)
        assertThat(videoPayload["mediaType"]).isEqualTo(PublicStoryShare.VIDEO_MEDIA_TYPE)
        assertThat(videoPayload["videoDurationMillis"]).isEqualTo(5_000L)
        val videoStory = PublicStoryShare.fromStoredFields(
            "alice_123", videoPayload + ("createdAt" to createdAt)
        )
        assertThat(videoStory.belongsTo("alice_123")).isTrue()

        assertThrows(IllegalArgumentException::class.java) {
            PublicStoryShare.toImageCreateMap("alice_123", profile, "invalid")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicStoryShare.toVideoCreateMap("alice_123", profile, videoId, 999L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicStoryShare.toVideoCreateMap("alice_123", profile, videoId, 60_001L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicStoryShare.toImageCreateMap("bob_456", profile, imageId)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicStoryShare.fromStoredFields(
                "alice_123", imagePayload + mapOf("createdAt" to createdAt, "privateField" to "no")
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicStoryShare.fromStoredFields(
                "alice_123", imagePayload + mapOf("createdAt" to createdAt, "mediaType" to "image")
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicStoryShare.fromStoredFields(
                "alice_123", videoPayload + mapOf("createdAt" to createdAt, "videoDurationMillis" to 999L)
            )
        }
    }

    @Test
    fun publicFollowingStoryObserverScopeIncludesSelfAndExcludesMutedOrBlockedAuthors() {
        val authors = effectivePublicFeedAuthors(
            viewerId = "alice_123",
            followedIds = listOf("bob_456", "carol_789", "bob_456", "bad/id", "alice_123"),
            mutedAuthorIds = setOf("carol_789"),
            blockedAuthorIds = setOf("dave_012")
        )

        assertThat(authors).containsExactly("bob_456", "alice_123").inOrder()
        assertThrows(IllegalArgumentException::class.java) {
            effectivePublicFeedAuthors("bad/id", emptyList(), emptySet())
        }
    }
}
