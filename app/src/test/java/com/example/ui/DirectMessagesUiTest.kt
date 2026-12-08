package com.example.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.example.data.DirectConversation
import com.example.data.DirectMessage
import com.example.data.DirectMessageDataSource
import com.example.data.DirectMessageInboxConversation
import com.example.data.PublicAccountBlocksStatus
import com.example.data.PublicPost
import com.example.data.PublicProfile
import com.example.data.directConversationId
import com.example.ui.theme.MyApplicationTheme
import com.google.common.truth.Truth.assertThat
import com.google.firebase.Timestamp
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [36])
class DirectMessagesUiTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun publicProfileMessageActionOpensTheProvidedAction() {
        val profile = PublicProfile(
            id = "bob_456",
            userId = "bob_456",
            username = "bob",
            usernameLower = "bob",
            discoverable = true
        )
        val messageActions = AtomicInteger(0)

        composeTestRule.setContent {
            MyApplicationTheme {
                PublicProfileDetailHeader(
                    profile = profile,
                    fallbackPost = null,
                    isOwnProfile = false,
                    isFollowing = true,
                    isBusy = false,
                    isMuted = false,
                    isMuteBusy = false,
                    isMuteEnabled = true,
                    notice = null,
                    actionMessage = null,
                    onFollowChanged = { _, _ -> },
                    onMuteChanged = { _, _, _ -> },
                    onMessage = { messageActions.incrementAndGet() }
                )
            }
        }

        composeTestRule.onNodeWithTag("public_profile_detail_message")
            .assertIsDisplayed()
            .performClick()
        assertThat(messageActions.get()).isEqualTo(1)
    }

    @Test
    fun blockCheckFailureHidesExistingThreadAndDisablesRefresh() {
        val conversation = testConversation()
        val message = DirectMessage(
            id = "m".repeat(20),
            senderId = "bob_456",
            text = "texto secreto",
            createdAt = Timestamp(Date(1_700_000_000_000))
        )
        val viewModel = DirectMessagesViewModel(
            repository = UiDirectMessageDataSource(conversation, message),
            session = UiDirectMessagesSession("alice_123")
        )

        composeTestRule.runOnIdle { viewModel.openConversation("bob_456") }
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            viewModel.state.value.selectedConversation?.id == conversation.id &&
                viewModel.state.value.messages.any { it.text == message.text }
        }

        composeTestRule.setContent {
            MyApplicationTheme {
                DirectMessagesScreen(
                    viewModel = viewModel,
                    blockStatus = PublicAccountBlocksStatus.ERROR,
                    blockedUserIds = emptySet()
                )
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            viewModel.state.value.selectedConversation == null
        }

        composeTestRule.onNodeWithText(
            "No se pudo comprobar tu lista de bloqueos. Por seguridad, los mensajes están ocultos."
        ).assertIsDisplayed()
        composeTestRule.onAllNodesWithText("texto secreto").assertCountEquals(0)
        composeTestRule.onNodeWithTag("direct_messages_refresh").assertIsNotEnabled()
    }

    @Test
    fun inboxShowsNewBadgeOnlyForThePrivateUnreadConversationRow() {
        val conversation = testConversation().copy(
            lastMessageId = "m".repeat(20),
            lastMessageText = "Nuevo texto",
            lastMessageSenderId = "bob_456"
        )
        val viewModel = DirectMessagesViewModel(
            repository = UiDirectMessageDataSource(
                conversation,
                DirectMessage(
                    id = conversation.lastMessageId,
                    senderId = "bob_456",
                    text = "Nuevo texto",
                    createdAt = Timestamp(Date(1_700_000_000_000))
                ),
                inboxRows = listOf(DirectMessageInboxConversation(conversation, hasUnreadMessage = true))
            ),
            session = UiDirectMessagesSession("alice_123")
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                DirectMessagesScreen(
                    viewModel = viewModel,
                    blockStatus = PublicAccountBlocksStatus.READY,
                    blockedUserIds = emptySet()
                )
            }
        }

        val rowTag = "direct_conversation_${conversation.id}"
        val unreadTag = "direct_conversation_unread_${conversation.id}"
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag(rowTag).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag(rowTag).assertIsDisplayed()
        composeTestRule.onNodeWithTag(unreadTag, useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("Nuevo", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun inboxHidesNewBadgeWhenTheLatestMessageIsAlreadyRead() {
        val conversation = testConversation().copy(
            lastMessageId = "m".repeat(20),
            lastMessageText = "Mensaje leído",
            lastMessageSenderId = "bob_456"
        )
        val viewModel = DirectMessagesViewModel(
            repository = UiDirectMessageDataSource(
                conversation,
                DirectMessage(
                    id = conversation.lastMessageId,
                    senderId = "bob_456",
                    text = "Mensaje leído",
                    createdAt = Timestamp(Date(1_700_000_000_000))
                ),
                inboxRows = listOf(DirectMessageInboxConversation(conversation, hasUnreadMessage = false))
            ),
            session = UiDirectMessagesSession("alice_123")
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                DirectMessagesScreen(
                    viewModel = viewModel,
                    blockStatus = PublicAccountBlocksStatus.READY,
                    blockedUserIds = emptySet()
                )
            }
        }

        val rowTag = "direct_conversation_${conversation.id}"
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag(rowTag).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag(rowTag).assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("direct_conversation_unread_${conversation.id}")
            .assertCountEquals(0)
    }

    @Test
    fun sharedPostMessageOpensOriginalPostWithStoredIds() {
        val conversation = testConversation()
        val postId = "public_post_${"a".repeat(32)}"
        val message = DirectMessage(
            id = "s".repeat(20),
            senderId = "bob_456",
            text = DirectMessage.PUBLIC_POST_SHARE_TEXT,
            createdAt = Timestamp(Date(1_700_000_000_000)),
            sharedPostId = postId,
            sharedPostAuthorId = "bob_456"
        )
        val viewModel = DirectMessagesViewModel(
            repository = UiDirectMessageDataSource(conversation, message),
            session = UiDirectMessagesSession("alice_123")
        )
        val openedNavigation = java.util.concurrent.atomic.AtomicReference<SharedPublicPostNavigation?>(null)

        composeTestRule.setContent {
            MyApplicationTheme {
                DirectMessagesScreen(
                    viewModel = viewModel,
                    blockStatus = PublicAccountBlocksStatus.READY,
                    blockedUserIds = emptySet(),
                    onOpenSharedPost = { openedNavigation.set(it) }
                )
            }
        }
        composeTestRule.runOnIdle { viewModel.openConversation("bob_456") }
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            viewModel.state.value.selectedConversation?.id == conversation.id &&
                viewModel.state.value.messages.any { it.id == message.id }
        }

        composeTestRule.onNodeWithTag("open_shared_post_${message.id}")
            .assertIsDisplayed()
            .performClick()

        assertThat(openedNavigation.get()).isEqualTo(SharedPublicPostNavigation(postId, "bob_456"))
    }

    @Test
    fun shareDialogRequiresExplicitSelectionBeforeSending() {
        val conversation = testConversation()
        val inboxRows = listOf(DirectMessageInboxConversation(conversation, hasUnreadMessage = false))
        val state = DirectMessagesUiState(
            sessionUserId = "alice_123",
            inboxStatus = DirectMessagesInboxStatus.READY,
            conversations = inboxRows
        )
        val post = PublicPost(
            id = "public_post_${"b".repeat(32)}",
            authorId = "bob_456",
            authorName = "bob",
            text = "Una publicación"
        )
        val sharedWith = java.util.concurrent.atomic.AtomicReference<String?>(null)

        composeTestRule.setContent {
            var selectedConversationId by remember { mutableStateOf<String?>(null) }
            MyApplicationTheme {
                PublicPostShareDialog(
                    post = post,
                    state = state,
                    blockStatus = PublicAccountBlocksStatus.READY,
                    blockedUserIds = emptySet(),
                    currentUserId = "alice_123",
                    selectedConversationId = selectedConversationId,
                    onSelectConversation = { selectedConversationId = it },
                    onShareConversation = { sharedWith.set(it) },
                    onRetryInbox = {},
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("send_shared_public_post").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("public_post_share_conversation_${conversation.id}")
            .assertIsDisplayed()
            .performClick()
        composeTestRule.onNodeWithTag("send_shared_public_post")
            .assertIsEnabled()
            .performClick()
        assertThat(sharedWith.get()).isEqualTo(conversation.id)
    }

    @Test
    fun shareDialogShowsFailureAndAllowsRetry() {
        val conversation = testConversation()
        val state = DirectMessagesUiState(
            sessionUserId = "alice_123",
            inboxStatus = DirectMessagesInboxStatus.READY,
            conversations = listOf(DirectMessageInboxConversation(conversation, false)),
            shareStatus = DirectMessageShareStatus.FAILED,
            shareError = "No se pudo compartir. Inténtalo de nuevo."
        )
        val post = PublicPost(
            id = "public_post_${"c".repeat(32)}",
            authorId = "bob_456",
            authorName = "bob",
            text = "Una publicación"
        )
        val retryCount = AtomicInteger()

        composeTestRule.setContent {
            MyApplicationTheme {
                PublicPostShareDialog(
                    post = post,
                    state = state,
                    blockStatus = PublicAccountBlocksStatus.READY,
                    blockedUserIds = emptySet(),
                    currentUserId = "alice_123",
                    selectedConversationId = conversation.id,
                    onSelectConversation = {},
                    onShareConversation = { retryCount.incrementAndGet() },
                    onRetryInbox = {},
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithText("No se pudo compartir. Inténtalo de nuevo.").assertIsDisplayed()
        composeTestRule.onNodeWithTag("send_shared_public_post")
            .assertIsEnabled()
            .assertIsDisplayed()
            .performClick()
        assertThat(retryCount.get()).isEqualTo(1)
    }

    @Test
    fun shareDialogHidesBlockedConversations() {
        val conversation = testConversation()
        val state = DirectMessagesUiState(
            sessionUserId = "alice_123",
            inboxStatus = DirectMessagesInboxStatus.READY,
            conversations = listOf(DirectMessageInboxConversation(conversation, hasUnreadMessage = false))
        )
        val post = PublicPost(
            id = "public_post_${"b".repeat(32)}",
            authorId = "bob_456",
            authorName = "bob",
            text = "Una publicación"
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                PublicPostShareDialog(
                    post = post,
                    state = state,
                    blockStatus = PublicAccountBlocksStatus.READY,
                    blockedUserIds = setOf("bob_456"),
                    currentUserId = "alice_123",
                    selectedConversationId = null,
                    onSelectConversation = {},
                    onShareConversation = {},
                    onRetryInbox = {},
                    onDismiss = {}
                )
            }
        }
        composeTestRule.onAllNodesWithTag("public_post_share_conversation_${conversation.id}")
            .assertCountEquals(0)
        composeTestRule.onNodeWithText("No tienes conversaciones disponibles para compartir esta publicación.")
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("send_shared_public_post").assertIsNotEnabled()
    }

    @Test
    fun publicSocialMessagesButtonShowsUnreadConversationCountAndOpensInbox() {
        val conversation = testConversation()
        val state = DirectMessagesUiState(
            conversations = listOf(
                DirectMessageInboxConversation(conversation, hasUnreadMessage = true),
                DirectMessageInboxConversation(conversation, hasUnreadMessage = false)
            )
        )
        val unreadCount = unreadDirectMessageConversationCount(state)
        val openedInbox = AtomicInteger()

        assertThat(unreadCount).isEqualTo(1)
        assertThat(unreadDirectMessageConversationCount(null)).isEqualTo(0)
        assertThat(unreadDirectMessageBadgeLabel(1)).isEqualTo("1")

        composeTestRule.setContent {
            MyApplicationTheme {
                PublicSocialMessagesButton(
                    unreadConversationCount = unreadCount,
                    onClick = { openedInbox.incrementAndGet() }
                )
            }
        }

        composeTestRule.onNodeWithTag("public_social_messages_button")
            .assertIsDisplayed()
            .performClick()
        composeTestRule.onNodeWithContentDescription(
            "Abrir mensajes privados, 1 conversación sin leer"
        ).assertIsDisplayed()
        composeTestRule.onNodeWithTag(
            "public_social_unread_messages_badge",
            useUnmergedTree = true
        ).assertIsDisplayed()
        assertThat(openedInbox.get()).isEqualTo(1)
    }

    @Test
    fun publicSocialMessagesButtonHidesZeroAndCapsLargeBadge() {
        val openedInbox = AtomicInteger()
        val unreadCount = mutableStateOf(0)
        assertThat(unreadDirectMessageBadgeLabel(0)).isNull()
        assertThat(unreadDirectMessageBadgeLabel(12)).isEqualTo("9+")

        composeTestRule.setContent {
            MyApplicationTheme {
                PublicSocialMessagesButton(
                    unreadConversationCount = unreadCount.value,
                    onClick = { openedInbox.incrementAndGet() }
                )
            }
        }
        composeTestRule.onAllNodesWithTag(
            "public_social_unread_messages_badge",
            useUnmergedTree = true
        ).assertCountEquals(0)
        composeTestRule.onNodeWithContentDescription("Abrir mensajes privados")
            .assertIsDisplayed()
            .performClick()
        assertThat(openedInbox.get()).isEqualTo(1)

        composeTestRule.runOnIdle { unreadCount.value = 12 }
        composeTestRule.onNodeWithTag(
            "public_social_unread_messages_badge",
            useUnmergedTree = true
        ).assertIsDisplayed().assertTextEquals("9+")
        composeTestRule.onNodeWithContentDescription(
            "Abrir mensajes privados, 12 conversaciones sin leer"
        ).assertIsDisplayed()
    }
}

private class UiDirectMessagesSession(
    private val userId: String?
) : DirectMessagesSessionSource {
    override fun currentUserId(): String? = userId

    override fun addListener(listener: (String?) -> Unit): () -> Unit {
        listener(userId)
        return {}
    }
}

private class UiDirectMessageDataSource(
    private val conversation: DirectConversation,
    private val message: DirectMessage,
    private val inboxRows: List<DirectMessageInboxConversation> = emptyList()
) : DirectMessageDataSource {
    override suspend fun openConversation(peerId: String, userId: String): Result<DirectConversation> =
        Result.success(conversation)

    override fun observeConversations(userId: String) = flowOf(inboxRows)

    override fun observeMessages(conversationId: String, userId: String) = flowOf(listOf(message))

    override suspend fun sendMessage(
        conversationId: String,
        text: String,
        userId: String
    ): Result<Unit> = Result.success(Unit)

    override suspend fun sharePublicPost(
        conversationId: String,
        postId: String,
        userId: String
    ): Result<Unit> = Result.success(Unit)

    override suspend fun markConversationRead(
        conversationId: String,
        messageId: String,
        userId: String
    ): Result<Unit> = Result.success(Unit)
}

private fun testConversation(): DirectConversation {
    val timestamp = Timestamp(Date(1_700_000_000_000))
    return DirectConversation(
        id = directConversationId("alice_123", "bob_456"),
        schemaVersion = 1L,
        participantIds = listOf("alice_123", "bob_456"),
        participantNames = mapOf("alice_123" to "alice", "bob_456" to "bob"),
        lastMessageId = "",
        lastMessageText = "",
        lastMessageSenderId = "",
        createdAt = timestamp,
        updatedAt = timestamp
    )
}
