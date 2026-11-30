package com.example.data

import com.example.base.FirestoreEmulatorTestBase
import com.google.common.truth.Truth.assertThat
import com.google.firebase.firestore.Source
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.tasks.await
import org.junit.Test
import java.util.UUID

class PublicAccountBlockRepositoryTest : FirestoreEmulatorTestBase() {
    @Test
    fun blockingRemovesBothFollowEdgesAndUnblockingDoesNotRestoreThem() = runBlocking {
        val aliceEmail = testEmail("alice")
        val bobEmail = testEmail("bob")
        val aliceUid = signInTestUser(aliceEmail)
        val aliceRepository = SocialRepository(firestore)
        enableProfile(aliceRepository, aliceUid, "alice")
        aliceRepository.createPublicPost("Alice's public post", aliceUid).getOrThrow()
        assertThat(firestore.collection("public_feed_indexes").document(aliceUid)
            .get(Source.SERVER).await().getLong("accessGeneration")).isNull()

        val bobUid = signInTestUser(bobEmail)
        val bobRepository = SocialRepository(firestore)
        enableProfile(bobRepository, bobUid, "bob")
        bobRepository.setFollowing(aliceUid, shouldFollow = true, userId = bobUid).getOrThrow()

        signInTestUser(aliceEmail)
        aliceRepository.setFollowing(bobUid, shouldFollow = true, userId = aliceUid).getOrThrow()
        assertThat(aliceRepository.observeFollowing(aliceUid).first { it.isNotEmpty() }.map { it.followedId })
            .containsExactly(bobUid)

        aliceRepository.setPublicAccountBlocked(
            targetUserId = bobUid,
            shouldBlock = true,
            targetUsername = "Bob",
            targetAvatarUrl = "",
            blockerId = aliceUid
        ).getOrThrow()
        assertThat(firestore.collection("public_feed_indexes").document(aliceUid)
            .get(Source.SERVER).await().getLong("accessGeneration")).isEqualTo(1L)
        aliceRepository.setPublicAccountBlocked(
            targetUserId = bobUid,
            shouldBlock = true,
            targetUsername = "Bob",
            targetAvatarUrl = "",
            blockerId = aliceUid
        ).getOrThrow()
        assertThat(firestore.collection("public_feed_indexes").document(aliceUid)
            .get(Source.SERVER).await().getLong("accessGeneration")).isEqualTo(1L)
        val blocked = withTimeout(TEST_TIMEOUT_MS) {
            aliceRepository.observePublicAccountBlocks(aliceUid).first { snapshot ->
                snapshot.blocks.any { it.blockedUserId == bobUid }
            }
        }
        assertThat(blocked.blocks.map { it.blockedUserId }).containsExactly(bobUid)
        assertThat(aliceRepository.observeFollowing(aliceUid).first { it.isEmpty() }).isEmpty()
        aliceRepository.createPublicPost("Index order stays independent of access changes", aliceUid).getOrThrow()
        assertThat(firestore.collection("public_feed_indexes").document(aliceUid)
            .get(Source.SERVER).await().getLong("accessGeneration")).isEqualTo(1L)

        signInTestUser(bobEmail)
        assertThat(bobRepository.observeFollowing(bobUid).first { it.isEmpty() }).isEmpty()
        assertThat(bobRepository.setFollowing(aliceUid, shouldFollow = true, userId = bobUid).isFailure).isTrue()

        signInTestUser(aliceEmail)
        aliceRepository.setPublicAccountBlocked(
            targetUserId = bobUid,
            shouldBlock = false,
            targetUsername = "Bob",
            targetAvatarUrl = "",
            blockerId = aliceUid
        ).getOrThrow()
        assertThat(firestore.collection("public_feed_indexes").document(aliceUid)
            .get(Source.SERVER).await().getLong("accessGeneration")).isEqualTo(2L)
        aliceRepository.setPublicAccountBlocked(
            targetUserId = bobUid,
            shouldBlock = false,
            targetUsername = "Bob",
            targetAvatarUrl = "",
            blockerId = aliceUid
        ).getOrThrow()
        assertThat(firestore.collection("public_feed_indexes").document(aliceUid)
            .get(Source.SERVER).await().getLong("accessGeneration")).isEqualTo(2L)
        withTimeout(TEST_TIMEOUT_MS) {
            aliceRepository.observePublicAccountBlocks(aliceUid).first { snapshot ->
                snapshot.blocks.none { it.blockedUserId == bobUid }
            }
        }
        assertThat(aliceRepository.observeFollowing(aliceUid).first { it.isEmpty() }).isEmpty()
        signInTestUser(bobEmail)
        assertThat(bobRepository.observeFollowing(bobUid).first { it.isEmpty() }).isEmpty()
    }

    @Test
    fun blockingWithoutAnyPublicPostsCreatesAnEmptyAccessIndex() = runBlocking {
        val authorEmail = testEmail("no-post-author")
        val authorUid = signInTestUser(authorEmail)
        val authorRepository = SocialRepository(firestore)
        enableProfile(authorRepository, authorUid, "author")

        val viewerUid = signInTestUser(testEmail("no-post-viewer"))
        signInTestUser(authorEmail)
        val indexRef = firestore.collection("public_feed_indexes").document(authorUid)
        assertThat(indexRef.get(Source.SERVER).await().exists()).isFalse()

        authorRepository.setPublicAccountBlocked(
            targetUserId = viewerUid,
            shouldBlock = true,
            targetUsername = "Viewer",
            targetAvatarUrl = "",
            blockerId = authorUid
        ).getOrThrow()
        val createdIndex = indexRef.get(Source.SERVER).await()
        assertThat(createdIndex.get("postIds")).isEqualTo(emptyList<String>())
        assertThat(createdIndex.getLong("accessGeneration")).isEqualTo(1L)

        authorRepository.setPublicAccountBlocked(
            targetUserId = viewerUid,
            shouldBlock = false,
            targetUsername = "Viewer",
            targetAvatarUrl = "",
            blockerId = authorUid
        ).getOrThrow()
        assertThat(indexRef.get(Source.SERVER).await().getLong("accessGeneration")).isEqualTo(2L)
    }

    @Test
    fun perAuthorPermissionDenialDoesNotDiscardReadableAuthorsFromTheFeed() = runBlocking {
        val bobUid = signInTestUser(testEmail("feed-author"))
        val bobRepository = SocialRepository(firestore)
        enableProfile(bobRepository, bobUid, "bob")
        val bobPostId = bobRepository.createPublicPost("Bob's post", bobUid).getOrThrow()

        val aliceUid = signInTestUser(testEmail("feed-viewer"))
        val aliceRepository = SocialRepository(firestore)
        enableProfile(aliceRepository, aliceUid, "alice")
        val alicePostId = aliceRepository.createPublicPost("Alice's own post", aliceUid).getOrThrow()
        aliceRepository.setFollowing(bobUid, shouldFollow = true, userId = aliceUid).getOrThrow()
        aliceRepository.setPublicAccountBlocked(
            targetUserId = bobUid,
            shouldBlock = true,
            targetUsername = "Bob",
            targetAvatarUrl = "",
            blockerId = aliceUid
        ).getOrThrow()

        val visiblePosts = withTimeout(TEST_TIMEOUT_MS) {
            aliceRepository.observePublicFeed(listOf(bobUid, aliceUid)).first { posts ->
                posts.any { it.id == alicePostId }
            }
        }
        assertThat(visiblePosts.map { it.id }).contains(alicePostId)
        assertThat(visiblePosts.map { it.id }).doesNotContain(bobPostId)
    }

    @Test
    fun blockedSavedPostHydratesAsUnavailableAndReturnsOnlyAfterFreshServerReadOnUnblock() = runBlocking {
        val aliceEmail = testEmail("save-author")
        val aliceUid = signInTestUser(aliceEmail)
        val aliceRepository = SocialRepository(firestore)
        enableProfile(aliceRepository, aliceUid, "alice")
        val postId = aliceRepository.createPublicPost("Saved text must disappear while blocked", aliceUid).getOrThrow()

        val bobEmail = testEmail("save-viewer")
        val bobUid = signInTestUser(bobEmail)
        val bobRepository = SocialRepository(firestore)
        bobRepository.setOwnPublicPostSaved(postId, saved = true).getOrThrow()

        signInTestUser(aliceEmail)
        aliceRepository.setPublicAccountBlocked(
            targetUserId = bobUid,
            shouldBlock = true,
            targetUsername = "Bob",
            targetAvatarUrl = "",
            blockerId = aliceUid
        ).getOrThrow()

        signInTestUser(bobEmail)
        val unavailablePage = withTimeout(TEST_TIMEOUT_MS) {
            bobRepository.observeSavedPublicPosts().first { page -> page.items.any { it.postId == postId } }
        }
        assertThat(unavailablePage.items.single { it.postId == postId }.post).isNull()

        signInTestUser(aliceEmail)
        aliceRepository.setPublicAccountBlocked(
            targetUserId = bobUid,
            shouldBlock = false,
            targetUsername = "Bob",
            targetAvatarUrl = "",
            blockerId = aliceUid
        ).getOrThrow()
        signInTestUser(bobEmail)
        val restoredByFreshServerHydration = withTimeout(TEST_TIMEOUT_MS) {
            bobRepository.observeSavedPublicPosts().first { page ->
                page.items.any { it.postId == postId && it.post?.text == "Saved text must disappear while blocked" }
            }
        }
        assertThat(restoredByFreshServerHydration.items.single { it.postId == postId }.post?.authorId)
            .isEqualTo(aliceUid)
    }

    @Test
    fun blockObserverReadsOnlyUpToLimitPlusOneAndSurfacesOverflow() = runBlocking {
        val uid = signInTestUser(testEmail("overflow"))
        val repository = SocialRepository(firestore)
        val batch = firestore.batch()
        (0..PublicAccountBlock.MAX_BLOCKED_PUBLIC_ACCOUNTS).forEach { index ->
            val targetId = "block_target_${index.toString().padStart(3, '0')}"
            val reference = firestore.collection("social_graph")
                .document(uid)
                .collection(SocialRepository.BLOCKED_SUBCOLLECTION)
                .document(targetId)
            batch.set(reference, PublicAccountBlock.toCreateMap(uid, targetId, "Target$index", ""))
        }
        withTimeout(TEST_TIMEOUT_MS) { batch.commit().await() }

        val snapshot = withTimeout(TEST_TIMEOUT_MS) {
            repository.observePublicAccountBlocks(uid).first { it.blocks.size > PublicAccountBlock.MAX_BLOCKED_PUBLIC_ACCOUNTS }
        }
        assertThat(snapshot.blocks).hasSize(PublicAccountBlock.MAX_BLOCKED_PUBLIC_ACCOUNTS + 1)
        assertThat(snapshot.isOverflow).isTrue()
    }

    private suspend fun enableProfile(repository: SocialRepository, uid: String, prefix: String) {
        val username = "$prefix${UUID.randomUUID().toString().replace("-", "").take(16)}"
        repository.saveUserProfile(UserProfile(username = username), uid).getOrThrow()
        repository.setPublicProfileEnabled(true, uid).getOrThrow()
    }

    private fun testEmail(suffix: String): String = "public-block-$suffix-${UUID.randomUUID()}@adora.test"

    private companion object {
        const val TEST_TIMEOUT_MS = 30_000L
    }
}
