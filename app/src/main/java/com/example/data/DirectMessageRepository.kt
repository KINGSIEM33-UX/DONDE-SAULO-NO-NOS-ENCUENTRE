package com.example.data

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.tasks.await

interface DirectMessageDataSource {
    suspend fun openConversation(peerId: String, userId: String): Result<DirectConversation>
    fun observeConversations(userId: String): Flow<List<DirectMessageInboxConversation>>
    fun observeMessages(conversationId: String, userId: String): Flow<List<DirectMessage>>
    suspend fun sendMessage(conversationId: String, text: String, userId: String): Result<Unit>
    suspend fun sharePublicPost(conversationId: String, postId: String, userId: String): Result<Unit>
    suspend fun markConversationRead(conversationId: String, messageId: String, userId: String): Result<Unit>
}

class DirectMessageRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = FirebaseAuth.getInstance()
) : DirectMessageDataSource {
    private fun checkSession(userId: String) {
        check(isValidDirectMessageUserId(userId) && auth.currentUser?.uid == userId) {
            "La cuenta autenticada cambió; vuelve a intentarlo"
        }
    }

    override suspend fun openConversation(peerId: String, userId: String): Result<DirectConversation> {
        val cleanUserId = userId.trim()
        val cleanPeerId = peerId.trim()
        return try {
            checkSession(cleanUserId)
            require(isValidDirectMessageUserId(cleanPeerId) && cleanPeerId != cleanUserId) {
                "La cuenta de destino no es válida"
            }
            val conversationId = directConversationId(cleanUserId, cleanPeerId)
            val conversationRef = db.collection(DIRECT_CONVERSATIONS_COLLECTION).document(conversationId)
            val orderedIds = listOf(cleanUserId, cleanPeerId).sorted()
            val ownInboxRef = inboxReference(cleanUserId, conversationId)
            val peerInboxRef = inboxReference(cleanPeerId, conversationId)
            db.runTransaction { transaction ->
                checkSession(cleanUserId)
                val existing = transaction.get(conversationRef)
                val ownInbox = transaction.get(ownInboxRef)
                if (existing.exists()) {
                    val conversation = existing.toDirectConversation()
                    check(conversation.belongsTo(cleanUserId, cleanPeerId)) {
                        "La conversación no pertenece a estas cuentas"
                    }
                    if (ownInbox.exists()) {
                        val entry = ownInbox.toDirectMessageInboxEntry()
                        check(entry.belongsTo(cleanUserId) && entry.peerId == cleanPeerId) {
                            "La referencia privada de mensajes no es válida"
                        }
                    }
                    checkSession(cleanUserId)
                    if (!ownInbox.exists()) {
                        transaction.set(
                            ownInboxRef,
                            DirectMessageInboxEntry.toCreateMap(
                                cleanUserId, cleanPeerId, conversationId,
                                conversation.updatedAt ?: error("La fecha de la conversación no es válida")
                            )
                        )
                    }
                } else {
                    check(!ownInbox.exists()) {
                        "La referencia de la conversación ya existe"
                    }
                    val firstProfileSnapshot = transaction.get(
                        db.collection(PUBLIC_PROFILES_COLLECTION).document(orderedIds[0])
                    )
                    val secondProfileSnapshot = transaction.get(
                        db.collection(PUBLIC_PROFILES_COLLECTION).document(orderedIds[1])
                    )
                    val firstProfile = firstProfileSnapshot.toDiscoverableDirectMessageProfile(orderedIds[0])
                    val secondProfile = secondProfileSnapshot.toDiscoverableDirectMessageProfile(orderedIds[1])
                    checkSession(cleanUserId)
                    transaction.set(
                        conversationRef,
                        DirectConversation.toCreateMap(
                            firstUserId = firstProfile.userId,
                            firstUsername = firstProfile.username,
                            secondUserId = secondProfile.userId,
                            secondUsername = secondProfile.username
                        )
                    )
                    transaction.set(
                        ownInboxRef,
                        DirectMessageInboxEntry.toCreateMap(cleanUserId, cleanPeerId, conversationId)
                    )
                    transaction.set(
                        peerInboxRef,
                        DirectMessageInboxEntry.toCreateMap(cleanPeerId, cleanUserId, conversationId)
                    )
                }
                checkSession(cleanUserId)
                true
            }.await()
            checkSession(cleanUserId)
            val snapshot = conversationRef.get(Source.SERVER).await()
            checkSession(cleanUserId)
            check(snapshot.exists()) { "La conversación no está disponible" }
            val conversation = snapshot.toDirectConversation()
            check(conversation.belongsTo(cleanUserId, cleanPeerId)) {
                "La conversación no pertenece a estas cuentas"
            }
            Result.success(conversation)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    override fun observeConversations(userId: String): Flow<List<DirectMessageInboxConversation>> {
        val cleanUserId = userId.trim()
        checkSession(cleanUserId)
        return db.collection(SOCIAL_GRAPH_COLLECTION)
            .document(cleanUserId)
            .collection(DIRECT_MESSAGE_INBOX_COLLECTION)
            .orderBy("updatedAt", Query.Direction.DESCENDING)
            .limit(DIRECT_MESSAGE_INBOX_LIMIT.toLong())
            .snapshots()
            .mapLatest { snapshot ->
                checkSession(cleanUserId)
                val entries = snapshot.documents.mapNotNull { document ->
                    runCatching { document.toDirectMessageInboxEntry() }
                        .getOrNull()
                        ?.takeIf { it.belongsTo(cleanUserId) }
                }
                coroutineScope {
                    entries.map { entry ->
                        async {
                            try {
                                checkSession(cleanUserId)
                                val parent = db.collection(DIRECT_CONVERSATIONS_COLLECTION)
                                    .document(entry.conversationId).get(Source.SERVER).await()
                                checkSession(cleanUserId)
                                val conversation = parent.toDirectConversation()
                                conversation.takeIf {
                                    it.belongsTo(cleanUserId, entry.peerId) && it.updatedAt == entry.updatedAt
                                }?.let {
                                    DirectMessageInboxConversation(
                                        conversation = it,
                                        hasUnreadMessage = it.lastMessageId.isNotBlank() &&
                                            it.lastMessageSenderId != cleanUserId &&
                                            it.lastMessageId != entry.lastReadMessageId
                                    )
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                // A live block or deleted/malformed parent hides only this row,
                                // never the rest of the participant's inbox query.
                                null
                            }
                        }
                    }.awaitAll().filterNotNull()
                }
            }
    }

    override fun observeMessages(conversationId: String, userId: String): Flow<List<DirectMessage>> {
        val cleanUserId = userId.trim()
        checkSession(cleanUserId)
        require(isValidDirectConversationId(conversationId)) { "La conversación no es válida" }
        val peerId = directConversationPeerId(conversationId, cleanUserId)
            ?: error("La conversación no pertenece a esta cuenta")
        val conversationRef = db.collection(DIRECT_CONVERSATIONS_COLLECTION).document(conversationId)
        val messagesFlow = conversationRef.collection(DIRECT_MESSAGES_SUBCOLLECTION)
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit(DIRECT_MESSAGE_HISTORY_LIMIT.toLong())
            .snapshots()
        return flow {
            checkSession(cleanUserId)
            val conversationSnapshot = conversationRef.get(Source.SERVER).await()
            checkSession(cleanUserId)
            val conversation = runCatching { conversationSnapshot.toDirectConversation() }
                .getOrNull()
                ?.takeIf { it.belongsTo(cleanUserId, peerId) }
            if (conversation == null) {
                emit(emptyList())
                return@flow
            }
            emitAll(messagesFlow.map { messageSnapshot ->
                checkSession(cleanUserId)
                messageSnapshot.documents.mapNotNull { document ->
                    runCatching { document.toDirectMessage() }.getOrNull()
                        ?.takeIf { it.belongsTo(conversation) }
                }.sortedWith(
                    compareBy<DirectMessage> { it.createdAt?.seconds ?: Long.MIN_VALUE }
                        .thenBy { it.createdAt?.nanoseconds ?: 0 }
                        .thenBy { it.id }
                )
            })
        }
    }

    override suspend fun sendMessage(
        conversationId: String,
        text: String,
        userId: String
    ): Result<Unit> {
        val cleanUserId = userId.trim()
        return try {
            checkSession(cleanUserId)
            require(isValidDirectConversationId(conversationId)) { "La conversación no es válida" }
            val peerId = directConversationPeerId(conversationId, cleanUserId)
                ?: error("La conversación no pertenece a esta cuenta")
            val normalizedText = DirectMessage.normalizeText(text)
            val conversationRef = db.collection(DIRECT_CONVERSATIONS_COLLECTION).document(conversationId)
            val messageRef = conversationRef.collection(DIRECT_MESSAGES_SUBCOLLECTION).document()
            val ownInboxRef = inboxReference(cleanUserId, conversationId)
            val peerInboxRef = inboxReference(peerId, conversationId)
            val batch = db.batch()
            batch.set(messageRef, DirectMessage.toCreateMap(cleanUserId, normalizedText))
            batch.update(
                conversationRef,
                mapOf(
                    "lastMessageId" to messageRef.id,
                    "lastMessageText" to normalizedText,
                    "lastMessageSenderId" to cleanUserId,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            )
            batch.update(ownInboxRef, DirectMessageInboxEntry.toUpdateMap())
            batch.update(peerInboxRef, DirectMessageInboxEntry.toUpdateMap())
            checkSession(cleanUserId)
            batch.commit().await()
            checkSession(cleanUserId)
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    override suspend fun sharePublicPost(
        conversationId: String,
        postId: String,
        userId: String
    ): Result<Unit> {
        val cleanUserId = userId.trim()
        return try {
            checkSession(cleanUserId)
            require(isValidDirectConversationId(conversationId)) { "La conversación no es válida" }
            val peerId = directConversationPeerId(conversationId, cleanUserId)
                ?: error("La conversación no pertenece a esta cuenta")
            val cleanPostId = postId.trim()
            require(isValidPublicPostId(cleanPostId)) { "La publicación pública no es válida" }

            val postSnapshot = db.collection(PUBLIC_POSTS_COLLECTION)
                .document(cleanPostId)
                .get(Source.SERVER)
                .await()
            checkSession(cleanUserId)
            check(postSnapshot.exists()) { "La publicación ya no está disponible" }
            val postFields = postSnapshot.data ?: error("La publicación pública no es válida")
            require(postFields.keys == PUBLIC_POST_FIELDS || postFields.keys == PUBLIC_POST_IMAGE_FIELDS ||
                postFields.keys == PUBLIC_POST_VIDEO_FIELDS
            ) { "La publicación pública contiene campos no válidos" }
            val post = postSnapshot.toObject(
                PublicPost::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            ) ?: error("La publicación pública no es válida")
            require(post.id == cleanPostId && post.isValidPublicPost() && post.createdAt != null &&
                post.updatedAt != null && post.updatedAt >= post.createdAt
            ) { "La publicación ya no está disponible" }

            val conversationRef = db.collection(DIRECT_CONVERSATIONS_COLLECTION).document(conversationId)
            val messageRef = conversationRef.collection(DIRECT_MESSAGES_SUBCOLLECTION).document()
            val ownInboxRef = inboxReference(cleanUserId, conversationId)
            val peerInboxRef = inboxReference(peerId, conversationId)
            val batch = db.batch()
            batch.set(
                messageRef,
                DirectMessage.toPublicPostShareCreateMap(cleanUserId, cleanPostId, post.authorId)
            )
            batch.update(
                conversationRef,
                mapOf(
                    "lastMessageId" to messageRef.id,
                    "lastMessageText" to DirectMessage.PUBLIC_POST_SHARE_TEXT,
                    "lastMessageSenderId" to cleanUserId,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            )
            batch.update(ownInboxRef, DirectMessageInboxEntry.toUpdateMap())
            batch.update(peerInboxRef, DirectMessageInboxEntry.toUpdateMap())
            checkSession(cleanUserId)
            batch.commit().await()
            checkSession(cleanUserId)
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    override suspend fun markConversationRead(
        conversationId: String,
        messageId: String,
        userId: String
    ): Result<Unit> {
        val cleanUserId = userId.trim()
        return try {
            checkSession(cleanUserId)
            require(isValidDirectConversationId(conversationId)) { "La conversación no es válida" }
            require(isValidDirectMessageId(messageId)) { "El mensaje no es válido" }
            val peerId = directConversationPeerId(conversationId, cleanUserId)
                ?: error("La conversación no pertenece a esta cuenta")
            val conversationRef = db.collection(DIRECT_CONVERSATIONS_COLLECTION).document(conversationId)
            val inboxRef = inboxReference(cleanUserId, conversationId)
            db.runTransaction { transaction ->
                checkSession(cleanUserId)
                val parentSnapshot = transaction.get(conversationRef)
                val inboxSnapshot = transaction.get(inboxRef)
                check(parentSnapshot.exists() && inboxSnapshot.exists()) {
                    "La conversación no está disponible"
                }
                val conversation = parentSnapshot.toDirectConversation()
                check(conversation.belongsTo(cleanUserId, peerId)) {
                    "La conversación no pertenece a esta cuenta"
                }
                val entry = inboxSnapshot.toDirectMessageInboxEntry()
                check(entry.belongsTo(cleanUserId) && entry.peerId == peerId &&
                    entry.updatedAt == conversation.updatedAt
                ) { "La referencia privada de mensajes no es válida" }

                // Only acknowledge the exact newest incoming message already observed by the UI.
                // If a newer message wins the race, the inbox listener will trigger another check.
                if (conversation.lastMessageId != messageId ||
                    conversation.lastMessageSenderId == cleanUserId ||
                    entry.lastReadMessageId == messageId
                ) {
                    false
                } else {
                    checkSession(cleanUserId)
                    transaction.update(inboxRef, DirectMessageInboxEntry.toMarkReadMap(messageId))
                    true
                }
            }.await()
            checkSession(cleanUserId)
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    private fun inboxReference(ownerId: String, conversationId: String) =
        db.collection(SOCIAL_GRAPH_COLLECTION)
            .document(ownerId)
            .collection(DIRECT_MESSAGE_INBOX_COLLECTION)
            .document(conversationId)

    private fun DocumentSnapshot.toDirectConversation(): DirectConversation =
        DirectConversation.fromStoredFields(
            documentId = id,
            fields = data ?: error("La conversación no contiene datos válidos")
        )

    private fun DocumentSnapshot.toDirectMessage(): DirectMessage =
        DirectMessage.fromStoredFields(
            documentId = id,
            fields = data ?: error("El mensaje no contiene datos válidos")
        )

    private fun DocumentSnapshot.toDirectMessageInboxEntry(): DirectMessageInboxEntry =
        DirectMessageInboxEntry.fromStoredFields(
            documentId = id,
            fields = data ?: error("La referencia privada de mensajes no contiene datos válidos")
        )

    private fun DocumentSnapshot.toDiscoverableDirectMessageProfile(expectedUserId: String): PublicProfile {
        val profile = toObject(
            PublicProfile::class.java,
            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
        ) ?: error("Este perfil público no está disponible")
        check(profile.belongsTo(expectedUserId) &&
            profile.username.matches(Regex("^[a-zA-Z0-9_.-]{2,60}$")) &&
            profile.usernameLower == profile.username.lowercase()
        ) { "Este perfil público no está disponible" }
        return profile
    }

    private companion object {
        const val DIRECT_CONVERSATIONS_COLLECTION = "direct_conversations"
        const val DIRECT_MESSAGES_SUBCOLLECTION = "messages"
        const val DIRECT_MESSAGE_INBOX_COLLECTION = "direct_message_inbox"
        const val SOCIAL_GRAPH_COLLECTION = "social_graph"
        const val PUBLIC_PROFILES_COLLECTION = "public_profiles"
        const val PUBLIC_POSTS_COLLECTION = "public_posts"
        val PUBLIC_POST_FIELDS = setOf(
            "schemaVersion", "authorId", "authorName", "authorAvatarUrl", "text", "visibility",
            "createdAt", "updatedAt"
        )
        val PUBLIC_POST_IMAGE_FIELDS = PUBLIC_POST_FIELDS + "imagePath"
        val PUBLIC_POST_VIDEO_FIELDS = PUBLIC_POST_FIELDS + setOf("videoPath", "videoDurationMillis")
    }
}
