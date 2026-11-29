package com.example.data

import com.example.base.FirestoreEmulatorTestBase
import com.google.common.truth.Truth.assertThat
import com.google.firebase.firestore.Source
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.util.UUID

class PublicPostLikeRepositoryTest : FirestoreEmulatorTestBase() {
    @Test
    fun ownPublicPostLikeReadAndWriteAreIdempotent() = runBlocking {
        val uid = signInTestUser(testEmail())
        val repository = SocialRepository(firestore)
        val postId = withTimeout(TEST_TIMEOUT_MS) { createPublicPost(repository, uid) }

        assertThat(withTimeout(TEST_TIMEOUT_MS) { repository.getOwnPublicPostLike(postId).getOrThrow() }).isFalse()
        withTimeout(TEST_TIMEOUT_MS) { repository.setOwnPublicPostLike(postId, true).getOrThrow() }
        assertThat(withTimeout(TEST_TIMEOUT_MS) { repository.getOwnPublicPostLike(postId).getOrThrow() }).isTrue()
        withTimeout(TEST_TIMEOUT_MS) { repository.setOwnPublicPostLike(postId, true).getOrThrow() }
        assertThat(withTimeout(TEST_TIMEOUT_MS) { repository.getOwnPublicPostLike(postId).getOrThrow() }).isTrue()
        withTimeout(TEST_TIMEOUT_MS) { repository.setOwnPublicPostLike(postId, false).getOrThrow() }
        withTimeout(TEST_TIMEOUT_MS) { repository.setOwnPublicPostLike(postId, false).getOrThrow() }
        assertThat(withTimeout(TEST_TIMEOUT_MS) { repository.getOwnPublicPostLike(postId).getOrThrow() }).isFalse()
    }

    @Test
    fun deletePublicPostAtomicallyTombstonesIdAndMakesLikeOperationsFailClosed() = runBlocking {
        val uid = signInTestUser(testEmail())
        val repository = SocialRepository(firestore)
        val postId = withTimeout(TEST_TIMEOUT_MS) { createPublicPost(repository, uid) }
        withTimeout(TEST_TIMEOUT_MS) { repository.setOwnPublicPostLike(postId, true).getOrThrow() }

        withTimeout(TEST_TIMEOUT_MS) { repository.deletePublicPost(postId, uid).getOrThrow() }
        assertThat(repository.getOwnPublicPostLike(postId).isFailure).isTrue()
        assertThat(repository.setOwnPublicPostLike(postId, false).isFailure).isTrue()

        val profileSnapshot = withTimeout(TEST_TIMEOUT_MS) {
            firestore.collection(SocialRepository.PUBLIC_PROFILES_COLLECTION)
                .document(uid)
                .get(Source.SERVER)
                .await()
        }
        val profile = profileSnapshot.toObject(PublicProfile::class.java)
            ?: error("El perfil público de prueba debe seguir disponible")
        val reusedPostPayload = PublicPost().toCreateMap(uid, profile, "Intento de reutilizar el ID")
        val reuseResult = runCatching {
            withTimeout(TEST_TIMEOUT_MS) {
                firestore.collection(SocialRepository.PUBLIC_POSTS_COLLECTION)
                    .document(postId)
                    .set(reusedPostPayload)
                    .await()
            }
        }
        assertThat(reuseResult.isFailure).isTrue()
    }

    private suspend fun createPublicPost(repository: SocialRepository, uid: String): String {
        val username = "like${UUID.randomUUID().toString().replace("-", "").take(16)}"
        repository.saveUserProfile(UserProfile(username = username), uid).getOrThrow()
        repository.setPublicProfileEnabled(true, uid).getOrThrow()
        return repository.createPublicPost("Publicación para probar los likes", uid).getOrThrow()
    }

    private fun testEmail(): String = "public-like-${UUID.randomUUID()}@quedadas.test"

    private companion object {
        const val TEST_TIMEOUT_MS = 15_000L
    }
}
