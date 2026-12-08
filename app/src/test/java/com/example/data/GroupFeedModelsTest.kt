package com.example.data

import com.google.common.truth.Truth.assertThat
import com.google.firebase.Timestamp
import org.junit.Assert.assertThrows
import org.junit.Test

class GroupFeedModelsTest {

    @Test
    fun belongsToGeneration_rejectsHistoricalGroupIncarnations() {
        val currentGeneration = "a".repeat(32)
        val currentPost = GroupPost(groupId = "group-1", groupGenerationId = currentGeneration)
        val oldPost = currentPost.copy(groupGenerationId = "b".repeat(32))

        assertThat(currentPost.belongsToGeneration("group-1", currentGeneration)).isTrue()
        assertThat(oldPost.belongsToGeneration("group-1", currentGeneration)).isFalse()
        assertThat(currentPost.belongsToGeneration("other-group", currentGeneration)).isFalse()
        assertThat(currentPost.belongsToGeneration("group-1", "")).isFalse()
    }

    @Test
    fun membershipMustMatchCurrentUserGroupAndGeneration() {
        val currentGeneration = "a".repeat(32)
        val group = SocialGroup(id = "group-1", generationId = currentGeneration)
        val currentMember = GroupMember(
            userId = "alice",
            groupId = "group-1",
            groupGenerationId = currentGeneration
        )

        assertThat(currentMember.belongsToActiveGroup("alice", group)).isTrue()
        assertThat(currentMember.copy(groupGenerationId = "b".repeat(32))
            .belongsToActiveGroup("alice", group)).isFalse()
        assertThat(currentMember.belongsToActiveGroup("bob", group)).isFalse()
        assertThat(currentMember.copy(groupId = "other-group")
            .belongsToActiveGroup("alice", group)).isFalse()
        assertThat(currentMember.belongsToActiveGroup("alice", group.copy(generationId = ""))).isFalse()
    }

    @Test
    fun toCreateMap_usesAuthenticatedUidAndSanitizesContent() {
        val post = GroupPost(
            authorId = "spoofed-author",
            authorName = "  Ana  ",
            groupId = "GROUP-1",
            groupGenerationId = "a".repeat(32),
            text = "  Mensaje para el grupo  "
        )

        val map = post.toCreateMap("real-auth-uid")

        assertThat(map["authorId"]).isEqualTo("real-auth-uid")
        assertThat(map["authorName"]).isEqualTo("Ana")
        assertThat(map["groupId"]).isEqualTo("GROUP-1")
        assertThat(map["groupGenerationId"]).isEqualTo("a".repeat(32))
        assertThat(map["text"]).isEqualTo("Mensaje para el grupo")
        assertThat(map).containsKey("createdAt")
        assertThat(map).containsKey("updatedAt")
    }

    @Test
    fun toCreateMap_rejectsMissingUidGroupAndText() {
        assertThrows(IllegalArgumentException::class.java) {
            GroupPost(groupId = "GROUP-1", groupGenerationId = "a".repeat(32), text = "Mensaje").toCreateMap("")
        }
        assertThrows(IllegalArgumentException::class.java) {
            GroupPost(groupId = "", groupGenerationId = "a".repeat(32), text = "Mensaje").toCreateMap("uid")
        }
        assertThrows(IllegalArgumentException::class.java) {
            GroupPost(groupId = "GROUP-1", groupGenerationId = "a".repeat(32), text = "   ").toCreateMap("uid")
        }
        assertThrows(IllegalArgumentException::class.java) {
            GroupPost(groupId = "GROUP-1", text = "Mensaje").toCreateMap("uid")
        }
        assertThrows(IllegalArgumentException::class.java) {
            GroupPost(groupId = "GROUP-1", groupGenerationId = "z".repeat(32), text = "Mensaje")
                .toCreateMap("uid")
        }
    }

    @Test
    fun toCreateMap_capsUserSuppliedLengths() {
        val map = GroupPost(
            authorName = "A".repeat(100),
            groupId = "GROUP-1",
            groupGenerationId = "a".repeat(32),
            text = "x".repeat(2200)
        ).toCreateMap("uid")

        assertThat(map["authorName"]).isEqualTo("A".repeat(80))
        assertThat(map["text"]).isEqualTo("x".repeat(2000))
    }

    @Test
    fun editUpdateMapChangesOnlyTextAndServerTimestampWithinTheSameAuthorAndGroup() {
        val generationId = "a".repeat(32)
        val post = GroupPost(
            id = "post_1",
            authorId = "alice",
            authorName = "Alice",
            groupId = "group_1",
            groupGenerationId = generationId,
            text = "Texto original",
            createdAt = Timestamp(10L, 0),
            updatedAt = Timestamp(11L, 0)
        )

        val update = post.toEditUpdateMap("alice", "post_1", "group_1", generationId, "  Texto corregido  ")

        assertThat(update.keys).containsExactly("text", "updatedAt")
        assertThat(update["text"]).isEqualTo("Texto corregido")
        assertThat(update["updatedAt"]).isNotNull()
        assertThrows(IllegalArgumentException::class.java) {
            post.toEditUpdateMap("bob", "post_1", "group_1", generationId, "No")
        }
        assertThrows(IllegalArgumentException::class.java) {
            post.toEditUpdateMap("alice", "post_1", "group_2", generationId, "No")
        }
        assertThrows(IllegalArgumentException::class.java) {
            post.toEditUpdateMap("alice", "post_1", "group_1", generationId, "   ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            post.toEditUpdateMap("alice", "post_1", "group_1", generationId, "x".repeat(2001))
        }
    }

    @Test
    fun feedState_tracksPublishingFailureAndSuccess() {
        val pending = GroupFeedState(status = GroupFeedStatus.EMPTY, isPublishing = true)
        val failed = pending.copy(isPublishing = false, actionMessage = "No se pudo publicar")
        val confirmed = failed.copy(
            actionMessage = null,
            publishSuccessToken = 1L,
            publishSuccessGroupId = "group-1"
        )

        assertThat(pending.isPublishing).isTrue()
        assertThat(failed.actionMessage).isEqualTo("No se pudo publicar")
        assertThat(confirmed.publishSuccessGroupId).isEqualTo("group-1")
        assertThat(confirmed.publishSuccessToken).isEqualTo(1L)
    }

    @Test
    fun feedState_tracksIncrementalLoadingWithoutDiscardingVisiblePosts() {
        val visiblePost = GroupPost(id = "visible", text = "Conservar")
        val ready = GroupFeedState(
            status = GroupFeedStatus.READY,
            posts = listOf(visiblePost),
            hasMore = true
        )
        val loading = ready.copy(isLoadingMore = true)
        val failed = loading.copy(
            isLoadingMore = false,
            loadMoreMessage = "No se pudo cargar más historial"
        )
        val changed = failed.copy(hasNewerPosts = true)

        assertThat(loading.posts).containsExactly(visiblePost)
        assertThat(failed.hasMore).isTrue()
        assertThat(failed.loadMoreMessage).isNotNull()
        assertThat(changed.hasNewerPosts).isTrue()
        assertThat(changed.posts).containsExactly(visiblePost)
    }

    @Test
    fun mergeGroupPostPages_deduplicatesAndUsesStableTimestampAndIdOrder() {
        val latest = GroupPost(id = "latest", createdAt = Timestamp(200L, 0))
        val tieZ = GroupPost(id = "tie-z", createdAt = Timestamp(100L, 5))
        val tieA = GroupPost(id = "tie-a", createdAt = Timestamp(100L, 5))
        val sharedRecent = GroupPost(id = "shared", text = "reciente", createdAt = Timestamp(100L, 0))
        val sharedStale = sharedRecent.copy(text = "antiguo")
        val oldest = GroupPost(id = "oldest", createdAt = Timestamp(99L, 999_999_999))

        val merged = mergeGroupPostPages(
            recentPosts = listOf(latest, tieA, sharedRecent),
            olderPosts = listOf(tieZ, sharedStale, oldest)
        )

        assertThat(merged.map { it.id }).containsExactly("latest", "tie-z", "tie-a", "shared", "oldest").inOrder()
        assertThat(merged.single { it.id == "shared" }.text).isEqualTo("reciente")
    }

    @Test
    fun groupPostCommentCreateMap_bindsAuthenticatedAuthorAndConversation() {
        val root = GroupPostComment().toCreateMap(
            authenticatedUid = "real-user",
            authenticatedDisplayName = "  Ana  ",
            expectedPostId = "post_1",
            expectedGroupId = "group_1",
            expectedGenerationId = "a".repeat(32),
            replyToCommentId = "",
            commentText = "  Buen plan  "
        )
        val reply = GroupPostComment().toCreateMap(
            authenticatedUid = "real-user",
            authenticatedDisplayName = "Ana",
            expectedPostId = "post_1",
            expectedGroupId = "group_1",
            expectedGenerationId = "a".repeat(32),
            replyToCommentId = "comment_root",
            commentText = "  Allí estaré  "
        )

        assertThat(root["authorId"]).isEqualTo("real-user")
        assertThat(root["schemaVersion"]).isEqualTo(GroupPostComment.CURRENT_SCHEMA_VERSION)
        assertThat(root["authorName"]).isEqualTo("Ana")
        assertThat(root["text"]).isEqualTo("Buen plan")
        assertThat(root["parentCommentId"]).isEqualTo("")
        assertThat(root["isDeleted"]).isEqualTo(false)
        assertThat(root).containsKey("createdAt")
        assertThat(root).containsKey("updatedAt")
        assertThat(reply["schemaVersion"]).isEqualTo(GroupPostComment.CURRENT_SCHEMA_VERSION)
        assertThat(reply["parentCommentId"]).isEqualTo("comment_root")
    }

    @Test
    fun groupPostCommentCreateMap_rejectsInvalidScopeParentAndText() {
        fun map(postId: String = "post_1", groupId: String = "group_1", generationId: String = "a".repeat(32), parentId: String = "", text: String = "comentario") =
            GroupPostComment().toCreateMap("uid", "Ana", postId, groupId, generationId, parentId, text)

        assertThrows(IllegalArgumentException::class.java) { map(postId = "../other") }
        assertThrows(IllegalArgumentException::class.java) { map(groupId = "") }
        assertThrows(IllegalArgumentException::class.java) { map(generationId = "z".repeat(32)) }
        assertThrows(IllegalArgumentException::class.java) { map(parentId = "comment/child") }
        assertThrows(IllegalArgumentException::class.java) { map(text = "  ") }
    }

    @Test
    fun mergeGroupPostCommentPages_deduplicatesAndKeepsNewestTimestampAndIdFirst() {
        val latest = GroupPostComment(id = "latest", createdAt = Timestamp(200L, 0))
        val tieZ = GroupPostComment(id = "tie-z", createdAt = Timestamp(100L, 5))
        val tieA = GroupPostComment(id = "tie-a", createdAt = Timestamp(100L, 5))
        val sharedRecent = GroupPostComment(id = "shared", text = "reciente", createdAt = Timestamp(100L, 0))
        val sharedStale = sharedRecent.copy(text = "antiguo")
        val oldest = GroupPostComment(id = "oldest", createdAt = Timestamp(99L, 999_999_999))

        val merged = mergeGroupPostCommentPages(
            recentComments = listOf(latest, tieA, sharedRecent),
            olderComments = listOf(tieZ, sharedStale, oldest)
        )

        assertThat(merged.map { it.id }).containsExactly("latest", "tie-z", "tie-a", "shared", "oldest").inOrder()
        assertThat(merged.single { it.id == "shared" }.text).isEqualTo("reciente")
        assertThat(GroupPostCommentsPaging.MAX_QUERY_SIZE).isEqualTo(21)
        assertThat(GroupPostCommentsPaging.PAGE_SIZE).isEqualTo(20)
    }
}
