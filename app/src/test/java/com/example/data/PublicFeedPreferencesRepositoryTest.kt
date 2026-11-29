package com.example.data

import com.example.base.FirestoreEmulatorTestBase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.tasks.await
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.UUID

class PublicFeedPreferencesRepositoryTest : FirestoreEmulatorTestBase() {

    @Test
    fun missingPreferencesAreEmptyAndMuteChangesAreObservedIdempotently() = runBlocking {
        val uid = signInTestUser(testEmail("owner"))
        val repository = SocialRepository(firestore)
        val targetId = "target_123"

        val initial = withTimeout(TEST_TIMEOUT_MS) {
            repository.observePublicFeedPreferences(uid).first()
        }
        assertThat(initial.viewerId).isEqualTo(uid)
        assertThat(initial.mutedAuthorIds).isEmpty()

        repository.setPublicAuthorMuted(targetId, shouldMute = true, viewerId = uid).getOrThrow()
        repository.setPublicAuthorMuted(targetId, shouldMute = true, viewerId = uid).getOrThrow()
        val muted = withTimeout(TEST_TIMEOUT_MS) {
            repository.observePublicFeedPreferences(uid).first { targetId in it.mutedAuthorIds }
        }
        assertThat(muted.mutedAuthorIds).containsExactly(targetId)

        repository.setPublicAuthorMuted(targetId, shouldMute = false, viewerId = uid).getOrThrow()
        repository.setPublicAuthorMuted(targetId, shouldMute = false, viewerId = uid).getOrThrow()
        val unmuted = withTimeout(TEST_TIMEOUT_MS) {
            repository.observePublicFeedPreferences(uid).first { it.mutedAuthorIds.isEmpty() }
        }
        assertThat(unmuted.mutedAuthorIds).isEmpty()

        val stored = firestore.collection(SocialRepository.SOCIAL_GRAPH_COLLECTION)
            .document(uid)
            .collection(SocialRepository.FEED_PREFERENCES_SUBCOLLECTION)
            .document(PublicFeedPreferences.DOCUMENT_ID)
            .get()
            .await()
        assertThat(stored.exists()).isTrue()
        assertThat(stored.get("mutedAuthorIds")).isEqualTo(emptyList<String>())
    }

    @Test
    fun muteCapIsEnforcedWithoutWritingAnExtraAuthor(): Unit = runBlocking {
        val uid = signInTestUser(testEmail("cap"))
        val repository = SocialRepository(firestore)
        val mutedIds = (0 until PublicFeedPreferences.MAX_MUTED_PUBLIC_AUTHORS)
            .map { "muted_${it.toString().padStart(3, '0')}" }

        withTimeout(CAP_TEST_TIMEOUT_MS) {
            mutedIds.forEach { targetId ->
                repository.setPublicAuthorMuted(targetId, shouldMute = true, viewerId = uid).getOrThrow()
            }
        }
        val idempotentAdd = repository.setPublicAuthorMuted(mutedIds.last(), shouldMute = true, viewerId = uid)
        assertThat(idempotentAdd.isSuccess).isTrue()

        val overflow = repository.setPublicAuthorMuted("muted_overflow", shouldMute = true, viewerId = uid)
        assertThat(overflow.isFailure).isTrue()
        assertThat(overflow.exceptionOrNull()?.message).contains("límite")
        val persisted = withTimeout(TEST_TIMEOUT_MS) {
            repository.observePublicFeedPreferences(uid).first {
                it.mutedAuthorIds.size == PublicFeedPreferences.MAX_MUTED_PUBLIC_AUTHORS
            }
        }
        assertThat(persisted.mutedAuthorIds).containsExactlyElementsIn(mutedIds)
        Unit
    }

    @Test
    fun selfMuteInvalidIdAndCrossAccountOperationsAreRejected() = runBlocking {
        val aliceUid = signInTestUser(testEmail("alice"))
        val repository = SocialRepository(firestore)

        val selfMute = repository.setPublicAuthorMuted(aliceUid, shouldMute = true, viewerId = aliceUid)
        assertThat(selfMute.isFailure).isTrue()
        val invalidId = repository.setPublicAuthorMuted("bad/id", shouldMute = true, viewerId = aliceUid)
        assertThat(invalidId.isFailure).isTrue()
        val forgedViewer = repository.setPublicAuthorMuted("target_123", shouldMute = true, viewerId = "other_user")
        assertThat(forgedViewer.isFailure).isTrue()
        assertThrows(IllegalStateException::class.java) {
            repository.observePublicFeedPreferences("other_user")
        }

        auth.signOut()
        val bobUid = signInTestUser(testEmail("bob"))
        assertThat(bobUid).isNotEqualTo(aliceUid)
        val oldAccountWrite = repository.setPublicAuthorMuted("target_123", shouldMute = true, viewerId = aliceUid)
        assertThat(oldAccountWrite.isFailure).isTrue()

        val bobPreferences = withTimeout(TEST_TIMEOUT_MS) {
            repository.observePublicFeedPreferences(bobUid).first()
        }
        assertThat(bobPreferences.mutedAuthorIds).isEmpty()
    }

    private fun testEmail(suffix: String): String = "public-mute-$suffix-${UUID.randomUUID()}@adora.test"

    private companion object {
        const val TEST_TIMEOUT_MS = 15_000L
        const val CAP_TEST_TIMEOUT_MS = 90_000L
    }
}
