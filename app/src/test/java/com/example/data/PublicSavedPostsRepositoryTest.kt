package com.example.data

import com.example.base.FirestoreEmulatorTestBase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.util.UUID

class PublicSavedPostsRepositoryTest : FirestoreEmulatorTestBase() {
    @Test
    fun ownPublicPostSaveCanBeReadAddedAndRemovedIdempotently() = runBlocking {
        val uid = signInTestUser(testEmail("owner"))
        val repository = SocialRepository(firestore)
        val postId = createPublicPost(repository, uid)

        assertThat(repository.getOwnPublicPostSaved(postId).getOrThrow()).isFalse()
        repository.setOwnPublicPostSaved(postId, true).getOrThrow()
        repository.setOwnPublicPostSaved(postId, true).getOrThrow()
        assertThat(repository.getOwnPublicPostSaved(postId).getOrThrow()).isTrue()
        repository.setOwnPublicPostSaved(postId, false).getOrThrow()
        repository.setOwnPublicPostSaved(postId, false).getOrThrow()
        assertThat(repository.getOwnPublicPostSaved(postId).getOrThrow()).isFalse()
    }

    @Test
    fun publicPostSaveIsPrivateToEachAccount() = runBlocking {
        val aliceEmail = testEmail("alice")
        val bobEmail = testEmail("bob")
        val aliceUid = signInTestUser(aliceEmail)
        val repository = SocialRepository(firestore)
        val postId = createPublicPost(repository, aliceUid)
        repository.setOwnPublicPostSaved(postId, true).getOrThrow()

        auth.signOut()
        val bobUid = signInTestUser(bobEmail)
        assertThat(bobUid).isNotEqualTo(aliceUid)
        assertThat(repository.getOwnPublicPostSaved(postId).getOrThrow()).isFalse()
        repository.setOwnPublicPostSaved(postId, true).getOrThrow()
        assertThat(repository.getOwnPublicPostSaved(postId).getOrThrow()).isTrue()

        auth.signOut()
        signInTestUser(aliceEmail)
        assertThat(repository.getOwnPublicPostSaved(postId).getOrThrow()).isTrue()
    }

    @Test
    fun deletedPublicPostRemainsRemovableFromPrivateSavedList() = runBlocking {
        val uid = signInTestUser(testEmail("deleted"))
        val repository = SocialRepository(firestore)
        val postId = createPublicPost(repository, uid)
        repository.setOwnPublicPostSaved(postId, true).getOrThrow()
        repository.deletePublicPost(postId, uid).getOrThrow()

        val page = withTimeout(TEST_TIMEOUT_MS) {
            repository.observeSavedPublicPosts().first { current ->
                current.items.any { it.postId == postId }
            }
        }
        val item = page.items.first { it.postId == postId }
        assertThat(item.post).isNull()

        repository.setOwnPublicPostSaved(postId, false).getOrThrow()
        assertThat(repository.getOwnPublicPostSaved(postId).getOrThrow()).isFalse()
    }

    @Test
    fun savedPostsUseStableServerPaginationWithoutDuplicates(): Unit = runBlocking {
        val uid = signInTestUser(testEmail("paging"))
        val repository = SocialRepository(firestore)
        val postIds = (1..21).map { index ->
            val postId = createPublicPost(repository, uid, "Publicación guardada $index")
            repository.setOwnPublicPostSaved(postId, true).getOrThrow()
            postId
        }

        val firstPage = withTimeout(PAGE_TIMEOUT_MS) {
            repository.observeSavedPublicPosts().first { it.hasMore }
        }
        assertThat(firstPage.items).hasSize(SavedPostsPaging.PAGE_SIZE)
        assertThat(firstPage.nextCursor).isNotNull()
        val secondPage = repository.fetchOlderSavedPublicPostsPage(firstPage.nextCursor).getOrThrow()
        assertThat(secondPage.items).hasSize(1)
        assertThat(secondPage.hasMore).isFalse()
        assertThat(secondPage.nextCursor).isNull()
        assertThat((firstPage.items + secondPage.items).map { it.postId }.toSet())
            .containsExactlyElementsIn(postIds.toSet())

        val completedState = SavedPostsState(
            status = SavedPostsStatus.READY,
            items = firstPage.items + secondPage.items,
            hasMore = secondPage.hasMore,
            cursor = secondPage.nextCursor
        )
        val refreshed = mergeLiveSavedPostsPage(
            currentState = completedState,
            page = firstPage,
            previousRecentPageIds = firstPage.items.map { it.postId },
            hasLoadedOlderPage = true,
            isLoadMoreInFlight = false
        )
        assertThat(refreshed.pageBoundaryChanged).isFalse()
        assertThat(refreshed.state.items.map { it.postId }.toSet()).containsExactlyElementsIn(postIds.toSet())
        assertThat(refreshed.state.hasMore).isFalse()
        assertThat(refreshed.state.cursor).isNull()
    }

    private suspend fun createPublicPost(
        repository: SocialRepository,
        uid: String,
        text: String = "Publicación para probar guardados"
    ): String {
        val username = "save${UUID.randomUUID().toString().replace("-", "").take(16)}"
        repository.saveUserProfile(UserProfile(username = username), uid).getOrThrow()
        repository.setPublicProfileEnabled(true, uid).getOrThrow()
        return repository.createPublicPost(text, uid).getOrThrow()
    }

    private fun testEmail(suffix: String): String = "public-save-$suffix-${UUID.randomUUID()}@adora.test"

    private companion object {
        const val TEST_TIMEOUT_MS = 15_000L
        const val PAGE_TIMEOUT_MS = 90_000L
    }
}
