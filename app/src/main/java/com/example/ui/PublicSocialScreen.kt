package com.example.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DynamicFeed
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.data.PublicFeedStatus
import com.example.data.PublicPost
import com.example.data.PublicProfile
import java.text.DateFormat

private enum class PublicSocialMode { FOLLOWING, DISCOVER }

@Composable
fun PublicSocialScreen(viewModel: MainViewModel) {
    val uid by viewModel.currentUserId.collectAsStateWithLifecycle()
    val ownProfile by viewModel.publicProfile.collectAsStateWithLifecycle()
    val following by viewModel.followingEntries.collectAsStateWithLifecycle()
    val feed by viewModel.publicFeedState.collectAsStateWithLifecycle()
    val postLikeStates by viewModel.publicPostLikeStates.collectAsStateWithLifecycle()
    val search by viewModel.publicProfileSearchState.collectAsStateWithLifecycle()
    val profileMessage by viewModel.publicProfileActionMessage.collectAsStateWithLifecycle()
    val followingIds = remember(following) { following.map { it.followedId }.toSet() }

    var mode by remember { mutableStateOf(PublicSocialMode.FOLLOWING) }
    var draft by remember(uid) { mutableStateOf("") }

    LaunchedEffect(feed.publishSuccessToken) {
        if (feed.publishSuccessToken > 0L) draft = ""
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 18.dp, vertical = 16.dp)
            .testTag("public_social_screen"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Default.DynamicFeed, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text("Adora Social", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("Publicaciones separadas de tu grupo privado", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = viewModel::retryPublicSocial, enabled = uid != null) {
                Icon(Icons.Default.Refresh, contentDescription = "Actualizar")
            }
        }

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
        }

        if (uid == null) {
            SocialInfoCard("Inicia sesión desde Inicio para ver publicaciones y descubrir perfiles públicos.")
        } else if (mode == PublicSocialMode.DISCOVER) {
            DiscoverProfiles(
                query = search.query,
                profiles = search.profiles,
                followingIds = followingIds,
                busyUserIds = search.busyUserIds,
                isSearching = search.isSearching,
                message = search.message,
                onQueryChanged = viewModel::searchPublicProfiles,
                onFollowChanged = viewModel::setFollowing
            )
        } else {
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
                    label = { Text("Comparte una idea") },
                    supportingText = { Text("Esta publicación será pública para cuentas de Adora y seguirá visible aunque retires tu perfil.") },
                    enabled = !feed.isPublishing
                )
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${draft.length}/${PublicPost.MAX_TEXT_LENGTH}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    Button(
                        onClick = { viewModel.publishPublicPost(draft) },
                        enabled = draft.isNotBlank() && !feed.isPublishing,
                        modifier = Modifier.testTag("public_post_publish")
                    ) {
                        if (feed.isPublishing) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        else Text("Publicar")
                    }
                }
            }

            feed.actionMessage?.let { SocialInfoCard(it) }
            when (feed.status) {
                PublicFeedStatus.SIGNED_OUT -> SocialInfoCard("Inicia sesión para cargar el feed público.")
                PublicFeedStatus.LOADING -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                PublicFeedStatus.ERROR -> RetrySocialMessage(
                    message = feed.message ?: "No se pudo cargar el feed.",
                    onRetry = viewModel::retryPublicSocial
                )
                PublicFeedStatus.EMPTY -> SocialInfoCard("Aún no hay publicaciones públicas tuyas ni de las cuentas que sigues.")
                PublicFeedStatus.READY -> LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(feed.posts, key = { it.id }) { post ->
                        PublicPostCard(
                            post = post,
                            isOwnPost = post.authorId == uid,
                            isDeleting = post.id in feed.deletingPostIds,
                            likeState = postLikeStates[post.id],
                            accountKey = uid,
                            onLoadLike = { viewModel.loadPublicPostLike(post.id) },
                            onToggleLike = { viewModel.togglePublicPostLike(post.id) },
                            onDelete = { viewModel.deletePublicPost(post.id) }
                        )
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
    onFollowChanged: (PublicProfile, Boolean) -> Unit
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
                    onFollowChanged = { onFollowChanged(profile, profile.userId !in followingIds) }
                )
            }
        }
    } else if (!isSearching && message == null) {
        SocialInfoCard("Escribe el nombre exacto de una cuenta que haya activado la visibilidad pública.")
    }
}

@Composable
private fun PublicProfileCard(
    profile: PublicProfile,
    isFollowing: Boolean,
    isBusy: Boolean,
    onFollowChanged: () -> Unit
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PublicAvatar(profile.username, profile.avatarUrl)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
internal fun PublicPostCard(
    post: PublicPost,
    isOwnPost: Boolean,
    isDeleting: Boolean,
    likeState: PublicPostLikeState?,
    accountKey: String?,
    onLoadLike: () -> Unit,
    onToggleLike: () -> Unit,
    onDelete: () -> Unit
) {
    // A feed refresh can clear like state while LazyColumn retains this keyed card.
    // Re-run only when state becomes absent, not on loading/ready/error transitions.
    LaunchedEffect(accountKey, post.id, likeState == null) {
        if (likeState == null) onLoadLike()
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PublicAvatar(post.authorName, post.authorAvatarUrl)
                Column(Modifier.weight(1f)) {
                    Text("@${post.authorName}", fontWeight = FontWeight.SemiBold)
                    val date = post.createdAt?.toDate()?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(it) }
                    Text(date ?: "Ahora", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Surface(shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                    Text("Pública", modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                if (isOwnPost) {
                    IconButton(onClick = onDelete, enabled = !isDeleting) {
                        if (isDeleting) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Default.Delete, contentDescription = "Borrar publicación pública")
                    }
                }
            }
            Text(post.text, style = MaterialTheme.typography.bodyLarge)
            PublicPostLikeControl(
                state = likeState,
                onClick = onToggleLike,
                onRetry = onLoadLike
            )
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
private fun PublicAvatar(name: String, avatarUrl: String) {
    Box(
        modifier = Modifier.size(42.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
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
