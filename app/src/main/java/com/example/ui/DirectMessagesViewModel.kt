package com.example.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.DirectConversation
import com.example.data.DirectMessage
import com.example.data.DirectMessageDataSource
import com.example.data.DirectMessageInboxConversation
import com.example.data.DirectMessageRepository
import com.example.data.directMessageCharacterCount
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

interface DirectMessagesSessionSource {
    fun currentUserId(): String?
    fun addListener(listener: (String?) -> Unit): () -> Unit
}

class FirebaseDirectMessagesSessionSource(
    private val auth: com.google.firebase.auth.FirebaseAuth = com.google.firebase.auth.FirebaseAuth.getInstance()
) : DirectMessagesSessionSource {
    override fun currentUserId(): String? = auth.currentUser?.uid

    override fun addListener(listener: (String?) -> Unit): () -> Unit {
        val authListener = com.google.firebase.auth.FirebaseAuth.AuthStateListener { firebaseAuth ->
            listener(firebaseAuth.currentUser?.uid)
        }
        auth.addAuthStateListener(authListener)
        return { auth.removeAuthStateListener(authListener) }
    }
}

enum class DirectMessagesInboxStatus { SIGNED_OUT, LOADING, READY, ERROR }
enum class DirectMessagesThreadStatus { IDLE, LOADING, READY, ERROR }
enum class DirectMessageShareStatus { IDLE, SENDING, FAILED, SENT }

data class DirectMessagesUiState(
    val sessionUserId: String? = null,
    val inboxStatus: DirectMessagesInboxStatus = DirectMessagesInboxStatus.SIGNED_OUT,
    val conversations: List<DirectMessageInboxConversation> = emptyList(),
    val selectedConversation: DirectConversation? = null,
    val messagesStatus: DirectMessagesThreadStatus = DirectMessagesThreadStatus.IDLE,
    val messages: List<DirectMessage> = emptyList(),
    val draft: String = "",
    val isOpening: Boolean = false,
    val isSending: Boolean = false,
    val shareStatus: DirectMessageShareStatus = DirectMessageShareStatus.IDLE,
    val sharingPostId: String? = null,
    val sharingConversationId: String? = null,
    val shareError: String? = null,
    val inboxError: String? = null,
    val actionMessage: String? = null,
    val blockedPeerIds: Set<String> = emptySet()
)

class DirectMessagesViewModel(
    private val repository: DirectMessageDataSource,
    private val session: DirectMessagesSessionSource
) : ViewModel() {
    private val _state = MutableStateFlow(DirectMessagesUiState())
    val state: StateFlow<DirectMessagesUiState> = _state.asStateFlow()

    private var sessionGeneration = 0L
    private var inboxJob: Job? = null
    private var messagesJob: Job? = null
    private var openConversationJob: Job? = null
    private var sendMessageJob: Job? = null
    private var sharePostJob: Job? = null
    private var markReadJob: Job? = null
    private var openingPeerId: String? = null
    private var openActionGeneration = 0L
    private var sendActionGeneration = 0L
    private var shareActionGeneration = 0L
    private var markReadGeneration = 0L
    private var markedReadMessageId: String? = null
    private var currentBlockedPeerIds: Set<String> = emptySet()
    private val removeSessionListener: () -> Unit

    init {
        removeSessionListener = session.addListener(::onSessionChanged)
        onSessionChanged(session.currentUserId())
    }

    fun openConversation(peerId: String) {
        val userId = _state.value.sessionUserId
        if (userId == null) {
            _state.value = _state.value.copy(actionMessage = "Inicia sesión para usar los mensajes privados.")
            return
        }
        if (peerId in currentBlockedPeerIds) {
            _state.value = _state.value.copy(actionMessage = "No se puede abrir esta conversación mientras exista un bloqueo.")
            return
        }
        val generation = sessionGeneration
        val openGeneration = ++openActionGeneration
        sendActionGeneration++
        openConversationJob?.cancel()
        sendMessageJob?.cancel()
        messagesJob?.cancel()
        markReadGeneration++
        markReadJob?.cancel()
        markedReadMessageId = null
        openingPeerId = peerId
        _state.value = _state.value.copy(
            selectedConversation = null,
            messages = emptyList(),
            messagesStatus = DirectMessagesThreadStatus.IDLE,
            isOpening = true,
            isSending = false,
            actionMessage = null
        )
        openConversationJob = viewModelScope.launch {
            val result = repository.openConversation(peerId, userId)
            if (!isCurrentSession(userId, generation) || openGeneration != openActionGeneration) return@launch
            result.fold(
                onSuccess = { conversation ->
                    openingPeerId = null
                    if (conversation.peerIdFor(userId)?.let { it in currentBlockedPeerIds } == true) {
                        _state.value = _state.value.copy(
                            isOpening = false,
                            actionMessage = "No se puede abrir esta conversación mientras exista un bloqueo."
                        )
                    } else {
                        startThread(conversation, userId, generation)
                    }
                },
                onFailure = { error ->
                    openingPeerId = null
                    _state.value = _state.value.copy(
                        isOpening = false,
                        actionMessage = if (error.isPermissionDenied()) {
                            "Para iniciar mensajes, ambos debéis seguiros y no bloquearos."
                        } else {
                            error.message ?: "No se pudo abrir la conversación. Inténtalo de nuevo."
                        }
                    )
                }
            )
        }
    }

    fun selectConversation(conversation: DirectConversation) {
        val userId = _state.value.sessionUserId ?: return
        val generation = sessionGeneration
        if (!conversation.participantIds.contains(userId) ||
            conversation.peerIdFor(userId)?.let { it in currentBlockedPeerIds } == true
        ) return
        openActionGeneration++
        openConversationJob?.cancel()
        openingPeerId = null
        startThread(conversation, userId, generation)
    }

    fun closeConversation() {
        openActionGeneration++
        sendActionGeneration++
        openConversationJob?.cancel()
        sendMessageJob?.cancel()
        markReadGeneration++
        markReadJob?.cancel()
        messagesJob?.cancel()
        openingPeerId = null
        markedReadMessageId = null
        _state.value = _state.value.copy(
            selectedConversation = null,
            messages = emptyList(),
            messagesStatus = DirectMessagesThreadStatus.IDLE,
            draft = "",
            isOpening = false,
            isSending = false,
            actionMessage = null
        )
    }

    fun updateDraft(value: String) {
        if (directMessageCharacterCount(value) > 2_000) return
        _state.value = _state.value.copy(draft = value, actionMessage = null)
    }

    fun sendMessage() {
        val current = _state.value
        val userId = current.sessionUserId ?: return
        val conversation = current.selectedConversation ?: return
        if (current.isSending || current.draft.isBlank() ||
            conversation.peerIdFor(userId)?.let { it in currentBlockedPeerIds } == true
        ) return
        val submittedDraft = current.draft
        val generation = sessionGeneration
        val sendGeneration = ++sendActionGeneration
        _state.value = current.copy(isSending = true, actionMessage = null)
        sendMessageJob = viewModelScope.launch {
            val result = repository.sendMessage(conversation.id, submittedDraft, userId)
            if (!isCurrentSession(userId, generation) || sendGeneration != sendActionGeneration ||
                _state.value.selectedConversation?.id != conversation.id
            ) return@launch
            result.fold(
                onSuccess = {
                    val latest = _state.value
                    _state.value = latest.copy(
                        draft = if (latest.draft == submittedDraft) "" else latest.draft,
                        isSending = false,
                        actionMessage = null
                    )
                },
                onFailure = { error ->
                    _state.value = _state.value.copy(
                        isSending = false,
                        actionMessage = if (error.isPermissionDenied()) {
                            "No se pudo enviar. La conversación puede estar bloqueada o ya no disponible."
                        } else {
                            error.message ?: "No se pudo enviar el mensaje. Conservamos el borrador."
                        }
                    )
                }
            )
        }
    }

    fun sharePublicPost(conversationId: String, postId: String) {
        val current = _state.value
        val userId = current.sessionUserId
        if (userId == null) {
            _state.value = current.copy(
                shareStatus = DirectMessageShareStatus.FAILED,
                sharingPostId = postId,
                sharingConversationId = conversationId,
                shareError = "Inicia sesión para compartir una publicación."
            )
            return
        }
        if (current.shareStatus == DirectMessageShareStatus.SENDING ||
            current.shareStatus == DirectMessageShareStatus.SENT
        ) return

        val target = current.conversations.firstOrNull { it.id == conversationId }?.conversation
        val peerId = target?.peerIdFor(userId)
        if (target == null || peerId == null || peerId in currentBlockedPeerIds) {
            _state.value = current.copy(
                shareStatus = DirectMessageShareStatus.FAILED,
                sharingPostId = postId,
                sharingConversationId = conversationId,
                shareError = "Esta conversación ya no está disponible o existe un bloqueo."
            )
            return
        }

        val generation = sessionGeneration
        val shareGeneration = ++shareActionGeneration
        sharePostJob?.cancel()
        _state.value = current.copy(
            shareStatus = DirectMessageShareStatus.SENDING,
            sharingPostId = postId,
            sharingConversationId = conversationId,
            shareError = null
        )
        sharePostJob = viewModelScope.launch {
            val result = repository.sharePublicPost(conversationId, postId, userId)
            if (!isCurrentSession(userId, generation) || shareGeneration != shareActionGeneration ||
                _state.value.sharingPostId != postId || _state.value.sharingConversationId != conversationId
            ) return@launch
            result.fold(
                onSuccess = {
                    _state.value = _state.value.copy(
                        shareStatus = DirectMessageShareStatus.SENT,
                        shareError = null
                    )
                },
                onFailure = { error ->
                    _state.value = _state.value.copy(
                        shareStatus = DirectMessageShareStatus.FAILED,
                        shareError = if (error.isPermissionDenied()) {
                            "No se pudo compartir. La publicación puede haber dejado de estar disponible o la conversación puede estar bloqueada."
                        } else {
                            error.message ?: "No se pudo compartir la publicación. Inténtalo de nuevo."
                        }
                    )
                }
            )
        }
    }

    fun resetShareStatus() {
        if (_state.value.shareStatus == DirectMessageShareStatus.SENDING) return
        _state.value = _state.value.copy(
            shareStatus = DirectMessageShareStatus.IDLE,
            sharingPostId = null,
            sharingConversationId = null,
            shareError = null
        )
    }

    fun retryInbox() {
        val userId = _state.value.sessionUserId ?: return
        startInbox(userId, sessionGeneration)
    }

    fun retryMessages() {
        val userId = _state.value.sessionUserId ?: return
        val conversation = _state.value.selectedConversation ?: return
        startThread(conversation, userId, sessionGeneration)
    }

    fun dismissMessage() {
        _state.value = _state.value.copy(actionMessage = null, inboxError = null)
    }

    fun updateBlockedPeerIds(blockedPeerIds: Set<String>) {
        currentBlockedPeerIds = blockedPeerIds.toSet()
        // Let Firestore resolve an in-flight atomic write; cancellation could hide a commit that already succeeded.
        val current = _state.value
        val selectedPeer = current.sessionUserId?.let { current.selectedConversation?.peerIdFor(it) }
        val openingWasBlocked = openingPeerId?.let { it in currentBlockedPeerIds } == true
        if (openingWasBlocked) {
            openActionGeneration++
            openConversationJob?.cancel()
            openingPeerId = null
        }
        val filtered = current.conversations.filterNot { inboxConversation ->
            current.sessionUserId?.let(inboxConversation.conversation::peerIdFor)
                ?.let { it in currentBlockedPeerIds } == true
        }
        if (selectedPeer != null && selectedPeer in currentBlockedPeerIds) {
            sendActionGeneration++
            sendMessageJob?.cancel()
            markReadGeneration++
            markReadJob?.cancel()
            messagesJob?.cancel()
            markedReadMessageId = null
            _state.value = current.copy(
                conversations = filtered,
                selectedConversation = null,
                messages = emptyList(),
                messagesStatus = DirectMessagesThreadStatus.IDLE,
                draft = "",
                isOpening = false,
                isSending = false,
                actionMessage = "La conversación se ocultó porque existe un bloqueo."
            )
        } else if (openingWasBlocked) {
            _state.value = current.copy(
                conversations = filtered,
                isOpening = false,
                actionMessage = "No se puede abrir esta conversación mientras exista un bloqueo."
            )
        } else {
            _state.value = current.copy(conversations = filtered)
        }
    }

    fun clearForUnavailableBlockState() {
        currentBlockedPeerIds = emptySet()
        openActionGeneration++
        sendActionGeneration++
        val current = _state.value
        val shareInFlight = current.shareStatus == DirectMessageShareStatus.SENDING
        if (!shareInFlight) {
            shareActionGeneration++
            sharePostJob?.cancel()
        }
        openConversationJob?.cancel()
        sendMessageJob?.cancel()
        markReadGeneration++
        markReadJob?.cancel()
        messagesJob?.cancel()
        openingPeerId = null
        markedReadMessageId = null
        _state.value = current.copy(
            conversations = emptyList(),
            selectedConversation = null,
            messages = emptyList(),
            messagesStatus = DirectMessagesThreadStatus.IDLE,
            draft = "",
            isOpening = false,
            isSending = false,
            shareStatus = if (shareInFlight) current.shareStatus else DirectMessageShareStatus.IDLE,
            sharingPostId = if (shareInFlight) current.sharingPostId else null,
            sharingConversationId = if (shareInFlight) current.sharingConversationId else null,
            shareError = if (shareInFlight) current.shareError else null,
            actionMessage = null
        )
    }

    private fun onSessionChanged(userId: String?) {
        val cleanUserId = userId?.takeIf { it.isNotBlank() }
        if (cleanUserId == _state.value.sessionUserId) return
        sessionGeneration += 1
        openActionGeneration++
        sendActionGeneration++
        shareActionGeneration++
        inboxJob?.cancel()
        messagesJob?.cancel()
        openConversationJob?.cancel()
        sendMessageJob?.cancel()
        sharePostJob?.cancel()
        markReadGeneration++
        markReadJob?.cancel()
        openingPeerId = null
        markedReadMessageId = null
        currentBlockedPeerIds = emptySet()
        _state.value = DirectMessagesUiState(
            sessionUserId = cleanUserId,
            inboxStatus = if (cleanUserId == null) DirectMessagesInboxStatus.SIGNED_OUT
            else DirectMessagesInboxStatus.LOADING
        )
        cleanUserId?.let { startInbox(it, sessionGeneration) }
    }

    private fun startInbox(userId: String, generation: Long) {
        inboxJob?.cancel()
        _state.value = _state.value.copy(
            inboxStatus = DirectMessagesInboxStatus.LOADING,
            inboxError = null
        )
        inboxJob = viewModelScope.launch {
            try {
                repository.observeConversations(userId).collect { conversations ->
                    if (!isCurrentSession(userId, generation)) return@collect
                    val filtered = conversations.filterNot { inboxConversation ->
                        inboxConversation.conversation.peerIdFor(userId)
                            ?.let { it in currentBlockedPeerIds } == true
                    }
                    _state.value = _state.value.copy(
                        inboxStatus = DirectMessagesInboxStatus.READY,
                        conversations = filtered,
                        inboxError = null
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrentSession(userId, generation)) {
                    _state.value = _state.value.copy(
                        inboxStatus = DirectMessagesInboxStatus.ERROR,
                        conversations = emptyList(),
                        inboxError = error.message ?: "No se pudieron cargar tus mensajes."
                    )
                }
            }
        }
    }

    private fun startThread(conversation: DirectConversation, userId: String, generation: Long) {
        sendActionGeneration++
        sendMessageJob?.cancel()
        markReadGeneration++
        markReadJob?.cancel()
        markedReadMessageId = null
        messagesJob?.cancel()
        _state.value = _state.value.copy(
            selectedConversation = conversation,
            messages = emptyList(),
            messagesStatus = DirectMessagesThreadStatus.LOADING,
            draft = "",
            isOpening = false,
            isSending = false,
            actionMessage = null
        )
        messagesJob = viewModelScope.launch {
            try {
                repository.observeMessages(conversation.id, userId).collect { messages ->
                    if (!isCurrentSession(userId, generation) ||
                        _state.value.selectedConversation?.id != conversation.id
                    ) return@collect
                    _state.value = _state.value.copy(
                        messagesStatus = DirectMessagesThreadStatus.READY,
                        messages = messages
                    )
                    messages.lastOrNull()
                        ?.takeIf { it.senderId != userId }
                        ?.let { markLatestObservedIncomingMessage(conversation.id, it.id, userId, generation) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrentSession(userId, generation) &&
                    _state.value.selectedConversation?.id == conversation.id
                ) {
                    _state.value = _state.value.copy(
                        messagesStatus = DirectMessagesThreadStatus.ERROR,
                        messages = emptyList(),
                        actionMessage = if (error.isPermissionDenied()) {
                            "Esta conversación ya no está disponible."
                        } else {
                            error.message ?: "No se pudieron cargar los mensajes."
                        }
                    )
                }
            }
        }
    }

    private fun markLatestObservedIncomingMessage(
        conversationId: String,
        messageId: String,
        userId: String,
        generation: Long
    ) {
        if (markedReadMessageId == messageId) return
        markedReadMessageId = messageId
        val readGeneration = ++markReadGeneration
        markReadJob?.cancel()
        markReadJob = viewModelScope.launch {
            val result = repository.markConversationRead(conversationId, messageId, userId)
            if (!isCurrentSession(userId, generation) || readGeneration != markReadGeneration ||
                _state.value.selectedConversation?.id != conversationId
            ) return@launch
            if (result.isFailure) markedReadMessageId = null
        }
    }

    private fun isCurrentSession(userId: String, generation: Long): Boolean =
        generation == sessionGeneration && _state.value.sessionUserId == userId &&
            session.currentUserId() == userId

    override fun onCleared() {
        removeSessionListener()
        inboxJob?.cancel()
        messagesJob?.cancel()
        openConversationJob?.cancel()
        sendMessageJob?.cancel()
        shareActionGeneration++
        sharePostJob?.cancel()
        markReadGeneration++
        markReadJob?.cancel()
        super.onCleared()
    }
}

class DirectMessagesViewModelFactory(
    private val repository: DirectMessageDataSource = DirectMessageRepository(
        com.google.firebase.firestore.FirebaseFirestore.getInstance(),
        com.google.firebase.auth.FirebaseAuth.getInstance()
    ),
    private val session: DirectMessagesSessionSource = FirebaseDirectMessagesSessionSource()
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(DirectMessagesViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return DirectMessagesViewModel(repository, session) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}

private fun Throwable.isPermissionDenied(): Boolean {
    var current: Throwable? = this
    while (current != null) {
        if (current is com.google.firebase.firestore.FirebaseFirestoreException &&
            current.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED
        ) return true
        current = current.cause
    }
    return false
}
