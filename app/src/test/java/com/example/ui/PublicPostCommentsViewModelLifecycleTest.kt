package com.example.ui

import android.content.Context
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.base.FirestoreEmulatorTestBase
import com.example.data.AppDatabase
import com.example.data.PublicAccountBlock
import com.example.data.PublicAccountBlocksStatus
import com.example.data.PublicFeedIndex
import com.example.data.Repository
import com.example.data.SocialRepository
import com.example.data.UserProfile
import com.example.data.PublicFeedStatus
import com.example.data.PublicPostCommentsStatus
import com.google.common.truth.Truth.assertThat
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class PublicPostCommentsViewModelLifecycleTest : FirestoreEmulatorTestBase() {
    @Test
    fun publishingWorksAndChangingSessionClearsTheOpenCommentsConversation(): Unit = runBlocking {
        val uid = signInTestUser("public-comments-vm-${UUID.randomUUID()}@quedadas.test")
        val socialRepository = SocialRepository(firestore)
        val username = "vm${UUID.randomUUID().toString().replace("-", "").take(16)}"
        socialRepository.saveUserProfile(UserProfile(username = username), uid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, uid).getOrThrow()
        val postId = socialRepository.createPublicPost("Publicación de prueba ViewModel", uid).getOrThrow()
        val seededCommentIds = (0 until 22).map { index ->
            socialRepository.createPublicPostComment(postId, "Comentario de inicio $index", userId = uid).getOrThrow()
        }.toSet()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val localDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val localRepository = Repository(
            bibleSectionDao = localDatabase.bibleSectionDao(),
            verseNoteDao = localDatabase.verseNoteDao(),
            favoriteVerseDao = localDatabase.favoriteVerseDao(),
            recentChapterDao = localDatabase.recentChapterDao(),
            studyEventDao = localDatabase.studyEventDao(),
            context = context
        )
        val viewModel = MainViewModel(localRepository, socialRepository)
        val viewModelStore = ViewModelStore().apply { put("comments-test", viewModel) }
        val mainLooperPump = startMainLooperPump()
        try {
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { state ->
                    state.status == PublicFeedStatus.READY && state.posts.any { it.id == postId }
                }
            }
            viewModel.togglePublicPostComments(postId)
            val opened = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.status == PublicPostCommentsStatus.READY &&
                        states[postId]?.comments?.size == 20 && states[postId]?.hasMore == true
                }
            }
            assertThat(opened.getValue(postId).comments.map { it.id }.toSet()).hasSize(20)
            viewModel.loadMorePublicPostComments(postId)
            val paged = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.comments?.size == 22 && states[postId]?.hasMore == false &&
                        states[postId]?.isLoadingMore == false
                }
            }
            assertThat(paged.getValue(postId).comments.map { it.id }.toSet()).containsAtLeastElementsIn(seededCommentIds)

            val realtimeCommentId = socialRepository.createPublicPostComment(
                postId,
                "Comentario que llega durante la paginación",
                userId = uid
            ).getOrThrow()
            val afterRealtimeInsert = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.comments?.any { it.id == realtimeCommentId } == true &&
                        states[postId]?.comments?.size == 23
                }
            }
            assertThat(afterRealtimeInsert.getValue(postId).comments.map { it.id }.toSet())
                .containsAtLeastElementsIn(seededCommentIds + realtimeCommentId)
            assertThat(afterRealtimeInsert.getValue(postId).comments.map { it.id }.toSet())
                .hasSize(afterRealtimeInsert.getValue(postId).comments.size)

            val oldest = afterRealtimeInsert.getValue(postId).comments.last()
            viewModel.beginEditPublicPostComment(postId, oldest.id)
            viewModel.updatePublicPostCommentEditDraft(postId, "Comentario antiguo editado")
            viewModel.saveEditPublicPostComment(postId, oldest.id)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.editingCommentId == null &&
                        states[postId]?.comments?.any { it.id == oldest.id && it.text == "Comentario antiguo editado" } == true
                }
            }
            val afterEditTriggerId = socialRepository.createPublicPostComment(
                postId, "Disparar actualización tras editar", userId = uid
            ).getOrThrow()
            val afterEditRealtime = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.comments?.any { it.id == afterEditTriggerId } == true
                }
            }
            assertThat(afterEditRealtime.getValue(postId).comments.single { it.id == oldest.id }.text)
                .isEqualTo("Comentario antiguo editado")

            viewModel.softDeletePublicPostComment(postId, oldest.id)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.comments?.any { it.id == oldest.id && it.isDeleted } == true
                }
            }
            val afterDeleteTriggerId = socialRepository.createPublicPostComment(
                postId, "Disparar actualización tras retirar", userId = uid
            ).getOrThrow()
            val afterDeleteRealtime = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.comments?.any { it.id == afterDeleteTriggerId } == true
                }
            }
            assertThat(afterDeleteRealtime.getValue(postId).comments.single { it.id == oldest.id }.isDeleted).isTrue()
            assertThat(afterDeleteRealtime.getValue(postId).comments.single { it.id == oldest.id }.text).isEmpty()

            viewModel.updatePublicPostCommentDraft(postId, "Comentario enviado desde ViewModel")
            viewModel.publishPublicPostComment(postId)
            val published = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.comments?.any { it.text == "Comentario enviado desde ViewModel" } == true &&
                        states[postId]?.draft.isNullOrEmpty()
                }
            }
            assertThat(published.getValue(postId).comments).hasSize(26)
            assertThat(published.getValue(postId).comments.map { it.id }.toSet()).hasSize(26)

            auth.signOut()
            val cleared = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { it.isEmpty() }
            }
            assertThat(cleared).isEmpty()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { it.status == PublicFeedStatus.SIGNED_OUT }
            }
        } finally {
            mainLooperPump.cancel()
            auth.signOut()
            viewModelStore.clear()
            localDatabase.close()
        }
    }

    @Test
    fun localBlockImmediatelyFiltersCommentAndReplyAuthorsAndUnblockRestoresThem(): Unit = runBlocking {
        val socialRepository = SocialRepository(firestore)
        val viewerEmail = testEmail("block-viewer")
        val viewerUid = signInTestUser(viewerEmail)
        val viewerName = username("viewer")
        socialRepository.saveUserProfile(UserProfile(username = viewerName), viewerUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, viewerUid).getOrThrow()

        auth.signOut()
        val postAuthorUid = signInTestUser(testEmail("block-post-author"))
        val postAuthorName = username("postauthor")
        socialRepository.saveUserProfile(UserProfile(username = postAuthorName), postAuthorUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, postAuthorUid).getOrThrow()
        val postId = socialRepository.createPublicPost("Conversation with a blocked commenter", postAuthorUid).getOrThrow()
        val visibleRootId = socialRepository.createPublicPostComment(
            postId, "Visible root", userId = postAuthorUid
        ).getOrThrow()

        auth.signOut()
        val blockedUid = signInTestUser(testEmail("blocked-comment-author"))
        val blockedName = username("blockeduser")
        socialRepository.saveUserProfile(UserProfile(username = blockedName), blockedUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, blockedUid).getOrThrow()
        val blockedRootId = socialRepository.createPublicPostComment(
            postId, "This root should be hidden", userId = blockedUid
        ).getOrThrow()
        val blockedReplyId = socialRepository.createPublicPostComment(
            postId, "This reply should be hidden", parentCommentId = visibleRootId, userId = blockedUid
        ).getOrThrow()

        auth.signOut()
        signInTestUser(viewerEmail)
        socialRepository.setFollowing(postAuthorUid, shouldFollow = true, userId = viewerUid).getOrThrow()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val localDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val localRepository = Repository(
            bibleSectionDao = localDatabase.bibleSectionDao(),
            verseNoteDao = localDatabase.verseNoteDao(),
            favoriteVerseDao = localDatabase.favoriteVerseDao(),
            recentChapterDao = localDatabase.recentChapterDao(),
            studyEventDao = localDatabase.studyEventDao(),
            context = context
        )
        val viewModel = MainViewModel(localRepository, socialRepository)
        val viewModelStore = ViewModelStore().apply { put("comments-block-visibility-test", viewModel) }
        val mainLooperPump = startMainLooperPump()
        try {
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { it.posts.any { post -> post.id == postId } }
            }
            viewModel.togglePublicPostComments(postId)
            val unfiltered = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.status == PublicPostCommentsStatus.READY &&
                        states[postId]?.comments?.any { it.id == blockedRootId } == true
                }
            }
            assertThat(unfiltered.getValue(postId).comments.map { it.id })
                .containsAtLeast(visibleRootId, blockedRootId)
            val visibleRoot = unfiltered.getValue(postId).comments.single { it.id == visibleRootId }
            viewModel.openPublicPostCommentThread(postId, visibleRoot)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    val state = states[postId]
                    state?.parentComment?.id == visibleRootId && state.comments.any { it.id == blockedReplyId }
                }
            }

            viewModel.setPublicAccountBlocked(blockedUid, blockedName, "", shouldBlock = true)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicAccountBlocksState.first {
                    it.status == PublicAccountBlocksStatus.READY && blockedUid in it.blockedUserIds
                }
            }
            val filteredReplies = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    val state = states[postId]
                    state?.parentComment?.id == visibleRootId && state.comments.none { it.id == blockedReplyId }
                }
            }
            assertThat(filteredReplies.getValue(postId).comments.map { it.id }).doesNotContain(blockedReplyId)

            viewModel.setPublicAccountBlocked(blockedUid, blockedName, "", shouldBlock = false)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicAccountBlocksState.first {
                    it.status == PublicAccountBlocksStatus.READY && blockedUid !in it.blockedUserIds
                }
            }
            val restoredReply = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.status == PublicPostCommentsStatus.READY &&
                        states[postId]?.parentComment?.id == visibleRootId &&
                        states[postId]?.comments?.any { it.id == blockedReplyId } == true
                }
            }
            assertThat(restoredReply.getValue(postId).comments.map { it.id }).contains(blockedReplyId)
        } finally {
            mainLooperPump.cancel()
            auth.signOut()
            viewModelStore.clear()
            localDatabase.close()
        }
    }

    @Test
    fun externalCommentAuthorBlockHidesRootAndReplyAndRestoresBothWithoutManualRetry(): Unit = runBlocking {
        val socialRepository = SocialRepository(firestore)
        val viewerEmail = testEmail("external-block-viewer")
        val viewerUid = signInTestUser(viewerEmail)
        val viewerName = username("viewer")
        socialRepository.saveUserProfile(UserProfile(username = viewerName), viewerUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, viewerUid).getOrThrow()

        auth.signOut()
        val postAuthorUid = signInTestUser(testEmail("external-block-post-author"))
        val postAuthorName = username("postauthor")
        socialRepository.saveUserProfile(UserProfile(username = postAuthorName), postAuthorUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, postAuthorUid).getOrThrow()
        val postId = socialRepository.createPublicPost("A comment author can block the viewer", postAuthorUid).getOrThrow()
        val visibleRootId = socialRepository.createPublicPostComment(
            postId, "Visible root", userId = postAuthorUid
        ).getOrThrow()

        auth.signOut()
        val commentAuthorEmail = testEmail("external-block-comment-author")
        val commentAuthorUid = signInTestUser(commentAuthorEmail)
        val commentAuthorName = username("commenter")
        socialRepository.saveUserProfile(UserProfile(username = commentAuthorName), commentAuthorUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, commentAuthorUid).getOrThrow()
        val blockedRootId = socialRepository.createPublicPostComment(
            postId, "Root hidden by an external block", userId = commentAuthorUid
        ).getOrThrow()
        val blockedReplyId = socialRepository.createPublicPostComment(
            postId, "Reply hidden by an external block", parentCommentId = visibleRootId, userId = commentAuthorUid
        ).getOrThrow()

        auth.signOut()
        signInTestUser(viewerEmail)
        socialRepository.setFollowing(postAuthorUid, shouldFollow = true, userId = viewerUid).getOrThrow()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val localDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val localRepository = Repository(
            bibleSectionDao = localDatabase.bibleSectionDao(),
            verseNoteDao = localDatabase.verseNoteDao(),
            favoriteVerseDao = localDatabase.favoriteVerseDao(),
            recentChapterDao = localDatabase.recentChapterDao(),
            studyEventDao = localDatabase.studyEventDao(),
            context = context
        )
        val viewModel = MainViewModel(localRepository, socialRepository)
        val viewModelStore = ViewModelStore().apply { put("external-comment-block-test", viewModel) }
        val mainLooperPump = startMainLooperPump()
        val targetAppName = "external-comment-block-${UUID.randomUUID()}"
        var targetAuthForCommentAuthor: FirebaseAuth? = null
        try {
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { state -> state.posts.any { it.id == postId } }
            }
            viewModel.togglePublicPostComments(postId)
            val rootsBeforeBlock = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    val comments = states[postId]?.comments.orEmpty()
                    states[postId]?.status == PublicPostCommentsStatus.READY &&
                        comments.any { it.id == visibleRootId } && comments.any { it.id == blockedRootId }
                }
            }
            viewModel.openPublicPostCommentThread(
                postId,
                rootsBeforeBlock.getValue(postId).comments.single { it.id == visibleRootId }
            )
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    val state = states[postId]
                    state?.parentComment?.id == visibleRootId && state.comments.any { it.id == blockedReplyId }
                }
            }

            val app = FirebaseApp.initializeApp(
                context.applicationContext,
                FirebaseOptions.Builder()
                    .setApplicationId("com.example.adora.external.comment.block.test")
                    .setProjectId("demo-no-project")
                    .setApiKey("fake-api-key-for-emulator")
                    .build(),
                targetAppName
            )
            val targetAuth = FirebaseAuth.getInstance(app)
            targetAuthForCommentAuthor = targetAuth
            val (authHost, authPort) = emulatorEndpoint("FIREBASE_AUTH_EMULATOR_HOST", "127.0.0.1:9098")
            targetAuth.useEmulator(authHost, authPort)
            targetAuth.signInWithEmailAndPassword(commentAuthorEmail, "password123").await()

            val targetFirestore = FirebaseFirestore.getInstance(app)
            val (firestoreHost, firestorePort) = emulatorEndpoint("FIRESTORE_EMULATOR_HOST", "127.0.0.1:8086")
            targetFirestore.useEmulator(firestoreHost, firestorePort)
            targetFirestore.firestoreSettings = FirebaseFirestoreSettings.Builder()
                .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
                .build()
            val blockRef = targetFirestore.collection("social_graph").document(commentAuthorUid)
                .collection("blocked").document(viewerUid)
            suspend fun setExternalBlock(blocked: Boolean) {
                if (blocked) {
                    blockRef.set(PublicAccountBlock.toCreateMap(commentAuthorUid, viewerUid, viewerName, "")).await()
                } else {
                    blockRef.delete().await()
                }
                val feedIndexRef = targetFirestore.collection("public_feed_indexes").document(commentAuthorUid)
                val feedIndex = feedIndexRef.get().await()
                if (!feedIndex.exists()) {
                    feedIndexRef.set(
                        PublicFeedIndex.toCreateMap(commentAuthorUid, emptyList(), accessGeneration = 1L)
                    ).await()
                } else {
                    val currentGeneration = feedIndex.getLong("accessGeneration") ?: 0L
                    check(currentGeneration < Long.MAX_VALUE)
                    feedIndexRef.update("accessGeneration", currentGeneration + 1L).await()
                }
            }

            setExternalBlock(true)
            val hiddenReplyState = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    val state = states[postId]
                    state?.parentComment?.id == visibleRootId && state.comments.none { it.id == blockedReplyId }
                }
            }
            assertThat(hiddenReplyState.getValue(postId).comments.map { it.id }).doesNotContain(blockedReplyId)

            setExternalBlock(false)
            withTimeout(5_000L) {
                socialRepository.observePublicAuthorAccess(listOf(commentAuthorUid))
                    .first { access -> access[commentAuthorUid]?.canRead == true }
            }
            withTimeout(10_000L) {
                viewModel.publicPostCommentsStates.first { states ->
                    val state = states[postId]
                    state?.status == PublicPostCommentsStatus.READY && state.parentComment?.id == visibleRootId &&
                        state.comments.any { it.id == blockedReplyId }
                }
            }

            viewModel.returnToPublicPostComments(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.status == PublicPostCommentsStatus.READY &&
                        states[postId]?.comments?.any { it.id == blockedRootId } == true
                }
            }
            setExternalBlock(true)
            val hiddenRootState = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.comments?.none { it.id == blockedRootId } == true
                }
            }
            assertThat(hiddenRootState.getValue(postId).comments.map { it.id }).doesNotContain(blockedRootId)

            setExternalBlock(false)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.status == PublicPostCommentsStatus.READY &&
                        states[postId]?.comments?.any { it.id == blockedRootId } == true
                }
            }
        } finally {
            mainLooperPump.cancel()
            targetAuthForCommentAuthor?.signOut()
            // Firebase Auth retains emulator callbacks keyed by the shared test API key.
            // Deleting this app leaves a callback that crashes later apps in the same JVM.
            // Keep the signed-out app until the test process exits, as the other multi-user tests do.
            auth.signOut()
            viewModelStore.clear()
            localDatabase.close()
        }
    }

    private fun emulatorEndpoint(name: String, defaultValue: String): Pair<String, Int> {
        val endpoint = System.getenv(name)?.takeIf { it.isNotBlank() } ?: defaultValue
        val separator = endpoint.lastIndexOf(':')
        require(separator > 0 && separator < endpoint.lastIndex) { "$name must use host:port format" }
        val host = endpoint.substring(0, separator).removeSurrounding("[", "]")
        val port = endpoint.substring(separator + 1).toInt()
        return host to port
    }

    private fun CoroutineScope.startMainLooperPump(): Job = launch {
        while (isActive) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(10)
        }
    }

    private fun username(prefix: String): String = "$prefix${UUID.randomUUID().toString().replace("-", "").take(12)}"
    private fun testEmail(label: String): String = "public-comments-$label-${UUID.randomUUID()}@adora.test"

    private companion object {
        const val TEST_TIMEOUT_MS = 45_000L
    }
}
