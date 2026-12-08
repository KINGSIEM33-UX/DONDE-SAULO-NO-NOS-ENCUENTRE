package com.example.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.PublicPost
import com.example.data.PublicProfileDetailStatus
import com.example.data.PublicStoryShare
import com.example.data.PublicStorySharesState
import com.example.data.PublicStorySharesStatus
import com.example.ui.theme.MyApplicationTheme
import com.google.common.truth.Truth.assertThat
import com.google.firebase.Timestamp
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class PublicPostLikeCardLifecycleTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun retainedCardReloadsLikeStateOnlyWhenStateBecomesMissing() {
        val loads = AtomicInteger(0)
        val likeState = mutableStateOf<PublicPostLikeState?>(null)
        val post = PublicPost(
            id = "public_post_${"a".repeat(32)}",
            authorId = "author_123",
            authorName = "Autora",
            text = "Publicación de prueba"
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                PublicPostCard(
                    post = post,
                    isOwnPost = false,
                    isDeleting = false,
                    likeState = likeState.value,
                    accountKey = "account_123",
                    onLoadLike = { loads.incrementAndGet() },
                    onToggleLike = {},
                    onDelete = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        assertThat(loads.get()).isEqualTo(1)

        composeTestRule.runOnIdle {
            likeState.value = PublicPostLikeState(status = PublicPostLikeStatus.LOADING)
        }
        composeTestRule.waitForIdle()
        composeTestRule.runOnIdle { likeState.value = PublicPostLikeState(status = PublicPostLikeStatus.READY) }
        composeTestRule.waitForIdle()
        assertThat(loads.get()).isEqualTo(1)

        composeTestRule.runOnIdle { likeState.value = null }
        composeTestRule.waitForIdle()
        assertThat(loads.get()).isEqualTo(2)
    }

    @Test
    fun storyActionIsOnlyShownForOwnPosts() {
        val ownPost = PublicPost(
            id = "public_post_${"b".repeat(32)}",
            authorId = "viewer_123",
            authorName = "Viewer",
            text = "Mi publicación"
        )
        val otherPost = PublicPost(
            id = "public_post_${"c".repeat(32)}",
            authorId = "author_123",
            authorName = "Autora",
            text = "Publicación ajena"
        )
        val clicks = AtomicInteger(0)

        composeTestRule.setContent {
            MyApplicationTheme {
                Column {
                    PublicPostCard(
                        post = ownPost,
                        isOwnPost = true,
                        isDeleting = false,
                        likeState = PublicPostLikeState(status = PublicPostLikeStatus.READY),
                        accountKey = "viewer_123",
                        onLoadLike = {},
                        onToggleLike = {},
                        onDelete = {},
                        onShareAsStory = { clicks.incrementAndGet() }
                    )
                    PublicPostCard(
                        post = otherPost,
                        isOwnPost = false,
                        isDeleting = false,
                        likeState = PublicPostLikeState(status = PublicPostLikeStatus.READY),
                        accountKey = "viewer_123",
                        onLoadLike = {},
                        onToggleLike = {},
                        onDelete = {},
                        onShareAsStory = { clicks.incrementAndGet() }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("share_public_story_${ownPost.id}").assertIsDisplayed().performClick()
        assertThat(composeTestRule.onAllNodesWithTag("share_public_story_${otherPost.id}").fetchSemanticsNodes())
            .isEmpty()
        assertThat(clicks.get()).isEqualTo(1)
    }

    @Test
    fun storyRailOpensTheLinkedPostAndOnlyOffersRemovalForOwnStory() {
        val now = System.currentTimeMillis()
        val ownStory = story("viewer_123", "viewer", "public_post_${"d".repeat(32)}", now)
        val followedStory = story("author_123", "author", "public_post_${"e".repeat(32)}", now)
        val openedPostIds = mutableListOf<String>()
        val removals = AtomicInteger(0)

        composeTestRule.setContent {
            MyApplicationTheme {
                PublicStoryRail(
                    state = PublicStorySharesState(
                        status = PublicStorySharesStatus.READY,
                        shares = listOf(ownStory, followedStory)
                    ),
                    currentUid = "viewer_123",
                    currentUserName = "Viewer",
                    currentAvatarUrl = "",
                    onOpenStory = { openedPostIds += it.postId },
                    onRemoveOwnStory = { removals.incrementAndGet() },
                    onRetry = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("public_story_author_123").assertIsDisplayed().performClick()
        assertThat(openedPostIds).containsExactly(followedStory.postId)
        composeTestRule.onNodeWithTag("remove_public_story").assertIsDisplayed().performClick()
        assertThat(removals.get()).isEqualTo(1)
    }

    @Test
    fun textStoryComposerRequiresTextAndTrimsWhatItPublishes() {
        val draft = mutableStateOf("")
        val published = mutableListOf<String>()

        composeTestRule.setContent {
            MyApplicationTheme {
                PublicTextStoryComposerDialog(
                    text = draft.value,
                    replacesCurrentStory = true,
                    onTextChanged = { draft.value = it },
                    onDismiss = {},
                    onPublish = { published += it }
                )
            }
        }

        composeTestRule.onNodeWithText("Al publicarla, reemplazará tu historia actual.").assertIsDisplayed()
        composeTestRule.onNodeWithTag("publish_public_text_story").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("public_text_story_input").performTextInput("  Texto de prueba  ")
        composeTestRule.onNodeWithTag("publish_public_text_story").assertIsEnabled().performClick()
        assertThat(published).containsExactly("Texto de prueba")
    }

    @Test
    fun textStoryViewerDoesNotDependOnLoadingItsAuthorPosts() {
        val story = PublicStoryShare(
            id = "author_123",
            schemaVersion = PublicStoryShare.TEXT_SCHEMA_VERSION,
            authorId = "author_123",
            authorName = "author",
            storyText = "Una historia sin post asociado"
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                PublicStoryViewer(
                    story = story,
                    post = null,
                    position = 1,
                    total = 1,
                    detailStatus = PublicProfileDetailStatus.CLOSED,
                    message = null,
                    onClose = {},
                    onPrevious = {},
                    onNext = {},
                    onOpenPost = {},
                    onRetry = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("public_text_story_canvas").assertIsDisplayed()
        composeTestRule.onNodeWithText("Una historia sin post asociado").assertIsDisplayed()
        assertThat(composeTestRule.onAllNodesWithTag("public_story_content_loading").fetchSemanticsNodes())
            .isEmpty()
        assertThat(composeTestRule.onAllNodesWithTag("open_public_story_post").fetchSemanticsNodes())
            .isEmpty()
    }

    @Test
    fun imageStoryViewerLoadsItsStoragePathWithoutRequiringAPost() {
        val story = mediaStory("author_123", "IMAGE")
        val requestedPath = AtomicReference<String?>(null)

        composeTestRule.setContent {
            MyApplicationTheme {
                PublicStoryViewer(
                    story = story,
                    post = null,
                    position = 1,
                    total = 1,
                    detailStatus = PublicProfileDetailStatus.CLOSED,
                    message = null,
                    onClose = {},
                    onPrevious = {},
                    onNext = {},
                    onOpenPost = {},
                    onRetry = {},
                    storyImageBytesLoader = { path ->
                        requestedPath.set(path)
                        byteArrayOf(0x01, 0x02, 0x03)
                    }
                )
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000L) { requestedPath.get() != null }
        composeTestRule.onNodeWithTag("public_story_viewer").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_story_image").assertIsDisplayed()
        assertThat(requestedPath.get()).isEqualTo(story.mediaPath)
        assertThat(composeTestRule.onAllNodesWithTag("open_public_story_post").fetchSemanticsNodes())
            .isEmpty()
        assertThat(composeTestRule.onAllNodesWithTag("public_story_content_loading").fetchSemanticsNodes())
            .isEmpty()
    }

    @Test
    fun videoStoryCacheFileIsRemovedWhenViewerCloses() {
        val story = mediaStory("author_123", "VIDEO")
        val cachedFile = AtomicReference<File?>(null)
        val isViewerVisible = mutableStateOf(true)

        composeTestRule.setContent {
            MyApplicationTheme {
                if (isViewerVisible.value) {
                    PublicStoryViewer(
                        story = story,
                        post = null,
                        position = 1,
                        total = 1,
                        detailStatus = PublicProfileDetailStatus.CLOSED,
                        message = null,
                        onClose = {},
                        onPrevious = {},
                        onNext = {},
                        onOpenPost = {},
                        onRetry = {},
                        storyVideoFileLoader = { _, destination ->
                            destination.parentFile?.mkdirs()
                            destination.writeBytes(byteArrayOf(0x00, 0x00, 0x00, 0x18))
                            cachedFile.set(destination)
                            destination
                        }
                    )
                }
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000L) { cachedFile.get()?.exists() == true }
        composeTestRule.waitForIdle()
        assertThat(cachedFile.get()?.exists()).isTrue()
        composeTestRule.runOnIdle { isViewerVisible.value = false }
        composeTestRule.waitForIdle()
        assertThat(cachedFile.get()?.exists()).isFalse()
    }

    private fun mediaStory(authorId: String, mediaType: String): PublicStoryShare {
        val mediaId = "public_story_${"1".repeat(32)}"
        val assetName = if (mediaType == PublicStoryShare.IMAGE_MEDIA_TYPE) "image" else "video"
        return PublicStoryShare(
            id = authorId,
            schemaVersion = PublicStoryShare.MEDIA_SCHEMA_VERSION,
            authorId = authorId,
            authorName = "author",
            mediaId = mediaId,
            mediaType = mediaType,
            mediaPath = "public-stories/$authorId/$mediaId/$assetName",
            videoDurationMillis = if (mediaType == PublicStoryShare.VIDEO_MEDIA_TYPE) 5_000L else 0L,
            createdAt = Timestamp(java.util.Date(System.currentTimeMillis() - 60_000L))
        )
    }

    @Test
    fun storyRailOpensViewerNavigationCloseAndOpenNormalPost() {
        val now = System.currentTimeMillis()
        val ownStory = story("viewer_123", "viewer", "public_post_${"d".repeat(32)}", now)
        val firstStory = story("author_123", "author", "public_post_${"e".repeat(32)}", now)
        val secondStory = story("author_456", "second", "public_post_${"f".repeat(32)}", now)
        val stories = listOf(ownStory, firstStory, secondStory)
        val posts = listOf(
            postForStory(ownStory, "Historia propia"),
            postForStory(firstStory, "Primera historia"),
            postForStory(secondStory, "Segunda historia")
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                PublicStoryRouteTestHost(stories, posts)
            }
        }

        composeTestRule.onNodeWithTag("public_story_author_123").performClick()
        composeTestRule.onNodeWithTag("public_story_viewer").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_story_position")
            .assertTextEquals("Historia 2 de 3 · 24 h")
        composeTestRule.onNodeWithText("Primera historia").assertIsDisplayed()

        composeTestRule.onNodeWithTag("close_public_story_viewer").performClick()
        composeTestRule.onNodeWithTag("public_story_rail").assertIsDisplayed()
        composeTestRule.onNodeWithTag("public_story_author_123").performClick()

        composeTestRule.onNodeWithTag("next_public_story").performClick()
        composeTestRule.onNodeWithTag("public_story_position")
            .assertTextEquals("Historia 3 de 3 · 24 h")
        composeTestRule.onNodeWithText("Segunda historia").assertIsDisplayed()
        composeTestRule.onNodeWithTag("previous_public_story").performClick()
        composeTestRule.onNodeWithTag("public_story_position")
            .assertTextEquals("Historia 2 de 3 · 24 h")

        composeTestRule.onNodeWithTag("open_public_story_post").performClick()
        composeTestRule.onNodeWithTag("normal_public_post_detail").assertIsDisplayed()
        composeTestRule.onNodeWithText("Publicación normal: Primera historia").assertIsDisplayed()
    }

    private fun story(authorId: String, name: String, postId: String, now: Long): PublicStoryShare {
        val createdAt = Timestamp(java.util.Date(now - 60_000L))
        return PublicStoryShare(
            id = authorId,
            authorId = authorId,
            authorName = name,
            postId = postId,
            createdAt = createdAt
        )
    }

    private fun postForStory(story: PublicStoryShare, text: String): PublicPost = PublicPost(
        id = story.postId,
        authorId = story.authorId,
        authorName = story.authorName,
        text = text
    )
}

@Composable
private fun PublicStoryRouteTestHost(stories: List<PublicStoryShare>, posts: List<PublicPost>) {
    val selectedStoryState = remember { mutableStateOf<PublicStoryShare?>(null) }
    val openedPostState = remember { mutableStateOf<PublicPost?>(null) }
    val selectedStory = selectedStoryState.value
    val openedPost = openedPostState.value

    when {
        openedPost != null -> Text(
            "Publicación normal: ${openedPost.text}",
            modifier = Modifier.testTag("normal_public_post_detail")
        )
        selectedStory != null -> {
            val index = stories.indexOfFirst {
                it.authorId == selectedStory.authorId && it.postId == selectedStory.postId
            }.coerceAtLeast(0)
            val post = posts.getOrNull(index)
            PublicStoryViewer(
                story = selectedStory,
                post = post,
                position = index + 1,
                total = stories.size,
                detailStatus = PublicProfileDetailStatus.READY,
                message = null,
                onClose = { selectedStoryState.value = null },
                onPrevious = { stories.getOrNull(index - 1)?.let { selectedStoryState.value = it } },
                onNext = { stories.getOrNull(index + 1)?.let { selectedStoryState.value = it } },
                onOpenPost = { post?.let { openedPostState.value = it } },
                onRetry = {}
            )
        }
        else -> PublicStoryRail(
            state = PublicStorySharesState(
                status = PublicStorySharesStatus.READY,
                shares = stories
            ),
            currentUid = stories.firstOrNull()?.authorId.orEmpty(),
            currentUserName = "Viewer",
            currentAvatarUrl = "",
            onOpenStory = { selectedStoryState.value = it },
            onRemoveOwnStory = {},
            onRetry = {}
        )
    }
}
