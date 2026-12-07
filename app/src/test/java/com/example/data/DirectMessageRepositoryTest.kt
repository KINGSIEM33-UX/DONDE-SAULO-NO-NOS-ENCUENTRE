package com.example.data

import com.example.base.FirestoreEmulatorTestBase
import com.google.common.truth.Truth.assertThat
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.util.UUID

class DirectMessageRepositoryTest : FirestoreEmulatorTestBase() {
    @Test
    fun mutuallyFollowingUsersCanOpenOneThreadSendAndObserveMessages() = runBlocking {
        val aliceEmail = testEmail("alice")
        val aliceUid = signInTestUser(aliceEmail)
        val aliceSocial = SocialRepository(firestore)
        val aliceUsername = enableProfile(aliceSocial, aliceUid, "alice")

        val bobEmail = testEmail("bob")
        val bobUid = signInTestUser(bobEmail)
        val bobSocial = SocialRepository(firestore)
        val bobUsername = enableProfile(bobSocial, bobUid, "bob")
        bobSocial.setFollowing(aliceUid, shouldFollow = true, userId = bobUid).getOrThrow()

        signInTestUser(aliceEmail)
        aliceSocial.setFollowing(bobUid, shouldFollow = true, userId = aliceUid).getOrThrow()
        val aliceMessages = DirectMessageRepository(firestore, auth)
        val firstOpen = aliceMessages.openConversation(bobUid, aliceUid).getOrThrow()

        assertThat(firstOpen.participantIds).containsExactly(aliceUid, bobUid)
        assertThat(firstOpen.participantNames[aliceUid]).isEqualTo(aliceUsername)
        assertThat(firstOpen.participantNames[bobUid]).isEqualTo(bobUsername)

        val conversationId = directConversationId(aliceUid, bobUid)
        val reopenedByAlice = aliceMessages.openConversation(bobUid, aliceUid).getOrThrow()
        assertThat(reopenedByAlice.id).isEqualTo(conversationId)

        val listenerReady = CompletableDeferred<Unit>()
        val aliceThread = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(TEST_TIMEOUT_MS) {
                aliceMessages.observeMessages(conversationId, aliceUid)
                    .onEach { listenerReady.complete(Unit) }
                    .first { it.isNotEmpty() }
            }
        }
        withTimeout(TEST_TIMEOUT_MS) { listenerReady.await() }
        aliceMessages.sendMessage(conversationId, "  Hola, Bob  ", aliceUid).getOrThrow()
        val sentMessage = aliceThread.await().single()
        assertThat(sentMessage.text).isEqualTo("Hola, Bob")

        val storedConversation = firestore.collection("direct_conversations")
            .document(conversationId).get(Source.SERVER).await()
        assertThat(storedConversation.exists()).isTrue()
        assertThat(storedConversation.getString("lastMessageText")).isEqualTo("Hola, Bob")

        val aliceInbox = withTimeout(TEST_TIMEOUT_MS) {
            aliceMessages.observeConversations(aliceUid).first { entries ->
                entries.any { it.id == conversationId && it.conversation.lastMessageText == "Hola, Bob" }
            }
        }
        assertThat(aliceInbox.map { it.id }).containsExactly(conversationId)
        assertThat(aliceInbox.single().hasUnreadMessage).isFalse()

        signInTestUser(bobEmail)
        val bobMessages = DirectMessageRepository(firestore, auth)
        val reopenedByBob = bobMessages.openConversation(aliceUid, bobUid).getOrThrow()
        assertThat(reopenedByBob.id).isEqualTo(conversationId)
        val bobInbox = withTimeout(TEST_TIMEOUT_MS) {
            bobMessages.observeConversations(bobUid).first { entries ->
                entries.any {
                    it.id == conversationId && it.conversation.lastMessageText == "Hola, Bob" &&
                        it.hasUnreadMessage
                }
            }
        }
        assertThat(bobInbox.map { it.id }).containsExactly(conversationId)
        signInTestUser(aliceEmail)
        aliceMessages.sendMessage(conversationId, "Otro mensaje", aliceUid).getOrThrow()
        val newestMessageId = firestore.collection("direct_conversations")
            .document(conversationId).get(Source.SERVER).await().getString("lastMessageId")!!
        signInTestUser(bobEmail)

        bobMessages.markConversationRead(conversationId, sentMessage.id, bobUid).getOrThrow()
        val stillUnreadInbox = withTimeout(TEST_TIMEOUT_MS) {
            bobMessages.observeConversations(bobUid).first { entries ->
                entries.any { it.id == conversationId && it.hasUnreadMessage }
            }
        }
        assertThat(stillUnreadInbox.single().hasUnreadMessage).isTrue()
        val bobInboxSnapshot = firestore.collection("social_graph").document(bobUid)
            .collection("direct_message_inbox").document(conversationId).get(Source.SERVER).await()
        assertThat(bobInboxSnapshot.getString("lastReadMessageId")).isEqualTo("")

        bobMessages.markConversationRead(conversationId, newestMessageId, bobUid).getOrThrow()
        val readBobInbox = withTimeout(TEST_TIMEOUT_MS) {
            bobMessages.observeConversations(bobUid).first { entries ->
                entries.any { it.id == conversationId && !it.hasUnreadMessage }
            }
        }
        assertThat(readBobInbox.single().hasUnreadMessage).isFalse()
        Unit
    }

    @Test
    fun openingConversationWithoutReciprocalFollowDoesNotCreateAnyDmRecords() = runBlocking {
        val aliceEmail = testEmail("one-way-alice")
        val aliceUid = signInTestUser(aliceEmail)
        val aliceSocial = SocialRepository(firestore)
        enableProfile(aliceSocial, aliceUid, "onewayalice")

        val bobUid = signInTestUser(testEmail("one-way-bob"))
        val bobSocial = SocialRepository(firestore)
        enableProfile(bobSocial, bobUid, "onewaybob")

        signInTestUser(aliceEmail)
        aliceSocial.setFollowing(bobUid, shouldFollow = true, userId = aliceUid).getOrThrow()
        val repository = DirectMessageRepository(firestore, auth)
        assertThat(repository.openConversation(bobUid, aliceUid).isFailure).isTrue()

        val conversationId = directConversationId(aliceUid, bobUid)
        assertThat(firestore.collection("direct_conversations").document(conversationId)
            .get(Source.SERVER).await().exists()).isFalse()
        assertThat(firestore.collection("social_graph").document(aliceUid)
            .collection("direct_message_inbox").document(conversationId)
            .get(Source.SERVER).await().exists()).isFalse()
    }

    @Test
    fun mutuallyFollowingUsersCanShareAVisiblePublicPostInAnExistingThread() = runBlocking {
        val aliceEmail = testEmail("share-alice")
        val aliceUid = signInTestUser(aliceEmail)
        val aliceSocial = SocialRepository(firestore)
        enableProfile(aliceSocial, aliceUid, "sharealice")

        val bobEmail = testEmail("share-bob")
        val bobUid = signInTestUser(bobEmail)
        val bobSocial = SocialRepository(firestore)
        enableProfile(bobSocial, bobUid, "sharebob")
        bobSocial.setFollowing(aliceUid, shouldFollow = true, userId = bobUid).getOrThrow()

        signInTestUser(aliceEmail)
        aliceSocial.setFollowing(bobUid, shouldFollow = true, userId = aliceUid).getOrThrow()
        val aliceMessages = DirectMessageRepository(firestore, auth)
        val conversation = aliceMessages.openConversation(bobUid, aliceUid).getOrThrow()

        signInTestUser(bobEmail)
        val postId = bobSocial.createPublicPost("Publicación para compartir", bobUid).getOrThrow()

        signInTestUser(aliceEmail)
        aliceMessages.sharePublicPost(conversation.id, postId, aliceUid).getOrThrow()
        val shared = withTimeout(TEST_TIMEOUT_MS) {
            aliceMessages.observeMessages(conversation.id, aliceUid).first { messages ->
                messages.any { it.sharedPostId == postId }
            }.single { it.sharedPostId == postId }
        }

        assertThat(shared.senderId).isEqualTo(aliceUid)
        assertThat(shared.sharedPostAuthorId).isEqualTo(bobUid)
        assertThat(shared.text).isEqualTo(DirectMessage.PUBLIC_POST_SHARE_TEXT)
        val parent = firestore.collection("direct_conversations").document(conversation.id)
            .get(Source.SERVER).await()
        assertThat(parent.getString("lastMessageId")).isEqualTo(shared.id)
        assertThat(parent.getString("lastMessageText")).isEqualTo(DirectMessage.PUBLIC_POST_SHARE_TEXT)

        val aliceInbox = firestore.collection("social_graph").document(aliceUid)
            .collection("direct_message_inbox").document(conversation.id).get(Source.SERVER).await()
        assertThat(aliceInbox.getTimestamp("updatedAt")).isEqualTo(parent.getTimestamp("updatedAt"))
        signInTestUser(bobEmail)
        val bobInbox = firestore.collection("social_graph").document(bobUid)
            .collection("direct_message_inbox").document(conversation.id).get(Source.SERVER).await()
        assertThat(bobInbox.getTimestamp("updatedAt")).isEqualTo(parent.getTimestamp("updatedAt"))
    }

    private suspend fun enableProfile(repository: SocialRepository, uid: String, prefix: String): String {
        val username = "${prefix}_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        repository.saveUserProfile(UserProfile(username = username), uid).getOrThrow()
        repository.setPublicProfileEnabled(true, uid).getOrThrow()
        return username
    }

    private fun testEmail(suffix: String): String = "direct-message-$suffix-${UUID.randomUUID()}@adora.test"

    private companion object {
        const val TEST_TIMEOUT_MS = 30_000L
    }
}
