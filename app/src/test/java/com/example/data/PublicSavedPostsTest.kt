package com.example.data

import com.google.common.truth.Truth.assertThat
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import org.junit.Assert.assertThrows
import org.junit.Test

class PublicSavedPostsTest {
    private val uid = "alice_123"
    private val postId = "public_post_${"a".repeat(32)}"
    private val savedAt = Timestamp(1_700_000_000L, 123_000_000)

    @Test
    fun defaultsAndStateShapeMatchContract() {
        val saved = PublicSavedPost()
        val state = SavedPostsState()

        assertThat(saved.id).isEmpty()
        assertThat(saved.schemaVersion).isEqualTo(1L)
        assertThat(saved.userId).isEmpty()
        assertThat(saved.postId).isEmpty()
        assertThat(saved.savedAt).isNull()
        assertThat(state.status).isEqualTo(SavedPostsStatus.SIGNED_OUT)
        assertThat(state.items).isEmpty()
        assertThat(state.message).isNull()
        assertThat(state.isLoadingMore).isFalse()
        assertThat(state.hasMore).isFalse()
        assertThat(state.cursor).isNull()
        assertThat(SavedPostsPaging.PAGE_SIZE).isEqualTo(20)
    }

    @Test
    fun toCreateMapUsesExactVersionedOwnerPostAndServerTimestamp() {
        val payload = PublicSavedPost.toCreateMap("  $uid  ", " $postId ")

        assertThat(payload.keys).containsExactly("schemaVersion", "userId", "postId", "savedAt")
        assertThat(payload["schemaVersion"]).isEqualTo(1L)
        assertThat(payload["userId"]).isEqualTo(uid)
        assertThat(payload["postId"]).isEqualTo(postId)
        assertThat(payload["savedAt"]).isEqualTo(FieldValue.serverTimestamp())
    }

    @Test
    fun toCreateMapIsConceptuallyIdempotentForSameOwnerAndPost() {
        val first = PublicSavedPost.toCreateMap(uid, postId)
        val second = PublicSavedPost.toCreateMap(" $uid ", " $postId ")

        assertThat(first.keys).containsExactlyElementsIn(second.keys)
        assertThat(first["schemaVersion"]).isEqualTo(second["schemaVersion"])
        assertThat(first["userId"]).isEqualTo(second["userId"])
        assertThat(first["postId"]).isEqualTo(second["postId"])
        assertThat(first["savedAt"]).isEqualTo(second["savedAt"])
    }

    @Test
    fun toCreateMapRejectsInvalidUidAndPublicPostId() {
        assertThrows(IllegalArgumentException::class.java) {
            PublicSavedPost.toCreateMap("bad/uid", postId)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicSavedPost.toCreateMap(uid, "public_post_${"A".repeat(32)}")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PublicSavedPost.toCreateMap(uid, "group_post_${"a".repeat(32)}")
        }
    }

    @Test
    fun belongsToRequiresPathIdentityVersionAndServerResolvedTimestamp() {
        val saved = PublicSavedPost(
            id = postId,
            schemaVersion = 1L,
            userId = uid,
            postId = postId,
            savedAt = savedAt
        )

        assertThat(saved.belongsTo(uid, postId)).isTrue()
        assertThat(saved.copy(id = "other").belongsTo(uid, postId)).isFalse()
        assertThat(saved.copy(userId = "other").belongsTo(uid, postId)).isFalse()
        assertThat(saved.copy(postId = "public_post_${"b".repeat(32)}").belongsTo(uid, postId)).isFalse()
        assertThat(saved.copy(schemaVersion = 2L).belongsTo(uid, postId)).isFalse()
        assertThat(saved.copy(savedAt = null).belongsTo(uid, postId)).isFalse()
        assertThat(saved.belongsTo("bad/uid", postId)).isFalse()
        assertThat(saved.belongsTo(uid, "group_post_${"a".repeat(32)}")).isFalse()
    }

    @Test
    fun liveRefreshResetsOlderPagesWhenTheRecentPageBoundaryChanges() {
        val oldIds = (1..21).map { index ->
            "public_post_${index.toString(16).padStart(32, '0')}"
        }
        val changedFirstPage = listOf("public_post_${"f".repeat(32)}") + oldIds.take(18)
        val livePage = SavedPostsPage(
            items = changedFirstPage.map(::SavedPostItem),
            nextCursor = null,
            hasMore = false
        )
        val currentState = SavedPostsState(
            status = SavedPostsStatus.READY,
            items = oldIds.map(::SavedPostItem),
            message = "Mensaje anterior",
            isLoadingMore = true,
            hasMore = false
        )

        val merge = mergeLiveSavedPostsPage(
            currentState = currentState,
            page = livePage,
            previousRecentPageIds = oldIds.take(SavedPostsPaging.PAGE_SIZE),
            hasLoadedOlderPage = true,
            isLoadMoreInFlight = true
        )

        assertThat(merge.pageBoundaryChanged).isTrue()
        assertThat(merge.state.items.map { it.postId }).containsExactlyElementsIn(changedFirstPage).inOrder()
        assertThat(merge.state.hasMore).isFalse()
        assertThat(merge.state.isLoadingMore).isFalse()
        assertThat(merge.state.message).isNull()
    }

    @Test
    fun blockPurgesHydratedBodiesAndFreshPageCanReplaceStaleOlderItems() {
        val blockedId = "bob_456"
        val blockedPostId = "public_post_${"b".repeat(32)}"
        val availablePostId = "public_post_${"c".repeat(32)}"
        val blockedPost = PublicPost(
            id = blockedPostId,
            authorId = blockedId,
            authorName = "Bob",
            text = "private cached body",
            createdAt = Timestamp(10, 0)
        )
        val availablePost = PublicPost(
            id = availablePostId,
            authorId = "carol_789",
            authorName = "Carol",
            text = "visible body",
            createdAt = Timestamp(11, 0)
        )
        val state = SavedPostsState(
            status = SavedPostsStatus.READY,
            items = listOf(SavedPostItem(blockedPostId, blockedPost), SavedPostItem(availablePostId, availablePost))
        )

        val hidden = hideSavedPostsByAuthor(state, setOf(blockedId))
        assertThat(hidden.items.map { it.post?.text }).containsExactly(null, "visible body").inOrder()
        assertThat(hideSavedPostsByAuthor(hidden, emptySet())).isSameInstanceAs(hidden)

        val refreshedOlderPage = mergeOlderSavedPostsPage(
            existingItems = listOf(SavedPostItem(blockedPostId, blockedPost)),
            olderPageItems = listOf(SavedPostItem(blockedPostId))
        )
        assertThat(refreshedOlderPage).containsExactly(SavedPostItem(blockedPostId))
    }
}
