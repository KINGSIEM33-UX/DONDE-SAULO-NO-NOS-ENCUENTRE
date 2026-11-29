package com.example.data

import com.example.base.FirestoreEmulatorTestBase
import com.google.common.truth.Truth.assertThat
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.Source
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import org.junit.Test
import java.util.UUID

class PublicPostEditRepositoryTest : FirestoreEmulatorTestBase() {
    @Test
    fun editChangesOnlyTextAndUpdatedAtAndKeepsPostIndexStable() = runBlocking {
        val ownerUid = signInTestUser(testEmail("owner"))
        val repository = SocialRepository(firestore)
        val username = "edit${UUID.randomUUID().toString().replace("-", "").take(14)}"
        repository.saveUserProfile(UserProfile(username = username), ownerUid).getOrThrow()
        repository.setPublicProfileEnabled(true, ownerUid).getOrThrow()
        val postId = repository.createPublicPost("Original text", ownerUid).getOrThrow()
        val postRef = firestore.collection(SocialRepository.PUBLIC_POSTS_COLLECTION).document(postId)
        val indexRef = firestore.collection(SocialRepository.PUBLIC_FEED_INDEXES_COLLECTION).document(ownerUid)
        val beforePost = requireNotNull(
            postRef.get(Source.SERVER).await().toObject(
                PublicPost::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            )
        )
        val beforeIndex = indexRef.get(Source.SERVER).await()

        val edited = repository.editPublicPost(postId, "  Corrected text  ", ownerUid).getOrThrow()

        assertThat(edited.text).isEqualTo("Corrected text")
        assertThat(edited.id).isEqualTo(postId)
        assertThat(edited.authorId).isEqualTo(ownerUid)
        assertThat(edited.authorName).isEqualTo(beforePost.authorName)
        assertThat(edited.authorAvatarUrl).isEqualTo(beforePost.authorAvatarUrl)
        assertThat(edited.visibility).isEqualTo(beforePost.visibility)
        assertThat(edited.schemaVersion).isEqualTo(beforePost.schemaVersion)
        assertThat(edited.createdAt).isEqualTo(beforePost.createdAt)
        assertThat(edited.updatedAt).isNotNull()
        val afterIndex = indexRef.get(Source.SERVER).await()
        assertThat(afterIndex.get("postIds")).isEqualTo(beforeIndex.get("postIds"))
        assertThat(afterIndex.getTimestamp("updatedAt")).isEqualTo(beforeIndex.getTimestamp("updatedAt"))

        assertThat(repository.editPublicPost("$postId/child", "No", ownerUid).isFailure).isTrue()
        assertThat(repository.editPublicPost(postId, "   ", ownerUid).isFailure).isTrue()
        assertThat(repository.editPublicPost(postId, "x".repeat(PublicPost.MAX_TEXT_LENGTH + 1), ownerUid).isFailure).isTrue()

        auth.signOut()
        val otherUid = signInTestUser(testEmail("other"))
        assertThat(otherUid).isNotEqualTo(ownerUid)
        assertThat(repository.editPublicPost(postId, "Foreign edit", otherUid).isFailure).isTrue()
        val unchanged = requireNotNull(
            postRef.get(Source.SERVER).await().toObject(
                PublicPost::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            )
        )
        assertThat(unchanged.text).isEqualTo("Corrected text")
    }

    @Test
    fun deletedAndSignedOutPublicPostsCannotBeEdited() = runBlocking {
        val ownerUid = signInTestUser(testEmail("deleted"))
        val repository = SocialRepository(firestore)
        val username = "edit${UUID.randomUUID().toString().replace("-", "").take(14)}"
        repository.saveUserProfile(UserProfile(username = username), ownerUid).getOrThrow()
        repository.setPublicProfileEnabled(true, ownerUid).getOrThrow()
        val postId = repository.createPublicPost("Delete before edit", ownerUid).getOrThrow()
        repository.deletePublicPost(postId, ownerUid).getOrThrow()
        assertThat(repository.editPublicPost(postId, "Resurrected", ownerUid).isFailure).isTrue()

        auth.signOut()
        assertThat(repository.editPublicPost(postId, "Signed out", ownerUid).isFailure).isTrue()
    }

    private fun testEmail(suffix: String): String = "public-post-edit-$suffix-${UUID.randomUUID()}@adora.test"
}
