package com.example.data

import com.example.base.FirestoreEmulatorTestBase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.util.UUID

class PublicPostCommentRepositoryTest : FirestoreEmulatorTestBase() {
    @Test
    fun createsRootAndReplyPaginatesWithoutDuplicatesAndSoftDeletesIrreversibly() = runBlocking {
        val uid = signInTestUser(testEmail())
        val repository = SocialRepository(firestore)
        val postId = withTimeout(TEST_TIMEOUT_MS) { createPublicPost(repository, uid) }
        repeat(5) { index ->
            withTimeout(TEST_TIMEOUT_MS) {
                repository.createPublicPostComment(postId, "Comentario $index", userId = uid).getOrThrow()
            }
        }

        val firstPage = withTimeout(TEST_TIMEOUT_MS) {
            repository.observePublicPostComments(postId, pageSize = 2).first { it.comments.size == 2 && it.hasMore }
        }
        val secondPage = withTimeout(TEST_TIMEOUT_MS) {
            repository.fetchOlderPublicPostCommentsPage(postId, "", firstPage.nextCursor, pageSize = 2).getOrThrow()
        }
        assertThat(firstPage.comments.map { it.id }.toSet().intersect(secondPage.comments.map { it.id }.toSet())).isEmpty()

        val root = firstPage.comments.first()
        val replyId = withTimeout(TEST_TIMEOUT_MS) {
            repository.createPublicPostComment(postId, "Respuesta al hilo", root.id, uid).getOrThrow()
        }
        val replyPage = withTimeout(TEST_TIMEOUT_MS) {
            repository.observePublicPostComments(postId, root.id).first { page -> page.comments.any { it.id == replyId } }
        }
        assertThat(replyPage.comments.single { it.id == replyId }.parentCommentId).isEqualTo(root.id)

        withTimeout(TEST_TIMEOUT_MS) {
            repository.editPublicPostComment(postId, root.id, "", "Comentario editado", uid).getOrThrow()
        }
        val editedRoot = withTimeout(TEST_TIMEOUT_MS) {
            repository.observePublicPostComments(postId, pageSize = 2).first { page ->
                page.comments.any { it.id == root.id && it.text == "Comentario editado" }
            }
        }
        assertThat(editedRoot.comments.single { it.id == root.id }.isDeleted).isFalse()

        withTimeout(TEST_TIMEOUT_MS) {
            repository.softDeletePublicPostComment(postId, root.id, "", uid).getOrThrow()
        }
        val removedRoot = withTimeout(TEST_TIMEOUT_MS) {
            repository.observePublicPostComments(postId, pageSize = 2).first { page ->
                page.comments.any { it.id == root.id && it.isDeleted }
            }
        }
        assertThat(removedRoot.comments.single { it.id == root.id }.text).isEmpty()
        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.createPublicPostComment(postId, "No debe añadirse", root.id, uid)
        }.isFailure).isTrue()
        val repliesAfterRemoval = withTimeout(TEST_TIMEOUT_MS) {
            repository.observePublicPostComments(postId, root.id).first { page -> page.comments.any { it.id == replyId } }
        }
        assertThat(repliesAfterRemoval.comments.single { it.id == replyId }.text).isEqualTo("Respuesta al hilo")
        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.editPublicPostComment(postId, root.id, "", "Resucitar", uid)
        }.isFailure).isTrue()
        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.softDeletePublicPostComment(postId, root.id, "", uid)
        }.isFailure).isTrue()
    }

    @Test
    fun createFailsClosedWhenPublicProfileOrPostIsNoLongerAvailable() = runBlocking {
        val uid = signInTestUser(testEmail())
        val repository = SocialRepository(firestore)
        val postId = withTimeout(TEST_TIMEOUT_MS) { createPublicPost(repository, uid) }
        repository.setPublicProfileEnabled(false, uid).getOrThrow()
        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.createPublicPostComment(postId, "Perfil desactivado", userId = uid)
        }.isFailure).isTrue()

        repository.setPublicProfileEnabled(true, uid).getOrThrow()
        repository.createPublicPostComment(postId, "Antes de borrar la publicación", userId = uid).getOrThrow()
        repository.deletePublicPost(postId, uid).getOrThrow()
        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.createPublicPostComment(postId, "Publicación retirada", userId = uid)
        }.isFailure).isTrue()
        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.fetchOlderPublicPostCommentsPage(postId, "", null, pageSize = 2)
        }.isFailure).isTrue()
    }

    @Test
    fun paginationCursorCannotCrossPostThreadPageSizeOrAuthenticatedSession() = runBlocking {
        val uid = signInTestUser(testEmail())
        val repository = SocialRepository(firestore)
        val postId = withTimeout(TEST_TIMEOUT_MS) { createPublicPost(repository, uid) }
        val otherPostId = withTimeout(TEST_TIMEOUT_MS) { createPublicPost(repository, uid) }
        val firstRootId = repository.createPublicPostComment(postId, "Primer hilo", userId = uid).getOrThrow()
        val secondRootId = repository.createPublicPostComment(postId, "Segundo hilo", userId = uid).getOrThrow()
        repeat(2) { index ->
            repository.createPublicPostComment(postId, "Reply $index", firstRootId, uid).getOrThrow()
        }
        repeat(3) { index ->
            repository.createPublicPostComment(postId, "Cursor $index", userId = uid).getOrThrow()
        }
        val page = withTimeout(TEST_TIMEOUT_MS) {
            repository.observePublicPostComments(postId, pageSize = 1).first { it.nextCursor != null }
        }
        val cursor = checkNotNull(page.nextCursor)
        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.fetchOlderPublicPostCommentsPage(otherPostId, "", cursor, pageSize = 1)
        }.isFailure).isTrue()
        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.fetchOlderPublicPostCommentsPage(postId, "", cursor, pageSize = 2)
        }.isFailure).isTrue()
        val threadPage = withTimeout(TEST_TIMEOUT_MS) {
            repository.observePublicPostComments(postId, firstRootId, pageSize = 1).first { it.nextCursor != null }
        }
        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.fetchOlderPublicPostCommentsPage(postId, secondRootId, threadPage.nextCursor, pageSize = 1)
        }.isFailure).isTrue()

        auth.signOut()
        signInTestUser(testEmail())
        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.fetchOlderPublicPostCommentsPage(postId, "", cursor, pageSize = 1)
        }.isFailure).isTrue()
    }

    @Test
    fun postAuthorCanSoftDeleteForeignCommentsAndRepliesWithAttribution() = runBlocking {
        val repository = SocialRepository(firestore)
        val aliceEmail = testEmail()
        val aliceUid = signInTestUser(aliceEmail)
        val postId = withTimeout(TEST_TIMEOUT_MS) { createPublicPost(repository, aliceUid) }

        auth.signOut()
        val bobUid = signInTestUser(testEmail())
        val bobName = "comment${UUID.randomUUID().toString().replace("-", "").take(16)}"
        repository.saveUserProfile(UserProfile(username = bobName), bobUid).getOrThrow()
        repository.setPublicProfileEnabled(true, bobUid).getOrThrow()
        val rootId = repository.createPublicPostComment(postId, "Comentario de Bob", userId = bobUid).getOrThrow()
        val replyId = repository.createPublicPostComment(postId, "Respuesta de Bob", rootId, bobUid).getOrThrow()

        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.softDeletePublicPostCommentAsPostAuthor(postId, rootId, "", bobUid)
        }.isFailure).isTrue()

        auth.signOut()
        assertThat(signInTestUser(aliceEmail)).isEqualTo(aliceUid)
        assertThat(withTimeout(TEST_TIMEOUT_MS) {
            repository.softDeletePublicPostComment(postId, rootId, "", aliceUid)
        }.isFailure).isTrue()
        repository.softDeletePublicPostCommentAsPostAuthor(postId, rootId, "", aliceUid).getOrThrow()

        val removedRoot = withTimeout(TEST_TIMEOUT_MS) {
            repository.observePublicPostComments(postId).first { page ->
                page.comments.any { it.id == rootId && it.isDeleted }
            }
        }.comments.single { it.id == rootId }
        assertThat(removedRoot.text).isEmpty()
        assertThat(removedRoot.authorId).isEqualTo(bobUid)
        assertThat(removedRoot.removedBy).isEqualTo(aliceUid)

        val repliesAfterRootRemoval = withTimeout(TEST_TIMEOUT_MS) {
            repository.observePublicPostComments(postId, rootId).first { page ->
                page.comments.any { it.id == replyId }
            }
        }
        assertThat(repliesAfterRootRemoval.comments.single { it.id == replyId }.text).isEqualTo("Respuesta de Bob")

        repository.softDeletePublicPostCommentAsPostAuthor(postId, replyId, rootId, aliceUid).getOrThrow()
        val removedReply = withTimeout(TEST_TIMEOUT_MS) {
            repository.observePublicPostComments(postId, rootId).first { page ->
                page.comments.any { it.id == replyId && it.isDeleted }
            }
        }.comments.single { it.id == replyId }
        assertThat(removedReply.removedBy).isEqualTo(aliceUid)
        assertThat(removedReply.authorId).isEqualTo(bobUid)
    }

    private suspend fun createPublicPost(repository: SocialRepository, uid: String): String {
        val username = "comment${UUID.randomUUID().toString().replace("-", "").take(16)}"
        repository.saveUserProfile(UserProfile(username = username), uid).getOrThrow()
        repository.setPublicProfileEnabled(true, uid).getOrThrow()
        return repository.createPublicPost("Publicación para comentarios", uid).getOrThrow()
    }

    private fun testEmail(): String = "public-comment-${UUID.randomUUID()}@quedadas.test"

    private companion object {
        const val TEST_TIMEOUT_MS = 15_000L
    }
}
