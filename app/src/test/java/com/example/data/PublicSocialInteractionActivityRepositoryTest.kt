package com.example.data

import com.example.base.FirestoreEmulatorTestBase
import com.google.common.truth.Truth.assertThat
import com.google.firebase.firestore.Source
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.util.UUID

class PublicSocialInteractionActivityRepositoryTest : FirestoreEmulatorTestBase() {
    @Test
    fun followsAndLikesCreateOnePrivateActivityAndDedupeMarkerEvenAfterRetriesAndUndo() = runBlocking {
        val aliceEmail = testEmail("alice")
        val aliceId = signInTestUser(aliceEmail)
        val aliceRepository = SocialRepository(firestore)
        val aliceUsername = username("alice")
        aliceRepository.saveUserProfile(UserProfile(username = aliceUsername), aliceId).getOrThrow()
        aliceRepository.setPublicProfileEnabled(true, aliceId).getOrThrow()
        val postId = withTimeout(TEST_TIMEOUT_MS) {
            aliceRepository.createPublicPost("Publicación para avisos privados", aliceId).getOrThrow()
        }

        auth.signOut()
        val bobId = signInTestUser(testEmail("bob"))
        val bobRepository = SocialRepository(firestore)
        withTimeout(TEST_TIMEOUT_MS) { bobRepository.setFollowing(aliceId, true, bobId).getOrThrow() }
        withTimeout(TEST_TIMEOUT_MS) { bobRepository.setFollowing(aliceId, true, bobId).getOrThrow() }
        withTimeout(TEST_TIMEOUT_MS) { bobRepository.setFollowing(aliceId, false, bobId).getOrThrow() }
        withTimeout(TEST_TIMEOUT_MS) { bobRepository.setFollowing(aliceId, true, bobId).getOrThrow() }
        withTimeout(TEST_TIMEOUT_MS) { bobRepository.setOwnPublicPostLike(postId, true).getOrThrow() }
        withTimeout(TEST_TIMEOUT_MS) { bobRepository.setOwnPublicPostLike(postId, true).getOrThrow() }
        withTimeout(TEST_TIMEOUT_MS) { bobRepository.setOwnPublicPostLike(postId, false).getOrThrow() }
        withTimeout(TEST_TIMEOUT_MS) { bobRepository.setOwnPublicPostLike(postId, true).getOrThrow() }

        val dedupeCollection = firestore.collection(PublicSocialActivityDedupe.COLLECTION)
            .document(bobId)
            .collection(PublicSocialActivityDedupe.EVENTS_SUBCOLLECTION)
        val followKey = PublicSocialActivityDedupe.eventKey(PublicSocialActivityType.FOLLOW, aliceId)
        val likeKey = PublicSocialActivityDedupe.eventKey(PublicSocialActivityType.LIKE, aliceId, postId)
        val followMarker = withTimeout(TEST_TIMEOUT_MS) {
            dedupeCollection.document(followKey).get(Source.SERVER).await()
        }
        val likeMarker = withTimeout(TEST_TIMEOUT_MS) {
            dedupeCollection.document(likeKey).get(Source.SERVER).await()
        }
        assertThat(followMarker.exists()).isTrue()
        assertThat(likeMarker.exists()).isTrue()
        assertThat(followMarker.getString("type")).isEqualTo(PublicSocialActivityType.FOLLOW.wireValue)
        assertThat(likeMarker.getString("type")).isEqualTo(PublicSocialActivityType.LIKE.wireValue)
        assertThat(followMarker.getString("targetId")).isEqualTo(aliceId)
        assertThat(likeMarker.getString("postId")).isEqualTo(postId)

        auth.signOut()
        signInTestUser(aliceEmail)
        val activitySnapshot = withTimeout(TEST_TIMEOUT_MS) {
            firestore.collection(PublicSocialActivity.COLLECTION)
                .document(aliceId)
                .collection(PublicSocialActivity.ITEMS_SUBCOLLECTION)
                .limit(PublicSocialActivity.PAGE_SIZE.toLong())
                .get(Source.SERVER)
                .await()
        }
        assertThat(activitySnapshot.documents).hasSize(2)
        val followActivity = activitySnapshot.documents.single {
            it.getString("type") == PublicSocialActivityType.FOLLOW.wireValue
        }
        val likeActivity = activitySnapshot.documents.single {
            it.getString("type") == PublicSocialActivityType.LIKE.wireValue
        }
        assertThat(followActivity.getString("actorName")).isEqualTo(PublicSocialActivity.PRIVATE_ACTOR_NAME)
        assertThat(likeActivity.getString("actorName")).isEqualTo(PublicSocialActivity.PRIVATE_ACTOR_NAME)
        assertThat(followMarker.getString("activityId")).isEqualTo(followActivity.id)
        assertThat(likeMarker.getString("activityId")).isEqualTo(likeActivity.id)

        val loadedActivityIds = activitySnapshot.documents.map { it.id }.toSet()
        val marked = withTimeout(TEST_TIMEOUT_MS) {
            aliceRepository.markPublicSocialActivitiesRead(loadedActivityIds.toList(), aliceId).getOrThrow()
        }
        assertThat(marked.failure).isNull()
        assertThat(marked.readIds).containsExactlyElementsIn(loadedActivityIds)
        val repeatedMark = withTimeout(TEST_TIMEOUT_MS) {
            aliceRepository.markPublicSocialActivitiesRead(loadedActivityIds.toList(), aliceId).getOrThrow()
        }
        assertThat(repeatedMark.failure).isNull()
        assertThat(repeatedMark.readIds).containsExactlyElementsIn(loadedActivityIds)
        loadedActivityIds.forEach { activityId ->
            val persistedActivity = firestore.collection(PublicSocialActivity.COLLECTION)
                .document(aliceId)
                .collection(PublicSocialActivity.ITEMS_SUBCOLLECTION)
                .document(activityId)
                .get(Source.SERVER)
                .await()
            assertThat(persistedActivity.getTimestamp("readAt")).isNotNull()
        }

        val unauthorizedMarkerRead = runCatching {
            firestore.collection(PublicSocialActivityDedupe.COLLECTION)
                .document(bobId)
                .collection(PublicSocialActivityDedupe.EVENTS_SUBCOLLECTION)
                .document(followKey)
                .get(Source.SERVER)
                .await()
        }
        assertThat(unauthorizedMarkerRead.isFailure).isTrue()
    }

    private fun username(prefix: String): String = "$prefix${UUID.randomUUID().toString().replace("-", "").take(16)}"

    private fun testEmail(prefix: String): String = "$prefix-${UUID.randomUUID()}@adora.test"

    private companion object {
        const val TEST_TIMEOUT_MS = 15_000L
    }
}
