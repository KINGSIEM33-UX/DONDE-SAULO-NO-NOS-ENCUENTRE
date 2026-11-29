package com.example.data

import com.example.base.FirestoreEmulatorTestBase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class PublicProfileDetailRepositoryTest : FirestoreEmulatorTestBase() {
    @Test
    fun profileDetailReadUsesOnlyThePublicProjectionAndHandlesOwnMissingProfile() = runBlocking {
        val repository = SocialRepository(firestore)
        val testEmailForOwner = testEmail("owner")
        val testEmailForViewer = testEmail("viewer")
        val ownerUid = signInTestUser(testEmailForOwner)
        val username = "detail${UUID.randomUUID().toString().replace("-", "").take(14)}"
        repository.saveUserProfile(UserProfile(username = username, bio = "Public bio"), ownerUid).getOrThrow()
        repository.setPublicProfileEnabled(true, ownerUid).getOrThrow()

        val ownProfile = repository.getDiscoverablePublicProfile(ownerUid, ownerUid).getOrThrow()
        assertThat(ownProfile?.userId).isEqualTo(ownerUid)
        assertThat(ownProfile?.username).isEqualTo(username)

        auth.signOut()
        val viewerUid = signInTestUser(testEmailForViewer)
        val publicProfile = repository.getDiscoverablePublicProfile(ownerUid, viewerUid).getOrThrow()
        assertThat(publicProfile?.userId).isEqualTo(ownerUid)
        assertThat(publicProfile?.bio).isEqualTo("Public bio")

        val publicDocument = firestore.collection("public_profiles").document(ownerUid).get().await()
        assertThat(checkNotNull(publicDocument.data).keys).containsExactlyElementsIn(
            setOf(
                "schemaVersion", "userId", "username", "usernameLower", "bio", "avatarUrl",
                "discoverable", "createdAt", "updatedAt"
            )
        )

        val privateRead = runCatching { firestore.collection("users").document(ownerUid).get().await() }
        assertThat(privateRead.isFailure).isTrue()

        val ownMissingProfile = repository.getDiscoverablePublicProfile(viewerUid, viewerUid).getOrThrow()
        assertThat(ownMissingProfile).isNull()
        assertThat(repository.getDiscoverablePublicProfile(ownerUid, ownerUid).isFailure).isTrue()

        auth.signOut()
        assertThat(signInTestUser(testEmailForOwner)).isEqualTo(ownerUid)
        repository.setPublicProfileEnabled(false, ownerUid).getOrThrow()
        assertThat(repository.getDiscoverablePublicProfile(ownerUid, ownerUid).getOrThrow()).isNull()

        auth.signOut()
        assertThat(signInTestUser(testEmailForViewer)).isEqualTo(viewerUid)
        assertThat(repository.getDiscoverablePublicProfile(ownerUid, viewerUid).isFailure).isTrue()
    }

    private fun testEmail(kind: String): String = "profile-detail-$kind-${UUID.randomUUID()}@adora.test"
}
