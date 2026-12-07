package com.example.data

import com.example.base.FirestoreEmulatorTestBase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.util.UUID

class OwnSocialDataExportRepositoryTest : FirestoreEmulatorTestBase() {
    @Test
    fun exportContainsOnlyOwnSocialProfileAndOwnPostsWithoutAccountOrGroupSecrets() = runBlocking {
        val ownerEmail = testEmail("owner")
        val uid = signInTestUser(ownerEmail)
        val repository = SocialRepository(firestore)
        val inviteCode = "private-invite-${UUID.randomUUID().toString().take(8)}"
        val username = "export_${UUID.randomUUID().toString().replace("-", "").take(18)}"
        repository.saveUserProfile(
            UserProfile(
                username = username,
                bio = "Mi biografía social",
                avatarUrl = "https://cdn.example.test/avatar.jpg?private=token",
                curiosities = listOf("dato privado"),
                groupId = "grupo-privado-no-exportar",
                groupInviteCode = inviteCode,
                groupName = "grupo que no debe salir",
                gamesHighScore = 99L
            ),
            uid
        ).getOrThrow()
        repository.setPublicProfileEnabled(true, uid).getOrThrow()
        val postText = "Mi publicación propia: ${UUID.randomUUID()}"
        val postId = repository.createPublicPost(postText, uid).getOrThrow()

        val export = withTimeout(TEST_TIMEOUT_MS) {
            repository.createOwnSocialDataExport(uid).getOrThrow()
        }
        val json = export.toPrettyJson()

        assertThat(export.schemaVersion).isEqualTo(OwnSocialDataExport.CURRENT_SCHEMA_VERSION)
        assertThat(export.profile?.username).isEqualTo(username)
        assertThat(export.profile?.bio).isEqualTo("Mi biografía social")
        assertThat(export.profile?.publicProfileEnabled).isTrue()
        assertThat(export.publicPosts.map { it.postId }).containsExactly(postId)
        assertThat(export.publicPosts.single().text).isEqualTo(postText)
        assertThat(export.publicPosts.single().mediaType).isEqualTo(OwnSocialDataExportPost.MEDIA_NONE)
        assertThat(export.publicPosts.single().mediaIncluded).isFalse()
        assertThat(export.omittedPostReferenceCount).isEqualTo(0)
        assertThat(export.scope.maximumPublicPosts).isEqualTo(60)
        assertThat(export.scope.completeAccountExport).isFalse()
        assertThat(export.scope.importable).isFalse()

        assertThat(json).doesNotContain(uid)
        assertThat(json).doesNotContain(ownerEmail)
        assertThat(json).doesNotContain(inviteCode)
        assertThat(json).doesNotContain("grupo-privado-no-exportar")
        assertThat(json).doesNotContain("grupo que no debe salir")
        assertThat(json).doesNotContain("dato privado")
        assertThat(json).doesNotContain("private=token")
        assertThat(json).doesNotContain("cdn.example.test")
        assertThat(json).doesNotContain("group_id")
        assertThat(json).doesNotContain("group_invite_code")
        assertThat(json).doesNotContain("avatar_url")
        assertThat(json).doesNotContain("image_path")
        assertThat(json).doesNotContain("video_path")
    }

    @Test
    fun exportNeverIncludesAnotherUsersPublicPostAndRejectsAChangedAccount() = runBlocking {
        val ownerEmail = testEmail("owner")
        val ownerId = signInTestUser(ownerEmail)
        val ownerRepository = SocialRepository(firestore)
        val ownerUsername = "owner_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        ownerRepository.saveUserProfile(UserProfile(username = ownerUsername), ownerId).getOrThrow()
        ownerRepository.setPublicProfileEnabled(true, ownerId).getOrThrow()
        val ownerPost = ownerRepository.createPublicPost("Solo pertenece a owner", ownerId).getOrThrow()

        val otherEmail = testEmail("other")
        val otherId = signInTestUser(otherEmail)
        val otherRepository = SocialRepository(firestore)
        val otherUsername = "other_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        otherRepository.saveUserProfile(UserProfile(username = otherUsername), otherId).getOrThrow()
        otherRepository.setPublicProfileEnabled(true, otherId).getOrThrow()
        otherRepository.createPublicPost("Contenido de otra persona", otherId).getOrThrow()

        signInTestUser(ownerEmail)
        val ownerExport = withTimeout(TEST_TIMEOUT_MS) {
            ownerRepository.createOwnSocialDataExport(ownerId).getOrThrow()
        }
        assertThat(ownerExport.publicPosts.map { it.postId }).containsExactly(ownerPost)
        assertThat(ownerExport.publicPosts.map { it.text }).containsExactly("Solo pertenece a owner")
        assertThat(ownerExport.toPrettyJson()).doesNotContain("Contenido de otra persona")
        assertThat(ownerExport.toPrettyJson()).doesNotContain(otherId)

        signInTestUser(otherEmail)
        val staleAccountExport = ownerRepository.createOwnSocialDataExport(ownerId)
        assertThat(staleAccountExport.isFailure).isTrue()
    }

    @Test
    fun exportFailsClosedWhenTheAuthenticatedSessionEnds() = runBlocking {
        val ownerId = signInTestUser(testEmail("owner"))
        val repository = SocialRepository(firestore)

        auth.signOut()
        val result = withTimeout(TEST_TIMEOUT_MS) {
            repository.createOwnSocialDataExport(ownerId)
        }

        assertThat(result.isFailure).isTrue()
    }

    private fun testEmail(prefix: String): String = "social-export-$prefix-${UUID.randomUUID()}@adora.test"

    private companion object {
        const val TEST_TIMEOUT_MS = 30_000L
    }
}
