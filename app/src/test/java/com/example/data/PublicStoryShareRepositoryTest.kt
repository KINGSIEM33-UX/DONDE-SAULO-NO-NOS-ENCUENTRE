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

    private fun username(prefix: String = "story"): String =
        prefix + UUID.randomUUID().toString().replace("-", "").take(16)

    private companion object {
        const val TEST_TIMEOUT_MS = 15_000L
    }
}
