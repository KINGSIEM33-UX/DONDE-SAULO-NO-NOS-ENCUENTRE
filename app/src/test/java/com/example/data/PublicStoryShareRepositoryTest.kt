package com.example.data

import com.example.base.FirestoreEmulatorTestBase
import com.google.common.truth.Truth.assertThat
import com.google.firebase.firestore.Source
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.util.UUID

class PublicStoryShareRepositoryTest : FirestoreEmulatorTestBase() {
    @Test
    fun deletingPublicPostRemovesOnlyTheStoryThatLinksToThatPost() = runBlocking {
        val uid = signInTestUser("public-story-${UUID.randomUUID()}@quedadas.test")
        val repository = SocialRepository(firestore)
        repository.saveUserProfile(UserProfile(username = username()), uid).getOrThrow()
        repository.setPublicProfileEnabled(true, uid).getOrThrow()
        val linkedPostId = withTimeout(TEST_TIMEOUT_MS) {
            repository.createPublicPost("Post enlazado a la historia", uid).getOrThrow()
        }
        val otherPostId = withTimeout(TEST_TIMEOUT_MS) {
            repository.createPublicPost("Post distinto de la historia", uid).getOrThrow()
        }

        withTimeout(TEST_TIMEOUT_MS) {
            repository.sharePublicPostAsStory(linkedPostId, uid).getOrThrow()
        }
        val storyRef = firestore.collection(PublicStoryShare.COLLECTION).document(uid)

        withTimeout(TEST_TIMEOUT_MS) { repository.deletePublicPost(otherPostId, uid).getOrThrow() }
        val afterDeletingOtherPost = withTimeout(TEST_TIMEOUT_MS) { storyRef.get(Source.SERVER).await() }
        assertThat(afterDeletingOtherPost.exists()).isTrue()
        assertThat(afterDeletingOtherPost.getString("postId")).isEqualTo(linkedPostId)

        withTimeout(TEST_TIMEOUT_MS) { repository.deletePublicPost(linkedPostId, uid).getOrThrow() }
        val afterDeletingLinkedPost = withTimeout(TEST_TIMEOUT_MS) { storyRef.get(Source.SERVER).await() }
        assertThat(afterDeletingLinkedPost.exists()).isFalse()
    }

    @Test
    fun deletingPublicPostsDoesNotRemoveIndependentTextStory() = runBlocking {
        val uid = signInTestUser("public-text-story-${UUID.randomUUID()}@quedadas.test")
        val repository = SocialRepository(firestore)
        repository.saveUserProfile(UserProfile(username = username()), uid).getOrThrow()
        repository.setPublicProfileEnabled(true, uid).getOrThrow()
        val firstPostId = withTimeout(TEST_TIMEOUT_MS) {
            repository.createPublicPost("Post que no es la historia", uid).getOrThrow()
        }
        val secondPostId = withTimeout(TEST_TIMEOUT_MS) {
            repository.createPublicPost("Otro post público", uid).getOrThrow()
        }
        withTimeout(TEST_TIMEOUT_MS) {
            repository.createPublicTextStory("Historia independiente", uid).getOrThrow()
        }
        val storyRef = firestore.collection(PublicStoryShare.COLLECTION).document(uid)

        withTimeout(TEST_TIMEOUT_MS) { repository.deletePublicPost(firstPostId, uid).getOrThrow() }
        withTimeout(TEST_TIMEOUT_MS) { repository.deletePublicPost(secondPostId, uid).getOrThrow() }

        val storedStory = withTimeout(TEST_TIMEOUT_MS) { storyRef.get(Source.SERVER).await() }
        assertThat(storedStory.exists()).isTrue()
        assertThat(storedStory.getLong("schemaVersion")).isEqualTo(PublicStoryShare.TEXT_SCHEMA_VERSION)
        assertThat(storedStory.getString("text")).isEqualTo("Historia independiente")
        withTimeout(TEST_TIMEOUT_MS) { repository.deletePublicStoryShare(uid).getOrThrow() }
    }

    private fun username(prefix: String = "story"): String =
        prefix + UUID.randomUUID().toString().replace("-", "").take(16)

    private companion object {
        const val TEST_TIMEOUT_MS = 15_000L
    }
}
