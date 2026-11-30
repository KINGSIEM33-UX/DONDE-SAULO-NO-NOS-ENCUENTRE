package com.example.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import com.example.data.DirectConversation
import com.example.data.DirectMessage
import com.example.data.DirectMessageDataSource
import com.example.data.PublicAccountBlocksStatus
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
    private val message: DirectMessage
) : DirectMessageDataSource {
    override suspend fun openConversation(peerId: String, userId: String): Result<DirectConversation> =
        Result.success(conversation)

    override fun observeConversations(userId: String) = flowOf(emptyList<DirectConversation>())

    override fun observeMessages(conversationId: String, userId: String) = flowOf(listOf(message))

    override suspend fun sendMessage(
        conversationId: String,
        text: String,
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
