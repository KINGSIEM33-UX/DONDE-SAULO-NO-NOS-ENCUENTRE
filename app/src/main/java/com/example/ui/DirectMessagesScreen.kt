package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.MailOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.DirectConversation
import com.example.data.DirectMessage
import com.example.data.PublicAccountBlocksStatus
import java.text.DateFormat
import java.util.Date

@Composable
fun DirectMessagesScreen(
    viewModel: DirectMessagesViewModel,
    blockStatus: PublicAccountBlocksStatus,
    blockedUserIds: Set<String>,
    onOpenSharedPost: (SharedPublicPostNavigation) -> Unit = {}
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val blocksReady = blockStatus == PublicAccountBlocksStatus.READY

    LaunchedEffect(blockStatus, blockedUserIds) {
        if (blocksReady) {
            viewModel.updateBlockedPeerIds(blockedUserIds)
            viewModel.retryInbox()
        } else {
            viewModel.clearForUnavailableBlockState()
        }
    }
    BackHandler(enabled = state.selectedConversation != null) {
        viewModel.closeConversation()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 18.dp, vertical = 14.dp)
            .testTag("direct_messages_screen"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        DirectMessagesHeader(
            title = state.selectedConversation?.peerNameFor(state.sessionUserId.orEmpty())?.let { "@$it" }
                ?: "Mensajes",
            isThread = state.selectedConversation != null,
            onBack = viewModel::closeConversation,
            onRefresh = if (state.selectedConversation == null) viewModel::retryInbox else viewModel::retryMessages,
            refreshEnabled = blocksReady
        )

        if (!blocksReady) {
            BlockListUnavailable(blockStatus)
        } else if (state.sessionUserId == null) {
            DirectMessagesInfo("Inicia sesión para ver tus mensajes privados.")
        } else if (state.selectedConversation != null) {
            DirectMessageThread(
                state = state,
                onDraftChanged = viewModel::updateDraft,
                onSend = viewModel::sendMessage,
                onRetry = viewModel::retryMessages,
                onDismissMessage = viewModel::dismissMessage,
                onOpenSharedPost = onOpenSharedPost
            )
        } else {
            DirectMessageInbox(
                state = state,
                onSelect = viewModel::selectConversation,
                onRetry = viewModel::retryInbox,
                onDismissMessage = viewModel::dismissMessage
            )
        }
    }
}

@Composable
private fun DirectMessagesHeader(
    title: String,
    isThread: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    refreshEnabled: Boolean
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (isThread) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("direct_message_thread_back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver a la bandeja")
            }
        } else {
            Icon(Icons.Default.MailOutline, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
        Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        IconButton(
            onClick = onRefresh,
            enabled = refreshEnabled,
            modifier = Modifier.testTag("direct_messages_refresh")
        ) {
            Icon(Icons.Default.Refresh, contentDescription = "Actualizar mensajes")
        }
    }
}

@Composable
private fun ColumnScope.DirectMessageInbox(
    state: DirectMessagesUiState,
    onSelect: (DirectConversation) -> Unit,
    onRetry: () -> Unit,
    onDismissMessage: () -> Unit
) {
    if (state.isOpening) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Text("  Abriendo conversación…", style = MaterialTheme.typography.bodySmall)
        }
    }
    state.actionMessage?.let { DirectMessageNotice(it, onDismissMessage) }
    when (state.inboxStatus) {
        DirectMessagesInboxStatus.SIGNED_OUT -> DirectMessagesInfo("Inicia sesión para ver tus mensajes privados.")
        DirectMessagesInboxStatus.LOADING -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        DirectMessagesInboxStatus.ERROR -> Column(
            modifier = Modifier.fillMaxWidth().weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            DirectMessagesInfo(state.inboxError ?: "No se pudieron cargar tus mensajes.")
            TextButton(onClick = onRetry) { Text("Volver a intentar") }
        }
        DirectMessagesInboxStatus.READY -> if (state.conversations.isEmpty()) {
            DirectMessagesInfo("Aún no tienes conversaciones. Abre un perfil público para iniciar una.")
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(state.conversations, key = { it.id }) { inboxConversation ->
                    DirectConversationRow(inboxConversation, state.sessionUserId.orEmpty()) {
                        onSelect(inboxConversation.conversation)
                    }
                }
            }
        }
    }
}

@Composable
private fun DirectConversationRow(
    inboxConversation: com.example.data.DirectMessageInboxConversation,
    userId: String,
    onClick: () -> Unit
) {
    val conversation = inboxConversation.conversation
    val peer = conversation.peerNameFor(userId) ?: "Cuenta"
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().testTag("direct_conversation_${conversation.id}"),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(42.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Text(peer.take(1).uppercase(), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("@$peer", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    conversation.lastMessageText.ifBlank { "Inicia la conversación" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (inboxConversation.hasUnreadMessage) {
                Surface(
                    modifier = Modifier.testTag("direct_conversation_unread_${conversation.id}"),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                ) {
                    Text(
                        "Nuevo",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            conversation.updatedAt?.let { timestamp ->
                Text(
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(timestamp.toDate().time)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.DirectMessageThread(
    state: DirectMessagesUiState,
    onDraftChanged: (String) -> Unit,
    onSend: () -> Unit,
    onRetry: () -> Unit,
    onDismissMessage: () -> Unit,
    onOpenSharedPost: (SharedPublicPostNavigation) -> Unit
) {
    val userId = state.sessionUserId.orEmpty()
    val messageListState = rememberLazyListState()
    LaunchedEffect(state.selectedConversation?.id, state.messages.lastOrNull()?.id) {
        if (state.messages.isNotEmpty()) messageListState.scrollToItem(state.messages.lastIndex)
    }
    state.actionMessage?.let { DirectMessageNotice(it, onDismissMessage) }
    when (state.messagesStatus) {
        DirectMessagesThreadStatus.IDLE,
        DirectMessagesThreadStatus.LOADING -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        DirectMessagesThreadStatus.ERROR -> Column(
            modifier = Modifier.fillMaxWidth().weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            DirectMessagesInfo(state.actionMessage ?: "No se pudieron cargar los mensajes.")
            TextButton(onClick = onRetry) { Text("Volver a intentar") }
        }
        DirectMessagesThreadStatus.READY -> {
            if (state.messages.isEmpty()) {
                DirectMessagesInfo("No hay mensajes todavía. Puedes enviar el primero.")
            }
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                state = messageListState
            ) {
                items(state.messages, key = { it.id }) { message ->
                    DirectMessageBubble(message, userId, onOpenSharedPost)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = state.draft,
                    onValueChange = onDraftChanged,
                    modifier = Modifier.weight(1f).testTag("direct_message_draft"),
                    placeholder = { Text("Escribe un mensaje") },
                    maxLines = 4,
                    supportingText = { Text("${state.draft.length}/2000") }
                )
                IconButton(
                    onClick = onSend,
                    enabled = !state.isSending && state.draft.isNotBlank(),
                    modifier = Modifier.testTag("direct_message_send")
                ) {
                    if (state.isSending) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    else Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Enviar mensaje", tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@Composable
private fun DirectMessageBubble(
    message: DirectMessage,
    userId: String,
    onOpenSharedPost: (SharedPublicPostNavigation) -> Unit
) {
    val own = message.senderId == userId
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (own) Arrangement.End else Arrangement.Start
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(0.82f).testTag("direct_message_${message.id}"),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (own) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
            )
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (message.sharedPostId != null && message.sharedPostAuthorId != null) {
                    Text("Publicación compartida", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    TextButton(
                        onClick = {
                            onOpenSharedPost(
                                SharedPublicPostNavigation(message.sharedPostId, message.sharedPostAuthorId)
                            )
                        },
                        modifier = Modifier.testTag("open_shared_post_${message.id}")
                    ) {
                        Text("Abrir publicación")
                    }
                } else {
                    Text(message.text, style = MaterialTheme.typography.bodyMedium)
                }
                message.createdAt?.let { timestamp ->
                    Text(
                        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(timestamp.toDate().time)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.BlockListUnavailable(status: PublicAccountBlocksStatus) {
    val message = if (status == PublicAccountBlocksStatus.ERROR) {
        "No se pudo comprobar tu lista de bloqueos. Por seguridad, los mensajes están ocultos."
    } else {
        "Comprobando bloqueos antes de mostrar tus mensajes…"
    }
    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (status != PublicAccountBlocksStatus.ERROR) CircularProgressIndicator()
            DirectMessagesInfo(message)
        }
    }
}

@Composable
private fun DirectMessagesInfo(message: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Text(message, modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun DirectMessageNotice(message: String, onDismiss: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(message, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
            TextButton(onClick = onDismiss) { Text("Cerrar") }
        }
    }
}

@Composable
fun DirectMessagesUnavailable() {
    Box(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        DirectMessagesInfo("No se pudo preparar la bandeja de mensajes en esta pantalla.")
    }
}
