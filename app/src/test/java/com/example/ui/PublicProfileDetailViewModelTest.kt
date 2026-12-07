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
import com.example.data.PublicContentReportReason
import com.example.data.PublicContentReportSubmission
import com.example.data.PublicContentReportTarget
import com.example.data.PublicFeedStatus
import com.example.data.PublicPostCommentsStatus
import com.example.data.PublicProfileDetailStatus
import com.example.data.Repository
import com.example.data.SavedPostsStatus
import com.example.data.SocialRepository
import com.example.data.UserProfile
import com.google.common.truth.Truth.assertThat
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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
class PublicProfileDetailViewModelTest : FirestoreEmulatorTestBase() {
    @Test
    fun nonFollowedProfilePostsSupportExistingActionsAndClearWhenPageCloses() = runBlocking {
        val socialRepository = SocialRepository(firestore)
        val viewerEmail = testEmail("viewer")
        val viewerUid = signInTestUser(viewerEmail)
        socialRepository.saveUserProfile(UserProfile(username = username("viewer")), viewerUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, viewerUid).getOrThrow()

        auth.signOut()
        val authorUid = signInTestUser(testEmail("author"))
        socialRepository.saveUserProfile(UserProfile(username = username("author")), authorUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, authorUid).getOrThrow()
        val postId = socialRepository.createPublicPost("Publicación de un perfil no seguido", authorUid).getOrThrow()
        val commentId = socialRepository.createPublicPostComment(postId, "Comentario público de prueba", userId = authorUid).getOrThrow()

        auth.signOut()
        signInTestUser(viewerEmail)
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
        val viewModelStore = ViewModelStore().apply { put("public-profile-detail-test", viewModel) }
        try {
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { it.status == PublicFeedStatus.EMPTY }
            }
            viewModel.openPublicProfileDetail(authorUid)
            val detail = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first { state ->
                    state.targetUserId == authorUid && state.status == PublicProfileDetailStatus.READY &&
                        state.posts.any { it.id == postId }
                }
            }
            assertThat(detail.profile?.userId).isEqualTo(authorUid)
            assertThat(viewModel.publicFeedState.value.posts.map { it.id }).doesNotContain(postId)
            assertThat(viewModel.followingEntries.value.map { it.followedId }).doesNotContain(authorUid)

            viewModel.beginEditPublicPost(detail.posts.single { it.id == postId })
            assertThat(viewModel.publicPostEditState.value.isOpen).isFalse()

            viewModel.loadPublicPostLike(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostLikeStates.first { it[postId]?.status == PublicPostLikeStatus.READY }
            }
            viewModel.togglePublicPostLike(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostLikeStates.first { it[postId]?.isLiked == true && it[postId]?.isSaving == false }
            }

            viewModel.togglePublicPostComments(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.status == PublicPostCommentsStatus.READY &&
                        states[postId]?.comments?.any { it.id == commentId } == true
                }
            }

            viewModel.loadPublicPostSaved(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostSaveStates.first { it[postId]?.status == PublicPostSaveStatus.READY }
            }
            viewModel.togglePublicPostSaved(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { state ->
                    state.status == SavedPostsStatus.READY && state.items.any { it.postId == postId && it.post?.id == postId }
                }
            }
            viewModel.removeSavedPublicPost(postId)
            shadowOf(Looper.getMainLooper()).idle()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { state ->
                    state.status == SavedPostsStatus.EMPTY && state.items.none { it.postId == postId }
                }
            }

            val reportTarget = PublicContentReportTarget.post(postId)
            viewModel.openPublicContentReport(reportTarget)
            assertThat(viewModel.publicContentReportState.value.target).isEqualTo(reportTarget)
            viewModel.selectPublicContentReportReason(PublicContentReportReason.SPAM)
            viewModel.submitPublicContentReport()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicContentReportState.first {
                    it.submission == PublicContentReportSubmission.SUBMITTED && !it.isSubmitting
                }
            }
            viewModel.dismissPublicContentReport()
            viewModel.openPublicContentReport(reportTarget)
            assertThat(viewModel.publicContentReportState.value.target).isEqualTo(reportTarget)

            viewModel.openPublicProfileDetail(viewerUid)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first {
                    it.targetUserId == viewerUid && it.status == PublicProfileDetailStatus.EMPTY
                }
            }
            assertThat(viewModel.publicPostLikeStates.value).doesNotContainKey(postId)
            assertThat(viewModel.publicPostSaveStates.value).doesNotContainKey(postId)
            assertThat(viewModel.publicPostCommentsStates.value).doesNotContainKey(postId)
            assertThat(viewModel.publicContentReportState.value.target).isNull()
            viewModel.openPublicContentReport(reportTarget)
            viewModel.togglePublicPostComments(postId)
            assertThat(viewModel.publicContentReportState.value.target).isNull()
            assertThat(viewModel.publicPostCommentsStates.value).doesNotContainKey(postId)

            val ownPostId = socialRepository.createPublicPost("Mi publicación de prueba", viewerUid).getOrThrow()
            val ownPostState = awaitProfileState(viewModel) { state ->
                state.targetUserId == viewerUid && state.posts.any { it.id == ownPostId }
            }
            val ownPost = ownPostState.posts.single { it.id == ownPostId }
            viewModel.beginEditPublicPost(ownPost)
            assertThat(viewModel.publicPostEditState.value.isOpen).isTrue()
            viewModel.updatePublicPostEditDraft("Mi publicación corregida")
            viewModel.savePublicPostEdit()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first { state ->
                    state.posts.any { it.id == ownPostId && it.text == "Mi publicación corregida" }
                }
            }
            viewModel.openPublicProfileDetail(viewerUid, ownPostId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first { state ->
                    state.targetUserId == viewerUid && state.focusedPostId == ownPostId &&
                        state.status == PublicProfileDetailStatus.READY && state.posts.any { it.id == ownPostId }
                }
            }
            viewModel.deletePublicPost(ownPostId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first { state ->
                    state.posts.none { it.id == ownPostId } && state.focusedPostId == null &&
                        state.actionMessage == "Publicación eliminada."
                }
            }

            viewModel.openPublicProfileDetail(authorUid)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first { it.status == PublicProfileDetailStatus.READY }
            }
            viewModel.loadPublicPostLike(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostLikeStates.first { it[postId]?.status == PublicPostLikeStatus.READY }
            }
            viewModel.closePublicProfileDetail()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first { it.status == PublicProfileDetailStatus.CLOSED }
            }
            assertThat(viewModel.publicPostLikeStates.value).doesNotContainKey(postId)
            assertThat(viewModel.publicPostSaveStates.value).doesNotContainKey(postId)
            assertThat(viewModel.publicPostCommentsStates.value).doesNotContainKey(postId)

            viewModel.openPublicProfileDetail(authorUid)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first { it.status == PublicProfileDetailStatus.READY }
            }
            auth.signOut()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first { it.status == PublicProfileDetailStatus.CLOSED }
            }
            assertThat(viewModel.publicProfileDetailState.value.posts).isEmpty()
        } finally {
            auth.signOut()
            viewModelStore.clear()
            localDatabase.close()
        }
    }

    @Test
    fun focusedPostCanOpenAfterItsAuthorDisablesTheirPublicProfile() = runBlocking {
        val socialRepository = SocialRepository(firestore)
        val viewerEmail = testEmail("focused-viewer")
        val viewerUid = signInTestUser(viewerEmail)
        socialRepository.saveUserProfile(UserProfile(username = username("viewer")), viewerUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, viewerUid).getOrThrow()

        auth.signOut()
        val authorUid = signInTestUser(testEmail("focused-author"))
        socialRepository.saveUserProfile(UserProfile(username = username("author")), authorUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, authorUid).getOrThrow()
        val postId = socialRepository.createPublicPost("Sigue siendo pública aunque el perfil se desactive", authorUid)
            .getOrThrow()
        socialRepository.setPublicProfileEnabled(false, authorUid).getOrThrow()

        auth.signOut()
        signInTestUser(viewerEmail)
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
        val viewModelStore = ViewModelStore().apply { put("focused-post-disabled-profile-test", viewModel) }
        try {
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { it.status == PublicFeedStatus.EMPTY }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicAccountBlocksState.first { it.status == PublicAccountBlocksStatus.READY }
            }
            viewModel.openPublicProfileDetail(authorUid, postId)
            val detail = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first { state ->
                    state.targetUserId == authorUid && state.focusedPostId == postId &&
                        state.status == PublicProfileDetailStatus.READY && state.posts.any { it.id == postId }
                }
            }

            assertThat(detail.profile).isNull()
            assertThat(detail.posts.map { it.id }).containsExactly(postId)
            assertThat(detail.notice).contains("esta publicación sigue disponible")
        } finally {
            auth.signOut()
            viewModelStore.clear()
            localDatabase.close()
        }
    }

    @Test
    fun blockPurgesProfileFeedAndSavedBodiesAndUnblockRequiresFreshHydration() = runBlocking {
        val socialRepository = SocialRepository(firestore)
        val viewerEmail = testEmail("block-viewer")
        val viewerUid = signInTestUser(viewerEmail)
        socialRepository.saveUserProfile(UserProfile(username = username("viewer")), viewerUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, viewerUid).getOrThrow()

        val authorEmail = testEmail("block-author")
        auth.signOut()
        val authorUid = signInTestUser(authorEmail)
        val authorName = username("author")
        socialRepository.saveUserProfile(UserProfile(username = authorName), authorUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, authorUid).getOrThrow()
        val postId = socialRepository.createPublicPost("This body is hidden by the block", authorUid).getOrThrow()
        socialRepository.setFollowing(viewerUid, shouldFollow = true, userId = authorUid).getOrThrow()

        auth.signOut()
        signInTestUser(viewerEmail)
        socialRepository.setFollowing(authorUid, shouldFollow = true, userId = viewerUid).getOrThrow()
        socialRepository.setOwnPublicPostSaved(postId, saved = true).getOrThrow()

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
        val viewModelStore = ViewModelStore().apply { put("public-account-block-viewmodel-test", viewModel) }
        try {
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicAccountBlocksState.first { it.status == PublicAccountBlocksStatus.READY }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { state -> state.posts.any { it.id == postId } }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { state ->
                    state.items.any { it.postId == postId && it.post?.text == "This body is hidden by the block" }
                }
            }
            viewModel.openPublicProfileDetail(authorUid)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first { it.status == PublicProfileDetailStatus.READY }
            }

            viewModel.setPublicAccountBlocked(authorUid, authorName, "", shouldBlock = true)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicAccountBlocksState.first {
                    it.status == PublicAccountBlocksStatus.READY && authorUid in it.blockedUserIds
                }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first { it.status == PublicProfileDetailStatus.CLOSED }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { state ->
                    state.status in setOf(PublicFeedStatus.READY, PublicFeedStatus.EMPTY) &&
                        state.posts.none { it.authorId == authorUid }
                }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.followingEntries.first { it.none { entry -> entry.followedId == authorUid } }
            }
            val hiddenSavedState = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { state ->
                    state.items.any { it.postId == postId && it.post == null }
                }
            }
            assertThat(hiddenSavedState.items.single { it.postId == postId }.post).isNull()

            viewModel.setPublicAccountBlocked(authorUid, authorName, "", shouldBlock = false)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicAccountBlocksState.first {
                    it.status == PublicAccountBlocksStatus.READY && authorUid !in it.blockedUserIds
                }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { state ->
                    state.items.any { it.postId == postId && it.post?.text == "This body is hidden by the block" }
                }
            }
            assertThat(viewModel.followingEntries.value.map { it.followedId }).doesNotContain(authorUid)
            assertThat(viewModel.publicProfileDetailState.value.status).isEqualTo(PublicProfileDetailStatus.CLOSED)
        } finally {
            auth.signOut()
            viewModelStore.clear()
            localDatabase.close()
        }
    }

    @Test
    fun externalBlockChangesOpenProfileFromEmptyToNeutralUnavailableAndRefreshesSaves(): Unit = runBlocking {
        val socialRepository = SocialRepository(firestore)
        val viewerEmail = testEmail("external-block-viewer")
        val viewerUid = signInTestUser(viewerEmail)
        socialRepository.saveUserProfile(UserProfile(username = username("viewer")), viewerUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, viewerUid).getOrThrow()

        val authorEmail = testEmail("external-block-author")
        auth.signOut()
        val authorUid = signInTestUser(authorEmail)
        val authorName = username("author")
        socialRepository.saveUserProfile(UserProfile(username = authorName), authorUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, authorUid).getOrThrow()
        val postId = socialRepository.createPublicPost("Body unavailable after an external block", authorUid).getOrThrow()

        auth.signOut()
        signInTestUser(viewerEmail)
        socialRepository.setFollowing(authorUid, shouldFollow = true, userId = viewerUid).getOrThrow()
        socialRepository.setOwnPublicPostSaved(postId, saved = true).getOrThrow()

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
        val viewModelStore = ViewModelStore().apply { put("external-block-profile-detail-test", viewModel) }
        val targetAppName = "external-block-test-${UUID.randomUUID()}"
        var targetAuthForAuthor: FirebaseAuth? = null
        try {
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { it.posts.any { post -> post.id == postId } }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first {
                    it.items.any { item -> item.postId == postId && item.post?.text == "Body unavailable after an external block" }
                }
            }
            viewModel.openPublicProfileDetail(authorUid, postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first {
                    it.status == PublicProfileDetailStatus.READY && it.focusedPostId == postId &&
                        it.posts.any { post -> post.id == postId }
                }
            }

            val appContext = context.applicationContext
            val app = FirebaseApp.initializeApp(
                appContext,
                FirebaseOptions.Builder()
                    .setApplicationId("com.example.adora.external.block.test")
                    .setProjectId("demo-no-project")
                    .setApiKey("fake-api-key-for-emulator")
                    .build(),
                targetAppName
            )
            val targetAuth = FirebaseAuth.getInstance(app)
            targetAuthForAuthor = targetAuth
            val (authHost, authPort) = emulatorEndpoint("FIREBASE_AUTH_EMULATOR_HOST", "127.0.0.1:9098")
            targetAuth.useEmulator(authHost, authPort)
            targetAuth.signInWithEmailAndPassword(authorEmail, "password123").await()

            val targetFirestore = FirebaseFirestore.getInstance(app)
            val (firestoreHost, firestorePort) = emulatorEndpoint("FIRESTORE_EMULATOR_HOST", "127.0.0.1:8086")
            targetFirestore.useEmulator(firestoreHost, firestorePort)
            targetFirestore.firestoreSettings = FirebaseFirestoreSettings.Builder()
                .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
                .build()
            targetFirestore.collection("social_graph").document(authorUid)
                .collection("blocked").document(viewerUid)
                .set(PublicAccountBlock.toCreateMap(authorUid, viewerUid, username("viewer"), ""))
                .await()
            // Bump only the owner's opaque access generation so feed ordering remains unchanged.
            targetFirestore.collection("public_feed_indexes").document(authorUid)
                .update(mapOf("accessGeneration" to FieldValue.increment(1)))
                .await()

            val unavailable = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicProfileDetailState.first {
                    it.targetUserId == authorUid && it.status == PublicProfileDetailStatus.ERROR && it.posts.isEmpty()
                }
            }
            assertThat(unavailable.profile).isNull()
            assertThat(unavailable.message).isEqualTo("Este perfil público no está disponible.")
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first {
                    it.status == SavedPostsStatus.READY && it.items.any { item -> item.postId == postId && item.post == null }
                }
            }
            val feedAfterExternalBlock = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { state ->
                    state.status == PublicFeedStatus.ERROR || state.posts.none { it.id == postId }
                }
            }
            check(feedAfterExternalBlock.posts.none { it.id == postId }) {
                "Externally blocked post remained in Following feed: $feedAfterExternalBlock"
            }
        } finally {
            targetAuthForAuthor?.signOut()
            auth.signOut()
            viewModelStore.clear()
            localDatabase.close()
        }
    }

    @Test
    fun externalBlockHidesSavedOnlyPostAndClosesOpenCommentsWithoutProfileNavigation(): Unit = runBlocking {
        val socialRepository = SocialRepository(firestore)
        val viewerEmail = testEmail("saved-only-viewer")
        val viewerUid = signInTestUser(viewerEmail)
        socialRepository.saveUserProfile(UserProfile(username = username("viewer")), viewerUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, viewerUid).getOrThrow()

        val authorEmail = testEmail("saved-only-author")
        auth.signOut()
        val authorUid = signInTestUser(authorEmail)
        val authorUsername = username("author")
        socialRepository.saveUserProfile(UserProfile(username = authorUsername), authorUid).getOrThrow()
        socialRepository.setPublicProfileEnabled(true, authorUid).getOrThrow()
        val postId = socialRepository.createPublicPost("Saved-only body must disappear", authorUid).getOrThrow()
        socialRepository.createPublicPostComment(postId, "Saved-only comment", userId = authorUid).getOrThrow()

        auth.signOut()
        signInTestUser(viewerEmail)
        socialRepository.setOwnPublicPostSaved(postId, saved = true).getOrThrow()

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
        val viewModelStore = ViewModelStore().apply { put("saved-only-external-block-test", viewModel) }
        val targetAppName = "saved-only-external-block-${UUID.randomUUID()}"
        var targetAuthForAuthor: FirebaseAuth? = null
        try {
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first {
                    it.status == SavedPostsStatus.READY &&
                        it.items.any { item -> item.postId == postId && item.post?.text == "Saved-only body must disappear" }
                }
            }
            assertThat(viewModel.publicProfileDetailState.value.status).isEqualTo(PublicProfileDetailStatus.CLOSED)
            assertThat(viewModel.followingEntries.value).isEmpty()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicFeedState.first { it.status == PublicFeedStatus.EMPTY }
            }
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicAccountBlocksState.first { it.status == PublicAccountBlocksStatus.READY }
            }
            viewModel.retrySavedPublicPosts()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { state ->
                    state.status == SavedPostsStatus.READY &&
                        state.items.any { item -> item.postId == postId && item.post?.text == "Saved-only body must disappear" }
                }
            }

            viewModel.togglePublicPostComments(postId)
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { states ->
                    states[postId]?.status == PublicPostCommentsStatus.READY &&
                        states[postId]?.comments?.any { it.text == "Saved-only comment" } == true
                }
            }

            val appContext = context.applicationContext
            val app = FirebaseApp.initializeApp(
                appContext,
                FirebaseOptions.Builder()
                    .setApplicationId("com.example.adora.saved.only.external.block.test")
                    .setProjectId("demo-no-project")
                    .setApiKey("fake-api-key-for-emulator")
                    .build(),
                targetAppName
            )
            val targetAuth = FirebaseAuth.getInstance(app)
            targetAuthForAuthor = targetAuth
            val (authHost, authPort) = emulatorEndpoint("FIREBASE_AUTH_EMULATOR_HOST", "127.0.0.1:9098")
            targetAuth.useEmulator(authHost, authPort)
            targetAuth.signInWithEmailAndPassword(authorEmail, "password123").await()

            val targetFirestore = FirebaseFirestore.getInstance(app)
            val (firestoreHost, firestorePort) = emulatorEndpoint("FIRESTORE_EMULATOR_HOST", "127.0.0.1:8086")
            targetFirestore.useEmulator(firestoreHost, firestorePort)
            targetFirestore.firestoreSettings = FirebaseFirestoreSettings.Builder()
                .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
                .build()
            targetFirestore.collection("social_graph").document(authorUid)
                .collection("blocked").document(viewerUid)
                .set(PublicAccountBlock.toCreateMap(authorUid, viewerUid, username("viewer"), ""))
                .await()
            targetFirestore.collection("public_feed_indexes").document(authorUid)
                .update(mapOf("accessGeneration" to FieldValue.increment(1)))
                .await()

            val hidden = withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { state ->
                    state.items.any { item -> item.postId == postId && item.post == null }
                }
            }
            assertThat(hidden.items.single { it.postId == postId }.post).isNull()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.publicPostCommentsStates.first { it.isEmpty() }
            }
            assertThat(viewModel.publicProfileDetailState.value.status).isEqualTo(PublicProfileDetailStatus.CLOSED)

            targetFirestore.collection("social_graph").document(authorUid)
                .collection("blocked").document(viewerUid).delete().await()
            targetFirestore.collection("public_feed_indexes").document(authorUid)
                .update(mapOf("accessGeneration" to FieldValue.increment(1)))
                .await()
            withTimeout(TEST_TIMEOUT_MS) {
                viewModel.savedPostsState.first { state ->
                    state.items.any {
                        it.postId == postId && it.post?.text == "Saved-only body must disappear"
                    }
                }
            }
        } finally {
            targetAuthForAuthor?.signOut()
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

    private fun username(prefix: String): String = "$prefix${UUID.randomUUID().toString().replace("-", "").take(14)}"
    private fun testEmail(kind: String): String = "public-profile-detail-$kind-${UUID.randomUUID()}@adora.test"

    private suspend fun awaitProfileState(
        viewModel: MainViewModel,
        predicate: (com.example.data.PublicProfileDetailState) -> Boolean
    ) = withTimeout(TEST_TIMEOUT_MS) {
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val state = viewModel.publicProfileDetailState.value
            if (predicate(state)) return@withTimeout state
            delay(100)
        }
        error("Unreachable")
    }

    private companion object {
        const val TEST_TIMEOUT_MS = 45_000L
    }
}
