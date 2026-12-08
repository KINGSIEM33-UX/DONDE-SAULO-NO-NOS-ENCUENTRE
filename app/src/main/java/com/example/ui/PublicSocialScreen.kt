package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DynamicFeed
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MailOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.google.firebase.storage.FirebaseStorage
import kotlinx.coroutines.tasks.await
import android.net.Uri
import android.widget.MediaController
import android.widget.VideoView
import com.example.data.PublicAccountReportState
import com.example.data.PublicAccountReportTarget
import com.example.data.PublicContentReportReason
import com.example.data.PublicContentReportState
import com.example.data.PublicContentReportSubmission
import com.example.data.PublicContentReportTarget
import com.example.data.FollowingEntry
import com.example.data.PublicFeedPreferencesState
import com.example.data.PublicFeedPreferencesStatus
import com.example.data.PublicFeedStatus
import com.example.data.PublicAccountBlock
import com.example.data.PublicAccountBlocksState
import com.example.data.PublicAccountBlocksStatus
import com.example.data.PublicPost
import com.example.data.PublicStoryShare
import com.example.data.PublicStorySharesState
import com.example.data.PublicStorySharesStatus
import com.example.data.DirectMessageInboxConversation
import com.example.data.PublicPostComment
import com.example.data.PublicPostCommentsPaging
import com.example.data.PublicPostCommentsState
import com.example.data.PublicPostCommentsStatus
import com.example.data.PublicPostEditState
import com.example.data.SavedPostsStatus
import com.example.data.PublicProfile
import com.example.data.PublicProfileDetailStatus
import com.example.data.PublicSocialActivity
import com.example.data.PublicSocialActivityState
import com.example.data.PublicSocialActivityStatus
import com.example.data.PublicSocialActivityType
import java.text.DateFormat
import java.io.File
import kotlinx.coroutines.CancellationException

private enum class PublicSocialMode { FOLLOWING, DISCOVER, SAVED, ACTIVITY }

data class SharedPublicPostNavigation(val postId: String, val authorId: String)

private data class PendingPublicSocialCommentsOpen(
    val sessionUserId: String,
    val postAuthorId: String,
    val postId: String,
    val navigationStarted: Boolean = false
)

internal fun shouldAutoOpenPublicPostComments(activity: PublicSocialActivity): Boolean =
    activity.type == PublicSocialActivityType.COMMENT || activity.type == PublicSocialActivityType.REPLY

private fun publicPostCommentActions(viewModel: MainViewModel, postId: String): PublicPostCommentActions =
    PublicPostCommentActions(
        toggle = { viewModel.togglePublicPostComments(postId) },
        retry = { viewModel.retryPublicPostComments(postId) },
        loadMore = { viewModel.loadMorePublicPostComments(postId) },
        openThread = { viewModel.openPublicPostCommentThread(postId, it) },
        returnToRoot = { viewModel.returnToPublicPostComments(postId) },
        draftChanged = { viewModel.updatePublicPostCommentDraft(postId, it) },
        publish = { viewModel.publishPublicPostComment(postId) },
        beginEdit = { viewModel.beginEditPublicPostComment(postId, it) },
        editDraftChanged = { viewModel.updatePublicPostCommentEditDraft(postId, it) },
        cancelEdit = { viewModel.cancelEditPublicPostComment(postId) },
        saveEdit = { viewModel.saveEditPublicPostComment(postId, it) },
        softDelete = { viewModel.softDeletePublicPostComment(postId, it) },
        removeAsPostAuthor = { viewModel.removePublicPostCommentAsPostAuthor(postId, it) },
        report = { comment ->
            viewModel.openPublicContentReport(
                PublicContentReportTarget.comment(
                    postId = comment.postId,
                    commentId = comment.id,
                    parentCommentId = comment.parentCommentId
                )
            )
        }
    )

@Composable
internal fun NewerPublicFollowingPostsButton(hasNewerPosts: Boolean, onRefresh: () -> Unit) {
    if (hasNewerPosts) {
        OutlinedButton(
            onClick = onRefresh,
            modifier = Modifier.fillMaxWidth().testTag("public_following_refresh_newer")
        ) {
            Text("Hay publicaciones nuevas. Actualizar")
        }
    }
}

@Composable
internal fun LoadMorePublicFollowingPostsButton(hasMore: Boolean, onLoadMore: () -> Unit) {
    if (hasMore) {
        OutlinedButton(
            onClick = onLoadMore,
            modifier = Modifier.fillMaxWidth().testTag("public_following_load_more")
        ) {
            Text("Mostrar 20 más")
        }
    }
}

@Composable
internal fun PublicStoryRail(
    state: PublicStorySharesState,
    currentUid: String,
    currentUserName: String,
    currentAvatarUrl: String,
    onOpenStory: (PublicStoryShare) -> Unit,
    onRemoveOwnStory: () -> Unit,
    onRetry: () -> Unit,
    onCreateTextStory: (() -> Unit)? = null,
    onCreateImageStory: (() -> Unit)? = null,
    onCreateVideoStory: (() -> Unit)? = null
) {
    when (state.status) {
        PublicStorySharesStatus.SIGNED_OUT -> return
        PublicStorySharesStatus.LOADING -> {
            Row(
                modifier = Modifier.fillMaxWidth().testTag("public_story_rail_loading"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text("Cargando historias…", style = MaterialTheme.typography.bodySmall)
            }
            return
        }
        PublicStorySharesStatus.ERROR -> {
            RetrySocialMessage(state.message ?: "No se pudieron cargar las historias.", onRetry)
            return
        }
        PublicStorySharesStatus.READY -> Unit
    }

    val ownStory = state.shares.firstOrNull { it.authorId == currentUid }
    val otherStories = state.shares.filter { it.authorId != currentUid }
    Column(
        modifier = Modifier.fillMaxWidth().testTag("public_story_rail"),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text("Historias públicas · 24 h", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            item("own_public_story") {
                PublicStoryChip(
                    name = currentUserName.ifBlank { "Tú" },
                    avatarUrl = currentAvatarUrl,
                    label = if (ownStory == null) "Tu historia" else "Tu historia",
                    testTag = "public_story_own",
                    enabled = ownStory != null,
                    onClick = { ownStory?.let(onOpenStory) }
                )
            }
            items(otherStories, key = { it.authorId }) { story ->
                PublicStoryChip(
                    name = story.authorName,
                    avatarUrl = story.authorAvatarUrl,
                    label = "@${story.authorName}",
                    testTag = "public_story_${story.authorId}",
                    enabled = true,
                    onClick = { onOpenStory(story) }
                )
            }
        }
        OutlinedButton(
            onClick = { onCreateTextStory?.invoke() },
            enabled = onCreateTextStory != null && !state.isSharing && !state.isRemoving,
            modifier = Modifier.fillMaxWidth().testTag("create_public_text_story")
        ) {
            if (state.isSharing) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            else Text("Crear historia de texto")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { onCreateImageStory?.invoke() },
                enabled = onCreateImageStory != null && !state.isSharing && !state.isRemoving,
                modifier = Modifier.weight(1f).testTag("create_public_image_story")
            ) { Text("Foto") }
            OutlinedButton(
                onClick = { onCreateVideoStory?.invoke() },
                enabled = onCreateVideoStory != null && !state.isSharing && !state.isRemoving,
                modifier = Modifier.weight(1f).testTag("create_public_video_story")
            ) { Text("Vídeo") }
        }
        if (onCreateTextStory == null || onCreateImageStory == null || onCreateVideoStory == null) {
            Text(
                "Activa tu perfil público para publicar una historia independiente.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (ownStory == null && otherStories.isEmpty()) {
            Text(
                "Crea una historia de texto, foto o vídeo, o comparte una publicación tuya desde su tarjeta.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (ownStory != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onRemoveOwnStory,
                    enabled = !state.isRemoving,
                    modifier = Modifier.testTag("remove_public_story")
                ) {
                    if (state.isRemoving) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    else Text("Retirar mi historia")
                }
            }
        }
        state.actionMessage?.let { SocialInfoCard(it) }
    }
}

@Composable
internal fun PublicTextStoryComposerDialog(
    text: String,
    replacesCurrentStory: Boolean,
    onTextChanged: (String) -> Unit,
    onDismiss: () -> Unit,
    onPublish: (String) -> Unit
) {
    AlertDialog(
        modifier = Modifier.testTag("public_text_story_dialog"),
        onDismissRequest = onDismiss,
        title = { Text("Nueva historia de texto") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Será pública durante 24 h.")
                if (replacesCurrentStory) {
                    Text("Al publicarla, reemplazará tu historia actual.")
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { candidate ->
                        if (candidate.length <= PublicStoryShare.MAX_TEXT_LENGTH) onTextChanged(candidate)
                    },
                    label = { Text("Tu historia") },
                    supportingText = {
                        Text("${text.length}/${PublicStoryShare.MAX_TEXT_LENGTH}")
                    },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth().testTag("public_text_story_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onPublish(text.trim()) },
                enabled = text.isNotBlank(),
                modifier = Modifier.testTag("publish_public_text_story")
            ) {
                Text("Publicar")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("cancel_public_text_story")) {
                Text("Cancelar")
            }
        }
    )
}

@Composable
internal fun PublicStoryViewer(
    story: PublicStoryShare,
    post: PublicPost?,
    position: Int,
    total: Int,
    detailStatus: PublicProfileDetailStatus,
    message: String?,
    onClose: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onOpenPost: () -> Unit,
    onMessageAuthor: (() -> Unit)? = null,
    onRetry: () -> Unit,
    storyImageBytesLoader: suspend (String) -> ByteArray = ::downloadPublicStoryImage,
    storyVideoFileLoader: suspend (PublicStoryShare, File) -> File = ::downloadPublicStoryVideo
) {
    val safeTotal = total.coerceAtLeast(1)
    val safePosition = position.coerceIn(1, safeTotal)
    val sourcePost = post?.takeIf { story.isPostStory &&
        it.id == story.postId && it.authorId == story.authorId && it.isValidPublicPost()
    }

    Column(
        modifier = Modifier.fillMaxSize().testTag("public_story_viewer"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconButton(onClick = onClose, modifier = Modifier.testTag("close_public_story_viewer")) {
                Icon(Icons.Default.ArrowBack, contentDescription = "Cerrar historia")
            }
            Column(Modifier.weight(1f)) {
                Text("@${story.authorName}", fontWeight = FontWeight.SemiBold)
                Text(
                    "Historia $safePosition de $safeTotal · 24 h",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("public_story_position")
                )
            }
            if (story.isPostStory) {
                TextButton(
                    onClick = onOpenPost,
                    enabled = sourcePost != null,
                    modifier = Modifier.testTag("open_public_story_post")
                ) {
                    Text("Ver publicación")
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            repeat(safeTotal) { index ->
                Surface(
                    modifier = Modifier.weight(1f).heightIn(min = 4.dp, max = 4.dp)
                        .testTag("public_story_segment_$index"),
                    shape = CircleShape,
                    color = if (index < safePosition) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.surfaceVariant
                ) {}
            }
        }

        if (story.isTextStory) {
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f)
                    .clip(RoundedCornerShape(24.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .testTag("public_text_story_canvas"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    story.storyText,
                    modifier = Modifier.fillMaxWidth().padding(24.dp).verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    textAlign = TextAlign.Center
                )
            }
        } else if (story.isMediaStory) {
            PublicStoryMediaContent(
                story = story,
                modifier = Modifier.fillMaxWidth().weight(1f),
                imageBytesLoader = storyImageBytesLoader,
                videoFileLoader = storyVideoFileLoader
            )
        } else when (detailStatus) {
            PublicProfileDetailStatus.CLOSED,
            PublicProfileDetailStatus.LOADING -> Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(Modifier.testTag("public_story_content_loading"))
            }
            PublicProfileDetailStatus.ERROR -> Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center
            ) {
                RetrySocialMessage(message ?: "No se pudo cargar esta historia.", onRetry)
            }
            PublicProfileDetailStatus.EMPTY -> Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center
            ) {
                SocialInfoCard("La publicación de esta historia ya no está disponible.")
            }
            PublicProfileDetailStatus.READY -> {
                if (sourcePost == null) {
                    Box(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        SocialInfoCard("La publicación de esta historia no está disponible para tu cuenta.")
                    }
                } else {
                    androidx.compose.runtime.key(story.postId) {
                        Column(
                            modifier = Modifier.fillMaxWidth().weight(1f)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (sourcePost.text.isNotBlank()) {
                                Text(sourcePost.text, style = MaterialTheme.typography.bodyLarge)
                            }
                            if (sourcePost.imagePath.isNotBlank()) {
                                PublicPostImage(sourcePost.id, sourcePost.imagePath) { imagePath ->
                                    FirebaseStorage.getInstance().reference.child(imagePath).downloadUrl.await().toString()
                                }
                            }
                            if (sourcePost.videoPath.isNotBlank()) {
                                PublicPostVideo(sourcePost.id, sourcePost.videoPath, sourcePost.videoDurationMillis) { videoPath ->
                                    FirebaseStorage.getInstance().reference.child(videoPath).downloadUrl.await().toString()
                                }
                            }
                        }
                    }
                }
            }
        }

        onMessageAuthor?.let { openConversation ->
            OutlinedButton(
                onClick = openConversation,
                enabled = story.isTextStory || story.isMediaStory || sourcePost != null,
                modifier = Modifier.fillMaxWidth().testTag("public_story_message_author")
            ) {
                Text("Mensaje privado")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            OutlinedButton(
                onClick = onPrevious,
                enabled = safePosition > 1 && detailStatus != PublicProfileDetailStatus.LOADING,
                modifier = Modifier.testTag("previous_public_story")
            ) {
                Text("Anterior")
            }
            OutlinedButton(
                onClick = onNext,
                enabled = safePosition < safeTotal && detailStatus != PublicProfileDetailStatus.LOADING,
                modifier = Modifier.testTag("next_public_story")
            ) {
                Text("Siguiente")
            }
        }
    }
}

@Composable
internal fun PublicStoryMediaContent(
    story: PublicStoryShare,
    modifier: Modifier = Modifier,
    imageBytesLoader: suspend (String) -> ByteArray = ::downloadPublicStoryImage,
    videoFileLoader: suspend (PublicStoryShare, File) -> File = ::downloadPublicStoryVideo
) {
    val context = LocalContext.current
    var retryCount by remember(story.id, story.mediaPath) { mutableStateOf(0) }
    var isLoading by remember(story.id, story.mediaPath) { mutableStateOf(true) }
    var hasError by remember(story.id, story.mediaPath) { mutableStateOf(false) }
    var imageBytes by remember(story.id, story.mediaPath) { mutableStateOf<ByteArray?>(null) }
    var videoFile by remember(story.id, story.mediaPath) { mutableStateOf<File?>(null) }
    var player by remember(story.id, story.mediaPath) { mutableStateOf<VideoView?>(null) }

    LaunchedEffect(story.id, story.mediaPath, story.mediaType, retryCount) {
        isLoading = true
        hasError = false
        imageBytes = null
        videoFile?.delete()
        videoFile = null
        if (!story.isMediaStory || !story.belongsTo(story.authorId)) {
            hasError = true
            isLoading = false
            return@LaunchedEffect
        }
        try {
            if (story.mediaType == PublicStoryShare.IMAGE_MEDIA_TYPE) {
                imageBytes = imageBytesLoader(story.mediaPath)
            } else {
                val destination = File(context.cacheDir, "public-story-${story.id}-${story.mediaId}.mp4")
                videoFile = videoFileLoader(story, destination)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            hasError = true
        } finally {
            isLoading = false
        }
    }

    DisposableEffect(story.id, story.mediaPath) {
        onDispose {
            player?.stopPlayback()
            videoFile?.delete()
        }
    }

    val loadedVideoFile = videoFile
    Box(
        modifier = modifier.fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .testTag("public_story_media_canvas"),
        contentAlignment = Alignment.Center
    ) {
        when {
            isLoading -> CircularProgressIndicator(Modifier.testTag("public_story_media_loading"))
            hasError -> RetrySocialMessage("No se pudo cargar este archivo multimedia.") { retryCount++ }
            story.mediaType == PublicStoryShare.IMAGE_MEDIA_TYPE && imageBytes != null -> AsyncImage(
                model = imageBytes,
                contentDescription = "Foto de la historia de ${story.authorName}",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().testTag("public_story_image")
            )
            story.mediaType == PublicStoryShare.VIDEO_MEDIA_TYPE && loadedVideoFile != null ->
                androidx.compose.runtime.key(story.id, story.mediaPath) {
                    AndroidView(
                        factory = { viewContext ->
                            VideoView(viewContext).also { videoView ->
                                player = videoView
                                videoView.setOnPreparedListener { mediaPlayer ->
                                    mediaPlayer.isLooping = false
                                    videoView.start()
                                }
                                videoView.setOnErrorListener { _, _, _ ->
                                    hasError = true
                                    true
                                }
                                videoView.tag = loadedVideoFile.absolutePath
                                videoView.setVideoURI(Uri.fromFile(loadedVideoFile))
                            }
                        },
                        update = { videoView ->
                            player = videoView
                            if (videoView.tag != loadedVideoFile.absolutePath) {
                                videoView.tag = loadedVideoFile.absolutePath
                                videoView.setVideoURI(Uri.fromFile(loadedVideoFile))
                            }
                        },
                        modifier = Modifier.fillMaxSize().testTag("public_story_video")
                    )
                }
        }
    }
}

private suspend fun downloadPublicStoryImage(path: String): ByteArray =
    FirebaseStorage.getInstance().reference.child(path)
        .getBytes(PublicPost.MAX_IMAGE_BYTES.toLong()).await()

private suspend fun downloadPublicStoryVideo(story: PublicStoryShare, destination: File): File {
    destination.delete()
    val task = FirebaseStorage.getInstance().reference.child(story.mediaPath).getFile(destination)
    return try {
        task.await()
        destination
    } catch (cancelled: CancellationException) {
        task.cancel()
        destination.delete()
        throw cancelled
    } catch (error: Exception) {
        destination.delete()
        throw error
    }
}

@Composable
private fun PublicStoryChip(
    name: String,
    avatarUrl: String,
    label: String,
    testTag: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .widthIn(min = 68.dp, max = 88.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .testTag(testTag)
            .semantics { contentDescription = if (enabled) "Abrir historia de $label" else label },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier.size(58.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            PublicAvatar(name, avatarUrl, modifier = Modifier.size(48.dp))
        }
        Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}

internal fun unreadDirectMessageConversationCount(state: DirectMessagesUiState?): Int =
    state?.conversations?.count { it.hasUnreadMessage } ?: 0

internal fun unreadDirectMessageBadgeLabel(count: Int): String? = when {
    count <= 0 -> null
    count > 9 -> "9+"
    else -> count.toString()
}

@Composable
internal fun PublicSocialMessagesButton(
    unreadConversationCount: Int,
    onClick: () -> Unit
) {
    val unreadCount = unreadConversationCount.coerceAtLeast(0)
    val badgeLabel = unreadDirectMessageBadgeLabel(unreadCount)
    val buttonDescription = when (unreadCount) {
        0 -> "Abrir mensajes privados"
        1 -> "Abrir mensajes privados, 1 conversación sin leer"
        else -> "Abrir mensajes privados, $unreadCount conversaciones sin leer"
    }

    IconButton(
        onClick = onClick,
        modifier = Modifier
            .testTag("public_social_messages_button")
            .semantics { contentDescription = buttonDescription }
    ) {
        Box {
            Icon(Icons.Default.MailOutline, contentDescription = null)
            if (badgeLabel != null) {
                Surface(
                    modifier = Modifier.align(Alignment.TopEnd),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ) {
                    Text(
                        text = badgeLabel,
                        modifier = Modifier
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                            .testTag("public_social_unread_messages_badge"),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
fun PublicSocialScreen(
    viewModel: MainViewModel,
    directMessagesViewModel: DirectMessagesViewModel? = null,
    onOpenMessages: () -> Unit = {},
    requestedSharedPostNavigation: SharedPublicPostNavigation? = null,
    onRequestedSharedPostConsumed: () -> Unit = {}
) {
    val uid by viewModel.currentUserId.collectAsStateWithLifecycle()
    val ownProfile by viewModel.publicProfile.collectAsStateWithLifecycle()
    val following by viewModel.followingEntries.collectAsStateWithLifecycle()
    val feed by viewModel.publicFeedState.collectAsStateWithLifecycle()
    val feedPreferences by viewModel.publicFeedPreferencesState.collectAsStateWithLifecycle()
    val accountBlocks by viewModel.publicAccountBlocksState.collectAsStateWithLifecycle()
    val publicStories by viewModel.publicStorySharesState.collectAsStateWithLifecycle()
    val postLikeStates by viewModel.publicPostLikeStates.collectAsStateWithLifecycle()
    val postSaveStates by viewModel.publicPostSaveStates.collectAsStateWithLifecycle()
    val savedPosts by viewModel.savedPostsState.collectAsStateWithLifecycle()
    val postCommentStates by viewModel.publicPostCommentsStates.collectAsStateWithLifecycle()
    val contentReport by viewModel.publicContentReportState.collectAsStateWithLifecycle()
    val accountReport by viewModel.publicAccountReportState.collectAsStateWithLifecycle()
    val postEdit by viewModel.publicPostEditState.collectAsStateWithLifecycle()
    val search by viewModel.publicProfileSearchState.collectAsStateWithLifecycle()
    val profileDetail by viewModel.publicProfileDetailState.collectAsStateWithLifecycle()
    val activity by viewModel.publicSocialActivityState.collectAsStateWithLifecycle()
    val profileMessage by viewModel.publicProfileActionMessage.collectAsStateWithLifecycle()
    val directMessagesState = directMessagesViewModel?.state?.collectAsStateWithLifecycle()?.value
    val unreadConversationCount = unreadDirectMessageConversationCount(directMessagesState)
    val activeUid = uid
    val context = LocalContext.current
    val followingIds = remember(following) { following.map { it.followedId }.toSet() }
    val ownStoryPostId = publicStories.shares.firstOrNull { it.authorId == activeUid }?.postId
    val visibleStoryShares = remember(publicStories.shares, uid, accountBlocks.blockedUserIds) {
        val eligible = publicStories.shares.filterNot { it.authorId in accountBlocks.blockedUserIds }
        listOfNotNull(eligible.firstOrNull { it.authorId == uid }) + eligible.filterNot { it.authorId == uid }
    }

    var mode by remember(uid) { mutableStateOf(PublicSocialMode.FOLLOWING) }
    var draft by remember(uid) { mutableStateOf("") }
    var selectedImageUri by remember(uid) { mutableStateOf<Uri?>(null) }
    var selectedVideoUri by remember(uid) { mutableStateOf<Uri?>(null) }
    var selectedProfileUserId by remember(uid) { mutableStateOf<String?>(null) }
    var selectedProfilePostId by remember(uid) { mutableStateOf<String?>(null) }
    var pendingCommentsOpen by remember(uid) { mutableStateOf<PendingPublicSocialCommentsOpen?>(null) }
    var selectedStory by remember(uid) { mutableStateOf<PublicStoryShare?>(null) }
    var textStoryComposerOpen by remember(uid) { mutableStateOf(false) }
    var textStoryDraft by remember(uid) { mutableStateOf("") }
    var selectedSharePost by remember(uid) { mutableStateOf<PublicPost?>(null) }
    var selectedShareConversationId by remember(uid) { mutableStateOf<String?>(null) }
    var followingManagerOpen by remember(uid) { mutableStateOf(false) }
    val canSharePublicPosts = directMessagesViewModel != null && uid != null &&
        accountBlocks.status == PublicAccountBlocksStatus.READY
    val requestPostShare: (PublicPost) -> Unit = { post ->
        selectedSharePost = post
        selectedShareConversationId = null
        directMessagesViewModel?.resetShareStatus()
    }
    val selectedStoryIndex = selectedStory?.let { story ->
        visibleStoryShares.indexOfFirst { it.authorId == story.authorId }
    } ?: -1
    val activeSelectedStory = visibleStoryShares.getOrNull(selectedStoryIndex)
    val closeSelectedStory: () -> Unit = {
        selectedStory = null
        selectedProfilePostId = null
        selectedProfileUserId = null
    }
    val openSelectedStory: (PublicStoryShare) -> Unit = { story ->
        selectedStory = story
        selectedProfilePostId = story.postId.takeIf { story.isPostStory }
        selectedProfileUserId = story.authorId.takeIf { story.isPostStory }
    }
    val moveSelectedStory: (Int) -> Unit = { offset ->
        if (selectedStoryIndex >= 0) {
            visibleStoryShares.getOrNull(selectedStoryIndex + offset)?.let { story ->
                selectedStory = story
                selectedProfilePostId = story.postId.takeIf { story.isPostStory }
                selectedProfileUserId = story.authorId.takeIf { story.isPostStory }
            }
        }
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            selectedImageUri = uri
            selectedVideoUri = null
        }
    }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            selectedVideoUri = uri
            selectedImageUri = null
        }
    }
    val storyImagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.createPublicImageStory(uri, context.contentResolver)
    }
    val storyVideoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.createPublicVideoStory(uri, context.contentResolver)
    }

    BackHandler(enabled = selectedStory != null) {
        closeSelectedStory()
    }
    BackHandler(enabled = selectedProfileUserId != null && selectedStory == null) {
        selectedProfileUserId = null
        selectedProfilePostId = null
    }
    BackHandler(enabled = selectedProfileUserId == null && followingManagerOpen) {
        followingManagerOpen = false
    }

    LaunchedEffect(feed.publishSuccessToken) {
        if (feed.publishSuccessToken > 0L) {
            draft = ""
            selectedImageUri = null
            selectedVideoUri = null
        }
    }
    LaunchedEffect(uid, selectedProfileUserId, selectedProfilePostId) {
        if (uid != null && selectedProfileUserId != null) {
            val targetId = selectedProfileUserId
            val postId = selectedProfilePostId
            targetId?.let { viewModel.openPublicProfileDetail(it, postId) }
            val pending = pendingCommentsOpen
            if (pending != null && pending.sessionUserId == uid &&
                pending.postAuthorId == targetId && pending.postId == postId
            ) {
                // Solo la navegación que instaló este scope puede activar la intención.
                pendingCommentsOpen = pending.copy(navigationStarted = true)
            }
        } else {
            viewModel.closePublicProfileDetail()
        }
    }
    LaunchedEffect(
        uid,
        pendingCommentsOpen,
        selectedProfileUserId,
        selectedProfilePostId,
        profileDetail.status,
        profileDetail.targetUserId,
        profileDetail.focusedPostId,
        profileDetail.posts,
        accountBlocks.status,
        accountBlocks.blockedUserIds,
        postCommentStates
    ) {
        val pending = pendingCommentsOpen ?: return@LaunchedEffect
        if (uid != pending.sessionUserId) {
            pendingCommentsOpen = null
            return@LaunchedEffect
        }
        if (selectedProfileUserId != pending.postAuthorId || selectedProfilePostId != pending.postId) {
            pendingCommentsOpen = null
            return@LaunchedEffect
        }
        if (!pending.navigationStarted) return@LaunchedEffect
        // Consultar el valor actual evita aceptar un snapshot capturado antes de abrir el perfil.
        val currentBlocks = viewModel.publicAccountBlocksState.value
        if (currentBlocks.status != PublicAccountBlocksStatus.READY) return@LaunchedEffect
        if (pending.postAuthorId in currentBlocks.blockedUserIds) {
            pendingCommentsOpen = null
            return@LaunchedEffect
        }
        val currentDetail = viewModel.publicProfileDetailState.value
        if (currentDetail.targetUserId != pending.postAuthorId ||
            currentDetail.focusedPostId != pending.postId ||
            currentDetail.status != PublicProfileDetailStatus.READY
        ) return@LaunchedEffect
        val focusedPost = currentDetail.posts.firstOrNull {
            it.id == pending.postId && it.authorId == pending.postAuthorId && it.isValidPublicPost()
        }
        if (focusedPost == null) {
            pendingCommentsOpen = null
            return@LaunchedEffect
        }
        val existingComments = viewModel.publicPostCommentsStates.value[pending.postId]
        // Consumir antes de iniciar el observer evita reabrir tras recomposición o cierre manual.
        pendingCommentsOpen = null
        when {
            existingComments == null -> viewModel.togglePublicPostComments(pending.postId)
            existingComments.parentComment != null -> viewModel.returnToPublicPostComments(pending.postId)
        }
    }
    LaunchedEffect(
        uid, selectedStory, publicStories.status, visibleStoryShares,
        accountBlocks.status, accountBlocks.blockedUserIds
    ) {
        val story = selectedStory ?: return@LaunchedEffect
        val removedOrExpired = publicStories.status == PublicStorySharesStatus.READY &&
            visibleStoryShares.none { it.authorId == story.authorId && it.postId == story.postId }
        val storyScopeUnavailable = publicStories.status == PublicStorySharesStatus.ERROR ||
            publicStories.status == PublicStorySharesStatus.SIGNED_OUT
        if (uid == null || storyScopeUnavailable || accountBlocks.status != PublicAccountBlocksStatus.READY ||
            story.authorId in accountBlocks.blockedUserIds || removedOrExpired
        ) {
            closeSelectedStory()
        }
    }
    LaunchedEffect(requestedSharedPostNavigation) {
        requestedSharedPostNavigation?.let { requested ->
            selectedStory = null
            selectedProfilePostId = requested.postId
            selectedProfileUserId = requested.authorId
            onRequestedSharedPostConsumed()
        }
    }
    LaunchedEffect(accountBlocks.status, accountBlocks.blockedUserIds, directMessagesViewModel) {
        if (accountBlocks.status == PublicAccountBlocksStatus.READY) {
            directMessagesViewModel?.updateBlockedPeerIds(accountBlocks.blockedUserIds)
        } else {
            selectedSharePost = null
            selectedShareConversationId = null
            directMessagesViewModel?.clearForUnavailableBlockState()
        }
    }
    DisposableEffect(viewModel) {
        onDispose { viewModel.closePublicProfileDetail() }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 18.dp, vertical = 16.dp)
            .testTag("public_social_screen"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (selectedStory == null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (selectedProfileUserId != null) {
                IconButton(
                    onClick = {
                        selectedProfileUserId = null
                        selectedProfilePostId = null
                    },
                    modifier = Modifier.testTag("public_profile_back")
                ) {
                    Icon(Icons.Default.ArrowBack, contentDescription = "Volver a publicaciones")
                }
                Column(Modifier.weight(1f)) {
                    val visibleName = profileDetail.profile?.username
                        ?: profileDetail.posts.firstOrNull()?.authorName
                    Text(visibleName?.let { "@$it" } ?: "Perfil público", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("Publicaciones recientes", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = viewModel::retryPublicProfileDetail, enabled = uid != null) {
                    Icon(Icons.Default.Refresh, contentDescription = "Actualizar perfil")
                }
            } else if (followingManagerOpen) {
                IconButton(
                    onClick = { followingManagerOpen = false },
                    modifier = Modifier.testTag("public_following_manager_back")
                ) {
                    Icon(Icons.Default.ArrowBack, contentDescription = "Volver a Siguiendo")
                }
                Column(Modifier.weight(1f)) {
                    Text("Cuentas que sigues", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("Lista privada de tu cuenta", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = viewModel::retryPublicSocial, enabled = uid != null) {
                    Icon(Icons.Default.Refresh, contentDescription = "Actualizar cuentas seguidas")
                }
            } else {
                Icon(Icons.Default.DynamicFeed, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    Text("Adora Social", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text("Publicaciones separadas de tu grupo privado", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (directMessagesViewModel != null) {
                    PublicSocialMessagesButton(
                        unreadConversationCount = unreadConversationCount,
                        onClick = onOpenMessages
                    )
                }
                IconButton(
                    onClick = {
                        when (mode) {
                            PublicSocialMode.SAVED -> viewModel.retrySavedPublicPosts()
                            PublicSocialMode.ACTIVITY -> viewModel.retryPublicSocialActivity()
                            else -> viewModel.retryPublicSocial()
                        }
                    },
                    enabled = uid != null
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Actualizar")
                }
            }
        }
        }

        if (selectedProfileUserId == null && !followingManagerOpen) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (mode == PublicSocialMode.FOLLOWING) {
                Button(onClick = { mode = PublicSocialMode.FOLLOWING }, modifier = Modifier.weight(1f).testTag("public_following_tab").semantics { selected = true }) {
                    Text("Siguiendo")
                }
            } else {
                OutlinedButton(onClick = { mode = PublicSocialMode.FOLLOWING }, modifier = Modifier.weight(1f).testTag("public_following_tab").semantics { selected = false }) {
                    Text("Siguiendo")
                }
            }
            if (mode == PublicSocialMode.DISCOVER) {
                Button(onClick = { mode = PublicSocialMode.DISCOVER }, modifier = Modifier.weight(1f).testTag("public_discover_tab").semantics { selected = true }) {
                    Text("Descubrir")
                }
            } else {
                OutlinedButton(onClick = { mode = PublicSocialMode.DISCOVER }, modifier = Modifier.weight(1f).testTag("public_discover_tab").semantics { selected = false }) {
                    Text("Descubrir")
                }
            }
            if (mode == PublicSocialMode.SAVED) {
                Button(onClick = { mode = PublicSocialMode.SAVED; viewModel.retrySavedPublicPosts() }, modifier = Modifier.weight(1f).testTag("public_saved_tab").semantics { selected = true }) {
                    Text("Guardados")
                }
            } else {
                OutlinedButton(onClick = { mode = PublicSocialMode.SAVED; viewModel.retrySavedPublicPosts() }, modifier = Modifier.weight(1f).testTag("public_saved_tab").semantics { selected = false }) {
                    Text("Guardados")
                }
            }
            if (mode == PublicSocialMode.ACTIVITY) {
                Button(
                    onClick = { mode = PublicSocialMode.ACTIVITY },
                    modifier = Modifier.weight(1f).testTag("public_activity_tab").semantics { selected = true }
                ) {
                    Text(if (activity.unreadCount > 0) "Actividad (${activity.unreadCount})" else "Actividad")
                }
            } else {
                OutlinedButton(
                    onClick = { mode = PublicSocialMode.ACTIVITY },
                    modifier = Modifier.weight(1f).testTag("public_activity_tab").semantics { selected = false }
                ) {
                    Text(if (activity.unreadCount > 0) "Actividad (${activity.unreadCount})" else "Actividad")
                }
            }
        }
        }

        if (uid != null && selectedProfileUserId == null && !followingManagerOpen &&
            mode == PublicSocialMode.FOLLOWING &&
            feedPreferences.status == PublicFeedPreferencesStatus.READY &&
            accountBlocks.status == PublicAccountBlocksStatus.READY
        ) {
            PublicStoryRail(
                state = publicStories.copy(
                    shares = publicStories.shares.filterNot { it.authorId in accountBlocks.blockedUserIds }
                ),
                currentUid = uid.orEmpty(),
                currentUserName = ownProfile?.username ?: "Tú",
                currentAvatarUrl = ownProfile?.avatarUrl.orEmpty(),
                onOpenStory = openSelectedStory,
                onRemoveOwnStory = viewModel::deletePublicStoryShare,
                onRetry = viewModel::retryPublicSocial,
                onCreateTextStory = if (activeUid != null && ownProfile?.belongsTo(activeUid) == true) {
                    {
                        textStoryDraft = ""
                        textStoryComposerOpen = true
                    }
                } else null,
                onCreateImageStory = if (activeUid != null && ownProfile?.belongsTo(activeUid) == true) {
                    { storyImagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                } else null,
                onCreateVideoStory = if (activeUid != null && ownProfile?.belongsTo(activeUid) == true) {
                    { storyVideoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) }
                } else null
            )
        }

        if (textStoryComposerOpen) {
            PublicTextStoryComposerDialog(
                text = textStoryDraft,
                replacesCurrentStory = publicStories.shares.any { it.authorId == activeUid },
                onTextChanged = { textStoryDraft = it },
                onDismiss = {
                    textStoryComposerOpen = false
                    textStoryDraft = ""
                },
                onPublish = { text ->
                    viewModel.createPublicTextStory(text)
                    textStoryComposerOpen = false
                    textStoryDraft = ""
                }
            )
        }

        if (uid == null) {
            SocialInfoCard("Inicia sesión desde Inicio para ver publicaciones y descubrir perfiles públicos.")
        } else if (selectedStory != null) {
            selectedStory?.let { fallbackStory ->
                val storyForViewer = activeSelectedStory ?: fallbackStory
                val hasActiveShare = activeSelectedStory != null
                val detailMatchesStory = storyForViewer.isPostStory &&
                    profileDetail.targetUserId == storyForViewer.authorId &&
                    profileDetail.focusedPostId == storyForViewer.postId
                PublicStoryViewer(
                    story = storyForViewer,
                    post = if (storyForViewer.isPostStory && hasActiveShare && detailMatchesStory) {
                        profileDetail.posts.firstOrNull {
                            it.id == storyForViewer.postId && it.authorId == storyForViewer.authorId
                        }
                    } else null,
                    position = if (selectedStoryIndex >= 0) selectedStoryIndex + 1 else 1,
                    total = if (hasActiveShare) visibleStoryShares.size else 1,
                    detailStatus = when {
                        storyForViewer.isTextStory || storyForViewer.isMediaStory -> PublicProfileDetailStatus.READY
                        !hasActiveShare && publicStories.status == PublicStorySharesStatus.LOADING ->
                            PublicProfileDetailStatus.LOADING
                        !hasActiveShare -> PublicProfileDetailStatus.EMPTY
                        !detailMatchesStory -> PublicProfileDetailStatus.LOADING
                        else -> profileDetail.status
                    },
                    message = profileDetail.message.takeIf { detailMatchesStory },
                    onClose = closeSelectedStory,
                    onPrevious = { if (hasActiveShare) moveSelectedStory(-1) },
                    onNext = { if (hasActiveShare) moveSelectedStory(1) },
                    onOpenPost = { if (hasActiveShare) selectedStory = null },
                    onMessageAuthor = if (directMessagesViewModel != null &&
                        accountBlocks.status == PublicAccountBlocksStatus.READY &&
                        storyForViewer.authorId != activeUid &&
                        storyForViewer.authorId !in accountBlocks.blockedUserIds
                    ) {
                        {
                            directMessagesViewModel.openConversation(storyForViewer.authorId)
                            onOpenMessages()
                        }
                    } else null,
                    onRetry = viewModel::retryPublicProfileDetail
                )
            }
        } else if (selectedProfileUserId != null) {
            when (profileDetail.status) {
                PublicProfileDetailStatus.CLOSED,
                PublicProfileDetailStatus.LOADING -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                PublicProfileDetailStatus.READY,
                PublicProfileDetailStatus.EMPTY,
                PublicProfileDetailStatus.ERROR -> LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item("public_profile_detail_header") {
                        PublicProfileDetailHeader(
                            profile = profileDetail.profile,
                            fallbackPost = profileDetail.posts.firstOrNull(),
                            isOwnProfile = profileDetail.profile?.userId == activeUid ||
                                (profileDetail.profile == null && selectedProfileUserId == activeUid),
                            isFollowing = profileDetail.profile?.userId?.let { it in followingIds } == true,
                            isBusy = profileDetail.profile?.userId?.let { it in search.busyUserIds } == true,
                            isMuted = selectedProfileUserId?.let { it in feedPreferences.mutedAuthorIds } == true,
                            isMuteBusy = selectedProfileUserId?.let { it in feedPreferences.busyAuthorIds } == true,
                            isMuteEnabled = feedPreferences.status == PublicFeedPreferencesStatus.READY,
                            isBlocked = selectedProfileUserId?.let { it in accountBlocks.blockedUserIds } == true,
                            isBlockBusy = selectedProfileUserId?.let { it in accountBlocks.busyUserIds } == true,
                            isBlockEnabled = accountBlocks.status == PublicAccountBlocksStatus.READY,
                            notice = profileDetail.notice,
                            actionMessage = profileDetail.actionMessage,
                            isFocusedPostOnly = profileDetail.profile == null && profileDetail.focusedPostId != null,
                            onFollowChanged = viewModel::setFollowing,
                            onMuteChanged = { targetId, name, shouldMute ->
                                viewModel.setPublicAuthorMuted(targetId, name, shouldMute)
                            },
                            onBlockChanged = { targetId, name, avatar, shouldBlock ->
                                viewModel.setPublicAccountBlocked(targetId, name, avatar, shouldBlock)
                            },
                            onMessage = if (directMessagesViewModel != null &&
                                accountBlocks.status == PublicAccountBlocksStatus.READY
                            ) {
                                profileDetail.profile
                                    ?.takeIf { it.userId !in accountBlocks.blockedUserIds }
                                    ?.let { profile ->
                                        {
                                            directMessagesViewModel.openConversation(profile.userId)
                                            onOpenMessages()
                                        }
                                    }
                            } else null,
                            onReportAccount = profileDetail.profile
                                ?.takeIf { it.userId != activeUid }
                                ?.let { accountProfile ->
                                    { viewModel.openPublicAccountReport(PublicAccountReportTarget(accountProfile.userId)) }
                                }
                        )
                    }
                    if (profileDetail.status == PublicProfileDetailStatus.ERROR) {
                        item("public_profile_detail_error") {
                            RetrySocialMessage(
                                profileDetail.message ?: "No se pudo cargar este perfil público.",
                                viewModel::retryPublicProfileDetail
                            )
                        }
                    }
                    if (profileDetail.status == PublicProfileDetailStatus.EMPTY) {
                        item("public_profile_detail_empty") {
                            SocialInfoCard("No hay publicaciones públicas recientes que mostrar.")
                        }
                    }
                    items(profileDetail.posts, key = { it.id }) { post ->
                        PublicPostCard(
                            post = post,
                            isOwnPost = post.authorId == activeUid,
                            isDeleting = post.id in feed.deletingPostIds,
                            likeState = postLikeStates[post.id],
                            saveState = postSaveStates[post.id],
                            onLoadSave = { viewModel.loadPublicPostSaved(post.id) },
                            onToggleSave = { viewModel.togglePublicPostSaved(post.id) },
                            commentsState = postCommentStates[post.id],
                            currentUid = activeUid,
                            canComment = activeUid?.let { ownProfile?.belongsTo(it) } == true,
                            accountKey = activeUid,
                            onLoadLike = { viewModel.loadPublicPostLike(post.id) },
                            onToggleLike = { viewModel.togglePublicPostLike(post.id) },
                            onDelete = { viewModel.deletePublicPost(post.id) },
                            onEdit = { viewModel.beginEditPublicPost(post) },
                            onReportPost = {
                                viewModel.openPublicContentReport(PublicContentReportTarget.post(post.id))
                            },
                            commentActions = publicPostCommentActions(viewModel, post.id),
                            onShare = if (canSharePublicPosts) ({ requestPostShare(post) }) else null,
                            currentStoryPostId = ownStoryPostId,
                            isStorySharing = publicStories.isSharing,
                            onShareAsStory = if (post.authorId == activeUid &&
                                publicStories.status == PublicStorySharesStatus.READY
                            ) ({ viewModel.sharePublicPostAsStory(post.id) }) else null,
                            onOpenProfile = {
                                selectedProfilePostId = null
                                selectedProfileUserId = it
                            }
                        )
                    }
                }
            }
        } else if (followingManagerOpen) {
            FollowingAccountsManager(
                following = following,
                searchMessage = search.message,
                searchBusyUserIds = search.busyUserIds,
                feedPreferences = feedPreferences,
                accountBlocks = accountBlocks,
                onOpenProfile = {
                    selectedProfilePostId = null
                    selectedProfileUserId = it
                },
                onUnfollow = viewModel::unfollowPublicAccount,
                onRetry = viewModel::retryPublicSocial
            )
        } else if (mode == PublicSocialMode.ACTIVITY) {
            PublicSocialActivityList(
                state = activity,
                onRetry = viewModel::retryPublicSocialActivity,
                onLoadMore = viewModel::loadMorePublicSocialActivity,
                onMarkLoadedRead = viewModel::markLoadedPublicSocialActivityRead,
                onOpen = { item ->
                    viewModel.markPublicSocialActivityRead(item.id)
                    if (item.type == PublicSocialActivityType.FOLLOW) {
                        pendingCommentsOpen = null
                        selectedProfilePostId = null
                        selectedProfileUserId = item.actorId.takeIf {
                            item.actorName != PublicSocialActivity.PRIVATE_ACTOR_NAME
                        }
                    } else {
                        pendingCommentsOpen = if (shouldAutoOpenPublicPostComments(item) && activeUid != null) {
                            PendingPublicSocialCommentsOpen(
                                sessionUserId = activeUid,
                                postAuthorId = item.postAuthorId,
                                postId = item.postId
                            )
                        } else {
                            null
                        }
                        selectedProfilePostId = item.postId
                        selectedProfileUserId = item.postAuthorId
                    }
                }
            )
        } else if (mode == PublicSocialMode.SAVED) {
            SavedPostsList(
                state = savedPosts,
                postLikeStates = postLikeStates,
                postSaveStates = postSaveStates,
                currentUid = activeUid,
                deletingPostIds = feed.deletingPostIds,
                postActionMessage = feed.actionMessage,
                onLoadLike = viewModel::loadPublicPostLike,
                onToggleLike = viewModel::togglePublicPostLike,
                onRetry = viewModel::retrySavedPublicPosts,
                onLoadMore = viewModel::loadMoreSavedPublicPosts,
                onRemove = viewModel::removeSavedPublicPost,
                onLoadSave = viewModel::loadPublicPostSaved,
                onToggleSave = viewModel::togglePublicPostSaved,
                onDelete = viewModel::deletePublicPost,
                onReportPost = { postId ->
                    viewModel.openPublicContentReport(PublicContentReportTarget.post(postId))
                },
                postCommentStates = postCommentStates,
                canComment = activeUid?.let { ownProfile?.belongsTo(it) } == true,
                commentActionsForPost = { postId -> publicPostCommentActions(viewModel, postId) },
                onEdit = { viewModel.beginEditPublicPost(it) },
                onSharePost = if (canSharePublicPosts) requestPostShare else null,
                currentStoryPostId = ownStoryPostId,
                isStorySharing = publicStories.isSharing,
                onShareAsStory = if (publicStories.status == PublicStorySharesStatus.READY) {
                    { post -> if (post.authorId == activeUid) viewModel.sharePublicPostAsStory(post.id) }
                } else null,
                onOpenProfile = {
                    selectedProfilePostId = null
                    selectedProfileUserId = it
                }
            )
        } else if (mode == PublicSocialMode.DISCOVER) {
            DiscoverProfiles(
                query = search.query,
                profiles = search.profiles,
                followingIds = followingIds,
                busyUserIds = search.busyUserIds,
                isSearching = search.isSearching,
                message = search.message,
                onQueryChanged = viewModel::searchPublicProfiles,
                onFollowChanged = viewModel::setFollowing,
                onOpenProfile = {
                    selectedProfilePostId = null
                    selectedProfileUserId = it
                }
            )
        } else {
            if (mode == PublicSocialMode.FOLLOWING) {
                val followingSafetyReady = feedPreferences.status == PublicFeedPreferencesStatus.READY &&
                    accountBlocks.status == PublicAccountBlocksStatus.READY
                val followingManagerLabel = when {
                    followingSafetyReady -> "Gestionar cuentas seguidas (${following.count { it.followedId !in accountBlocks.blockedUserIds }})"
                    feedPreferences.status == PublicFeedPreferencesStatus.LOADING ||
                        accountBlocks.status == PublicAccountBlocksStatus.LOADING -> "Gestionar cuentas seguidas (cargando…)"
                    feedPreferences.status == PublicFeedPreferencesStatus.ERROR ||
                        accountBlocks.status == PublicAccountBlocksStatus.ERROR -> "Gestionar cuentas seguidas (revisar)"
                    else -> "Gestionar cuentas seguidas"
                }
                OutlinedButton(
                    onClick = { followingManagerOpen = true },
                    modifier = Modifier.fillMaxWidth().testTag("public_following_manage")
                ) {
                    Text(followingManagerLabel)
                }
            }
            if (ownProfile == null) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Activa tu perfil público para publicar", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Puedes seguir perfiles aunque mantengas el tuyo privado. Actívalo desde Inicio cuando quieras compartir publicaciones públicas.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        profileMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            } else {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { if (it.length <= PublicPost.MAX_TEXT_LENGTH) draft = it },
                    modifier = Modifier.fillMaxWidth().testTag("public_post_composer"),
                    minLines = 2,
                    maxLines = 5,
                    label = {
                        Text(if (selectedImageUri == null && selectedVideoUri == null) "Comparte una idea" else "Añade un texto (opcional)")
                    },
                    supportingText = {
                        Text("Las publicaciones son públicas para cuentas de Adora. Puedes añadir una foto de hasta 8 MB o un vídeo MP4 de hasta 60 s y 50 MB.")
                    },
                    enabled = !feed.isPublishing
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = { imagePicker.launch("image/*") },
                        enabled = !feed.isPublishing,
                        modifier = Modifier.weight(1f).testTag("public_post_add_image")
                    ) {
                        Text(if (selectedImageUri == null) "Añadir foto" else "Cambiar foto")
                    }
                    OutlinedButton(
                        onClick = { videoPicker.launch("video/mp4") },
                        enabled = !feed.isPublishing,
                        modifier = Modifier.weight(1f).testTag("public_post_add_video")
                    ) {
                        Text(if (selectedVideoUri == null) "Añadir vídeo" else "Cambiar vídeo")
                    }
                }
                if (selectedImageUri != null || selectedVideoUri != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        if (selectedImageUri != null) {
                            TextButton(
                                onClick = { selectedImageUri = null },
                                enabled = !feed.isPublishing,
                                modifier = Modifier.testTag("public_post_remove_image")
                            ) { Text("Quitar foto") }
                        }
                        if (selectedVideoUri != null) {
                            TextButton(
                                onClick = { selectedVideoUri = null },
                                enabled = !feed.isPublishing,
                                modifier = Modifier.testTag("public_post_remove_video")
                            ) { Text("Quitar vídeo") }
                        }
                    }
                }
                selectedImageUri?.let { imageUri ->
                    AsyncImage(
                        model = imageUri,
                        contentDescription = "Vista previa de la foto de la publicación",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .testTag("public_post_image_preview")
                    )
                }
                selectedVideoUri?.let {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 100.dp, max = 180.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .testTag("public_post_video_preview"),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("Vídeo MP4 seleccionado", fontWeight = FontWeight.SemiBold)
                            Text("Máximo 60 s · 50 MB", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${draft.length}/${PublicPost.MAX_TEXT_LENGTH}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    Button(
                        onClick = {
                            viewModel.publishPublicPost(
                                draft,
                                selectedImageUri,
                                context.contentResolver,
                                videoUri = selectedVideoUri
                            )
                        },
                        enabled = (draft.isNotBlank() || selectedImageUri != null || selectedVideoUri != null) && !feed.isPublishing,
                        modifier = Modifier.testTag("public_post_publish")
                    ) {
                        if (feed.isPublishing) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        else Text("Publicar")
                    }
                }
            }

            if (mode == PublicSocialMode.FOLLOWING) {
                MutedPublicAccountsSection(
                    following = following,
                    state = feedPreferences,
                    onUnmute = { targetId, name -> viewModel.setPublicAuthorMuted(targetId, name, false) }
                )
                BlockedPublicAccountsSection(
                    state = accountBlocks,
                    onUnblock = { block ->
                        viewModel.setPublicAccountBlocked(
                            block.blockedUserId,
                            block.blockedUsername.ifBlank { "Usuario" },
                            block.blockedAvatarUrl,
                            false
                        )
                    },
                    onRetry = viewModel::retryPublicSocial
                )
            }
            feed.actionMessage?.let { SocialInfoCard(it) }
            if (mode == PublicSocialMode.FOLLOWING) {
                NewerPublicFollowingPostsButton(
                    hasNewerPosts = feed.hasNewerPosts,
                    onRefresh = viewModel::refreshPublicFollowingFeed
                )
            }
            when (feed.status) {
                PublicFeedStatus.SIGNED_OUT -> SocialInfoCard("Inicia sesión para cargar el feed público.")
                PublicFeedStatus.LOADING -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                PublicFeedStatus.ERROR -> RetrySocialMessage(
                    message = feed.message ?: "No se pudo cargar el feed.",
                    onRetry = viewModel::retryPublicSocial
                )
                PublicFeedStatus.EMPTY -> SocialInfoCard("Aún no hay publicaciones públicas tuyas ni de las cuentas que sigues.")
                PublicFeedStatus.READY -> {
                    feed.message?.let { SocialInfoCard(it) }
                    Text(
                        "Se cargan hasta 60 publicaciones recientes de tus cuentas seguidas; no es un historial completo. Muestra 20 más cuando quieras.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(feed.posts, key = { it.id }) { post ->
                            PublicPostCard(
                                post = post,
                                isOwnPost = post.authorId == activeUid,
                                isDeleting = post.id in feed.deletingPostIds,
                                likeState = postLikeStates[post.id],
                                saveState = postSaveStates[post.id],
                                onLoadSave = { viewModel.loadPublicPostSaved(post.id) },
                                onToggleSave = { viewModel.togglePublicPostSaved(post.id) },
                                commentsState = postCommentStates[post.id],
                                currentUid = activeUid,
                                canComment = activeUid?.let { ownProfile?.belongsTo(it) } == true,
                                accountKey = activeUid,
                                onLoadLike = { viewModel.loadPublicPostLike(post.id) },
                                onToggleLike = { viewModel.togglePublicPostLike(post.id) },
                                onDelete = { viewModel.deletePublicPost(post.id) },
                                onEdit = { viewModel.beginEditPublicPost(post) },
                                onReportPost = {
                                    viewModel.openPublicContentReport(PublicContentReportTarget.post(post.id))
                                },
                                commentActions = publicPostCommentActions(viewModel, post.id),
                                onShare = if (canSharePublicPosts) ({ requestPostShare(post) }) else null,
                                currentStoryPostId = ownStoryPostId,
                                isStorySharing = publicStories.isSharing,
                                onShareAsStory = if (post.authorId == activeUid &&
                                    publicStories.status == PublicStorySharesStatus.READY
                                ) ({ viewModel.sharePublicPostAsStory(post.id) }) else null,
                                onOpenProfile = {
                                    selectedProfilePostId = null
                                    selectedProfileUserId = it
                                }
                            )
                        }
                        if (feed.hasMore) {
                            item("public_following_load_more") {
                                LoadMorePublicFollowingPostsButton(
                                    hasMore = true,
                                    onLoadMore = viewModel::loadMorePublicFollowingPosts
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    PublicContentReportDialog(
        state = contentReport,
        onReasonSelected = viewModel::selectPublicContentReportReason,
        onDismiss = viewModel::dismissPublicContentReport,
        onSubmit = viewModel::submitPublicContentReport
    )
    PublicAccountReportDialog(
        state = accountReport,
        onReasonSelected = viewModel::selectPublicAccountReportReason,
        onDismiss = viewModel::dismissPublicAccountReport,
        onSubmit = viewModel::submitPublicAccountReport
    )
    PublicPostEditDialog(
        state = postEdit,
        onDraftChanged = viewModel::updatePublicPostEditDraft,
        onDismiss = viewModel::cancelPublicPostEdit,
        onSave = viewModel::savePublicPostEdit
    )
    PublicPostShareDialog(
        post = selectedSharePost,
        state = directMessagesState,
        blockStatus = accountBlocks.status,
        blockedUserIds = accountBlocks.blockedUserIds,
        currentUserId = activeUid,
        selectedConversationId = selectedShareConversationId,
        onSelectConversation = { conversationId ->
            if (selectedShareConversationId != conversationId) directMessagesViewModel?.resetShareStatus()
            selectedShareConversationId = conversationId
        },
        onShareConversation = { conversationId ->
            selectedShareConversationId = conversationId
            selectedSharePost?.let { post -> directMessagesViewModel?.sharePublicPost(conversationId, post.id) }
        },
        onRetryInbox = { directMessagesViewModel?.retryInbox() },
        onDismiss = {
            selectedSharePost = null
            selectedShareConversationId = null
            directMessagesViewModel?.resetShareStatus()
        }
    )
}

@Composable
internal fun ColumnScope.PublicSocialActivityList(
    state: PublicSocialActivityState,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onMarkLoadedRead: () -> Unit = {},
    onOpen: (PublicSocialActivity) -> Unit
) {
    when (state.status) {
        PublicSocialActivityStatus.SIGNED_OUT -> SocialInfoCard("Inicia sesión para ver tu actividad privada.")
        PublicSocialActivityStatus.LOADING -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
        PublicSocialActivityStatus.ERROR -> RetrySocialMessage(
            state.message ?: "No se pudo cargar la actividad.",
            onRetry
        )
        PublicSocialActivityStatus.READY -> {
            if (state.unreadCount > 0) {
                OutlinedButton(
                    onClick = onMarkLoadedRead,
                    enabled = !state.isMarkingLoadedRead && state.busyIds.isEmpty(),
                    modifier = Modifier.fillMaxWidth().testTag("public_activity_mark_loaded_read")
                ) {
                    if (state.isMarkingLoadedRead) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(8.dp))
                    }
                    Text(
                        if (state.isMarkingLoadedRead) "Marcando actividad cargada…"
                        else "Marcar actividad cargada como leída (${state.unreadCount})"
                    )
                }
            }
            state.message?.let { SocialInfoCard(it) }
            if (state.items.isEmpty() && !state.hasMore) {
                SocialInfoCard("Todavía no tienes actividad. Los comentarios, las respuestas, los nuevos seguidores y los Me gusta aparecerán aquí.")
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f).testTag("public_activity_list"),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(state.items, key = { it.id }) { item ->
                        val isUnread = state.isUnread(item)
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpen(item) }
                                .testTag("public_activity_item_${item.id}"),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isUnread) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surface
                                }
                            )
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Surface(
                                    modifier = Modifier.size(38.dp),
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.primaryContainer
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(item.actorName.take(1).uppercase(), fontWeight = FontWeight.Bold)
                                    }
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        when (item.type) {
                                            PublicSocialActivityType.COMMENT -> "@${item.actorName} comentó tu publicación"
                                            PublicSocialActivityType.REPLY -> "@${item.actorName} respondió a un comentario tuyo"
                                            PublicSocialActivityType.FOLLOW -> if (
                                                item.actorName == PublicSocialActivity.PRIVATE_ACTOR_NAME
                                            ) {
                                                "Alguien ha empezado a seguirte"
                                            } else {
                                                "@${item.actorName} ha empezado a seguirte"
                                            }
                                            PublicSocialActivityType.LIKE -> if (
                                                item.actorName == PublicSocialActivity.PRIVATE_ACTOR_NAME
                                            ) {
                                                "A alguien le gusta tu publicación"
                                            } else {
                                                "@${item.actorName} ha indicado que le gusta tu publicación"
                                            }
                                        },
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        when {
                                            item.id in state.busyIds -> "Marcando como leído…"
                                            item.type == PublicSocialActivityType.FOLLOW &&
                                                item.actorName == PublicSocialActivity.PRIVATE_ACTOR_NAME -> "Identidad privada"
                                            item.type == PublicSocialActivityType.FOLLOW -> "Toca para ver el perfil"
                                            else -> "Toca para abrir la publicación"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (isUnread) {
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = MaterialTheme.colorScheme.primary
                                    ) {
                                        Text(
                                            "Nuevo",
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimary
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (state.hasMore) {
                        item("public_activity_load_more") {
                            OutlinedButton(
                                onClick = onLoadMore,
                                enabled = !state.isLoadingMore,
                                modifier = Modifier.fillMaxWidth().testTag("public_activity_load_more")
                            ) {
                                if (state.isLoadingMore) {
                                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.size(8.dp))
                                }
                                Text(if (state.isLoadingMore) "Cargando actividad…" else "Cargar más actividad")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.DiscoverProfiles(
    query: String,
    profiles: List<PublicProfile>,
    followingIds: Set<String>,
    busyUserIds: Set<String>,
    isSearching: Boolean,
    message: String?,
    onQueryChanged: (String) -> Unit,
    onFollowChanged: (PublicProfile, Boolean) -> Unit,
    onOpenProfile: (String) -> Unit
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChanged,
        modifier = Modifier.fillMaxWidth().testTag("public_profile_search"),
        singleLine = true,
        label = { Text("Buscar nombre exacto") },
        placeholder = { Text("Ej. @alex") },
        supportingText = { Text("Escribe el nombre completo del perfil público.") },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search)
    )
    if (isSearching) {
        CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
    }
    message?.let { SocialInfoCard(it) }
    if (profiles.isNotEmpty()) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(profiles, key = { it.userId }) { profile ->
                PublicProfileCard(
                    profile = profile,
                    isFollowing = profile.userId in followingIds,
                    isBusy = profile.userId in busyUserIds,
                    onFollowChanged = { onFollowChanged(profile, profile.userId !in followingIds) },
                    onOpenProfile = { onOpenProfile(profile.userId) }
                )
            }
        }
    } else if (!isSearching && message == null) {
        SocialInfoCard("Escribe el nombre exacto de una cuenta que haya activado la visibilidad pública.")
    }
}

@Composable
internal fun PublicProfileCard(
    profile: PublicProfile,
    isFollowing: Boolean,
    isBusy: Boolean,
    onFollowChanged: () -> Unit,
    onOpenProfile: (() -> Unit)? = null
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PublicAvatar(
                profile.username,
                profile.avatarUrl,
                modifier = Modifier.clickable(enabled = onOpenProfile != null) { onOpenProfile?.invoke() }
            )
            Column(
                Modifier
                    .weight(1f)
                    .clickable(enabled = onOpenProfile != null) { onOpenProfile?.invoke() }
                    .testTag("public_profile_open_${profile.userId}")
                    .semantics { contentDescription = "Abrir perfil de @${profile.username}" },
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text("@${profile.username}", fontWeight = FontWeight.SemiBold)
                if (profile.bio.isNotBlank()) Text(profile.bio, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(
                onClick = onFollowChanged,
                enabled = !isBusy,
                modifier = Modifier.semantics {
                    contentDescription = if (isFollowing) "Dejar de seguir a @${profile.username}" else "Seguir a @${profile.username}"
                }
            ) {
                if (isBusy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                else Text(if (isFollowing) "Siguiendo" else "Seguir")
            }
        }
    }
}

@Composable
internal fun ColumnScope.FollowingAccountsManager(
    following: List<FollowingEntry>,
    searchMessage: String?,
    searchBusyUserIds: Set<String>,
    feedPreferences: PublicFeedPreferencesState,
    accountBlocks: PublicAccountBlocksState,
    onOpenProfile: (String) -> Unit,
    onUnfollow: (FollowingEntry) -> Unit,
    onRetry: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().weight(1f),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            "Esta lista es privada y solo muestra las cuentas que sigues tú. Los nombres son una captura guardada al seguirlas y pueden estar desactualizados.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("public_following_private_scope")
        )
        searchMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("public_following_feedback")) }

        val safetyReady = feedPreferences.status == PublicFeedPreferencesStatus.READY &&
            accountBlocks.status == PublicAccountBlocksStatus.READY
        val hasError = feedPreferences.status == PublicFeedPreferencesStatus.ERROR ||
            accountBlocks.status == PublicAccountBlocksStatus.ERROR
        val isLoading = feedPreferences.status == PublicFeedPreferencesStatus.LOADING ||
            accountBlocks.status == PublicAccountBlocksStatus.LOADING

        when {
            isLoading -> CircularProgressIndicator(
                Modifier.align(Alignment.CenterHorizontally).testTag("public_following_loading")
            )
            hasError -> {
                Text(
                    feedPreferences.message ?: accountBlocks.message ?: "No se pudo cargar tu lista privada de cuentas seguidas.",
                    modifier = Modifier.testTag("public_following_error")
                )
                TextButton(onClick = onRetry, modifier = Modifier.testTag("public_following_retry")) {
                    Text("Reintentar")
                }
            }
            safetyReady -> {
                val visibleEntries = following.filter { it.followedId !in accountBlocks.blockedUserIds }
                if (visibleEntries.isEmpty()) {
                    Text("No sigues ninguna cuenta disponible en esta lista.", modifier = Modifier.testTag("public_following_empty"))
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(visibleEntries, key = { it.followedId }) { entry ->
                            val name = entry.followedUsername.trim().ifBlank { "Cuenta sin nombre" }
                            val isBusy = entry.followedId in searchBusyUserIds
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                modifier = Modifier.testTag("public_following_account_${entry.followedId}")
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        // Do not load the cached avatar URL: it is only a stale follow-time snapshot.
                                        PublicAvatar(name, "", modifier = Modifier.size(40.dp))
                                        Column(
                                            Modifier.weight(1f).clickable { onOpenProfile(entry.followedId) },
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text("@$name", fontWeight = FontWeight.SemiBold)
                                            Text("Nombre guardado al seguir · puede estar desactualizado", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = { onUnfollow(entry) },
                                        enabled = !isBusy,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("public_following_unfollow_${entry.followedId}")
                                            .semantics { contentDescription = "Dejar de seguir a @$name" }
                                    ) {
                                        if (isBusy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                        else Text("Dejar de seguir")
                                    }
                                }
                            }
                        }
                    }
                }
            }
            else -> Text("Inicia sesión para gestionar esta lista privada.", modifier = Modifier.testTag("public_following_signed_out"))
        }
    }
}

@Composable
internal fun MutedPublicAccountsSection(
    following: List<FollowingEntry>,
    state: PublicFeedPreferencesState,
    onUnmute: (String, String) -> Unit
) {
    var showManager by remember { mutableStateOf(false) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TextButton(
                onClick = { showManager = true },
                enabled = state.status == PublicFeedPreferencesStatus.READY,
                modifier = Modifier.testTag("public_muted_accounts_manage")
            ) {
                Text("Cuentas silenciadas (${state.mutedAuthorIds.size})")
            }
            Text(
                "El silencio solo afecta al feed Siguiendo. No bloquea cuentas ni cambia la privacidad de sus publicaciones.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
    if (showManager) {
        AlertDialog(
            onDismissRequest = { showManager = false },
            title = { Text("Cuentas silenciadas") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Solo se ocultan del feed Siguiendo. Puedes quitar el silencio aunque ya no sigas la cuenta.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    when (state.status) {
                        PublicFeedPreferencesStatus.SIGNED_OUT -> Text("Inicia sesión para gestionar esta lista.")
                        PublicFeedPreferencesStatus.LOADING -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                        PublicFeedPreferencesStatus.ERROR -> Text(state.message ?: "No se pudo cargar la lista privada.")
                        PublicFeedPreferencesStatus.READY -> {
                            if (state.mutedAuthorIds.isEmpty()) {
                                Text("No has silenciado ninguna cuenta.")
                            } else {
                                LazyColumn(
                                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    items(state.mutedAuthorIds.sorted(), key = { it }) { authorId ->
                                        val entry = following.firstOrNull { it.followedId == authorId }
                                        val name = entry?.followedUsername?.takeIf { it.isNotBlank() }
                                            ?: "Cuenta no seguida"
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            PublicAvatar(name, entry?.followedAvatarUrl.orEmpty(), modifier = Modifier.size(36.dp))
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Text(if (entry == null) name else "@$name", fontWeight = FontWeight.SemiBold)
                                                if (entry == null) {
                                                    Text("ID: $authorId", style = MaterialTheme.typography.labelSmall)
                                                }
                                            }
                                            OutlinedButton(
                                                onClick = { onUnmute(authorId, name) },
                                                enabled = authorId !in state.busyAuthorIds,
                                                modifier = Modifier.testTag("public_muted_author_$authorId")
                                            ) {
                                                if (authorId in state.busyAuthorIds) {
                                                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                                } else Text("Quitar silencio")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showManager = false }) { Text("Cerrar") }
            }
        )
    }
}

@Composable
internal fun BlockedPublicAccountsSection(
    state: PublicAccountBlocksState,
    onUnblock: (PublicAccountBlock) -> Unit,
    onRetry: () -> Unit
) {
    var showManager by remember { mutableStateOf(false) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TextButton(
                onClick = { showManager = true },
                enabled = state.status != PublicAccountBlocksStatus.SIGNED_OUT &&
                    state.status != PublicAccountBlocksStatus.LOADING,
                modifier = Modifier.testTag("public_blocked_accounts_manage")
            ) {
                Text("Cuentas bloqueadas (${state.blocks.size})")
            }
            Text(
                "La lista es privada. Bloquear oculta perfiles y publicaciones en ambas direcciones y elimina los seguimientos; desbloquear no los restaura.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    if (showManager) {
        AlertDialog(
            onDismissRequest = { showManager = false },
            title = { Text("Cuentas bloqueadas") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Solo tú puedes ver esta lista. Puedes desbloquear una cuenta cuando quieras.", style = MaterialTheme.typography.bodySmall)
                    when (state.status) {
                        PublicAccountBlocksStatus.SIGNED_OUT -> Text("Inicia sesión para gestionar esta lista.")
                        PublicAccountBlocksStatus.LOADING -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                        PublicAccountBlocksStatus.ERROR -> {
                            Text(state.message ?: "No se pudo cargar la lista privada.")
                            val recoverableBlocks = state.blocks.filter {
                                it.blockedUserId in state.blockedUserIds
                            }
                            if (recoverableBlocks.isNotEmpty()) {
                                Text(
                                    "Puedes quitar registros usando solo el ID de su ruta; los datos guardados no se mostrarán.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                LazyColumn(
                                    modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    items(recoverableBlocks, key = { it.blockedUserId }) { block ->
                                        val name = block.safeDisplayName
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            PublicAvatar(name, block.blockedAvatarUrl, modifier = Modifier.size(36.dp))
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Text(if (block.isMalformed) name else "@$name", fontWeight = FontWeight.SemiBold)
                                                Text("ID: ${block.blockedUserId}", style = MaterialTheme.typography.labelSmall)
                                            }
                                            OutlinedButton(
                                                onClick = { onUnblock(block) },
                                                enabled = block.blockedUserId !in state.busyUserIds,
                                                modifier = Modifier.testTag("public_blocked_author_${block.blockedUserId}")
                                            ) {
                                                if (block.blockedUserId in state.busyUserIds) {
                                                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                                } else Text("Desbloquear")
                                            }
                                        }
                                    }
                                }
                            }
                            TextButton(onClick = onRetry, modifier = Modifier.testTag("public_blocked_accounts_retry")) {
                                Text("Reintentar")
                            }
                        }
                        PublicAccountBlocksStatus.READY -> {
                            if (state.blocks.isEmpty()) {
                                Text("No has bloqueado ninguna cuenta.")
                            } else {
                                LazyColumn(
                                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    items(state.blocks.sortedBy { it.blockedUserId }, key = { it.blockedUserId }) { block ->
                                        val name = block.safeDisplayName
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            PublicAvatar(name, block.blockedAvatarUrl, modifier = Modifier.size(36.dp))
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Text(if (block.isMalformed) name else "@$name", fontWeight = FontWeight.SemiBold)
                                                Text("ID: ${block.blockedUserId}", style = MaterialTheme.typography.labelSmall)
                                            }
                                            OutlinedButton(
                                                onClick = { onUnblock(block) },
                                                enabled = block.blockedUserId !in state.busyUserIds,
                                                modifier = Modifier.testTag("public_blocked_author_${block.blockedUserId}")
                                            ) {
                                                if (block.blockedUserId in state.busyUserIds) {
                                                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                                } else Text("Desbloquear")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showManager = false }) { Text("Cerrar") }
            }
        )
    }
}

@Composable
internal fun PublicProfileDetailHeader(
    profile: PublicProfile?,
    fallbackPost: PublicPost?,
    isOwnProfile: Boolean,
    isFollowing: Boolean,
    isBusy: Boolean,
    isMuted: Boolean,
    isMuteBusy: Boolean,
    isMuteEnabled: Boolean,
    notice: String?,
    actionMessage: String?,
    isFocusedPostOnly: Boolean = false,
    onFollowChanged: (PublicProfile, Boolean) -> Unit,
    onMuteChanged: (String, String, Boolean) -> Unit,
    isBlocked: Boolean = false,
    isBlockBusy: Boolean = false,
    isBlockEnabled: Boolean = false,
    onBlockChanged: (String, String, String, Boolean) -> Unit = { _, _, _, _ -> },
    onMessage: (() -> Unit)? = null,
    onReportAccount: (() -> Unit)? = null
) {
    val name = profile?.username ?: fallbackPost?.authorName ?: "Perfil público"
    val avatarUrl = profile?.avatarUrl ?: fallbackPost?.authorAvatarUrl.orEmpty()
    var showBlockConfirmation by remember(profile?.userId) { mutableStateOf(false) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PublicAvatar(name, avatarUrl)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("@$name", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    profile?.bio?.takeIf { it.isNotBlank() }?.let { bio ->
                        Text(bio, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (profile != null && !isOwnProfile) {
                onMessage?.let { openMessages ->
                    OutlinedButton(
                        onClick = openMessages,
                        modifier = Modifier.fillMaxWidth().testTag("public_profile_detail_message")
                    ) {
                        Text("Mensaje privado")
                    }
                }
                Button(
                    onClick = { onFollowChanged(profile, !isFollowing) },
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth().testTag("public_profile_detail_follow").semantics {
                        contentDescription = if (isFollowing) "Dejar de seguir a @$name" else "Seguir a @$name"
                    }
                ) {
                    if (isBusy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    else Text(if (isFollowing) "Siguiendo" else "Seguir")
                }
                if (isFollowing || isMuted) {
                    OutlinedButton(
                        onClick = { onMuteChanged(profile.userId, name, !isMuted) },
                        enabled = !isMuteBusy && isMuteEnabled,
                        modifier = Modifier.fillMaxWidth().testTag("public_profile_detail_mute").semantics {
                            contentDescription = if (isMuted) "Quitar silencio a @$name en el feed Siguiendo" else "Silenciar a @$name solo en el feed Siguiendo"
                        }
                    ) {
                        if (isMuteBusy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        else Text(if (isMuted) "Quitar silencio" else "Silenciar en Siguiendo")
                    }
                    Text(
                        "Esto solo oculta sus publicaciones del feed Siguiendo. No bloquea la cuenta ni cambia quién puede ver las publicaciones.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(
                    onClick = {
                        if (isBlocked) onBlockChanged(profile.userId, name, avatarUrl, false)
                        else showBlockConfirmation = true
                    },
                    enabled = isBlockEnabled && !isBlockBusy,
                    modifier = Modifier.fillMaxWidth().testTag("public_profile_detail_block").semantics {
                        contentDescription = if (isBlocked) "Desbloquear a @$name" else "Bloquear a @$name"
                    }
                ) {
                    if (isBlockBusy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    else Text(if (isBlocked) "Desbloquear" else "Bloquear")
                }
                Text(
                    "El bloqueo es privado y oculta perfiles y publicaciones en ambas direcciones. Desbloquear no restaura los seguimientos.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                onReportAccount?.let { reportAccount ->
                    TextButton(
                        onClick = reportAccount,
                        modifier = Modifier.fillMaxWidth().testTag("public_profile_detail_report_account")
                    ) {
                        Text("Denunciar cuenta")
                    }
                }
            }
            Text(
                if (isFocusedPostOnly) "Publicación enlazada" else "Publicaciones recientes · se muestran hasta 60",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            actionMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
    if (showBlockConfirmation && profile != null && !isOwnProfile) {
        AlertDialog(
            onDismissRequest = { showBlockConfirmation = false },
            title = { Text("¿Bloquear a @$name?") },
            text = {
                Text(
                    "No podréis ver los perfiles ni las publicaciones públicas del otro. Se eliminarán los seguimientos mutuos si existen. La lista de bloqueos solo la ves tú; no se enviará un aviso. Si desbloqueas después, tendrás que volver a seguir la cuenta manualmente."
                )
            },
            dismissButton = {
                TextButton(
                    onClick = { showBlockConfirmation = false },
                    modifier = Modifier.testTag("public_profile_detail_block_cancel")
                ) { Text("Cancelar") }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showBlockConfirmation = false
                        onBlockChanged(profile.userId, name, avatarUrl, true)
                    },
                    enabled = isBlockEnabled && !isBlockBusy,
                    modifier = Modifier.testTag("public_profile_detail_block_confirm")
                ) { Text("Bloquear") }
            }
        )
    }
}

@Composable
internal fun PublicPostCard(
    post: PublicPost,
    isOwnPost: Boolean,
    isDeleting: Boolean,
    likeState: PublicPostLikeState?,
    saveState: PublicPostSaveState? = null,
    onLoadSave: () -> Unit = {},
    onToggleSave: () -> Unit = {},
    accountKey: String?,
    onLoadLike: () -> Unit,
    onToggleLike: () -> Unit,
    onDelete: () -> Unit,
    onEdit: () -> Unit = {},
    onReportPost: (() -> Unit)? = null,
    commentsState: PublicPostCommentsState? = null,
    currentUid: String? = null,
    canComment: Boolean = false,
    commentActions: PublicPostCommentActions? = null,
    onOpenProfile: ((String) -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    currentStoryPostId: String? = null,
    isStorySharing: Boolean = false,
    onShareAsStory: (() -> Unit)? = null,
    imageUrlLoader: suspend (String) -> String = { imagePath ->
        FirebaseStorage.getInstance().reference.child(imagePath).downloadUrl.await().toString()
    },
    videoUrlLoader: suspend (String) -> String = { videoPath ->
        FirebaseStorage.getInstance().reference.child(videoPath).downloadUrl.await().toString()
    }
) {
    // A feed refresh can clear like state while LazyColumn retains this keyed card.
    // Re-run only when state becomes absent, not on loading/ready/error transitions.
    LaunchedEffect(accountKey, post.id, likeState == null) {
        if (likeState == null) onLoadLike()
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PublicAvatar(
                    post.authorName,
                    post.authorAvatarUrl,
                    modifier = Modifier.clickable(enabled = onOpenProfile != null) { onOpenProfile?.invoke(post.authorId) }
                )
                Column(
                    Modifier
                        .weight(1f)
                        .clickable(enabled = onOpenProfile != null) { onOpenProfile?.invoke(post.authorId) }
                        .testTag("public_post_author_${post.id}")
                        .semantics { contentDescription = "Abrir perfil de @${post.authorName}" }
                ) {
                    Text("@${post.authorName}", fontWeight = FontWeight.SemiBold)
                    val date = post.createdAt?.toDate()?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(it) }
                    Text(date ?: "Ahora", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Surface(shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                    Text("Pública", modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                if (isOwnPost) {
                    Row {
                        IconButton(
                            onClick = onEdit,
                            enabled = !isDeleting,
                            modifier = Modifier.testTag("edit_public_post_${post.id}")
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = "Editar publicación pública")
                        }
                        IconButton(onClick = onDelete, enabled = !isDeleting) {
                            if (isDeleting) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            else Icon(Icons.Default.Delete, contentDescription = "Borrar publicación pública")
                        }
                    }
                }
            }
            if (post.text.isNotBlank()) Text(post.text, style = MaterialTheme.typography.bodyLarge)
            if (post.imagePath.isNotBlank()) {
                PublicPostImage(post.id, post.imagePath, imageUrlLoader)
            }
            if (post.videoPath.isNotBlank()) {
                PublicPostVideo(post.id, post.videoPath, post.videoDurationMillis, videoUrlLoader)
            }
            if (!isOwnPost && currentUid != null && onReportPost != null) {
                TextButton(
                    onClick = onReportPost,
                    modifier = Modifier.testTag("report_public_post_${post.id}")
                ) {
                    Text("Denunciar publicación")
                }
            }
            PublicPostLikeControl(
                state = likeState,
                onClick = onToggleLike,
                onRetry = onLoadLike
            )
            PublicPostSaveControl(
                state = saveState,
                onLoad = onLoadSave,
                onToggle = onToggleSave,
                postId = post.id
            )
            if (onShare != null) {
                OutlinedButton(
                    onClick = onShare,
                    enabled = !isDeleting,
                    modifier = Modifier.fillMaxWidth().testTag("share_public_post_${post.id}")
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text("Compartir")
                }
            }
            if (isOwnPost && onShareAsStory != null) {
                OutlinedButton(
                    onClick = onShareAsStory,
                    enabled = !isDeleting && !isStorySharing && currentStoryPostId != post.id,
                    modifier = Modifier.fillMaxWidth().testTag("share_public_story_${post.id}")
                ) {
                    Text(
                        when {
                            currentStoryPostId == post.id -> "Ya está en tu historia"
                            currentStoryPostId != null -> "Reemplazar mi historia"
                            else -> "Compartir en mi historia"
                        }
                    )
                }
            }
            if (commentActions != null) {
                TextButton(
                    onClick = { commentActions.toggle() },
                    enabled = !isDeleting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            contentDescription = if (commentsState == null) {
                                "Mostrar comentarios de la publicación"
                            } else "Cerrar comentarios de la publicación"
                        }
                        .testTag("public_post_comments_toggle_${post.id}")
                ) {
                    Text(if (commentsState == null) "Comentarios" else "Cerrar comentarios")
                }
            }
            if (commentsState != null && commentActions != null) {
                PublicPostCommentsPanel(
                    postId = post.id,
                    postAuthorId = post.authorId,
                    isPostAuthor = isOwnPost && currentUid != null && post.authorId == currentUid,
                    currentUid = currentUid,
                    canComment = canComment,
                    state = commentsState,
                    actions = commentActions
                )
            }
        }
    }
}

@Composable
internal fun PublicPostImage(
    postId: String,
    imagePath: String,
    imageUrlLoader: suspend (String) -> String
) {
    var imageUrl by remember(postId, imagePath) { mutableStateOf<String?>(null) }
    var failed by remember(postId, imagePath) { mutableStateOf(false) }
    LaunchedEffect(postId, imagePath) {
        val result = runCatching { imageUrlLoader(imagePath) }
        imageUrl = result.getOrNull()
        failed = result.isFailure
    }
    val imageModifier = Modifier
        .fillMaxWidth()
        .heightIn(max = 420.dp)
        .clip(RoundedCornerShape(12.dp))
        .testTag("public_post_image_$postId")
    if (imageUrl != null) {
        AsyncImage(
            model = imageUrl,
            contentDescription = "Foto pública de la publicación",
            contentScale = ContentScale.Fit,
            modifier = imageModifier
        )
    } else {
        Surface(
            modifier = imageModifier,
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Box(
                modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (failed) "No se pudo cargar la foto." else "Cargando foto…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
internal fun PublicPostVideo(
    postId: String,
    videoPath: String,
    durationMillis: Long,
    videoUrlLoader: suspend (String) -> String
) {
    var showPlayer by remember(postId, videoPath) { mutableStateOf(false) }
    var videoUrl by remember(postId, videoPath) { mutableStateOf<String?>(null) }
    var loading by remember(postId, videoPath) { mutableStateOf(false) }
    var loadFailed by remember(postId, videoPath) { mutableStateOf(false) }
    var playbackFailed by remember(postId, videoPath) { mutableStateOf(false) }
    var player by remember(postId, videoPath) { mutableStateOf<VideoView?>(null) }

    LaunchedEffect(showPlayer, postId, videoPath) {
        if (showPlayer) {
            loading = true
            loadFailed = false
            playbackFailed = false
            val result = runCatching { videoUrlLoader(videoPath) }
            videoUrl = result.getOrNull()
            loadFailed = result.isFailure
            loading = false
        } else {
            videoUrl = null
        }
    }
    DisposableEffect(showPlayer, postId, videoPath) {
        onDispose { player?.stopPlayback() }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 108.dp, max = 180.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable { showPlayer = true }
            .semantics { contentDescription = "Reproducir vídeo público" }
            .testTag("public_post_video_$postId"),
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column {
                Text("Reproducir vídeo", fontWeight = FontWeight.SemiBold)
                Text(
                    "MP4 · ${(durationMillis + 999L) / 1000L} s",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (showPlayer) {
        val loadedVideoUrl = videoUrl
        AlertDialog(
            modifier = Modifier.testTag("public_post_video_player_$postId"),
            onDismissRequest = { showPlayer = false },
            title = { Text("Vídeo público") },
            text = {
                when {
                    loading -> CircularProgressIndicator(Modifier.size(36.dp))
                    loadFailed -> Text("No se pudo cargar este vídeo.")
                    playbackFailed -> Text("No se pudo reproducir este vídeo.")
                    loadedVideoUrl == null -> Text("Vídeo no disponible.")
                    else -> AndroidView(
                        factory = { viewContext ->
                            VideoView(viewContext).also { view ->
                                player = view
                                view.setMediaController(MediaController(viewContext).apply { setAnchorView(view) })
                                view.setOnPreparedListener { mediaPlayer ->
                                    mediaPlayer.isLooping = false
                                    view.start()
                                }
                                view.setOnErrorListener { _, _, _ ->
                                    playbackFailed = true
                                    true
                                }
                                view.setVideoURI(Uri.parse(loadedVideoUrl))
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp, max = 440.dp),
                        update = {}
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showPlayer = false }) { Text("Cerrar") }
            }
        )
    }
}

internal data class PublicPostCommentActions(
    val toggle: () -> Unit,
    val retry: () -> Unit,
    val loadMore: () -> Unit,
    val openThread: (PublicPostComment) -> Unit,
    val returnToRoot: () -> Unit,
    val draftChanged: (String) -> Unit,
    val publish: () -> Unit,
    val beginEdit: (String) -> Unit,
    val editDraftChanged: (String) -> Unit,
    val cancelEdit: () -> Unit,
    val saveEdit: (String) -> Unit,
    val softDelete: (String) -> Unit,
    val removeAsPostAuthor: (String) -> Unit = {},
    val report: (PublicPostComment) -> Unit = {}
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PublicPostCommentsPanel(
    postId: String,
    postAuthorId: String,
    isPostAuthor: Boolean,
    currentUid: String?,
    canComment: Boolean,
    state: PublicPostCommentsState,
    actions: PublicPostCommentActions
) {
    var commentToDelete by remember(postId) { mutableStateOf<PublicPostComment?>(null) }
    val bringIntoViewRequester = remember(postId) { BringIntoViewRequester() }
    LaunchedEffect(postId, state.parentComment?.id) {
        bringIntoViewRequester.bringIntoView()
    }
    Column(
        modifier = Modifier.fillMaxWidth().testTag("public_post_comments_panel_${postId}"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (state.parentComment == null) {
            Text(
                "Comentarios",
                modifier = Modifier.bringIntoViewRequester(bringIntoViewRequester),
                fontWeight = FontWeight.SemiBold
            )
        } else {
            Row(
                modifier = Modifier.bringIntoViewRequester(bringIntoViewRequester),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = actions.returnToRoot) { Text("← Comentarios") }
                Text("Respuestas", fontWeight = FontWeight.SemiBold)
            }
            PublicPostCommentRow(
                postId = postId,
                postAuthorId = postAuthorId,
                isPostAuthor = isPostAuthor,
                comment = state.parentComment,
                currentUid = currentUid,
                state = state,
                actions = actions,
                onDeleteRequested = { commentToDelete = it },
                showThreadButton = false
            )
        }

        when (state.status) {
            PublicPostCommentsStatus.LOADING -> CircularProgressIndicator(
                modifier = Modifier.align(Alignment.CenterHorizontally).size(20.dp),
                strokeWidth = 2.dp
            )
            PublicPostCommentsStatus.ERROR -> {
                Text(
                    state.message ?: "No se pudieron cargar los comentarios.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
                TextButton(onClick = actions.retry) { Text("Reintentar") }
            }
            PublicPostCommentsStatus.READY -> {
                if (state.comments.isEmpty()) {
                    Text(
                        if (state.parentComment == null) "Todavía no hay comentarios." else "Todavía no hay respuestas.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        state.comments.forEach { comment ->
                            PublicPostCommentRow(
                                postId = postId,
                                postAuthorId = postAuthorId,
                                isPostAuthor = isPostAuthor,
                                comment = comment,
                                currentUid = currentUid,
                                state = state,
                                actions = actions,
                                onDeleteRequested = { commentToDelete = it },
                                showThreadButton = state.parentComment == null
                            )
                        }
                    }
                }
                if (state.hasMore) {
                    TextButton(onClick = actions.loadMore, enabled = !state.isLoadingMore) {
                        if (state.isLoadingMore) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.size(8.dp))
                        }
                        Text(if (state.isLoadingMore) "Cargando…" else "Cargar más")
                    }
                }
            }
        }

        state.message?.takeIf { state.status != PublicPostCommentsStatus.ERROR }?.let { message ->
            Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }

        if (state.status == PublicPostCommentsStatus.READY) {
            if (!canComment) {
                Text(
                    "Activa tu perfil público desde Inicio para publicar comentarios.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (state.parentComment?.isDeleted == true) {
                Text(
                    "No se pueden añadir respuestas a un comentario retirado.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                OutlinedTextField(
                    value = state.draft,
                    onValueChange = actions.draftChanged,
                    modifier = Modifier.fillMaxWidth().testTag("public_post_comment_composer_${postId}"),
                    label = { Text(if (state.parentComment == null) "Escribe un comentario" else "Escribe una respuesta") },
                    supportingText = { Text("${state.draft.length}/${PublicPostCommentsPaging.MAX_TEXT_LENGTH}") },
                    minLines = 1,
                    maxLines = 4,
                    enabled = !state.isPublishing
                )
                TextButton(
                    onClick = actions.publish,
                    enabled = state.draft.isNotBlank() && !state.isPublishing,
                    modifier = Modifier.align(Alignment.End).testTag("public_post_comment_publish_${postId}")
                ) {
                    if (state.isPublishing) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(8.dp))
                    }
                    Text(if (state.isPublishing) "Publicando…" else "Enviar")
                }
            }
        }
    }

    commentToDelete?.let { comment ->
        AlertDialog(
            onDismissRequest = { commentToDelete = null },
            title = {
                Text(if (isPostAuthor && comment.authorId != currentUid) {
                    "¿Retirar comentario de tu publicación?"
                } else "¿Retirar comentario?")
            },
            text = {
                Text(if (isPostAuthor && comment.authorId != currentUid) {
                    "Se ocultará el texto, se conservarán las respuestas y quedará constancia de que lo retiraste."
                } else "Se ocultará el texto y se conservarán las respuestas del hilo.")
            },
            confirmButton = {
                TextButton(onClick = {
                    commentToDelete = null
                    if (isPostAuthor && comment.authorId != currentUid) {
                        actions.removeAsPostAuthor(comment.id)
                    } else {
                        actions.softDelete(comment.id)
                    }
                }, modifier = Modifier.testTag("confirm_public_post_comment_delete")) { Text("Retirar") }
            },
            dismissButton = {
                TextButton(onClick = { commentToDelete = null }) { Text("Cancelar") }
            }
        )
    }
}

@Composable
private fun PublicPostCommentRow(
    postId: String,
    postAuthorId: String,
    isPostAuthor: Boolean,
    comment: PublicPostComment,
    currentUid: String?,
    state: PublicPostCommentsState,
    actions: PublicPostCommentActions,
    onDeleteRequested: (PublicPostComment) -> Unit,
    showThreadButton: Boolean
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("@${comment.authorName}", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            comment.createdAt?.toDate()?.let { createdAt ->
                Text(
                    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(createdAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (state.editingCommentId == comment.id) {
            OutlinedTextField(
                value = state.editingDraft,
                onValueChange = actions.editDraftChanged,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Editar comentario") },
                supportingText = { Text("${state.editingDraft.length}/${PublicPostCommentsPaging.MAX_TEXT_LENGTH}") },
                minLines = 1,
                maxLines = 4,
                enabled = !state.isSavingEdit
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = { actions.saveEdit(comment.id) },
                    enabled = state.editingDraft.isNotBlank() && !state.isSavingEdit
                ) {
                    if (state.isSavingEdit) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text("Guardar")
                }
                TextButton(onClick = actions.cancelEdit, enabled = !state.isSavingEdit) { Text("Cancelar") }
            }
        } else {
            Text(
                when {
                    !comment.isDeleted -> comment.text
                    comment.removedBy == postAuthorId && comment.authorId != postAuthorId ->
                        "Comentario retirado por quien publicó"
                    else -> "Comentario retirado"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (comment.isDeleted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (showThreadButton) {
                    TextButton(onClick = { actions.openThread(comment) }) {
                        Text(if (comment.isDeleted) "Ver respuestas" else "Responder")
                    }
                }
                if (comment.authorId == currentUid && !comment.isDeleted) {
                    TextButton(onClick = { actions.beginEdit(comment.id) }) { Text("Editar") }
                    TextButton(
                        onClick = { onDeleteRequested(comment) },
                        enabled = comment.id !in state.deletingCommentIds
                    ) {
                        if (comment.id in state.deletingCommentIds) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        Text("Retirar")
                    }
                } else if (isPostAuthor && comment.authorId != currentUid && !comment.isDeleted) {
                    TextButton(
                        onClick = { onDeleteRequested(comment) },
                        enabled = comment.id !in state.deletingCommentIds,
                        modifier = Modifier.testTag("moderate_public_post_comment_${comment.id}")
                    ) {
                        if (comment.id in state.deletingCommentIds) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        Text("Retirar")
                    }
                }
                if (currentUid != null && comment.authorId != currentUid && !comment.isDeleted) {
                    TextButton(
                        onClick = { actions.report(comment) },
                        modifier = Modifier.testTag("report_public_comment_${comment.id}")
                    ) {
                        Text("Denunciar")
                    }
                }
            }
        }
    }
}

@Composable
internal fun PublicContentReportDialog(
    state: PublicContentReportState,
    onReasonSelected: (PublicContentReportReason) -> Unit,
    onDismiss: () -> Unit,
    onSubmit: () -> Unit
) {
    if (state.target == null) return
    val submission = state.submission
    AlertDialog(
        modifier = Modifier.testTag("public_content_report_dialog"),
        onDismissRequest = { if (!state.isSubmitting) onDismiss() },
        title = {
            Text(
                when (submission) {
                    PublicContentReportSubmission.SUBMITTED -> "Reporte guardado"
                    PublicContentReportSubmission.ALREADY_SUBMITTED -> "Ya habías enviado un reporte"
                    null -> "Denunciar contenido"
                }
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when (submission) {
                    PublicContentReportSubmission.SUBMITTED -> Text(
                        "Se guardó tu reporte. Adora todavía no revisa reportes automáticamente."
                    )
                    PublicContentReportSubmission.ALREADY_SUBMITTED -> Text(
                        "Esta cuenta ya había enviado un reporte para este contenido. Adora todavía no revisa reportes automáticamente."
                    )
                    null -> {
                        Text("Elige el motivo que mejor describa el contenido.")
                        PublicContentReportReason.entries.forEach { reason ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !state.isSubmitting) { onReasonSelected(reason) }
                                    .testTag("public_content_report_reason_${reason.name}"),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = state.reason == reason,
                                    onClick = { onReasonSelected(reason) },
                                    enabled = !state.isSubmitting
                                )
                                Text(reason.label)
                            }
                        }
                        Text(
                            "El reporte se guarda en tu cuenta, pero todavía no hay revisión automática.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                state.errorMessage?.let { message ->
                    Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            if (submission != null) {
                TextButton(onClick = onDismiss) { Text("Cerrar") }
            } else {
                Button(
                    onClick = onSubmit,
                    enabled = state.reason != null && !state.isSubmitting,
                    modifier = Modifier.testTag("submit_public_content_report")
                ) {
                    if (state.isSubmitting) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(8.dp))
                    }
                    Text(if (state.isSubmitting) "Enviando…" else "Enviar")
                }
            }
        },
        dismissButton = {
            if (submission == null) {
                TextButton(onClick = onDismiss, enabled = !state.isSubmitting) { Text("Cancelar") }
            }
        }
    )
}

@Composable
internal fun PublicAccountReportDialog(
    state: PublicAccountReportState,
    onReasonSelected: (PublicContentReportReason) -> Unit,
    onDismiss: () -> Unit,
    onSubmit: () -> Unit
) {
    if (state.target == null) return
    val submission = state.submission
    AlertDialog(
        modifier = Modifier.testTag("public_account_report_dialog"),
        onDismissRequest = { if (!state.isSubmitting) onDismiss() },
        title = {
            Text(
                when (submission) {
                    PublicContentReportSubmission.SUBMITTED -> "Reporte de cuenta guardado"
                    PublicContentReportSubmission.ALREADY_SUBMITTED -> "Ya habías enviado un reporte"
                    null -> "Denunciar cuenta"
                }
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when (submission) {
                    PublicContentReportSubmission.SUBMITTED -> Text(
                        "Se guardó tu reporte. Adora todavía no revisa reportes automáticamente."
                    )
                    PublicContentReportSubmission.ALREADY_SUBMITTED -> Text(
                        "Ya habías enviado un reporte para esta cuenta. Adora todavía no revisa reportes automáticamente."
                    )
                    null -> {
                        Text("Elige el motivo que mejor describa la cuenta.")
                        PublicContentReportReason.entries.forEach { reason ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !state.isSubmitting) { onReasonSelected(reason) }
                                    .testTag("public_account_report_reason_${reason.name}"),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = state.reason == reason,
                                    onClick = { onReasonSelected(reason) },
                                    enabled = !state.isSubmitting
                                )
                                Text(reason.label)
                            }
                        }
                        Text(
                            "El reporte se guarda de forma privada, pero todavía no hay revisión automática.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                state.errorMessage?.let { message ->
                    Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            if (submission != null) {
                TextButton(onClick = onDismiss) { Text("Cerrar") }
            } else {
                Button(
                    onClick = onSubmit,
                    enabled = state.reason != null && !state.isSubmitting,
                    modifier = Modifier.testTag("submit_public_account_report")
                ) {
                    if (state.isSubmitting) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(8.dp))
                    }
                    Text(if (state.isSubmitting) "Enviando…" else "Enviar")
                }
            }
        },
        dismissButton = {
            if (submission == null) {
                TextButton(onClick = onDismiss, enabled = !state.isSubmitting) { Text("Cancelar") }
            }
        }
    )
}

@Composable
internal fun PublicPostEditDialog(
    state: PublicPostEditState,
    onDraftChanged: (String) -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit
) {
    if (!state.isOpen) return
    AlertDialog(
        modifier = Modifier.testTag("public_post_edit_dialog"),
        onDismissRequest = { if (!state.isSaving) onDismiss() },
        title = { Text("Editar publicación pública") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = state.draft,
                    onValueChange = { if (it.length <= PublicPost.MAX_TEXT_LENGTH) onDraftChanged(it) },
                    modifier = Modifier.fillMaxWidth().testTag("edit_public_post_field"),
                    enabled = !state.isSaving,
                    minLines = 3,
                    maxLines = 8,
                    label = { Text(if (state.allowBlankText) "Texto de la publicación (opcional)" else "Texto de la publicación") },
                    supportingText = { Text("${state.draft.length}/${PublicPost.MAX_TEXT_LENGTH} caracteres") },
                    isError = state.message != null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default)
                )
                Text(
                    "La publicación seguirá siendo pública y conservará su fecha y posición originales.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                state.message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(
                onClick = onSave,
                enabled = (state.draft.isNotBlank() || state.allowBlankText) && !state.isSaving,
                modifier = Modifier.testTag("save_public_post_edit")
            ) {
                if (state.isSaving) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.size(8.dp))
                }
                Text(if (state.isSaving) "Guardando…" else "Guardar")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !state.isSaving, modifier = Modifier.testTag("cancel_public_post_edit")) {
                Text("Cancelar")
            }
        }
    )
}

@Composable
internal fun PublicPostShareDialog(
    post: PublicPost?,
    state: DirectMessagesUiState?,
    blockStatus: PublicAccountBlocksStatus,
    blockedUserIds: Set<String>,
    currentUserId: String?,
    selectedConversationId: String?,
    onSelectConversation: (String) -> Unit,
    onShareConversation: (String) -> Unit,
    onRetryInbox: () -> Unit,
    onDismiss: () -> Unit
) {
    if (post == null) return

    val shareStatus = state?.shareStatus ?: DirectMessageShareStatus.IDLE
    val isSending = shareStatus == DirectMessageShareStatus.SENDING
    val isSent = shareStatus == DirectMessageShareStatus.SENT
    val currentSessionMatches = currentUserId != null && state?.sessionUserId == currentUserId
    val availableConversations = if (currentSessionMatches) {
        state?.conversations.orEmpty().filter { item ->
            item.conversation.peerIdFor(currentUserId.orEmpty())?.let { it !in blockedUserIds } == true
        }
    } else {
        emptyList()
    }

    AlertDialog(
        modifier = Modifier.testTag("public_post_share_dialog"),
        onDismissRequest = { if (!isSending) onDismiss() },
        title = { Text("Compartir publicación") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("De @${post.authorName}", style = MaterialTheme.typography.bodyMedium)
                when {
                    isSent -> Text("Publicación compartida. Podrás abrirla desde la conversación.")
                    isSending -> {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text("Enviando publicación…")
                        }
                    }
                    state?.shareStatus == DirectMessageShareStatus.FAILED -> {
                        Text(
                            state.shareError ?: "No se pudo compartir la publicación. Inténtalo de nuevo.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                if (!isSent) {
                    when {
                        blockStatus != PublicAccountBlocksStatus.READY -> Text(
                            if (blockStatus == PublicAccountBlocksStatus.ERROR) {
                                "No se pudo comprobar la lista de bloqueos. Por seguridad, no se enviará nada."
                            } else {
                                "Comprobando bloqueos antes de compartir…"
                            },
                            color = if (blockStatus == PublicAccountBlocksStatus.ERROR) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        currentUserId == null -> Text("Inicia sesión para compartir una publicación.")
                        state == null -> Text("Mensajes no disponibles en esta pantalla.")
                        !currentSessionMatches -> Text("Cargando tus conversaciones privadas…")
                        state?.inboxStatus == DirectMessagesInboxStatus.LOADING -> {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                Text("Cargando conversaciones…")
                            }
                        }
                        state?.inboxStatus == DirectMessagesInboxStatus.ERROR -> {
                            Text(state.inboxError ?: "No se pudieron cargar tus conversaciones.", color = MaterialTheme.colorScheme.error)
                            TextButton(onClick = onRetryInbox, enabled = !isSending) { Text("Volver a intentar") }
                        }
                        state?.inboxStatus == DirectMessagesInboxStatus.SIGNED_OUT ->
                            Text("Inicia sesión para ver tus conversaciones privadas.")
                        state?.inboxStatus == DirectMessagesInboxStatus.READY && availableConversations.isEmpty() ->
                            Text("No tienes conversaciones disponibles para compartir esta publicación.")
                        state?.inboxStatus == DirectMessagesInboxStatus.READY -> {
                            Text("Elige una conversación:", style = MaterialTheme.typography.titleSmall)
                            availableConversations.forEach { item ->
                                val conversation = item.conversation
                                val isSelected = conversation.id == selectedConversationId
                                Surface(
                                    onClick = { onSelectConversation(conversation.id) },
                                    enabled = !isSending,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .semantics { selected = isSelected }
                                        .testTag("public_post_share_conversation_${conversation.id}"),
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (isSelected) MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.surfaceVariant
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        RadioButton(
                                            selected = isSelected,
                                            onClick = { onSelectConversation(conversation.id) },
                                            enabled = !isSending
                                        )
                                        Text(
                                            "@${conversation.peerNameFor(currentUserId.orEmpty()) ?: "cuenta"}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (isSent) {
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("finish_public_post_share")) {
                    Text("Listo")
                }
            } else {
                Button(
                    onClick = { selectedConversationId?.let(onShareConversation) },
                    enabled = !isSending && blockStatus == PublicAccountBlocksStatus.READY &&
                        currentSessionMatches && selectedConversationId != null &&
                        availableConversations.any { it.id == selectedConversationId },
                    modifier = Modifier.testTag("send_shared_public_post")
                ) {
                    if (isSending) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(8.dp))
                    }
                    Text(
                        when {
                            isSending -> "Enviando…"
                            state?.shareStatus == DirectMessageShareStatus.FAILED -> "Reintentar"
                            else -> "Compartir"
                        }
                    )
                }
            }
        },
        dismissButton = {
            if (!isSent) {
                TextButton(onClick = onDismiss, enabled = !isSending, modifier = Modifier.testTag("cancel_public_post_share")) {
                    Text("Cancelar")
                }
            }
        }
    )
}

@Composable
internal fun ColumnScope.SavedPostsList(
    state: com.example.data.SavedPostsState,
    postLikeStates: Map<String, PublicPostLikeState>,
    postSaveStates: Map<String, PublicPostSaveState>,
    currentUid: String?,
    deletingPostIds: Set<String>,
    postActionMessage: String?,
    onLoadLike: (String) -> Unit,
    onToggleLike: (String) -> Unit,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onRemove: (String) -> Unit,
    onLoadSave: (String) -> Unit,
    onToggleSave: (String) -> Unit,
    onDelete: (String) -> Unit,
    onReportPost: (String) -> Unit,
    postCommentStates: Map<String, PublicPostCommentsState> = emptyMap(),
    canComment: Boolean = false,
    commentActionsForPost: (String) -> PublicPostCommentActions? = { null },
    onEdit: (PublicPost) -> Unit = {},
    onSharePost: ((PublicPost) -> Unit)? = null,
    currentStoryPostId: String? = null,
    isStorySharing: Boolean = false,
    onShareAsStory: ((PublicPost) -> Unit)? = null,
    onOpenProfile: (String) -> Unit = {}
) {
    when (state.status) {
        SavedPostsStatus.LOADING -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
        SavedPostsStatus.ERROR -> RetrySocialMessage(state.message ?: "No se pudieron cargar tus guardados.", onRetry)
        SavedPostsStatus.EMPTY -> SocialInfoCard("Todavía no has guardado publicaciones públicas.")
        SavedPostsStatus.SIGNED_OUT -> SocialInfoCard("Inicia sesión para ver tus guardados.")
        SavedPostsStatus.READY -> LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            state.message?.let { message -> item("saved_message") { SocialInfoCard(message) } }
            postActionMessage?.let { message -> item("saved_post_action_message") { SocialInfoCard(message) } }
            items(state.items, key = { it.postId }) { item ->
                if (item.post == null) {
                    Card(modifier = Modifier.fillMaxWidth().testTag("saved_missing_${item.postId}")) {
                        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Publicación ya no disponible", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = { onRemove(item.postId) }, modifier = Modifier.testTag("saved_remove_${item.postId}")) { Text("Quitar") }
                        }
                    }
                } else {
                    val post = item.post
                    PublicPostCard(
                        post = post,
                        isOwnPost = post.authorId == currentUid,
                        isDeleting = post.id in deletingPostIds,
                        likeState = postLikeStates[post.id],
                        saveState = postSaveStates[post.id],
                        onLoadSave = { onLoadSave(post.id) },
                        onToggleSave = { onToggleSave(post.id) },
                        accountKey = currentUid,
                        currentUid = currentUid,
                        onLoadLike = { onLoadLike(post.id) },
                        onToggleLike = { onToggleLike(post.id) },
                        onDelete = { onDelete(post.id) },
                        onEdit = { onEdit(post) },
                        onReportPost = { onReportPost(post.id) },
                        commentsState = postCommentStates[post.id],
                        canComment = canComment,
                        commentActions = commentActionsForPost(post.id),
                        onShare = onSharePost?.let { share -> { share(post) } },
                        currentStoryPostId = currentStoryPostId,
                        isStorySharing = isStorySharing,
                        onShareAsStory = onShareAsStory?.let { share -> { share(post) } },
                        onOpenProfile = onOpenProfile
                    )
                }
            }
            if (state.hasMore) item("saved_load_more") {
                TextButton(onClick = onLoadMore, enabled = !state.isLoadingMore, modifier = Modifier.fillMaxWidth().testTag("saved_load_more")) {
                    if (state.isLoadingMore) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(if (state.isLoadingMore) "Cargando…" else "Cargar más")
                }
            }
        }
    }
}

@Composable
private fun PublicPostSaveControl(
    state: PublicPostSaveState?,
    onLoad: () -> Unit,
    onToggle: () -> Unit,
    postId: String
) {
    LaunchedEffect(postId, state == null) { if (state == null) onLoad() }
    val busy = state == null || state.isSaving || state.status == PublicPostSaveStatus.LOADING
    val saved = state?.isSaved == true
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(
            onClick = onToggle,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().testTag("public_post_save_$postId").semantics { contentDescription = if (saved) "Quitar de guardados" else "Guardar publicación" }
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Text(if (state?.isSaving == true) "Guardando…" else if (saved) "Quitar de guardados" else "Guardar")
        }
        state?.takeIf { it.status == PublicPostSaveStatus.ERROR }?.let { error ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(error.message ?: "No se pudo comprobar el guardado.", Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = onLoad) { Text("Reintentar") }
            }
        }
    }
}

@Composable
private fun PublicPostLikeControl(
    state: PublicPostLikeState?,
    onClick: () -> Unit,
    onRetry: () -> Unit
) {
    val isBusy = state == null || state.status == PublicPostLikeStatus.LOADING || state.isSaving
    val isLiked = state?.isLiked == true
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(
            onClick = onClick,
            enabled = !isBusy,
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = if (isLiked) "Te gusta esta publicación pública" else "Me gusta esta publicación pública"
                }
        ) {
            if (isBusy) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.size(8.dp))
                Text(if (state?.isSaving == true) "Guardando…" else "Comprobando…")
            } else {
                Text(if (isLiked) "Te gusta" else "Me gusta")
            }
        }
        if (state?.status == PublicPostLikeStatus.ERROR) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    state.message ?: "No se pudo cargar tu reacción.",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                TextButton(onClick = onRetry) { Text("Reintentar") }
            }
        }
    }
}

@Composable
private fun PublicAvatar(name: String, avatarUrl: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.size(42.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center
    ) {
        if (avatarUrl.startsWith("https://", ignoreCase = true)) {
            AsyncImage(model = avatarUrl, contentDescription = "Avatar de $name", modifier = Modifier.fillMaxSize().clip(CircleShape))
        } else {
            Text(name.trim().firstOrNull()?.uppercase() ?: "?", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}

@Composable
private fun SocialInfoCard(message: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(16.dp)
    ) {
        Text(message, modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RetrySocialMessage(message: String, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SocialInfoCard(message)
        TextButton(onClick = onRetry) {
            Icon(Icons.Default.Refresh, contentDescription = null)
            Spacer(Modifier.size(6.dp))
            Text("Reintentar")
        }
    }
}
