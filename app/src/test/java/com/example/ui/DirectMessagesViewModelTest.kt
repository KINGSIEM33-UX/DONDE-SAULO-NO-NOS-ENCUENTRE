package com.example.ui

import com.example.data.DirectConversation
import com.example.data.DirectMessage
import com.example.data.DirectMessageDataSource
import com.example.data.DirectMessageInboxConversation
import com.example.data.directConversationId
import com.google.firebase.Timestamp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import java.util.Date

@OptIn(ExperimentalCoroutinesApi::class)
class DirectMessagesViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun switchingAccountsClearsInboxAndIgnoresLateConversationOpen() = runTest(mainDispatcherRule.dispatcher) {
        val session = FakeDirectMessagesSession("alice_123")
        val repository = FakeDirectMessageRepository()
        val viewModel = DirectMessagesViewModel(repository, session)
        val oldConversation = conversation("alice_123", "carol_789")
        repository.inboxFor("alice_123").value = listOf(DirectMessageInboxConversation(oldConversation, false))
        runCurrent()
        assertEquals(listOf(DirectMessageInboxConversation(oldConversation, false)), viewModel.state.value.conversations)

        val pendingOpen = CompletableDeferred<Result<DirectConversation>>()
        repository.openResult = pendingOpen
        viewModel.openConversation("bob_456")
        runCurrent()
        assertTrue(viewModel.state.value.isOpening)

        session.switchTo("bob_456")
        assertEquals("bob_456", viewModel.state.value.sessionUserId)
        assertTrue(viewModel.state.value.conversations.isEmpty())
        assertNull(viewModel.state.value.selectedConversation)
        assertFalse(viewModel.state.value.isOpening)

        pendingOpen.complete(Result.success(conversation("alice_123", "bob_456")))
        advanceUntilIdle()
        assertEquals("bob_456", viewModel.state.value.sessionUserId)
        assertTrue(viewModel.state.value.conversations.isEmpty())
        assertNull(viewModel.state.value.selectedConversation)
    }

    @Test
    fun switchingAccountsClearsThreadAndIgnoresLateSendResult() = runTest(mainDispatcherRule.dispatcher) {
        val session = FakeDirectMessagesSession("alice_123")
        val repository = FakeDirectMessageRepository()
        val viewModel = DirectMessagesViewModel(repository, session)
        val targetConversation = conversation("alice_123", "bob_456")
        repository.openResult = CompletableDeferred(Result.success(targetConversation))
        viewModel.openConversation("bob_456")
        runCurrent()
        assertEquals(targetConversation.id, viewModel.state.value.selectedConversation?.id)
        assertEquals(DirectMessagesThreadStatus.READY, viewModel.state.value.messagesStatus)

        val pendingSend = CompletableDeferred<Result<Unit>>()
        repository.sendResult = pendingSend
        viewModel.updateDraft("Should not leak")
        viewModel.sendMessage()
        runCurrent()
        assertTrue(viewModel.state.value.isSending)

        session.switchTo("carol_789")
        assertEquals("carol_789", viewModel.state.value.sessionUserId)
        assertNull(viewModel.state.value.selectedConversation)
        assertTrue(viewModel.state.value.messages.isEmpty())
        assertEquals("", viewModel.state.value.draft)
        assertFalse(viewModel.state.value.isSending)

        pendingSend.complete(Result.success(Unit))
        advanceUntilIdle()
        assertEquals("carol_789", viewModel.state.value.sessionUserId)
        assertNull(viewModel.state.value.selectedConversation)
        assertTrue(viewModel.state.value.messages.isEmpty())
        assertEquals("", viewModel.state.value.draft)
    }

    @Test
    fun blockedProfileDoesNotStartOpenRequest() = runTest(mainDispatcherRule.dispatcher) {
        val session = FakeDirectMessagesSession("alice_123")
        val repository = FakeDirectMessageRepository()
        val viewModel = DirectMessagesViewModel(repository, session)
        viewModel.updateBlockedPeerIds(setOf("bob_456"))

        viewModel.openConversation("bob_456")
        runCurrent()

        assertEquals(0, repository.openRequests)
        assertFalse(viewModel.state.value.isOpening)
        assertTrue(viewModel.state.value.actionMessage.orEmpty().contains("bloqueo"))
    }

    @Test
    fun publicPostShareUsesAnExistingConversationAndReportsSuccess() = runTest(mainDispatcherRule.dispatcher) {
        val session = FakeDirectMessagesSession("alice_123")
        val repository = FakeDirectMessageRepository()
        val conversation = conversation("alice_123", "bob_456")
        repository.inboxFor("alice_123").value = listOf(DirectMessageInboxConversation(conversation, false))
        val viewModel = DirectMessagesViewModel(repository, session)
        runCurrent()

        val postId = "public_post_${"a".repeat(32)}"
        viewModel.sharePublicPost(conversation.id, postId)
        advanceUntilIdle()

        assertEquals(listOf(Triple(conversation.id, postId, "alice_123")), repository.shareRequests)
        assertEquals(DirectMessageShareStatus.SENT, viewModel.state.value.shareStatus)
        assertEquals(postId, viewModel.state.value.sharingPostId)
    }

    @Test
    fun blockedConversationCannotShareAPublicPost() = runTest(mainDispatcherRule.dispatcher) {
        val session = FakeDirectMessagesSession("alice_123")
        val repository = FakeDirectMessageRepository()
        val conversation = conversation("alice_123", "bob_456")
        repository.inboxFor("alice_123").value = listOf(DirectMessageInboxConversation(conversation, false))
        val viewModel = DirectMessagesViewModel(repository, session)
        runCurrent()
        viewModel.updateBlockedPeerIds(setOf("bob_456"))

        viewModel.sharePublicPost(conversation.id, "public_post_${"b".repeat(32)}")
        runCurrent()

        assertTrue(repository.shareRequests.isEmpty())
        assertEquals(DirectMessageShareStatus.FAILED, viewModel.state.value.shareStatus)
        assertTrue(viewModel.state.value.shareError.orEmpty().contains("bloqueo"))
    }

    @Test
    fun blockArrivingDuringPublicPostShareDoesNotHideSuccessfulAtomicResult() = runTest(mainDispatcherRule.dispatcher) {
        val session = FakeDirectMessagesSession("alice_123")
        val repository = FakeDirectMessageRepository()
        val conversation = conversation("alice_123", "bob_456")
        repository.inboxFor("alice_123").value = listOf(DirectMessageInboxConversation(conversation, false))
        val viewModel = DirectMessagesViewModel(repository, session)
        runCurrent()
        val pendingShare = CompletableDeferred<Result<Unit>>()
        repository.shareResult = pendingShare
        val postId = "public_post_${"d".repeat(32)}"

        viewModel.sharePublicPost(conversation.id, postId)
        runCurrent()
        assertEquals(DirectMessageShareStatus.SENDING, viewModel.state.value.shareStatus)

        viewModel.updateBlockedPeerIds(setOf("bob_456"))
        assertEquals(DirectMessageShareStatus.SENDING, viewModel.state.value.shareStatus)

        pendingShare.complete(Result.success(Unit))
        advanceUntilIdle()
        assertEquals(DirectMessageShareStatus.SENT, viewModel.state.value.shareStatus)
    }

    @Test
    fun unavailableBlockStateDuringPublicPostShareStillReportsAtomicResult() = runTest(mainDispatcherRule.dispatcher) {
        val session = FakeDirectMessagesSession("alice_123")
        val repository = FakeDirectMessageRepository()
        val conversation = conversation("alice_123", "bob_456")
        repository.inboxFor("alice_123").value = listOf(DirectMessageInboxConversation(conversation, false))
        val viewModel = DirectMessagesViewModel(repository, session)
        runCurrent()
        val pendingShare = CompletableDeferred<Result<Unit>>()
        repository.shareResult = pendingShare
        val postId = "public_post_${"e".repeat(32)}"

        viewModel.sharePublicPost(conversation.id, postId)
        runCurrent()
        assertEquals(DirectMessageShareStatus.SENDING, viewModel.state.value.shareStatus)

        viewModel.clearForUnavailableBlockState()
        assertTrue(viewModel.state.value.conversations.isEmpty())
        assertEquals(DirectMessageShareStatus.SENDING, viewModel.state.value.shareStatus)

        pendingShare.complete(Result.success(Unit))
        advanceUntilIdle()

        assertEquals(DirectMessageShareStatus.SENT, viewModel.state.value.shareStatus)
        assertEquals(postId, viewModel.state.value.sharingPostId)
    }

    @Test
    fun switchingAccountsClearsShareStateAndIgnoresLateShareResult() = runTest(mainDispatcherRule.dispatcher) {
        val session = FakeDirectMessagesSession("alice_123")
        val repository = FakeDirectMessageRepository()
        val conversation = conversation("alice_123", "bob_456")
        repository.inboxFor("alice_123").value = listOf(DirectMessageInboxConversation(conversation, false))
        val viewModel = DirectMessagesViewModel(repository, session)
        runCurrent()
        val pendingShare = CompletableDeferred<Result<Unit>>()
        repository.shareResult = pendingShare
        val postId = "public_post_${"c".repeat(32)}"

        viewModel.sharePublicPost(conversation.id, postId)
        runCurrent()
        assertEquals(DirectMessageShareStatus.SENDING, viewModel.state.value.shareStatus)

        session.switchTo("carol_789")
        assertEquals("carol_789", viewModel.state.value.sessionUserId)
        assertEquals(DirectMessageShareStatus.IDLE, viewModel.state.value.shareStatus)
        assertNull(viewModel.state.value.sharingPostId)

        pendingShare.complete(Result.success(Unit))
        advanceUntilIdle()
        assertEquals("carol_789", viewModel.state.value.sessionUserId)
        assertEquals(DirectMessageShareStatus.IDLE, viewModel.state.value.shareStatus)
        assertNull(viewModel.state.value.sharingPostId)
    }

    @Test
    fun observingLatestIncomingMessageMarksOnlyThatMessageRead() = runTest(mainDispatcherRule.dispatcher) {
        val session = FakeDirectMessagesSession("alice_123")
        val repository = FakeDirectMessageRepository()
        val viewModel = DirectMessagesViewModel(repository, session)
        val olderIncoming = DirectMessage(
            id = "a".repeat(20),
            senderId = "bob_456",
            text = "Mensaje anterior",
            createdAt = Timestamp(Date(1_699_999_000_000))
        )
        val incoming = DirectMessage(
            id = "m".repeat(20),
            senderId = "bob_456",
            text = "Hola, Alice",
            createdAt = Timestamp(Date(1_700_000_000_000))
        )
        repository.messagesByConversation[directConversationId("alice_123", "bob_456")] =
            listOf(olderIncoming, incoming)
        repository.openResult = CompletableDeferred(Result.success(
            conversation(
                "alice_123", "bob_456",
                lastMessageId = incoming.id,
                lastMessageText = incoming.text,
                lastMessageSenderId = incoming.senderId
            )
        ))

        viewModel.openConversation("bob_456")
        advanceUntilIdle()

        assertEquals(listOf(Triple(
            directConversationId("alice_123", "bob_456"), incoming.id, "alice_123"
        )), repository.markedReadRequests)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    val dispatcher: TestDispatcher = StandardTestDispatcher()
) : TestWatcher() {
    override fun starting(description: Description) {
        Dispatchers.setMain(dispatcher)
    }

    override fun finished(description: Description) {
        Dispatchers.resetMain()
    }
}

private class FakeDirectMessagesSession(initialUserId: String?) : DirectMessagesSessionSource {
    private var userId = initialUserId
    private val listeners = mutableSetOf<(String?) -> Unit>()

    override fun currentUserId(): String? = userId

    override fun addListener(listener: (String?) -> Unit): () -> Unit {
        listeners += listener
        listener(userId)
        return { listeners -= listener }
    }

    fun switchTo(nextUserId: String?) {
        userId = nextUserId
        listeners.toList().forEach { it(userId) }
    }
}

private class FakeDirectMessageRepository : DirectMessageDataSource {
    private val inboxes = mutableMapOf<String, MutableStateFlow<List<DirectMessageInboxConversation>>>()
    val messagesByConversation = mutableMapOf<String, List<DirectMessage>>()
    val markedReadRequests = mutableListOf<Triple<String, String, String>>()
    val shareRequests = mutableListOf<Triple<String, String, String>>()
    var openResult: CompletableDeferred<Result<DirectConversation>>? = null
    var sendResult: CompletableDeferred<Result<Unit>>? = null
    var shareResult: CompletableDeferred<Result<Unit>>? = null
    var openRequests: Int = 0
        private set

    fun inboxFor(userId: String): MutableStateFlow<List<DirectMessageInboxConversation>> =
        inboxes.getOrPut(userId) { MutableStateFlow(emptyList()) }

    override suspend fun openConversation(peerId: String, userId: String): Result<DirectConversation> {
        openRequests += 1
        val result = openResult ?: return Result.success(conversation(userId, peerId))
        return withContext(NonCancellable) { result.await() }
    }

    override fun observeConversations(userId: String): StateFlow<List<DirectMessageInboxConversation>> =
        inboxFor(userId).asStateFlow()

    override fun observeMessages(conversationId: String, userId: String) =
        kotlinx.coroutines.flow.flowOf(messagesByConversation[conversationId].orEmpty())

    override suspend fun sendMessage(
        conversationId: String,
        text: String,
        userId: String
    ): Result<Unit> {
        val result = sendResult ?: return Result.success(Unit)
        return withContext(NonCancellable) { result.await() }
    }

    override suspend fun sharePublicPost(
        conversationId: String,
        postId: String,
        userId: String
    ): Result<Unit> {
        shareRequests += Triple(conversationId, postId, userId)
        val result = shareResult ?: return Result.success(Unit)
        return withContext(NonCancellable) { result.await() }
    }

    override suspend fun markConversationRead(
        conversationId: String,
        messageId: String,
        userId: String
    ): Result<Unit> {
        markedReadRequests += Triple(conversationId, messageId, userId)
        return Result.success(Unit)
    }
}

private fun conversation(
    first: String,
    second: String,
    lastMessageId: String = "",
    lastMessageText: String = "",
    lastMessageSenderId: String = ""
): DirectConversation {
    val ordered = listOf(first, second).sorted()
    val timestamp = Timestamp(Date(1_700_000_000_000))
    return DirectConversation(
        id = directConversationId(first, second),
        schemaVersion = 1L,
        participantIds = ordered,
        participantNames = mapOf(first to "Alice", second to "Bob"),
        lastMessageId = lastMessageId,
        lastMessageText = lastMessageText,
        lastMessageSenderId = lastMessageSenderId,
        createdAt = timestamp,
        updatedAt = timestamp
    )
}
