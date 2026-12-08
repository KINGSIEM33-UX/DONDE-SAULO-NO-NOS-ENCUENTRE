package com.example.data

import android.content.Context
import android.util.Log
import com.example.R
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.Source
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageException
import com.google.firebase.storage.StorageMetadata
import com.google.firebase.storage.StorageReference
import com.google.firebase.storage.UploadTask
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID

private sealed interface PublicFeedIndexObservation {
    data class Available(val index: PublicFeedIndex?) : PublicFeedIndexObservation
    object BlockedOrDenied : PublicFeedIndexObservation
}

internal data class PublicAuthorAccessSnapshot(
    val canRead: Boolean,
    val accessGeneration: Long? = null
)

private fun Throwable.isFirestorePermissionDenied(): Boolean {
    var current: Throwable? = this
    while (current != null) {
        if (current is FirebaseFirestoreException &&
            current.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
        ) return true
        current = current.cause
    }
    return false
}

private fun publicAccessRetryDelayMs(attempt: Long): Long {
    var delayMs = 1_000L
    repeat(attempt.coerceAtMost(5L).toInt()) {
        delayMs = (delayMs * 2).coerceAtMost(30_000L)
    }
    return delayMs
}

private suspend fun waitForPublicAccessRetry(attempt: Long) {
    withContext(Dispatchers.IO) { delay(publicAccessRetryDelayMs(attempt)) }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun Flow<List<PublicStoryShare>>.withPublicStoryExpiry(
    nowMillis: () -> Long = System::currentTimeMillis,
    waitForExpiry: suspend (Long) -> Unit = { delay(it) }
): Flow<List<PublicStoryShare>> = flatMapLatest { observedShares ->
    flow {
        var activeShares = observedShares.filter { it.isActiveAt(nowMillis()) }
        emit(activeShares)
        while (activeShares.isNotEmpty()) {
            val nextExpiryMillis = activeShares
                .mapNotNull { it.expiresAt?.toDate()?.time }
                .minOrNull() ?: break
            waitForExpiry((nextExpiryMillis - nowMillis()).coerceAtLeast(1L))
            val stillActive = activeShares.filter { it.isActiveAt(nowMillis()) }
            if (stillActive != activeShares) emit(stillActive)
            activeShares = stillActive
        }
    }
}

class SocialRepository(
    private val db: FirebaseFirestore
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String {
        return checkNotNull(FirebaseAuth.getInstance().currentUser?.uid) {
            "User must be authenticated before performing Firestore operations"
        }
    }

    // --- 0. Social Groups, Per-Member Subcollection & High-Entropy Invites ---
    fun observeGroup(groupId: String): Flow<SocialGroup?> {
        return db.collection(GROUPS_COLLECTION)
            .document(groupId)
            .snapshots()
            .map { snap ->
                if (snap.exists()) {
                    snap.toObject(SocialGroup::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                } else {
                    null
                }
            }
    }

    fun observeGroupMembers(groupId: String): Flow<List<GroupMember>> {
        return observeGroup(groupId).flatMapLatest { group ->
            if (group == null) return@flatMapLatest emptyFlow()
            val generationId = requireCurrentGroupGenerationId(groupId, group.generationId)
            db.collection(GROUPS_COLLECTION)
                .document(groupId)
                .collection(MEMBERS_SUBCOLLECTION)
                .whereEqualTo("groupGenerationId", generationId)
                .snapshots().map { snap ->
                snap.toObjects(GroupMember::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    .sortedWith(compareBy<GroupMember> { it.groupRole.ordinal }.thenBy { it.displayName.lowercase() })
            }
        }
    }

    fun observeGroupInvites(groupId: String): Flow<List<GroupInvite>> {
        return observeGroup(groupId).flatMapLatest { group ->
            if (group == null) return@flatMapLatest emptyFlow()
            val generationId = requireCurrentGroupGenerationId(groupId, group.generationId)
            db.collection(GROUP_INVITES_COLLECTION)
                .whereEqualTo("groupId", groupId)
                .whereEqualTo("groupGenerationId", generationId)
                .snapshots().map { snap ->
                snap.toObjects(GroupInvite::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    .sortedByDescending { it.createdAt?.seconds ?: 0L }
            }
        }
    }

    /**
     * Atomically creates a schema v2 group with a 130-bit random groupId (decoupled from invites)
     * and initializes an immutable registry tombstone plus the creator's OWNER
     * document in /groups/{groupId}/members/{creatorUid}, all in one batch.
     */
    suspend fun createGroupAtomic(
        groupName: String,
        creatorUid: String = requireUserId(),
        creatorName: String
    ): Result<SocialGroup> = runCatching {
        val cleanName = groupName.trim().take(80).ifBlank { "Grupo de Salidas" }
        val groupId = GroupInviteCrypto.generateHighEntropyGroupId()
        val groupGenerationId = UUID.randomUUID().toString().replace("-", "")
        val groupRef = db.collection(GROUPS_COLLECTION).document(groupId)
        val registryRef = db.collection(GROUP_ID_REGISTRY_COLLECTION).document(groupId)
        val ownerMemberRef = groupRef.collection(MEMBERS_SUBCOLLECTION).document(creatorUid)
        try {
            val group = SocialGroup(
                id = groupId,
                name = cleanName,
                createdBy = creatorUid,
                schemaVersion = 2L,
                generationId = groupGenerationId
            )
            val batch = db.batch()
            batch.set(registryRef, mapOf(
                "groupId" to groupId,
                "createdBy" to creatorUid,
                "schemaVersion" to 2L,
                "generationId" to groupGenerationId,
                "createdAt" to FieldValue.serverTimestamp()
            ))
            batch.set(groupRef, group.toV2CreateMap(creatorUid))
            batch.set(ownerMemberRef, GroupMember.toOwnerCreateMap(creatorUid, groupId, creatorName, groupGenerationId))
            batch.commit().await()
            group
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, groupRef.path)
            throw e
        }
    }

    /**
     * Creates a 160-bit high-entropy, revocable, expirable invite token in /group_invites/{token}.
     * Only OWNER or ADMIN of the target group is permitted by firestore.rules.
     */
    suspend fun createGroupInvite(
        groupId: String,
        groupNamePreview: String,
        creatorUid: String = requireUserId(),
        maxUses: Long = 1L,
        expiresInHours: Long = 24L
    ): Result<GroupInvite> = runCatching {
        val cleanGroupId = groupId.trim()
        require(cleanGroupId.isNotBlank()) { "El grupo no es válido" }
        val groupGenerationId = resolveGroupGenerationId(cleanGroupId)
        val token = GroupInviteCrypto.generateHighEntropyInviteToken()
        val safeMaxUses = maxUses.coerceIn(1L, 100L)
        val safeHours = expiresInHours.coerceIn(1L, 24L * 30L)
        val expiresAt = com.google.firebase.Timestamp(
            java.util.Date(System.currentTimeMillis() + safeHours * 3_600_000L)
        )
        val inviteRef = db.collection(GROUP_INVITES_COLLECTION).document(token)
        try {
            inviteRef.set(
                GroupInvite.toCreateMap(
                    token = token,
                    groupId = cleanGroupId,
                    groupNamePreview = groupNamePreview,
                    creatorUid = creatorUid,
                    expiresAt = expiresAt,
                    maxUses = safeMaxUses,
                    groupGenerationId = groupGenerationId
                )
            ).await()
            GroupInvite(
                id = token,
                token = token,
                groupId = cleanGroupId,
                groupGenerationId = groupGenerationId,
                groupNamePreview = groupNamePreview.take(80).ifBlank { "Grupo" },
                createdBy = creatorUid,
                revoked = false,
                expiresAt = expiresAt,
                maxUses = safeMaxUses,
                useCount = 0L
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, inviteRef.path)
            throw e
        }
    }

    suspend fun revokeGroupInvite(token: String): Result<Unit> = runCatching {
        val cleanToken = GroupInviteCrypto.normalizeInviteToken(token)
        val inviteRef = db.collection(GROUP_INVITES_COLLECTION).document(cleanToken)
        try {
            inviteRef.update(
                mapOf(
                    "revoked" to true,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, inviteRef.path)
            throw e
        }
    }

    /**
     * Atomically and idempotently redeems a high-entropy invite token inside a single Firestore
     * transaction: increments /group_invites/{token}.useCount by +1 and creates the user's own
     * /groups/{groupId}/members/{userId} doc with role MEMBER. Prevents race conditions on
     * concurrent joins and never consumes a use if the user is already a member.
     */
    suspend fun redeemInviteAndJoinGroupAtomic(
        rawTokenInput: String,
        userId: String = requireUserId(),
        displayName: String
    ): InviteRedemptionOutcome {
        val normalized = GroupInviteCrypto.normalizeInviteToken(rawTokenInput)
        if (normalized.isBlank()) {
            return InviteRedemptionOutcome.InvalidOrUnavailable("Introduce un token o enlace de invitación válido.")
        }
        if (GroupInviteCrypto.isLegacyGroupCode(rawTokenInput)) {
            return InviteRedemptionOutcome.LegacyCodeUnsupported
        }
        if (!GroupInviteCrypto.isHighEntropyInviteToken(normalized)) {
            return InviteRedemptionOutcome.InvalidOrUnavailable(
                "Formato de invitación no válido. Pega el token completo (INV-…)."
            )
        }

        val inviteRef = db.collection(GROUP_INVITES_COLLECTION).document(normalized)
        return try {
            // If an orphaned child record survived a prior group incarnation, remove only
            // this user's stale membership first. The invite redemption below remains atomic;
            // this cleanup grants no access and is safe to retry if redemption later fails.
            val invitePreview = inviteRef.get().await().toObject(GroupInvite::class.java)
            if (invitePreview != null) {
                val memberRef = db.collection(GROUPS_COLLECTION)
                    .document(invitePreview.groupId)
                    .collection(MEMBERS_SUBCOLLECTION)
                    .document(userId)
                val memberPreview = memberRef.get().await()
                if (memberPreview.exists() &&
                    memberPreview.getString("groupGenerationId").orEmpty() != invitePreview.groupGenerationId
                ) {
                    memberRef.delete().await()
                }
            }

            val (joinedGroupId, alreadyMember) = db.runTransaction { tx ->
                val inviteSnap = tx.get(inviteRef)
                if (!inviteSnap.exists()) {
                    throw IllegalStateException("INVITE_UNAVAILABLE")
                }
                val invite = inviteSnap.toObject(GroupInvite::class.java)
                    ?: throw IllegalStateException("INVITE_UNAVAILABLE")

                val memberRef = db.collection(GROUPS_COLLECTION)
                    .document(invite.groupId)
                    .collection(MEMBERS_SUBCOLLECTION)
                    .document(userId)
                val existingMemberSnap = tx.get(memberRef)
                val existingMember = existingMemberSnap.toObject(GroupMember::class.java)
                if (existingMemberSnap.exists() && existingMember?.groupGenerationId == invite.groupGenerationId) {
                    return@runTransaction invite.groupId to true
                }

                val validation = GroupInviteCrypto.validateInviteForRedemption(
                    token = normalized,
                    revoked = invite.revoked,
                    expiresAtMillis = invite.expiresAt?.toDate()?.time,
                    useCount = invite.useCount,
                    maxUses = invite.maxUses,
                    nowMillis = System.currentTimeMillis(),
                    isAlreadyMember = false
                )
                when (validation) {
                    GroupInviteCrypto.InviteValidationResult.Valid -> {
                        tx.update(
                            inviteRef,
                            mapOf(
                                "useCount" to FieldValue.increment(1L),
                                "lastRedeemedBy" to userId,
                                "updatedAt" to FieldValue.serverTimestamp()
                            )
                        )
                        tx.set(
                            memberRef,
                            GroupMember.toInviteJoinCreateMap(
                                uid = userId,
                                groupId = invite.groupId,
                                displayName = displayName,
                                inviteToken = normalized,
                                groupGenerationId = invite.groupGenerationId
                            )
                        )
                        invite.groupId to false
                    }
                    GroupInviteCrypto.InviteValidationResult.AlreadyMember -> invite.groupId to true
                    GroupInviteCrypto.InviteValidationResult.Revoked -> throw IllegalStateException("INVITE_REVOKED")
                    GroupInviteCrypto.InviteValidationResult.Expired -> throw IllegalStateException("INVITE_EXPIRED")
                    GroupInviteCrypto.InviteValidationResult.Exhausted -> throw IllegalStateException("INVITE_EXHAUSTED")
                    GroupInviteCrypto.InviteValidationResult.InvalidFormat -> throw IllegalStateException("INVITE_UNAVAILABLE")
                }
            }.await()

            // Now that the user is an authenticated member, read the group metadata safely
            val groupSnap = db.collection(GROUPS_COLLECTION).document(joinedGroupId).get().await()
            val group = groupSnap.toObject(SocialGroup::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?: SocialGroup(id = joinedGroupId, name = "Grupo")
            InviteRedemptionOutcome.Joined(group = group, alreadyMember = alreadyMember)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            when (e.message) {
                "INVITE_REVOKED" -> InviteRedemptionOutcome.InvalidOrUnavailable("Esta invitación fue revocada por el administrador.")
                "INVITE_EXPIRED" -> InviteRedemptionOutcome.InvalidOrUnavailable("Esta invitación ha caducado. Pide una nueva.")
                "INVITE_EXHAUSTED" -> InviteRedemptionOutcome.InvalidOrUnavailable("Esta invitación ya alcanzó su límite de usos.")
                else -> InviteRedemptionOutcome.InvalidOrUnavailable("Invitación inválida, caducada, revocada o ya utilizada.")
            }
        } catch (e: Exception) {
            val raw = e.message.orEmpty()
            handleFirestoreError(e, OperationType.WRITE, inviteRef.path)
            if (raw.contains("PERMISSION_DENIED", ignoreCase = true)) {
                InviteRedemptionOutcome.InvalidOrUnavailable(
                    "Invitación inválida, caducada, revocada o ya utilizada."
                )
            } else {
                InviteRedemptionOutcome.Error(
                    "No se pudo completar la unión: ${e.localizedMessage ?: "error de conexión"}"
                )
            }
        }
    }

    /**
     * Reversible lazy self-backfill for users who are ALREADY members of a legacy v1 group
     * (listed in legacy memberIds). Never grants access to non-members.
     */
    suspend fun backfillLegacyMembershipIfNeeded(
        group: SocialGroup,
        userId: String = requireUserId(),
        displayName: String
    ): Result<Unit> = runCatching {
        if (group.id.isBlank() || !group.memberIds.contains(userId)) return@runCatching
        val memberRef = db.collection(GROUPS_COLLECTION)
            .document(group.id)
            .collection(MEMBERS_SUBCOLLECTION)
            .document(userId)
        val snap = memberRef.get().await()
        if (!snap.exists()) {
            val role = if (group.createdBy == userId) GroupRole.OWNER else GroupRole.MEMBER
            memberRef.set(
                GroupMember.toLegacyBackfillCreateMap(
                    uid = userId,
                    groupId = group.id,
                    displayName = displayName,
                    role = role,
                    groupGenerationId = group.generationId
                )
            ).await()
        }
    }

    suspend fun updateOwnMemberDisplayName(
        groupId: String,
        userId: String = requireUserId(),
        displayName: String
    ): Result<Unit> = runCatching {
        val memberRef = db.collection(GROUPS_COLLECTION)
            .document(groupId)
            .collection(MEMBERS_SUBCOLLECTION)
            .document(userId)
        memberRef.update(GroupMember.toSelfUpdateMap(displayName)).await()
    }

    suspend fun leaveGroup(groupId: String, userId: String = requireUserId()): Result<Unit> = runCatching {
        val memberRef = db.collection(GROUPS_COLLECTION)
            .document(groupId)
            .collection(MEMBERS_SUBCOLLECTION)
            .document(userId)
        try {
            memberRef.delete().await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, memberRef.path)
            throw e
        }
    }

    fun observeGroupPosts(
        groupId: String,
        generationId: String,
        pageSize: Int = GroupFeedPaging.PAGE_SIZE
    ): Flow<GroupPostsPage> {
        val cleanGroupId = groupId.trim()
        require(cleanGroupId.isNotBlank()) { "El grupo activo es obligatorio" }
        val cleanGenerationId = requireCurrentGroupGenerationId(cleanGroupId, generationId)
        val userId = requireUserId()
        return groupPostsQuery(cleanGroupId, cleanGenerationId, pageSize)
            .snapshots(MetadataChanges.INCLUDE)
            .map { snapshot ->
                snapshot.toGroupPostsPage(userId, cleanGroupId, cleanGenerationId, pageSize)
            }
    }

    suspend fun createGroupPost(post: GroupPost, userId: String = requireUserId()): Result<String> = runCatching {
        val generationId = resolveGroupGenerationId(post.groupId)
        require(generationId.isNotBlank()) { "No se pudo verificar la generación actual del grupo" }
        val currentPost = post.copy(groupGenerationId = generationId)
        val postId = post.id.ifBlank { "post_${UUID.randomUUID().toString().replace("-", "").take(20)}" }
        val docRef = db.collection(GROUP_POSTS_COLLECTION).document(postId)
        try {
            docRef.set(currentPost.toCreateMap(userId)).await()
            postId
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docRef.path)
            throw e
        }
    }

    suspend fun deleteGroupPost(
        postId: String,
        expectedGroupId: String,
        userId: String = requireUserId()
    ): Result<Unit> = runCatching {
        require(postId.isNotBlank()) { "La publicación no es válida" }
        val docRef = db.collection(GROUP_POSTS_COLLECTION).document(postId)
        try {
            val snapshot = docRef.get().await()
            if (!snapshot.exists()) return@runCatching Unit
            val post = snapshot.toObject(GroupPost::class.java)
                ?: throw IllegalStateException("La publicación no es válida")
            require(post.groupId == expectedGroupId && post.authorId == userId) {
                "Solo puedes borrar tus propias publicaciones del grupo activo"
            }
            docRef.delete().await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            throw e
        }
    }

    suspend fun editGroupPost(
        postId: String,
        expectedGroupId: String,
        expectedGenerationId: String,
        text: String,
        userId: String = requireUserId()
    ): Result<GroupPost> {
        return try {
            val cleanUserId = requireValidSocialDocumentId(userId, "La cuenta no es válida")
            val cleanPostId = requireValidSocialDocumentId(postId, "La publicación no es válida")
            val cleanGroupId = requireValidSocialDocumentId(expectedGroupId, "El grupo activo no es válido")
            val cleanGenerationId = requireCurrentGroupGenerationId(cleanGroupId, expectedGenerationId)
            check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            val cleanText = text.trim()
            require(cleanText.isNotBlank() && cleanText.length <= 2000) {
                "El texto debe tener entre 1 y 2000 caracteres"
            }
            check(resolveGroupGenerationId(cleanGroupId) == cleanGenerationId) {
                "El grupo cambió de generación; vuelve a cargar el feed"
            }

            val postRef = db.collection(GROUP_POSTS_COLLECTION).document(cleanPostId)
            db.runTransaction { transaction ->
                val snapshot = transaction.get(postRef)
                val existing = snapshot.toValidGroupPostForEdit(
                    cleanPostId,
                    cleanUserId,
                    cleanGroupId,
                    cleanGenerationId
                )
                transaction.update(
                    postRef,
                    existing.toEditUpdateMap(
                        cleanUserId,
                        cleanPostId,
                        cleanGroupId,
                        cleanGenerationId,
                        cleanText
                    )
                )
            }.await()

            val updatedPost = postRef.get(Source.SERVER).await().toValidGroupPostForEdit(
                cleanPostId,
                cleanUserId,
                cleanGroupId,
                cleanGenerationId
            )
            check(updatedPost.text == cleanText) { "No se pudo confirmar la publicación editada" }
            Result.success(updatedPost)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, "$GROUP_POSTS_COLLECTION/$postId")
            Result.failure(e)
        }
    }

    suspend fun fetchOlderGroupPostsPage(
        groupId: String,
        generationId: String,
        cursor: GroupPostCursor?,
        pageSize: Int = GroupFeedPaging.PAGE_SIZE
    ): Result<GroupPostsPage> {
        return try {
            val cleanGroupId = groupId.trim()
            require(cleanGroupId.isNotBlank()) { "El grupo activo es obligatorio" }
            val cleanGenerationId = requireCurrentGroupGenerationId(cleanGroupId, generationId)
            val userId = requireUserId()
            require(cursor == null || (
                cursor.userId == userId &&
                    cursor.groupId == cleanGroupId &&
                    cursor.generationId == cleanGenerationId &&
                    cursor.pageSize == pageSize
                )
            ) { "El cursor ya no corresponde a la sesión o al grupo activo" }

            val query = groupPostsQuery(cleanGroupId, cleanGenerationId, pageSize)
            val pageQuery = cursor?.let { query.startAfter(it.lastDocument) } ?: query
            val snapshot = pageQuery.get(Source.SERVER).await()
            check(!snapshot.metadata.hasPendingWrites() && !snapshot.metadata.isFromCache) {
                "La página no tiene una frontera de servidor estable; vuelve a intentarlo"
            }
            Result.success(snapshot.toGroupPostsPage(userId, cleanGroupId, cleanGenerationId, pageSize))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getOwnGroupPostLike(
        postId: String,
        groupId: String,
        generationId: String
    ): Result<Boolean> {
        val cleanPostId = postId.trim()
        val cleanGroupId = groupId.trim()
        val cleanGenerationId = generationId.trim()
        return try {
            require(cleanPostId.isNotBlank() && cleanPostId.length <= 128 && '/' !in cleanPostId) {
                "La publicación no es válida"
            }
            require(cleanGroupId.isNotBlank() && cleanGroupId.length <= 128 && '/' !in cleanGroupId) {
                "El grupo activo no es válido"
            }
            requireCurrentGroupGenerationId(cleanGroupId, cleanGenerationId)
            check(resolveGroupGenerationId(cleanGroupId) == cleanGenerationId) {
                "La publicación ya no pertenece a la generación activa del grupo"
            }
            val uid = requireUserId()
            val reactionSnapshot = db.collection(GROUP_POSTS_COLLECTION)
                .document(cleanPostId)
                .collection(GROUP_POST_REACTIONS_SUBCOLLECTION)
                .document(uid)
                .get(Source.SERVER)
                .await()
            if (!reactionSnapshot.exists()) {
                Result.success(false)
            } else {
                val reaction = reactionSnapshot.toObject(
                    GroupPostReaction::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                ) ?: error("La reacción no es válida")
                check(reaction.matchesOwnerAndPost(uid, cleanPostId, cleanGroupId, cleanGenerationId)) {
                    "La reacción no corresponde a tu cuenta o al feed activo"
                }
                check(reaction.createdAt != null && reaction.updatedAt != null) {
                    "La reacción no tiene marcas temporales válidas"
                }
                Result.success(true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, null)
            Result.failure(e)
        }
    }

    suspend fun setOwnGroupPostLike(
        postId: String,
        groupId: String,
        generationId: String,
        liked: Boolean
    ): Result<Unit> {
        val cleanPostId = postId.trim()
        val cleanGroupId = groupId.trim()
        val cleanGenerationId = generationId.trim()
        return try {
            require(cleanPostId.isNotBlank() && cleanPostId.length <= 128 && '/' !in cleanPostId) {
                "La publicación no es válida"
            }
            require(cleanGroupId.isNotBlank() && cleanGroupId.length <= 128 && '/' !in cleanGroupId) {
                "El grupo activo no es válido"
            }
            requireCurrentGroupGenerationId(cleanGroupId, cleanGenerationId)
            check(resolveGroupGenerationId(cleanGroupId) == cleanGenerationId) {
                "La publicación ya no pertenece a la generación activa del grupo"
            }
            val uid = requireUserId()
            val reactionRef = db.collection(GROUP_POSTS_COLLECTION)
                .document(cleanPostId)
                .collection(GROUP_POST_REACTIONS_SUBCOLLECTION)
                .document(uid)
            db.runTransaction { transaction ->
                val reactionSnapshot = transaction.get(reactionRef)
                if (liked) {
                    if (!reactionSnapshot.exists()) {
                        transaction.set(
                            reactionRef,
                            GroupPostReaction().toCreateMap(
                                uid,
                                cleanPostId,
                                cleanGroupId,
                                cleanGenerationId
                            )
                        )
                    } else {
                        val reaction = reactionSnapshot.toObject(GroupPostReaction::class.java)
                            ?: error("La reacción no es válida")
                        check(reaction.matchesOwnerAndPost(uid, cleanPostId, cleanGroupId, cleanGenerationId)) {
                            "La reacción no corresponde a tu cuenta o al feed activo"
                        }
                    }
                } else if (reactionSnapshot.exists()) {
                    val reaction = reactionSnapshot.toObject(GroupPostReaction::class.java)
                        ?: error("La reacción no es válida")
                    check(reaction.matchesOwnerAndPost(uid, cleanPostId, cleanGroupId, cleanGenerationId)) {
                        "La reacción no corresponde a tu cuenta o al feed activo"
                    }
                    transaction.delete(reactionRef)
                }
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, null)
            Result.failure(e)
        }
    }

    suspend fun getOwnPublicPostLike(postId: String): Result<Boolean> {
        val cleanPostId = postId.trim()
        return try {
            require(cleanPostId.matches(Regex("^public_post_[a-f0-9]{32}$"))) {
                "La publicación pública no es válida"
            }
            val uid = requireUserId()
            require(uid.matches(Regex("^[a-zA-Z0-9_-]{1,128}$"))) {
                "La cuenta autenticada no es válida"
            }
            val reactionSnapshot = db.collection(PUBLIC_POSTS_COLLECTION)
                .document(cleanPostId)
                .collection(PUBLIC_POST_LIKES_SUBCOLLECTION)
                .document(uid)
                .get(Source.SERVER)
                .await()
            if (!reactionSnapshot.exists()) {
                Result.success(false)
            } else {
                val reaction = reactionSnapshot.toObject(
                    PublicPostLike::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                ) ?: error("La reacción pública no es válida")
                check(reaction.matchesOwnerAndPost(uid, cleanPostId)) {
                    "La reacción no corresponde a tu cuenta o publicación"
                }
                check(reaction.createdAt != null && reaction.updatedAt != null) {
                    "La reacción pública no tiene marcas temporales válidas"
                }
                Result.success(true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, null)
            Result.failure(e)
        }
    }

    suspend fun setOwnPublicPostLike(postId: String, liked: Boolean): Result<Unit> {
        val cleanPostId = postId.trim()
        return try {
            require(cleanPostId.matches(Regex("^public_post_[a-f0-9]{32}$"))) {
                "La publicación pública no es válida"
            }
            val uid = requireUserId()
            require(uid.matches(Regex("^[a-zA-Z0-9_-]{1,128}$"))) {
                "La cuenta autenticada no es válida"
            }
            val postRef = db.collection(PUBLIC_POSTS_COLLECTION).document(cleanPostId)
            val reactionRef = postRef.collection(PUBLIC_POST_LIKES_SUBCOLLECTION).document(uid)
            val actorProfileRef = db.collection(PUBLIC_PROFILES_COLLECTION).document(uid)
            val activityId = PublicSocialActivity.interactionActivityId(
                PublicSocialActivityType.LIKE,
                UUID.randomUUID().toString().replace("-", "")
            )
            db.runTransaction { transaction ->
                check(requireUserId() == uid) { "La cuenta autenticada cambió; vuelve a intentarlo" }
                val postSnapshot = transaction.get(postRef)
                val reactionSnapshot = transaction.get(reactionRef)
                check(postSnapshot.exists()) { "La publicación pública no es válida" }
                val post = postSnapshot.toValidPublicPost(cleanPostId)
                val shouldCreateActivity = liked && !reactionSnapshot.exists() && post.authorId != uid
                val eventKey = PublicSocialActivityDedupe.eventKey(
                    PublicSocialActivityType.LIKE,
                    post.authorId,
                    cleanPostId
                )
                val dedupeRef = if (shouldCreateActivity) {
                    db.collection(PublicSocialActivityDedupe.COLLECTION)
                        .document(uid)
                        .collection(PublicSocialActivityDedupe.EVENTS_SUBCOLLECTION)
                        .document(eventKey)
                } else null
                val dedupeSnapshot = dedupeRef?.let(transaction::get)
                if (dedupeSnapshot?.exists() == true) {
                    val dedupe = PublicSocialActivityDedupe.fromStoredFields(
                        dedupeSnapshot.id,
                        dedupeSnapshot.data.orEmpty()
                    )
                    check(dedupe.belongsTo(uid, eventKey)) { "La deduplicación de actividad no es válida" }
                }
                val actorProfileSnapshot = if (shouldCreateActivity && dedupeSnapshot?.exists() != true) {
                    transaction.get(actorProfileRef)
                } else null
                if (liked) {
                    if (!reactionSnapshot.exists()) {
                        transaction.set(reactionRef, PublicPostLike().toCreateMap(uid, cleanPostId))
                        if (shouldCreateActivity && dedupeSnapshot?.exists() != true) {
                            val actorName = actorProfileSnapshot
                                ?.toObject(PublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                                ?.takeIf { it.belongsTo(uid) }
                                ?.username
                                ?: PublicSocialActivity.PRIVATE_ACTOR_NAME
                            val activityRef = db.collection(PublicSocialActivity.COLLECTION)
                                .document(post.authorId)
                                .collection(PublicSocialActivity.ITEMS_SUBCOLLECTION)
                                .document(activityId)
                            transaction.set(
                                activityRef,
                                PublicSocialActivity.toInteractionCreateMap(
                                    activityId = activityId,
                                    targetId = post.authorId,
                                    actorId = uid,
                                    actorName = actorName,
                                    type = PublicSocialActivityType.LIKE,
                                    postAuthorId = post.authorId,
                                    postId = cleanPostId
                                )
                            )
                            transaction.set(
                                checkNotNull(dedupeRef),
                                PublicSocialActivityDedupe.toCreateMap(
                                    actorId = uid,
                                    type = PublicSocialActivityType.LIKE,
                                    targetId = post.authorId,
                                    postId = cleanPostId,
                                    activityId = activityId
                                )
                            )
                        }
                    } else {
                        val reaction = reactionSnapshot.toObject(
                            PublicPostLike::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        ) ?: error("La reacción pública no es válida")
                        check(reaction.matchesOwnerAndPost(uid, cleanPostId)) {
                            "La reacción no corresponde a tu cuenta o publicación"
                        }
                        check(reaction.createdAt != null && reaction.updatedAt != null) {
                            "La reacción pública no tiene marcas temporales válidas"
                        }
                    }
                } else if (reactionSnapshot.exists()) {
                    val reaction = reactionSnapshot.toObject(
                        PublicPostLike::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ) ?: error("La reacción pública no es válida")
                    check(reaction.matchesOwnerAndPost(uid, cleanPostId)) {
                        "La reacción no corresponde a tu cuenta o publicación"
                    }
                    check(reaction.createdAt != null && reaction.updatedAt != null) {
                        "La reacción pública no tiene marcas temporales válidas"
                    }
                    transaction.delete(reactionRef)
                }
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, null)
            Result.failure(e)
        }
    }

    fun observeSavedPublicPosts(
        pageSize: Int = SavedPostsPaging.PAGE_SIZE
    ): Flow<SavedPostsPage> {
        val userId = requireUserId()
        requireValidSavedPostsUserId(userId)
        require(pageSize in 1..SavedPostsPaging.PAGE_SIZE) { "El tamaño de página no es válido" }
        return savedPublicPostsQuery(userId, pageSize)
            .snapshots(MetadataChanges.INCLUDE)
            .map { snapshot -> snapshot.toSavedPublicPostsPage(userId, pageSize) }
    }

    suspend fun fetchOlderSavedPublicPostsPage(
        cursor: SavedPostsCursor?,
        pageSize: Int = SavedPostsPaging.PAGE_SIZE
    ): Result<SavedPostsPage> {
        return try {
            val userId = requireValidSavedPostsUserId(requireUserId())
            require(pageSize in 1..SavedPostsPaging.PAGE_SIZE) { "El tamaño de página no es válido" }
            require(cursor == null || (
                cursor.userId == userId &&
                    cursor.pageSize == pageSize &&
                    cursor.lastDocument.reference.parent.path == savedPublicPostsCollectionPath(userId)
                )
            ) { "El cursor ya no corresponde a la sesión activa" }
            val query = savedPublicPostsQuery(userId, pageSize)
            val pageQuery = cursor?.let { query.startAfter(it.lastDocument) } ?: query
            val snapshot = pageQuery.get(Source.SERVER).await()
            check(!snapshot.metadata.hasPendingWrites() && !snapshot.metadata.isFromCache) {
                "La página no tiene una frontera de servidor estable; vuelve a intentarlo"
            }
            Result.success(snapshot.toSavedPublicPostsPage(userId, pageSize))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, PRIVATE_SAVES_COLLECTION)
            Result.failure(e)
        }
    }

    suspend fun getOwnPublicPostSaved(postId: String): Result<Boolean> {
        return try {
            val cleanPostId = requireValidPublicPostDocumentId(postId)
            val userId = requireValidSavedPostsUserId(requireUserId())
            val snapshot = savedPublicPostsCollection(userId).document(cleanPostId)
                .get(Source.SERVER)
                .await()
            if (!snapshot.exists()) {
                Result.success(false)
            } else {
                snapshot.toValidSavedPublicPost(userId, cleanPostId)
                Result.success(true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, PRIVATE_SAVES_COLLECTION)
            Result.failure(e)
        }
    }

    suspend fun setOwnPublicPostSaved(postId: String, saved: Boolean): Result<Unit> {
        return try {
            val cleanPostId = requireValidPublicPostDocumentId(postId)
            val userId = requireValidSavedPostsUserId(requireUserId())
            val saveRef = savedPublicPostsCollection(userId).document(cleanPostId)
            val postRef = db.collection(PUBLIC_POSTS_COLLECTION).document(cleanPostId)
            db.runTransaction { transaction ->
                val savedSnapshot = transaction.get(saveRef)
                if (savedSnapshot.exists()) {
                    savedSnapshot.toValidSavedPublicPost(userId, cleanPostId)
                }
                if (saved) {
                    if (!savedSnapshot.exists()) {
                        val postSnapshot = transaction.get(postRef)
                        postSnapshot.toValidPublicPost(cleanPostId)
                        transaction.set(saveRef, PublicSavedPost.toCreateMap(userId, cleanPostId))
                    }
                } else if (savedSnapshot.exists()) {
                    // Deleting a stale reference is intentionally allowed even when its post is gone.
                    transaction.delete(saveRef)
                }
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, PRIVATE_SAVES_COLLECTION)
            Result.failure(e)
        }
    }

    fun observePublicPostComments(
        postId: String,
        parentCommentId: String = "",
        pageSize: Int = PublicPostCommentsPaging.PAGE_SIZE
    ): Flow<PublicPostCommentsPage> {
        val cleanPostId = requireValidPublicPostDocumentId(postId)
        val cleanParentId = requireValidPublicPostParentId(parentCommentId)
        val userId = requireUserId()
        return publicPostCommentsQuery(cleanPostId, cleanParentId, pageSize)
            .snapshots(MetadataChanges.INCLUDE)
            .mapLatest { snapshot -> snapshot.toPublicPostCommentsPage(userId, cleanPostId, cleanParentId, pageSize) }
    }

    fun observePublicSocialActivity(
        userId: String = requireUserId(),
        pageSize: Int = PublicSocialActivity.PAGE_SIZE
    ): Flow<PublicSocialActivityPage> {
        val cleanUid = userId.trim()
        check(cleanUid.isNotBlank() && cleanUid == requireUserId()) {
            "La cuenta autenticada cambió; vuelve a intentarlo"
        }
        return publicSocialActivityQuery(cleanUid, pageSize)
            .snapshots(MetadataChanges.INCLUDE)
            .mapLatest { snapshot ->
                check(cleanUid == requireUserId()) { "La cuenta autenticada cambió; vuelve a intentarlo" }
                snapshot.toPublicSocialActivityPage(cleanUid, pageSize)
            }
    }

    suspend fun fetchOlderPublicSocialActivityPage(
        cursor: PublicSocialActivityCursor,
        pageSize: Int = PublicSocialActivity.PAGE_SIZE
    ): Result<PublicSocialActivityPage> {
        return try {
            val userId = requireUserId()
            require(pageSize in 1..PublicSocialActivity.PAGE_SIZE) { "El tamaño de página no es válido" }
            require(
                cursor.userId == userId && cursor.pageSize == pageSize &&
                    cursor.lastDocument.reference.parent.path == publicSocialActivityCollectionPath(userId)
            ) { "El cursor ya no corresponde a la sesión o actividad activa" }

            val snapshot = publicSocialActivityQuery(userId, pageSize)
                .startAfter(cursor.lastDocument)
                .get(Source.SERVER)
                .await()
            check(!snapshot.metadata.hasPendingWrites() && !snapshot.metadata.isFromCache) {
                "La página no tiene una frontera de servidor estable; vuelve a intentarlo"
            }
            check(userId == requireUserId()) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            Result.success(snapshot.toPublicSocialActivityPage(userId, pageSize))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            handleFirestoreError(error, OperationType.LIST, PublicSocialActivity.COLLECTION)
            Result.failure(error)
        }
    }

    private fun publicSocialActivityQuery(userId: String, pageSize: Int): Query {
        require(pageSize in 1..PublicSocialActivity.PAGE_SIZE) { "El tamaño de página no es válido" }
        return publicSocialActivityCollection(userId)
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit(pageSize.toLong())
    }

    private fun publicSocialActivityCollection(userId: String): CollectionReference =
        db.collection(PublicSocialActivity.COLLECTION)
            .document(userId)
            .collection(PublicSocialActivity.ITEMS_SUBCOLLECTION)

    private fun publicSocialActivityCollectionPath(userId: String): String =
        "${PublicSocialActivity.COLLECTION}/$userId/${PublicSocialActivity.ITEMS_SUBCOLLECTION}"

    private fun QuerySnapshot.toPublicSocialActivityPage(
        userId: String,
        pageSize: Int
    ): PublicSocialActivityPage {
        val stableServerBoundary = !metadata.hasPendingWrites() && !metadata.isFromCache
        val activities = documents.mapNotNull { document ->
            runCatching {
                PublicSocialActivity.fromStoredFields(document.id, document.data.orEmpty())
            }.getOrNull()?.takeIf { it.belongsTo(userId) }
        }
        val hasMore = stableServerBoundary && documents.size == pageSize
        val nextCursor = if (hasMore) {
            documents.lastOrNull()?.let { PublicSocialActivityCursor(userId, pageSize, it) }
        } else {
            null
        }
        return PublicSocialActivityPage(activities, nextCursor, hasMore)
    }

    suspend fun markPublicSocialActivityRead(
        activityId: String,
        userId: String = requireUserId()
    ): Result<Unit> {
        val cleanUid = userId.trim()
        return try {
            check(cleanUid.isNotBlank() && cleanUid == requireUserId()) {
                "La cuenta autenticada cambió; vuelve a intentarlo"
            }
            require(activityId.matches(Regex("^public_activity_[a-z0-9_]{1,200}$"))) {
                "La actividad social no es válida"
            }
            val activityRef = db.collection(PublicSocialActivity.COLLECTION)
                .document(cleanUid)
                .collection(PublicSocialActivity.ITEMS_SUBCOLLECTION)
                .document(activityId)
            db.runTransaction { transaction ->
                check(cleanUid == requireUserId()) { "La cuenta autenticada cambió; vuelve a intentarlo" }
                val snapshot = transaction.get(activityRef)
                val activity = PublicSocialActivity.fromStoredFields(activityId, snapshot.data.orEmpty())
                check(activity.belongsTo(cleanUid)) { "La actividad no pertenece a esta cuenta" }
                if (activity.isUnread) transaction.update(activityRef, "readAt", FieldValue.serverTimestamp())
                Unit
            }.await()
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            handleFirestoreError(error, OperationType.UPDATE, PublicSocialActivity.COLLECTION)
            Result.failure(error)
        }
    }

    suspend fun markPublicSocialActivitiesRead(
        activityIds: List<String>,
        userId: String = requireUserId()
    ): Result<PublicSocialActivityReadBatchProgress> {
        val cleanUid = userId.trim()
        val readIds = linkedSetOf<String>()
        return try {
            check(cleanUid.isNotBlank() && cleanUid == requireUserId()) {
                "La cuenta autenticada cambió; vuelve a intentarlo"
            }
            val cleanIds = activityIds.map { it.trim() }.distinct()
            require(cleanIds.all { it.matches(Regex("^public_activity_[a-z0-9_]{1,200}$")) }) {
                "La actividad social no es válida"
            }
            val activityCollection = db.collection(PublicSocialActivity.COLLECTION)
                .document(cleanUid)
                .collection(PublicSocialActivity.ITEMS_SUBCOLLECTION)

            cleanIds.chunked(PUBLIC_SOCIAL_ACTIVITY_READ_BATCH_SIZE).forEach { chunk ->
                val batchReadIds = try {
                    db.runTransaction { transaction ->
                        check(cleanUid == requireUserId()) {
                            "La cuenta autenticada cambió; vuelve a intentarlo"
                        }
                        val snapshots = chunk.associateWith { id ->
                            transaction.get(activityCollection.document(id))
                        }
                        val toMarkRead = linkedSetOf<String>()
                        val alreadyRead = linkedSetOf<String>()
                        chunk.forEach { id ->
                            val snapshot = snapshots.getValue(id)
                            if (snapshot.exists()) {
                                val activity = PublicSocialActivity.fromStoredFields(id, snapshot.data.orEmpty())
                                check(activity.belongsTo(cleanUid)) {
                                    "La actividad no pertenece a esta cuenta"
                                }
                                if (activity.isUnread) toMarkRead += id
                                else alreadyRead += id
                            }
                        }
                        toMarkRead.forEach { id ->
                            transaction.update(activityCollection.document(id), "readAt", FieldValue.serverTimestamp())
                        }
                        alreadyRead + toMarkRead
                    }.await()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    handleFirestoreError(error, OperationType.UPDATE, PublicSocialActivity.COLLECTION)
                    return Result.success(PublicSocialActivityReadBatchProgress(readIds.toSet(), error))
                }
                readIds += batchReadIds
                check(cleanUid == requireUserId()) {
                    "La cuenta autenticada cambió; vuelve a intentarlo"
                }
            }
            Result.success(PublicSocialActivityReadBatchProgress(readIds.toSet()))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            handleFirestoreError(error, OperationType.UPDATE, PublicSocialActivity.COLLECTION)
            Result.failure(error)
        }
    }

    suspend fun fetchOlderPublicPostCommentsPage(
        postId: String,
        parentCommentId: String,
        cursor: PublicPostCommentCursor?,
        pageSize: Int = PublicPostCommentsPaging.PAGE_SIZE
    ): Result<PublicPostCommentsPage> {
        return try {
            val cleanPostId = requireValidPublicPostDocumentId(postId)
            val cleanParentId = requireValidPublicPostParentId(parentCommentId)
            val userId = requireUserId()
            require(cursor == null || (
                cursor.userId == userId &&
                    cursor.postId == cleanPostId &&
                    cursor.parentCommentId == cleanParentId &&
                    cursor.pageSize == pageSize &&
                    cursor.lastDocument.reference.parent.path == publicPostCommentIndexCollectionPath(cleanPostId, cleanParentId)
                )
            ) { "El cursor ya no corresponde a la sesión o conversación activa" }

            val query = publicPostCommentsQuery(cleanPostId, cleanParentId, pageSize)
            val pageQuery = cursor?.let { query.startAfter(it.lastDocument) } ?: query
            val snapshot = pageQuery.get(Source.SERVER).await()
            check(!snapshot.metadata.hasPendingWrites() && !snapshot.metadata.isFromCache) {
                "La página no tiene una frontera de servidor estable; vuelve a intentarlo"
            }
            Result.success(snapshot.toPublicPostCommentsPage(userId, cleanPostId, cleanParentId, pageSize))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, null)
            Result.failure(e)
        }
    }

    suspend fun createPublicPostComment(
        postId: String,
        text: String,
        parentCommentId: String = "",
        userId: String = requireUserId()
    ): Result<String> {
        return try {
            val cleanPostId = requireValidPublicPostDocumentId(postId)
            val cleanParentId = requireValidPublicPostParentId(parentCommentId)
            val cleanUid = userId.trim()
            check(cleanUid.isNotBlank() && cleanUid == requireUserId()) {
                "La cuenta autenticada cambió; vuelve a intentarlo"
            }
            val postRef = db.collection(PUBLIC_POSTS_COLLECTION).document(cleanPostId)
            val profileRef = db.collection(PUBLIC_PROFILES_COLLECTION).document(cleanUid)
            val parentRef = cleanParentId.takeIf { it.isNotEmpty() }?.let {
                postRef.collection(PUBLIC_POST_COMMENTS_SUBCOLLECTION).document(it)
            }
            val commentId = "public_comment_${UUID.randomUUID().toString().replace("-", "")}"
            val commentRef = publicPostCommentCollection(cleanPostId, cleanParentId).document(commentId)
            val commentIndexRef = publicPostCommentIndexCollection(cleanPostId, cleanParentId).document(commentId)
            val activityType = if (cleanParentId.isEmpty()) {
                PublicSocialActivityType.COMMENT
            } else {
                PublicSocialActivityType.REPLY
            }
            val createdId = db.runTransaction { transaction ->
                val postSnapshot = transaction.get(postRef)
                val profileSnapshot = transaction.get(profileRef)
                val parentSnapshot = parentRef?.let(transaction::get)
                val existingCommentSnapshot = transaction.get(commentRef)
                val existingIndexSnapshot = transaction.get(commentIndexRef)
                val post = postSnapshot.toValidPublicPost(cleanPostId)
                val profile = profileSnapshot.toValidPublicCommentProfile(cleanUid)
                check(!existingCommentSnapshot.exists() && !existingIndexSnapshot.exists()) {
                    "El identificador del comentario ya está en uso"
                }
                val parent = if (parentRef != null) {
                    checkNotNull(parentSnapshot).toValidPublicPostComment(cleanPostId, "")
                } else {
                    null
                }
                if (parent != null) {
                    check(parent.id == cleanParentId && !parent.isDeleted) {
                        "No se puede responder a un comentario eliminado o no válido"
                    }
                }
                val activityTargetId = parent?.authorId ?: post.authorId
                val activityRef = if (activityTargetId != cleanUid) {
                    db.collection(PublicSocialActivity.COLLECTION)
                        .document(activityTargetId)
                        .collection(PublicSocialActivity.ITEMS_SUBCOLLECTION)
                        .document(PublicSocialActivity.activityId(activityType, commentId, cleanParentId))
                } else {
                    null
                }
                transaction.set(
                    commentRef,
                    PublicPostComment().toCreateMap(
                        authenticatedUserId = cleanUid,
                        publicProfile = profile,
                        expectedPostId = cleanPostId,
                        replyToCommentId = cleanParentId,
                        commentText = text
                    )
                )
                transaction.set(commentIndexRef, PublicPostCommentIndex.toCreateMap(cleanPostId, cleanParentId))
                if (activityRef != null) {
                    transaction.set(
                        activityRef,
                        PublicSocialActivity.toCreateMap(
                            targetId = activityTargetId,
                            actorId = cleanUid,
                            actorName = profile.username,
                            type = activityType,
                            postAuthorId = post.authorId,
                            postId = cleanPostId,
                            commentId = commentId,
                            parentCommentId = cleanParentId
                        )
                    )
                }
                commentId
            }.await()
            Result.success(createdId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, "$PUBLIC_POSTS_COLLECTION/$postId/$PUBLIC_POST_COMMENTS_SUBCOLLECTION")
            Result.failure(e)
        }
    }

    suspend fun editPublicPostComment(
        postId: String,
        commentId: String,
        parentCommentId: String,
        text: String,
        userId: String = requireUserId()
    ): Result<Unit> = mutatePublicPostComment(
        postId = postId,
        commentId = commentId,
        parentCommentId = parentCommentId,
        userId = userId,
        operation = OperationType.UPDATE
    ) { transaction, commentRef, comment ->
        val cleanText = text.trim()
        require(cleanText.isNotBlank() && cleanText.length <= PublicPostCommentsPaging.MAX_TEXT_LENGTH) {
            "El comentario debe tener entre 1 y ${PublicPostCommentsPaging.MAX_TEXT_LENGTH} caracteres"
        }
        check(!comment.isDeleted) { "No se puede editar un comentario eliminado" }
        transaction.update(
            commentRef,
            mapOf("text" to cleanText, "updatedAt" to FieldValue.serverTimestamp())
        )
    }

    suspend fun softDeletePublicPostComment(
        postId: String,
        commentId: String,
        parentCommentId: String,
        userId: String = requireUserId()
    ): Result<Unit> = mutatePublicPostComment(
        postId = postId,
        commentId = commentId,
        parentCommentId = parentCommentId,
        userId = userId,
        operation = OperationType.UPDATE
    ) { transaction, commentRef, comment ->
        check(!comment.isDeleted) { "El comentario ya se ha retirado" }
        transaction.update(
            commentRef,
            mapOf(
                "text" to "",
                "isDeleted" to true,
                "removedBy" to userId.trim(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
        )
    }

    suspend fun softDeletePublicPostCommentAsPostAuthor(
        postId: String,
        commentId: String,
        parentCommentId: String,
        userId: String = requireUserId()
    ): Result<Unit> = mutatePublicPostComment(
        postId = postId,
        commentId = commentId,
        parentCommentId = parentCommentId,
        userId = userId,
        operation = OperationType.UPDATE,
        requirePostAuthor = true
    ) { transaction, commentRef, comment ->
        check(!comment.isDeleted) { "El comentario ya se ha retirado" }
        transaction.update(
            commentRef,
            mapOf(
                "text" to "",
                "isDeleted" to true,
                "removedBy" to userId.trim(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
        )
    }

    private suspend fun mutatePublicPostComment(
        postId: String,
        commentId: String,
        parentCommentId: String,
        userId: String,
        operation: OperationType,
        requirePostAuthor: Boolean = false,
        update: (com.google.firebase.firestore.Transaction, com.google.firebase.firestore.DocumentReference, PublicPostComment) -> Unit
    ): Result<Unit> {
        return try {
            val cleanPostId = requireValidPublicPostDocumentId(postId)
            val cleanCommentId = requireValidPublicPostCommentDocumentId(commentId)
            val cleanParentId = requireValidPublicPostParentId(parentCommentId)
            val cleanUid = userId.trim()
            check(cleanUid.isNotBlank() && cleanUid == requireUserId()) {
                "La cuenta autenticada cambió; vuelve a intentarlo"
            }
            val postRef = db.collection(PUBLIC_POSTS_COLLECTION).document(cleanPostId)
            val commentRef = publicPostCommentCollection(cleanPostId, cleanParentId).document(cleanCommentId)
            val commentIndexRef = publicPostCommentIndexCollection(cleanPostId, cleanParentId).document(cleanCommentId)
            val parentRef = cleanParentId.takeIf { it.isNotEmpty() }?.let {
                postRef.collection(PUBLIC_POST_COMMENTS_SUBCOLLECTION).document(it)
            }
            db.runTransaction { transaction ->
                val postSnapshot = transaction.get(postRef)
                val commentSnapshot = transaction.get(commentRef)
                val commentIndexSnapshot = transaction.get(commentIndexRef)
                val parentSnapshot = parentRef?.let(transaction::get)
                val post = postSnapshot.toValidPublicPost(cleanPostId)
                val comment = commentSnapshot.toValidPublicPostComment(cleanPostId, cleanParentId)
                val commentIndex = commentIndexSnapshot.data?.let { fields ->
                    parsePublicPostCommentIndex(cleanCommentId, cleanPostId, cleanParentId, fields)
                } ?: error("El índice del comentario no es válido")
                check(commentIndex.matches(comment)) { "El índice del comentario no coincide con su contenido" }
                check(comment.id == cleanCommentId) { "El comentario no es válido" }
                if (requirePostAuthor) {
                    check(post.authorId == cleanUid && comment.authorId != cleanUid) {
                        "Solo quien publicó puede retirar comentarios ajenos"
                    }
                } else {
                    check(comment.authorId == cleanUid) {
                        "Solo puedes modificar tus propios comentarios"
                    }
                }
                if (parentRef != null) {
                    checkNotNull(parentSnapshot).toValidPublicPostComment(cleanPostId, "")
                }
                update(transaction, commentRef, comment)
                transaction.update(commentIndexRef, "updatedAt", FieldValue.serverTimestamp())
                Unit
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, operation, "$PUBLIC_POSTS_COLLECTION/$postId/$PUBLIC_POST_COMMENTS_SUBCOLLECTION/$commentId")
            Result.failure(e)
        }
    }

    suspend fun submitPublicContentReport(
        target: PublicContentReportTarget,
        reason: PublicContentReportReason,
        userId: String = requireUserId()
    ): Result<PublicContentReportSubmission> {
        return try {
            require(target.isValid()) { "El contenido que quieres denunciar no es válido" }
            val cleanUid = userId.trim()
            check(cleanUid.isNotBlank() && cleanUid == requireUserId()) {
                "La cuenta autenticada cambió; vuelve a intentarlo"
            }
            val reportRef = db.collection(PublicContentReport.COLLECTION)
                .document(cleanUid)
                .collection(PublicContentReport.POSTS_SUBCOLLECTION)
                .document(target.postId)
                .let { postReportRef ->
                    val commentId = target.commentId
                    if (commentId == null) {
                        postReportRef
                    } else {
                        val commentReports = postReportRef.collection(PublicContentReport.COMMENTS_SUBCOLLECTION)
                        if (target.parentCommentId.isEmpty()) {
                            commentReports.document(commentId)
                        } else {
                            commentReports.document(target.parentCommentId)
                                .collection(PublicContentReport.REPLIES_SUBCOLLECTION)
                                .document(commentId)
                        }
                    }
                }
            val submission = db.runTransaction { transaction ->
                if (transaction.get(reportRef).exists()) {
                    PublicContentReportSubmission.ALREADY_SUBMITTED
                } else {
                    transaction.set(reportRef, PublicContentReport.toCreateMap(cleanUid, reason))
                    PublicContentReportSubmission.SUBMITTED
                }
            }.await()
            Result.success(submission)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(
                e,
                OperationType.CREATE,
                "${PublicContentReport.COLLECTION}/$userId/${PublicContentReport.POSTS_SUBCOLLECTION}/${target.postId}"
            )
            Result.failure(e)
        }
    }

    suspend fun submitPublicAccountReport(
        target: PublicAccountReportTarget,
        reason: PublicContentReportReason,
        userId: String = requireUserId()
    ): Result<PublicContentReportSubmission> {
        return try {
            require(target.isValid()) { "La cuenta que quieres denunciar no es válida" }
            val cleanUid = userId.trim()
            check(cleanUid.isNotBlank() && cleanUid == requireUserId()) {
                "La cuenta autenticada cambió; vuelve a intentarlo"
            }
            require(target.accountId != cleanUid) { "No puedes denunciar tu propia cuenta" }
            val reportRef = db.collection(PublicContentReport.COLLECTION)
                .document(cleanUid)
                .collection(PublicContentReport.ACCOUNTS_SUBCOLLECTION)
                .document(target.accountId)
            val submission = db.runTransaction { transaction ->
                if (transaction.get(reportRef).exists()) {
                    PublicContentReportSubmission.ALREADY_SUBMITTED
                } else {
                    transaction.set(reportRef, PublicContentReport.toCreateMap(cleanUid, reason))
                    PublicContentReportSubmission.SUBMITTED
                }
            }.await()
            Result.success(submission)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(
                e,
                OperationType.CREATE,
                "${PublicContentReport.COLLECTION}/$userId/${PublicContentReport.ACCOUNTS_SUBCOLLECTION}/${target.accountId}"
            )
            Result.failure(e)
        }
    }

    fun observeGroupPostComments(
        postId: String,
        groupId: String,
        generationId: String,
        parentCommentId: String = "",
        pageSize: Int = GroupPostCommentsPaging.PAGE_SIZE
    ): Flow<GroupPostCommentsPage> {
        val cleanPostId = requireValidSocialDocumentId(postId, "La publicación no es válida")
        val cleanGroupId = requireValidSocialDocumentId(groupId, "El grupo activo no es válido")
        val cleanGenerationId = requireCurrentGroupGenerationId(cleanGroupId, generationId)
        val cleanParentId = requireValidSocialParentId(parentCommentId)
        val userId = requireUserId()
        return groupPostCommentsQuery(
            cleanPostId,
            cleanGroupId,
            cleanGenerationId,
            cleanParentId,
            pageSize
        ).snapshots(MetadataChanges.INCLUDE).map { snapshot ->
            snapshot.toGroupPostCommentsPage(
                userId,
                cleanPostId,
                cleanGroupId,
                cleanGenerationId,
                cleanParentId,
                pageSize
            )
        }
    }

    suspend fun createGroupPostComment(
        postId: String,
        groupId: String,
        generationId: String,
        authorName: String,
        text: String,
        parentCommentId: String = "",
        userId: String = requireUserId()
    ): Result<String> = runCatching {
        val cleanPostId = requireValidSocialDocumentId(postId, "La publicación no es válida")
        val cleanGroupId = requireValidSocialDocumentId(groupId, "El grupo activo no es válido")
        val cleanGenerationId = requireCurrentGroupGenerationId(cleanGroupId, generationId)
        val cleanParentId = requireValidSocialParentId(parentCommentId)
        check(userId.isNotBlank() && userId == requireUserId()) {
            "La cuenta autenticada cambió; vuelve a intentarlo"
        }
        val commentId = "comment_${UUID.randomUUID().toString().replace("-", "").take(20)}"
        val commentRef = groupPostCommentCollection(cleanPostId, cleanParentId).document(commentId)
        try {
            commentRef.set(
                GroupPostComment().toCreateMap(
                    authenticatedUid = userId,
                    authenticatedDisplayName = authorName,
                    expectedPostId = cleanPostId,
                    expectedGroupId = cleanGroupId,
                    expectedGenerationId = cleanGenerationId,
                    replyToCommentId = cleanParentId,
                    commentText = text
                )
            ).await()
            commentId
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, commentRef.path)
            throw e
        }
    }

    suspend fun fetchOlderGroupPostCommentsPage(
        postId: String,
        groupId: String,
        generationId: String,
        parentCommentId: String,
        cursor: GroupPostCommentCursor?,
        pageSize: Int = GroupPostCommentsPaging.PAGE_SIZE
    ): Result<GroupPostCommentsPage> {
        return try {
            val cleanPostId = requireValidSocialDocumentId(postId, "La publicación no es válida")
            val cleanGroupId = requireValidSocialDocumentId(groupId, "El grupo activo no es válido")
            val cleanGenerationId = requireCurrentGroupGenerationId(cleanGroupId, generationId)
            val cleanParentId = requireValidSocialParentId(parentCommentId)
            val userId = requireUserId()
            require(cursor == null || (
                cursor.userId == userId &&
                    cursor.postId == cleanPostId &&
                    cursor.groupId == cleanGroupId &&
                    cursor.generationId == cleanGenerationId &&
                    cursor.parentCommentId == cleanParentId &&
                    cursor.pageSize == pageSize
                )
            ) { "El cursor ya no corresponde a la sesión o conversación activa" }

            val query = groupPostCommentsQuery(
                cleanPostId,
                cleanGroupId,
                cleanGenerationId,
                cleanParentId,
                pageSize
            )
            val pageQuery = cursor?.let { query.startAfter(it.lastDocument) } ?: query
            val snapshot = pageQuery.get(Source.SERVER).await()
            check(!snapshot.metadata.hasPendingWrites() && !snapshot.metadata.isFromCache) {
                "La página no tiene una frontera de servidor estable; vuelve a intentarlo"
            }
            Result.success(
                snapshot.toGroupPostCommentsPage(
                    userId,
                    cleanPostId,
                    cleanGroupId,
                    cleanGenerationId,
                    cleanParentId,
                    pageSize
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun softDeleteGroupPostComment(
        postId: String,
        groupId: String,
        generationId: String,
        commentId: String,
        parentCommentId: String,
        userId: String = requireUserId()
    ): Result<Unit> = runCatching {
        val cleanPostId = requireValidSocialDocumentId(postId, "La publicación no es válida")
        val cleanGroupId = requireValidSocialDocumentId(groupId, "El grupo activo no es válido")
        val cleanGenerationId = requireCurrentGroupGenerationId(cleanGroupId, generationId)
        val cleanCommentId = requireValidSocialDocumentId(commentId, "El comentario no es válido")
        val cleanParentId = requireValidSocialParentId(parentCommentId)
        check(userId.isNotBlank() && userId == requireUserId()) {
            "La cuenta autenticada cambió; vuelve a intentarlo"
        }
        val commentRef = groupPostCommentCollection(cleanPostId, cleanParentId).document(cleanCommentId)
        try {
            db.runTransaction { transaction ->
                val snapshot = transaction.get(commentRef)
                if (!snapshot.exists()) return@runTransaction Unit
                val comment = snapshot.toObject(GroupPostComment::class.java)
                    ?: error("El comentario no es válido")
                check(comment.authorId == userId &&
                    comment.id == cleanCommentId &&
                    comment.postId == cleanPostId &&
                    comment.groupId == cleanGroupId &&
                    comment.groupGenerationId == cleanGenerationId &&
                    comment.parentCommentId == cleanParentId &&
                    !comment.isDeleted
                ) { "Solo puedes borrar tu propio comentario activo" }
                transaction.update(
                    commentRef,
                    mapOf(
                        "text" to "",
                        "isDeleted" to true,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                Unit
            }.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, commentRef.path)
            throw e
        }
    }

    suspend fun editGroupPostComment(
        postId: String,
        groupId: String,
        generationId: String,
        commentId: String,
        parentCommentId: String,
        text: String,
        userId: String = requireUserId()
    ): Result<Unit> = runCatching {
        val cleanPostId = requireValidSocialDocumentId(postId, "La publicación no es válida")
        val cleanGroupId = requireValidSocialDocumentId(groupId, "El grupo activo no es válido")
        requireCurrentGroupGenerationId(cleanGroupId, generationId)
        val cleanCommentId = requireValidSocialDocumentId(commentId, "El comentario no es válido")
        val cleanParentId = requireValidSocialParentId(parentCommentId)
        val cleanText = text.trim().take(GroupPostCommentsPaging.MAX_TEXT_LENGTH)
        require(cleanText.isNotBlank()) { "El comentario no puede estar vacío" }
        check(userId.isNotBlank() && userId == requireUserId()) {
            "La cuenta autenticada cambió; vuelve a intentarlo"
        }
        val commentRef = groupPostCommentCollection(cleanPostId, cleanParentId).document(cleanCommentId)
        try {
            commentRef.update(
                mapOf(
                    "text" to cleanText,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, commentRef.path)
            throw e
        }
    }

    private fun groupPostsQuery(groupId: String, generationId: String, pageSize: Int): Query {
        require(pageSize in 1..GroupFeedPaging.PAGE_SIZE) { "El tamaño de página no es válido" }
        return db.collection(GROUP_POSTS_COLLECTION)
            .whereEqualTo("groupId", groupId)
            .whereEqualTo("groupGenerationId", generationId)
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit((pageSize + 1).coerceAtMost(GroupFeedPaging.MAX_QUERY_SIZE).toLong())
    }

    private fun groupPostCommentsQuery(
        postId: String,
        groupId: String,
        generationId: String,
        parentCommentId: String,
        pageSize: Int
    ): Query {
        require(pageSize in 1..GroupPostCommentsPaging.PAGE_SIZE) { "El tamaño de página no es válido" }
        return groupPostCommentCollection(postId, parentCommentId)
            .whereEqualTo("schemaVersion", GroupPostComment.CURRENT_SCHEMA_VERSION)
            .whereEqualTo("postId", postId)
            .whereEqualTo("groupId", groupId)
            .whereEqualTo("groupGenerationId", generationId)
            .whereEqualTo("parentCommentId", parentCommentId)
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit((pageSize + 1).coerceAtMost(GroupPostCommentsPaging.MAX_QUERY_SIZE).toLong())
    }

    private fun groupPostCommentCollection(postId: String, parentCommentId: String): CollectionReference {
        val comments = db.collection(GROUP_POSTS_COLLECTION)
            .document(postId)
            .collection(GROUP_POST_COMMENTS_SUBCOLLECTION)
        return if (parentCommentId.isBlank()) comments else {
            comments.document(parentCommentId).collection(GROUP_POST_COMMENT_REPLIES_SUBCOLLECTION)
        }
    }

    private fun QuerySnapshot.toGroupPostsPage(
        userId: String,
        groupId: String,
        generationId: String,
        pageSize: Int
    ): GroupPostsPage {
        val visibleDocuments = documents.take(pageSize)
        val hasStableServerBoundary = !metadata.hasPendingWrites() && !metadata.isFromCache
        val posts = visibleDocuments.mapNotNull { document ->
            document.toObject(
                GroupPost::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            )
        }
        val nextCursor = visibleDocuments.lastOrNull()?.takeIf { hasStableServerBoundary }?.let { lastDocument ->
            GroupPostCursor(userId, groupId, generationId, pageSize, lastDocument)
        }
        return GroupPostsPage(
            posts = posts,
            nextCursor = nextCursor,
            hasMore = hasStableServerBoundary && documents.size > pageSize
        )
    }

    private fun DocumentSnapshot.toValidGroupPostForEdit(
        postId: String,
        userId: String,
        groupId: String,
        generationId: String
    ): GroupPost {
        val storedFields = data ?: throw IllegalStateException("La publicación ya no está disponible")
        check(storedFields.keys == setOf(
            "authorId", "authorName", "groupId", "groupGenerationId", "text", "createdAt", "updatedAt"
        )) { "La publicación no tiene un esquema válido" }
        val post = toObject(
            GroupPost::class.java,
            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
        ) ?: throw IllegalStateException("La publicación no es válida")
        check(id == postId && post.id == postId && post.authorId == userId) {
            "Solo puedes editar tus propias publicaciones disponibles"
        }
        check(post.belongsToGeneration(groupId, generationId)) {
            "La publicación no pertenece a la generación actual del grupo"
        }
        check(post.authorName.isNotBlank() && post.authorName.length <= 80 &&
            post.text.isNotBlank() && post.text.trim() == post.text && post.text.length <= 2000 &&
            post.createdAt != null && post.updatedAt != null
        ) { "La publicación no tiene datos válidos para editar" }
        return post
    }

    private fun QuerySnapshot.toGroupPostCommentsPage(
        userId: String,
        postId: String,
        groupId: String,
        generationId: String,
        parentCommentId: String,
        pageSize: Int
    ): GroupPostCommentsPage {
        val visibleDocuments = documents.take(pageSize)
        val hasStableServerBoundary = !metadata.hasPendingWrites() && !metadata.isFromCache
        val comments = visibleDocuments.mapNotNull { document ->
            document.toObject(
                GroupPostComment::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            )?.takeIf {
                it.belongsToConversation(postId, groupId, generationId, parentCommentId)
            }
        }
        val nextCursor = visibleDocuments.lastOrNull()
            ?.takeIf { hasStableServerBoundary }
            ?.let { lastDocument ->
                GroupPostCommentCursor(
                    userId,
                    postId,
                    groupId,
                    generationId,
                    parentCommentId,
                    pageSize,
                    lastDocument
                )
            }
        return GroupPostCommentsPage(
            comments = comments,
            nextCursor = nextCursor,
            hasMore = hasStableServerBoundary && documents.size > pageSize
        )
    }

    private fun publicPostCommentsQuery(
        postId: String,
        parentCommentId: String,
        pageSize: Int
    ): Query {
        require(pageSize in 1..PublicPostCommentsPaging.PAGE_SIZE) { "El tamaño de página no es válido" }
        return publicPostCommentIndexCollection(postId, parentCommentId)
            .whereEqualTo("schemaVersion", PublicPostComment.CURRENT_SCHEMA_VERSION)
            .whereEqualTo("postId", postId)
            .whereEqualTo("parentCommentId", parentCommentId)
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit((pageSize + 1).coerceAtMost(PublicPostCommentsPaging.MAX_QUERY_SIZE).toLong())
    }

    private fun publicPostCommentCollection(postId: String, parentCommentId: String): CollectionReference {
        val roots = db.collection(PUBLIC_POSTS_COLLECTION)
            .document(postId)
            .collection(PUBLIC_POST_COMMENTS_SUBCOLLECTION)
        return if (parentCommentId.isEmpty()) roots else {
            roots.document(parentCommentId).collection(PUBLIC_POST_COMMENT_REPLIES_SUBCOLLECTION)
        }
    }

    private fun publicPostCommentIndexCollection(postId: String, parentCommentId: String): CollectionReference {
        val conversationId = parentCommentId.ifEmpty { PUBLIC_POST_COMMENT_ROOT_CONVERSATION_ID }
        return db.collection(PUBLIC_POSTS_COLLECTION)
            .document(postId)
            .collection(PUBLIC_POST_COMMENT_INDEXES_SUBCOLLECTION)
            .document(conversationId)
            .collection(PUBLIC_POST_COMMENT_INDEX_ENTRIES_SUBCOLLECTION)
    }

    private fun publicPostCommentIndexCollectionPath(postId: String, parentCommentId: String): String {
        val conversationId = parentCommentId.ifEmpty { PUBLIC_POST_COMMENT_ROOT_CONVERSATION_ID }
        return "$PUBLIC_POSTS_COLLECTION/$postId/$PUBLIC_POST_COMMENT_INDEXES_SUBCOLLECTION/$conversationId/$PUBLIC_POST_COMMENT_INDEX_ENTRIES_SUBCOLLECTION"
    }

    private fun publicPostCommentCollectionPath(postId: String, parentCommentId: String): String =
        if (parentCommentId.isEmpty()) "$PUBLIC_POSTS_COLLECTION/$postId/$PUBLIC_POST_COMMENTS_SUBCOLLECTION"
        else "$PUBLIC_POSTS_COLLECTION/$postId/$PUBLIC_POST_COMMENTS_SUBCOLLECTION/$parentCommentId/$PUBLIC_POST_COMMENT_REPLIES_SUBCOLLECTION"

    private suspend fun QuerySnapshot.toPublicPostCommentsPage(
        userId: String,
        postId: String,
        parentCommentId: String,
        pageSize: Int
    ): PublicPostCommentsPage {
        val visibleDocuments = documents.take(pageSize)
        val stableServerBoundary = !metadata.hasPendingWrites() && !metadata.isFromCache
        val indexedDocuments = visibleDocuments.mapNotNull { document ->
            document.data?.let { fields ->
                parsePublicPostCommentIndex(document.id, postId, parentCommentId, fields)
                    ?.let { index -> document to index }
            }
        }
        val comments = coroutineScope {
            indexedDocuments.map { (document, index) ->
                async {
                    val commentSnapshot = try {
                        publicPostCommentCollection(postId, parentCommentId)
                            .document(document.id)
                            .get(Source.SERVER)
                            .await()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (e.isFirestorePermissionDenied()) return@async null
                        throw e
                    }
                    val comment = commentSnapshot.data?.let { fields ->
                        parsePublicPostComment(document.id, postId, parentCommentId, fields)
                    }
                    comment?.takeIf(index::matches)
                }
            }.awaitAll().filterNotNull()
        }
        val nextCursor = visibleDocuments.lastOrNull()
            ?.takeIf { stableServerBoundary }
            ?.let { lastDocument -> PublicPostCommentCursor(userId, postId, parentCommentId, pageSize, lastDocument) }
        return PublicPostCommentsPage(
            comments = comments,
            nextCursor = nextCursor,
            hasMore = stableServerBoundary && documents.size > pageSize
        )
    }

    private fun savedPublicPostsQuery(userId: String, pageSize: Int): Query {
        require(pageSize in 1..SavedPostsPaging.PAGE_SIZE) { "El tamaño de página no es válido" }
        return savedPublicPostsCollection(userId)
            .whereEqualTo("schemaVersion", PublicSavedPost.CURRENT_SCHEMA_VERSION)
            .whereEqualTo("userId", userId)
            .orderBy("savedAt", Query.Direction.DESCENDING)
            .limit((pageSize + 1).toLong())
    }

    private fun savedPublicPostsCollection(userId: String): CollectionReference =
        db.collection(PRIVATE_SAVES_COLLECTION)
            .document(userId)
            .collection(PRIVATE_SAVED_PUBLIC_POSTS_SUBCOLLECTION)

    private fun savedPublicPostsCollectionPath(userId: String): String =
        "$PRIVATE_SAVES_COLLECTION/$userId/$PRIVATE_SAVED_PUBLIC_POSTS_SUBCOLLECTION"

    private suspend fun QuerySnapshot.toSavedPublicPostsPage(
        userId: String,
        pageSize: Int
    ): SavedPostsPage {
        val visibleDocuments = documents.take(pageSize)
        val stableServerBoundary = !metadata.hasPendingWrites() && !metadata.isFromCache
        val items = coroutineScope {
            visibleDocuments.map { savedDocument ->
                async { savedDocument.toSavedPublicPostItem(userId) }
            }.awaitAll()
        }
        val hasMore = stableServerBoundary && documents.size > pageSize
        val nextCursor = visibleDocuments.lastOrNull()
            ?.takeIf { hasMore }
            ?.let { lastDocument -> SavedPostsCursor(userId, pageSize, lastDocument) }
        return SavedPostsPage(
            items = items,
            nextCursor = nextCursor,
            hasMore = hasMore
        )
    }

    private suspend fun DocumentSnapshot.toSavedPublicPostItem(userId: String): SavedPostItem {
        val savedPost = toValidSavedPublicPost(userId, id)
        val postSnapshot = try {
            db.collection(PUBLIC_POSTS_COLLECTION)
                .document(savedPost.postId)
                .get(Source.SERVER)
                .await()
        } catch (e: FirebaseFirestoreException) {
            // The public post's get rule intentionally rejects deleted or malformed posts.
            // A denied get is represented as an unavailable saved item only while the same
            // authenticated account is still active; other failures remain visible.
            if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED &&
                FirebaseAuth.getInstance().currentUser?.uid == userId
            ) {
                return SavedPostItem(postId = savedPost.postId)
            }
            throw e
        }
        check(FirebaseAuth.getInstance().currentUser?.uid == userId) {
            "La cuenta autenticada cambió; vuelve a cargar tus guardados"
        }
        if (!postSnapshot.exists()) return SavedPostItem(postId = savedPost.postId)
        return SavedPostItem(postId = savedPost.postId, post = postSnapshot.toValidPublicPost(savedPost.postId))
    }

    private fun DocumentSnapshot.toValidPublicPost(postId: String): PublicPost {
        require(data?.keys == PUBLIC_POST_FIELDS || data?.keys == PUBLIC_POST_IMAGE_FIELDS ||
            data?.keys == PUBLIC_POST_VIDEO_FIELDS) {
            "La publicación pública contiene campos no válidos"
        }
        val post = toObject(PublicPost::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            ?: error("La publicación pública no es válida")
        require(post.id == postId && post.isValidPublicPost() && post.createdAt != null &&
            post.updatedAt != null && post.updatedAt >= post.createdAt) {
            "La publicación pública no es válida o ya no está disponible"
        }
        return post
    }

    private fun DocumentSnapshot.toValidPublicStoryShare(authorId: String): PublicStoryShare {
        val fields = data ?: error("La historia pública no contiene campos")
        val share = PublicStoryShare.fromStoredFields(id, fields)
        require(share.belongsTo(authorId)) { "La historia pública no pertenece a este autor" }
        return share
    }

    private fun DocumentSnapshot.toValidPublicCommentProfile(userId: String): PublicProfile {
        require(data?.keys == PUBLIC_PROFILE_FIELDS) { "El perfil público contiene campos no válidos" }
        val profile = toObject(PublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            ?: error("El perfil público no está disponible")
        require(profile.belongsTo(userId) && isValidPublicHandleForRepository(profile.username) &&
            profile.usernameLower == profile.username.lowercase(Locale.ROOT) &&
            profile.bio.length <= PublicProfile.MAX_BIO_LENGTH &&
            PublicProfile.sanitizePublicAvatarUrl(profile.avatarUrl) == profile.avatarUrl &&
            profile.createdAt != null && profile.updatedAt != null && profile.updatedAt >= profile.createdAt) {
            "Activa un perfil público válido para comentar"
        }
        return profile
    }

    private fun DocumentSnapshot.toValidPublicPostComment(
        postId: String,
        parentCommentId: String
    ): PublicPostComment {
        val comment = data?.let { fields -> parsePublicPostComment(id, postId, parentCommentId, fields) }
        requireNotNull(comment) {
            "El comentario público no pertenece a esta conversación"
        }
        return comment
    }

    private fun DocumentSnapshot.toValidSavedPublicPost(userId: String, postId: String): PublicSavedPost {
        require(data?.keys == PRIVATE_SAVED_PUBLIC_POST_FIELDS) {
            "El guardado privado contiene campos no válidos"
        }
        val savedPost = toObject(
            PublicSavedPost::class.java,
            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
        ) ?: error("El guardado privado no es válido")
        require(savedPost.belongsTo(userId, postId)) { "El guardado no corresponde a la cuenta activa" }
        return savedPost
    }

    private fun requireValidPublicPostDocumentId(value: String): String = value.trim().also {
        require(it.matches(Regex("^public_post_[a-f0-9]{32}$"))) { "La publicación pública no es válida" }
    }

    private fun requireValidSavedPostsUserId(value: String): String = value.trim().also {
        require(it.matches(Regex("^[a-zA-Z0-9_-]{1,128}$"))) { "La cuenta autenticada no es válida" }
    }

    private fun requireValidPublicPostParentId(value: String): String = value.trim().also {
        require(it.isEmpty() || isValidPublicPostCommentId(it)) { "El comentario al que respondes no es válido" }
    }

    private fun requireValidPublicPostCommentDocumentId(value: String): String = value.trim().also {
        require(isValidPublicPostCommentId(it)) { "El comentario público no es válido" }
    }

    private fun isValidPublicHandleForRepository(value: String): Boolean =
        value.matches(Regex("^[a-zA-Z0-9_.-]{2,60}$"))

    // --- 1. User Profile ---
    fun observeUserProfile(userId: String = requireUserId()): Flow<UserProfile?> {
        return db.collection(USERS_COLLECTION)
            .document(userId)
            .snapshots()
            .map { snapshot ->
                if (snapshot.exists()) {
                    snapshot.toObject(
                        UserProfile::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                } else {
                    null
                }
            }
    }

    suspend fun getUserProfile(userId: String = requireUserId()): Result<UserProfile?> = runCatching {
        val docRef = db.collection(USERS_COLLECTION).document(userId)
        try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                snap.toObject(UserProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            } else {
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, docRef.path)
            throw e
        }
    }

    suspend fun saveUserProfile(profile: UserProfile, userId: String = requireUserId()): Result<Unit> = runCatching {
        check(requireUserId() == userId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
        val docRef = db.collection(USERS_COLLECTION).document(userId)
        val publicProfileRef = db.collection(PUBLIC_PROFILES_COLLECTION).document(userId)
        val publicHandleCollection = db.collection(PUBLIC_PROFILE_HANDLES_COLLECTION)
        try {
            db.runTransaction { tx ->
                val snap = tx.get(docRef)
                val publicProfileSnap = tx.get(publicProfileRef)
                val publicProjection = if (publicProfileSnap.exists()) {
                    PublicProfile.fromPrivateProfile(
                        profile,
                        userId,
                        publicProfileSnap.getTimestamp("createdAt") ?: FieldValue.serverTimestamp()
                    )
                } else null
                val newHandle = publicProjection?.get("usernameLower") as? String
                val oldHandle = publicProfileSnap.getString("usernameLower").orEmpty()
                val newHandleRef = newHandle?.let(publicHandleCollection::document)
                val newHandleSnap = newHandleRef?.let(tx::get)
                val oldHandleRef = oldHandle
                    .takeIf { it.isNotBlank() && it != newHandle && it.matches(Regex("^[a-zA-Z0-9_.-]{2,60}$")) }
                    ?.let(publicHandleCollection::document)
                val oldHandleSnap = oldHandleRef?.let(tx::get)

                if (snap.exists()) {
                    tx.update(docRef, profile.toUpdateMap())
                } else {
                    tx.set(docRef, profile.toCreateMap(userId))
                }
                if (publicProjection != null && newHandle != null && newHandleRef != null) {
                    if (newHandleSnap?.exists() == true) {
                        val existingHandle = newHandleSnap.toObject(PublicProfileHandle::class.java)
                        check(existingHandle?.belongsTo(newHandle, userId) == true) {
                            "Ese nombre público ya está en uso"
                        }
                    }
                    if (oldHandleSnap?.exists() == true && oldHandleRef != null) {
                        val existingOldHandle = oldHandleSnap.toObject(PublicProfileHandle::class.java)
                        if (existingOldHandle?.belongsTo(oldHandle, userId) == true) tx.delete(oldHandleRef)
                    }
                    if (newHandleSnap?.exists() != true) {
                        tx.set(newHandleRef, PublicProfileHandle.toCreateMap(newHandle, userId))
                    }
                    tx.set(publicProfileRef, publicProjection)
                }
            }.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            throw e
        }
    }

    fun observePublicProfile(userId: String = requireUserId()): Flow<PublicProfile?> {
        val cleanUserId = requireValidSocialDocumentId(userId, "La cuenta no es válida")
        return db.collection(PUBLIC_PROFILES_COLLECTION)
            .document(cleanUserId)
            .snapshots()
            .map { snapshot ->
                if (!snapshot.exists()) null else snapshot.toObject(
                    PublicProfile::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )?.takeIf { it.belongsTo(cleanUserId) }
            }
    }

    suspend fun setPublicProfileEnabled(
        enabled: Boolean,
        userId: String = requireUserId()
    ): Result<Unit> {
        val cleanUserId = requireValidSocialDocumentId(userId, "La cuenta no es válida")
        return try {
            check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            val privateProfileRef = db.collection(USERS_COLLECTION).document(cleanUserId)
            val publicProfileRef = db.collection(PUBLIC_PROFILES_COLLECTION).document(cleanUserId)
            val publicHandleCollection = db.collection(PUBLIC_PROFILE_HANDLES_COLLECTION)
            db.runTransaction { tx ->
                val publicSnapshot = tx.get(publicProfileRef)
                if (enabled) {
                    val privateSnapshot = tx.get(privateProfileRef)
                    val privateProfile = privateSnapshot.toObject(
                        UserProfile::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ) ?: error("Guarda primero los datos de tu perfil")
                    val createdAt = publicSnapshot.getTimestamp("createdAt") ?: FieldValue.serverTimestamp()
                    val publicProjection = PublicProfile.fromPrivateProfile(privateProfile, cleanUserId, createdAt)
                    val handleId = publicProjection["usernameLower"] as String
                    val handleRef = publicHandleCollection.document(handleId)
                    val handleSnapshot = tx.get(handleRef)
                    if (handleSnapshot.exists()) {
                        val existingHandle = handleSnapshot.toObject(PublicProfileHandle::class.java)
                        check(existingHandle?.belongsTo(handleId, cleanUserId) == true) {
                            "Ese nombre público ya está en uso"
                        }
                    } else {
                        tx.set(handleRef, PublicProfileHandle.toCreateMap(handleId, cleanUserId))
                    }
                    tx.set(publicProfileRef, publicProjection)
                } else if (publicSnapshot.exists()) {
                    val handleId = publicSnapshot.getString("usernameLower").orEmpty()
                    if (handleId.matches(Regex("^[a-zA-Z0-9_.-]{2,60}$"))) {
                        val handleRef = publicHandleCollection.document(handleId)
                        val handleSnapshot = tx.get(handleRef)
                        if (handleSnapshot.exists()) {
                            val existingHandle = handleSnapshot.toObject(PublicProfileHandle::class.java)
                            if (existingHandle?.belongsTo(handleId, cleanUserId) == true) tx.delete(handleRef)
                        }
                    }
                    tx.delete(publicProfileRef)
                }
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, if (enabled) OperationType.CREATE else OperationType.DELETE, "$PUBLIC_PROFILES_COLLECTION/$cleanUserId")
            Result.failure(e)
        }
    }

    suspend fun searchPublicProfiles(query: String, limit: Int = PUBLIC_PROFILE_SEARCH_LIMIT): Result<List<PublicProfile>> {
        return try {
            val currentUserId = requireUserId()
            val handleId = query.trim().removePrefix("@").trim().lowercase(Locale.ROOT)
            require(limit in 1..PUBLIC_PROFILE_SEARCH_LIMIT) { "El tamaño de búsqueda no es válido" }
            if (!handleId.matches(Regex("^[a-z0-9_.-]{2,60}$"))) return Result.success(emptyList())
            val handleSnapshot = db.collection(PUBLIC_PROFILE_HANDLES_COLLECTION)
                .document(handleId)
                .get(Source.SERVER)
                .await()
            val handle = handleSnapshot.toObject(
                PublicProfileHandle::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            )?.takeIf { it.belongsTo(handleId, it.userId) }
                ?: return Result.success(emptyList())
            if (handle.userId == currentUserId) return Result.success(emptyList())
            val profileSnapshot = db.collection(PUBLIC_PROFILES_COLLECTION)
                .document(handle.userId)
                .get(Source.SERVER)
                .await()
            val profile = profileSnapshot.toObject(
                PublicProfile::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            )?.takeIf { it.belongsTo(handle.userId) && it.usernameLower == handleId }
            Result.success(
                listOfNotNull(profile).take(limit)
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e.isFirestorePermissionDenied()) {
                // A blocked handle is indistinguishable from an unavailable public profile.
                Result.success(emptyList())
            } else {
                handleFirestoreError(e, OperationType.LIST, PUBLIC_PROFILES_COLLECTION)
                Result.failure(e)
            }
        }
    }

    suspend fun getDiscoverablePublicProfile(
        targetUserId: String,
        viewerUserId: String = requireUserId()
    ): Result<PublicProfile?> {
        val cleanViewerId = requireValidSocialDocumentId(viewerUserId, "La cuenta no es válida")
        val cleanTargetId = requireValidSocialDocumentId(targetUserId, "El perfil no es válido")
        return try {
            check(requireUserId() == cleanViewerId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            val snapshot = db.collection(PUBLIC_PROFILES_COLLECTION)
                .document(cleanTargetId)
                .get(Source.SERVER)
                .await()
            check(requireUserId() == cleanViewerId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            if (!snapshot.exists()) {
                check(cleanTargetId == cleanViewerId) { "Este perfil público no está disponible" }
                Result.success(null)
            } else {
                Result.success(snapshot.toValidPublicCommentProfile(cleanTargetId))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "$PUBLIC_PROFILES_COLLECTION/$cleanTargetId")
            Result.failure(e)
        }
    }

    suspend fun createOwnSocialDataExport(
        expectedUserId: String = requireUserId()
    ): Result<OwnSocialDataExport> {
        val cleanUserId = requireValidSocialDocumentId(expectedUserId, "La cuenta no es válida")
        return try {
            check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }

            val privateProfileSnapshot = db.collection(USERS_COLLECTION)
                .document(cleanUserId)
                .get(Source.SERVER)
                .await()
            check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            val privateProfile = if (!privateProfileSnapshot.exists()) {
                null
            } else {
                privateProfileSnapshot.toObject(
                    UserProfile::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )?.also { profile ->
                    check(profile.id == cleanUserId && profile.userId == cleanUserId) {
                        "El perfil no pertenece a la cuenta autenticada"
                    }
                    check(profile.username.length <= PublicProfile.MAX_USERNAME_LENGTH &&
                        profile.bio.length <= PublicProfile.MAX_BIO_LENGTH
                    ) { "El perfil contiene campos no válidos para exportar" }
                } ?: error("El perfil propio no se puede validar")
            }

            val publicProfileSnapshot = db.collection(PUBLIC_PROFILES_COLLECTION)
                .document(cleanUserId)
                .get(Source.SERVER)
                .await()
            check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            val publicProfile = if (!publicProfileSnapshot.exists()) {
                null
            } else {
                publicProfileSnapshot.toObject(
                    PublicProfile::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )?.takeIf { it.belongsTo(cleanUserId) }
                    ?: error("El perfil público propio no se puede validar")
            }
            check(publicProfile == null || privateProfile != null) {
                "El perfil público no corresponde a un perfil privado disponible"
            }

            val feedIndexSnapshot = db.collection(PUBLIC_FEED_INDEXES_COLLECTION)
                .document(cleanUserId)
                .get(Source.SERVER)
                .await()
            check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            val feedIndex = feedIndexSnapshot.toPublicFeedIndexOrNull(cleanUserId)
            val indexedPostIds = feedIndex?.postIds.orEmpty()
            check(indexedPostIds.size <= OwnSocialDataExport.MAX_PUBLIC_POSTS) {
                "El índice propio de publicaciones supera el límite permitido"
            }

            val postSnapshots = coroutineScope {
                indexedPostIds.map { postId ->
                    async {
                        check(requireUserId() == cleanUserId) {
                            "La cuenta autenticada cambió; vuelve a intentarlo"
                        }
                        val snapshot = db.collection(PUBLIC_POSTS_COLLECTION)
                            .document(postId)
                            .get(Source.SERVER)
                            .await()
                        check(requireUserId() == cleanUserId) {
                            "La cuenta autenticada cambió; vuelve a intentarlo"
                        }
                        postId to snapshot
                    }
                }.awaitAll()
            }

            var omittedPostReferenceCount = 0
            val exportedPosts = postSnapshots.mapNotNull { (postId, snapshot) ->
                if (!snapshot.exists()) {
                    omittedPostReferenceCount++
                    null
                } else {
                    val post = snapshot.toValidPublicPost(postId)
                    if (post.authorId != cleanUserId) {
                        omittedPostReferenceCount++
                        null
                    } else {
                        val createdAt = post.createdAt?.toDate()?.time
                            ?: error("Una publicación propia no tiene fecha de creación válida")
                        val updatedAt = post.updatedAt?.toDate()?.time
                            ?: error("Una publicación propia no tiene fecha de actualización válida")
                        val mediaType = when {
                            post.imagePath.isNotBlank() -> OwnSocialDataExportPost.MEDIA_IMAGE
                            post.videoPath.isNotBlank() -> OwnSocialDataExportPost.MEDIA_VIDEO
                            else -> OwnSocialDataExportPost.MEDIA_NONE
                        }
                        OwnSocialDataExportPost(
                            postId = post.id,
                            text = post.text,
                            visibility = post.visibility,
                            createdAtEpochMillis = createdAt,
                            updatedAtEpochMillis = updatedAt,
                            mediaType = mediaType
                        )
                    }
                }
            }

            check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            Result.success(
                OwnSocialDataExport(
                    schemaVersion = OwnSocialDataExport.CURRENT_SCHEMA_VERSION,
                    exportedAtEpochMillis = System.currentTimeMillis(),
                    profile = privateProfile?.let {
                        OwnSocialDataExportProfile(
                            username = it.username,
                            bio = it.bio,
                            publicProfileEnabled = publicProfile != null
                        )
                    },
                    publicPosts = exportedPosts,
                    omittedPostReferenceCount = omittedPostReferenceCount
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "own_social_data_export")
            Result.failure(e)
        }
    }

    suspend fun getPublicPostById(
        postId: String,
        expectedAuthorId: String,
        viewerUserId: String = requireUserId()
    ): Result<PublicPost?> {
        val cleanPostId = requireValidPublicPostDocumentId(postId)
        val cleanAuthorId = requireValidSocialDocumentId(expectedAuthorId, "El autor no es válido")
        val cleanViewerId = requireValidSocialDocumentId(viewerUserId, "La cuenta no es válida")
        return try {
            check(requireUserId() == cleanViewerId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            val snapshot = db.collection(PUBLIC_POSTS_COLLECTION)
                .document(cleanPostId)
                .get(Source.SERVER)
                .await()
            check(requireUserId() == cleanViewerId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            if (!snapshot.exists()) {
                Result.success(null)
            } else {
                val post = snapshot.toValidPublicPost(cleanPostId)
                Result.success(post.takeIf { it.authorId == cleanAuthorId })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "$PUBLIC_POSTS_COLLECTION/$cleanPostId")
            Result.failure(e)
        }
    }

    fun observePublicPostById(
        postId: String,
        expectedAuthorId: String,
        viewerUserId: String = requireUserId()
    ): Flow<PublicPost?> {
        val cleanPostId = requireValidPublicPostDocumentId(postId)
        val cleanAuthorId = requireValidSocialDocumentId(expectedAuthorId, "El autor no es válido")
        val cleanViewerId = requireValidSocialDocumentId(viewerUserId, "La cuenta no es válida")
        check(requireUserId() == cleanViewerId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
        return db.collection(PUBLIC_POSTS_COLLECTION)
            .document(cleanPostId)
            .snapshots(MetadataChanges.INCLUDE)
            .filter { !it.metadata.isFromCache }
            .mapLatest { snapshot ->
                check(requireUserId() == cleanViewerId) {
                    "La cuenta autenticada cambió; vuelve a intentarlo"
                }
                if (!snapshot.exists()) {
                    null
                } else {
                    snapshot.toValidPublicPost(cleanPostId).takeIf { it.authorId == cleanAuthorId }
                }
            }
    }

    fun observeFollowing(userId: String = requireUserId()): Flow<List<FollowingEntry>> {
        val cleanUserId = requireValidSocialDocumentId(userId, "La cuenta no es válida")
        check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
        return db.collection(SOCIAL_GRAPH_COLLECTION)
            .document(cleanUserId)
            .collection(FOLLOWING_SUBCOLLECTION)
            .snapshots()
            .map { snapshot ->
                snapshot.documents.mapNotNull { document ->
                    val fields = document.data ?: return@mapNotNull null
                    if (fields.keys != setOf(
                            "followerId", "followedId", "followedUsername", "followedAvatarUrl", "createdAt"
                        )) return@mapNotNull null
                    document.toObject(
                        FollowingEntry::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )?.takeIf { it.belongsTo(cleanUserId, document.id) }
                }
                    .sortedBy { it.followedUsername.lowercase(Locale.ROOT) }
            }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observePublicAccountBlocks(blockerId: String = requireUserId()): Flow<PublicAccountBlocksSnapshot> {
        val cleanBlockerId = requireValidSocialDocumentId(blockerId, "La cuenta no es válida")
        check(requireUserId() == cleanBlockerId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
        val blockedCollection = db.collection(SOCIAL_GRAPH_COLLECTION)
            .document(cleanBlockerId)
            .collection(BLOCKED_SUBCOLLECTION)
        return callbackFlow {
            val registration = blockedCollection
                .limit((PublicAccountBlock.MAX_BLOCKED_PUBLIC_ACCOUNTS + 1).toLong())
                .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                    if (error != null) {
                        close(error)
                    } else if (snapshot != null && !snapshot.metadata.hasPendingWrites() &&
                        !snapshot.metadata.isFromCache
                    ) {
                        try {
                            check(requireUserId() == cleanBlockerId) {
                                "La cuenta autenticada cambió; vuelve a intentarlo"
                            }
                            val blocks = snapshot.documents.map { document ->
                                runCatching {
                                    PublicAccountBlock.fromStoredFields(
                                        documentId = document.id,
                                        blockerId = cleanBlockerId,
                                        fields = document.data ?: error("El registro de bloqueo no contiene datos")
                                    )
                                }.getOrElse {
                                    PublicAccountBlock.malformedPlaceholder(cleanBlockerId, document.id)
                                }
                            }.sortedWith(
                                compareBy<PublicAccountBlock> { it.safeDisplayName.lowercase(Locale.ROOT) }
                                    .thenBy { it.blockedUserId }
                            )
                            trySend(PublicAccountBlocksSnapshot(cleanBlockerId, blocks))
                        } catch (exception: Exception) {
                            close(exception)
                        }
                    }
                }
            awaitClose { registration.remove() }
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observePublicFeedPreferences(viewerId: String = requireUserId()): Flow<PublicFeedPreferences> {
        val cleanViewerId = requireValidSocialDocumentId(viewerId, "La cuenta no es válida")
        check(requireUserId() == cleanViewerId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
        val preferencesRef = db.collection(SOCIAL_GRAPH_COLLECTION)
            .document(cleanViewerId)
            .collection(FEED_PREFERENCES_SUBCOLLECTION)
            .document(PublicFeedPreferences.DOCUMENT_ID)
        return callbackFlow {
            val registration = preferencesRef.addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (error != null) {
                    close(error)
                } else if (snapshot != null && !snapshot.metadata.hasPendingWrites()) {
                    try {
                        check(requireUserId() == cleanViewerId) {
                            "La cuenta autenticada cambió; vuelve a intentarlo"
                        }
                        val preferences = if (!snapshot.exists()) {
                            PublicFeedPreferences(cleanViewerId, emptySet())
                        } else {
                            val fields = snapshot.data ?: error("Las preferencias del feed público no contienen datos")
                            PublicFeedPreferences.fromStoredFields(snapshot.id, cleanViewerId, fields)
                        }
                        trySend(preferences)
                    } catch (exception: Exception) {
                        close(exception)
                    }
                }
            }
            awaitClose { registration.remove() }
        }
    }

    suspend fun setFollowing(
        followedUserId: String,
        shouldFollow: Boolean,
        userId: String = requireUserId()
    ): Result<Unit> {
        return try {
            val followerId = requireValidSocialDocumentId(userId, "La cuenta no es válida")
            val targetId = requireValidSocialDocumentId(followedUserId, "El perfil no es válido")
            check(requireUserId() == followerId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            require(followerId != targetId) { "No puedes seguir tu propia cuenta" }
            val ownBlockRef = db.collection(SOCIAL_GRAPH_COLLECTION)
                .document(followerId)
                .collection(BLOCKED_SUBCOLLECTION)
                .document(targetId)
            val profileRef = db.collection(PUBLIC_PROFILES_COLLECTION).document(targetId)
            val followingRef = db.collection(SOCIAL_GRAPH_COLLECTION)
                .document(followerId)
                .collection(FOLLOWING_SUBCOLLECTION)
                .document(targetId)
            val actorProfileRef = db.collection(PUBLIC_PROFILES_COLLECTION).document(followerId)
            val activityId = PublicSocialActivity.interactionActivityId(
                PublicSocialActivityType.FOLLOW,
                UUID.randomUUID().toString().replace("-", "")
            )
            val eventKey = PublicSocialActivityDedupe.eventKey(
                PublicSocialActivityType.FOLLOW,
                targetId
            )
            val dedupeRef = db.collection(PublicSocialActivityDedupe.COLLECTION)
                .document(followerId)
                .collection(PublicSocialActivityDedupe.EVENTS_SUBCOLLECTION)
                .document(eventKey)
            val activityRef = db.collection(PublicSocialActivity.COLLECTION)
                .document(targetId)
                .collection(PublicSocialActivity.ITEMS_SUBCOLLECTION)
                .document(activityId)
            db.runTransaction { tx ->
                check(requireUserId() == followerId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
                val existingEdge = tx.get(followingRef)
                if (shouldFollow) {
                    check(!tx.get(ownBlockRef).exists()) { "No puedes seguir a una cuenta bloqueada" }
                    val profileSnapshot = tx.get(profileRef)
                    val profile = profileSnapshot.toObject(
                        PublicProfile::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )?.takeIf { it.belongsTo(targetId) }
                        ?: error("Este perfil ya no está disponible públicamente")
                    if (!existingEdge.exists()) {
                        val dedupeSnapshot = tx.get(dedupeRef)
                        if (dedupeSnapshot.exists()) {
                            val dedupe = PublicSocialActivityDedupe.fromStoredFields(
                                dedupeSnapshot.id,
                                dedupeSnapshot.data.orEmpty()
                            )
                            check(dedupe.belongsTo(followerId, eventKey)) {
                                "La deduplicación de actividad no es válida"
                            }
                        }
                        val actorProfileSnapshot = if (!dedupeSnapshot.exists()) tx.get(actorProfileRef) else null
                        tx.set(followingRef, FollowingEntry().toCreateMap(followerId, profile))
                        if (!dedupeSnapshot.exists()) {
                            val actorName = actorProfileSnapshot
                                ?.toObject(PublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                                ?.takeIf { it.belongsTo(followerId) }
                                ?.username
                                ?: PublicSocialActivity.PRIVATE_ACTOR_NAME
                            tx.set(
                                activityRef,
                                PublicSocialActivity.toInteractionCreateMap(
                                    activityId = activityId,
                                    targetId = targetId,
                                    actorId = followerId,
                                    actorName = actorName,
                                    type = PublicSocialActivityType.FOLLOW,
                                    postAuthorId = targetId
                                )
                            )
                            tx.set(
                                dedupeRef,
                                PublicSocialActivityDedupe.toCreateMap(
                                    actorId = followerId,
                                    type = PublicSocialActivityType.FOLLOW,
                                    targetId = targetId,
                                    activityId = activityId
                                )
                            )
                        }
                    }
                } else if (existingEdge.exists()) {
                    tx.delete(followingRef)
                }
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, if (shouldFollow) OperationType.CREATE else OperationType.DELETE, "$SOCIAL_GRAPH_COLLECTION/$userId/$FOLLOWING_SUBCOLLECTION/$followedUserId")
            Result.failure(e)
        }
    }

    suspend fun setPublicAccountBlocked(
        targetUserId: String,
        shouldBlock: Boolean,
        targetUsername: String,
        targetAvatarUrl: String,
        blockerId: String = requireUserId()
    ): Result<Unit> {
        val path = "$SOCIAL_GRAPH_COLLECTION/$blockerId/$BLOCKED_SUBCOLLECTION/$targetUserId"
        return try {
            val cleanBlockerId = requireValidSocialDocumentId(blockerId, "La cuenta no es válida")
            val cleanTargetId = requireValidSocialDocumentId(targetUserId, "El perfil no es válido")
            check(requireUserId() == cleanBlockerId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            require(cleanBlockerId != cleanTargetId) { "No puedes bloquear tu propia cuenta" }
            val createPayload = if (shouldBlock) {
                PublicAccountBlock.toCreateMap(
                    blockerId = cleanBlockerId,
                    blockedUserId = cleanTargetId,
                    blockedUsername = targetUsername,
                    blockedAvatarUrl = targetAvatarUrl
                )
            } else null
            val blockRef = db.collection(SOCIAL_GRAPH_COLLECTION)
                .document(cleanBlockerId)
                .collection(BLOCKED_SUBCOLLECTION)
                .document(cleanTargetId)
            val ownFollowingRef = db.collection(SOCIAL_GRAPH_COLLECTION)
                .document(cleanBlockerId)
                .collection(FOLLOWING_SUBCOLLECTION)
                .document(cleanTargetId)
            // This reverse path is constructed on the caller's Firestore instance; do not read
            // the target's private following list or document.
            val reverseFollowingRef = db.collection(SOCIAL_GRAPH_COLLECTION)
                .document(cleanTargetId)
                .collection(FOLLOWING_SUBCOLLECTION)
                .document(cleanBlockerId)
            val feedIndexRef = db.collection(PUBLIC_FEED_INDEXES_COLLECTION).document(cleanBlockerId)
            db.runTransaction { transaction ->
                check(requireUserId() == cleanBlockerId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
                val existingBlock = transaction.get(blockRef)
                val ownFollowing = if (shouldBlock) transaction.get(ownFollowingRef) else null
                val feedIndexSnapshot = transaction.get(feedIndexRef)
                val feedIndex = if (feedIndexSnapshot.exists()) runCatching {
                    feedIndexSnapshot.toPublicFeedIndexOrNull(cleanBlockerId)
                }.getOrNull()
                else null
                val nextAccessGeneration = feedIndex?.accessGeneration?.let { current ->
                    current.takeIf { it < Long.MAX_VALUE }?.plus(1L)
                } ?: if (feedIndex != null && feedIndex.accessGeneration == null) 1L else null
                // Recheck after all reads and before any write. Rules also bind every write to
                // the authenticated owner, so a later token change either denies the batch or
                // completes the request that was actually authorized at commit time.
                check(requireUserId() == cleanBlockerId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
                if (shouldBlock) {
                    if (!existingBlock.exists()) {
                        transaction.set(blockRef, checkNotNull(createPayload))
                    }
                    if (ownFollowing?.exists() == true) transaction.delete(ownFollowingRef)
                    transaction.delete(reverseFollowingRef)
                    if (!existingBlock.exists() && !feedIndexSnapshot.exists()) {
                        // Even authors with no posts need an observable version document so
                        // comment readers can react when this account blocks them.
                        transaction.set(
                            feedIndexRef,
                            PublicFeedIndex.toCreateMap(cleanBlockerId, emptyList(), accessGeneration = 1L)
                        )
                    } else if (!existingBlock.exists() && nextAccessGeneration != null) {
                        // An opaque index generation tells live public readers to recheck Rules;
                        // it does not change feed ordering or reveal which account was blocked.
                        transaction.update(feedIndexRef, "accessGeneration", nextAccessGeneration)
                    }
                } else if (existingBlock.exists()) {
                    transaction.delete(blockRef)
                    if (!feedIndexSnapshot.exists()) {
                        transaction.set(
                            feedIndexRef,
                            PublicFeedIndex.toCreateMap(cleanBlockerId, emptyList(), accessGeneration = 1L)
                        )
                    } else if (nextAccessGeneration != null) {
                        transaction.update(feedIndexRef, "accessGeneration", nextAccessGeneration)
                    }
                }
                Unit
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, if (shouldBlock) OperationType.CREATE else OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun setPublicAuthorMuted(
        targetUserId: String,
        shouldMute: Boolean,
        viewerId: String = requireUserId()
    ): Result<Unit> {
        val path = "$SOCIAL_GRAPH_COLLECTION/$viewerId/$FEED_PREFERENCES_SUBCOLLECTION/${PublicFeedPreferences.DOCUMENT_ID}"
        return try {
            val cleanViewerId = requireValidSocialDocumentId(viewerId, "La cuenta no es válida")
            val cleanTargetId = requireValidSocialDocumentId(targetUserId, "El perfil no es válido")
            check(requireUserId() == cleanViewerId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            require(cleanViewerId != cleanTargetId) { "No puedes silenciar tu propia cuenta" }
            val preferencesRef = db.collection(SOCIAL_GRAPH_COLLECTION)
                .document(cleanViewerId)
                .collection(FEED_PREFERENCES_SUBCOLLECTION)
                .document(PublicFeedPreferences.DOCUMENT_ID)
            db.runTransaction { transaction ->
                val snapshot = transaction.get(preferencesRef)
                val current = if (snapshot.exists()) {
                    val fields = snapshot.data ?: error("Las preferencias del feed público no contienen datos")
                    PublicFeedPreferences.fromStoredFields(snapshot.id, cleanViewerId, fields)
                } else {
                    PublicFeedPreferences(cleanViewerId, emptySet())
                }
                val updatedIds = if (shouldMute) {
                    if (cleanTargetId !in current.mutedAuthorIds) {
                        require(current.mutedAuthorIds.size < PublicFeedPreferences.MAX_MUTED_PUBLIC_AUTHORS) {
                            "Has alcanzado el límite de ${PublicFeedPreferences.MAX_MUTED_PUBLIC_AUTHORS} cuentas silenciadas"
                        }
                    }
                    current.mutedAuthorIds + cleanTargetId
                } else {
                    current.mutedAuthorIds - cleanTargetId
                }
                transaction.set(
                    preferencesRef,
                    PublicFeedPreferences.toWriteMap(cleanViewerId, updatedIds)
                )
            }.await()
            check(requireUserId() == cleanViewerId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    private fun DocumentSnapshot.toPublicFeedIndexOrNull(authorId: String): PublicFeedIndex? {
        if (!exists()) return null
        val values = data ?: error("El índice del feed público no contiene datos")
        return PublicFeedIndex.fromStoredFields(id, authorId, values)
    }

    internal suspend fun fetchPublicAuthorAccess(
        authorIds: List<String>
    ): Map<String, PublicAuthorAccessSnapshot> {
        requireUserId()
        val authors = authorIds.map { requireValidSocialDocumentId(it, "El autor no es válido") }.distinct()
        return coroutineScope {
            authors.map { authorId ->
                async {
                    val snapshot = try {
                        db.collection(PUBLIC_FEED_INDEXES_COLLECTION)
                            .document(authorId)
                            .get(Source.SERVER)
                            .await()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        if (error.isFirestorePermissionDenied()) {
                            return@async authorId to PublicAuthorAccessSnapshot(canRead = false)
                        }
                        throw error
                    }
                    authorId to PublicAuthorAccessSnapshot(
                        canRead = true,
                        accessGeneration = snapshot.toPublicFeedIndexOrNull(authorId)?.accessGeneration
                    )
                }
            }.awaitAll().toMap()
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal fun observePublicAuthorAccess(authorIds: List<String>): Flow<Map<String, PublicAuthorAccessSnapshot>> {
        requireUserId()
        val authors = authorIds.map { requireValidSocialDocumentId(it, "El autor no es válido") }.distinct()
        if (authors.isEmpty()) return flowOf(emptyMap())
        val accessFlows = authors.map { authorId ->
            callbackFlow {
                val registration = db.collection(PUBLIC_FEED_INDEXES_COLLECTION)
                    .document(authorId)
                    .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                        if (error != null) {
                            close(error)
                        } else if (snapshot != null && !snapshot.metadata.hasPendingWrites()) {
                            trySend(snapshot)
                        }
                    }
                awaitClose { registration.remove() }
            }
                .map { snapshot ->
                    val index = snapshot.toPublicFeedIndexOrNull(authorId)
                    PublicAuthorAccessSnapshot(canRead = true, accessGeneration = index?.accessGeneration)
                }
                .retryWhen { error, attempt ->
                    if (!error.isFirestorePermissionDenied()) return@retryWhen false
                    emit(PublicAuthorAccessSnapshot(canRead = false))
                    waitForPublicAccessRetry(attempt)
                    true
                }
        }
        return combine(accessFlows) { observations ->
            authors.indices.associate { index -> authors[index] to observations[index] }
        }.distinctUntilChanged()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observePublicStoryShares(
        authorIds: List<String>,
        viewerId: String = requireUserId()
    ): Flow<List<PublicStoryShare>> {
        val cleanViewerId = requireValidSocialDocumentId(viewerId, "La cuenta no es válida")
        check(cleanViewerId == requireUserId()) { "La cuenta autenticada cambió; vuelve a intentarlo" }
        val authors = authorIds.map { requireValidSocialDocumentId(it, "El autor no es válido") }.distinct()
        require(cleanViewerId in authors) { "La lista de historias debe incluir tu propia cuenta" }
        val shareFlows = authors.map { authorId ->
            callbackFlow<PublicStoryShare?> {
                val registration = db.collection(PublicStoryShare.COLLECTION)
                    .document(authorId)
                    .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                        if (error != null) {
                            close(error)
                        } else if (snapshot != null && !snapshot.metadata.hasPendingWrites() &&
                            !snapshot.metadata.isFromCache
                        ) {
                            try {
                                check(cleanViewerId == requireUserId()) {
                                    "La cuenta autenticada cambió; vuelve a intentarlo"
                                }
                                val share = if (snapshot.exists()) {
                                    runCatching { snapshot.toValidPublicStoryShare(authorId) }.getOrNull()
                                } else {
                                    null
                                }
                                trySend(share)
                            } catch (sessionError: Exception) {
                                close(sessionError)
                            }
                        }
                    }
                awaitClose { registration.remove() }
            }.retryWhen { error, attempt ->
                if (!error.isFirestorePermissionDenied()) return@retryWhen false
                emit(null)
                waitForPublicAccessRetry(attempt)
                true
            }
        }
        return combine(shareFlows) { observations ->
            observations.filterNotNull()
                .distinctBy { it.authorId }
                .sortedWith(
                    compareByDescending<PublicStoryShare> { it.createdAt?.seconds ?: Long.MIN_VALUE }
                        .thenByDescending { it.createdAt?.nanoseconds ?: -1 }
                        .thenBy { it.authorId }
                )
        }.withPublicStoryExpiry()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observePublicFeed(
        authorIds: List<String>,
        pageSize: Int = PUBLIC_FEED_PAGE_SIZE
    ): Flow<List<PublicPost>> {
        requireUserId()
        require(pageSize in 1..PUBLIC_FEED_PAGE_SIZE) { "El tamaño del feed no es válido" }
        val authors = authorIds.map { requireValidSocialDocumentId(it, "El autor no es válido") }.distinct()
        if (authors.isEmpty()) return flowOf(emptyList())
        val indexFlows = authors.map { authorId ->
            callbackFlow {
                val registration = db.collection(PUBLIC_FEED_INDEXES_COLLECTION)
                    .document(authorId)
                    .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                        if (error != null) {
                            close(error)
                        } else if (snapshot != null && !snapshot.metadata.hasPendingWrites()) {
                            trySend(snapshot)
                        }
                    }
                awaitClose { registration.remove() }
                }
                .map { snapshot ->
                    val observation: PublicFeedIndexObservation =
                        PublicFeedIndexObservation.Available(snapshot.toPublicFeedIndexOrNull(authorId))
                    observation
                }
                .retryWhen { error, attempt ->
                    if (!error.isFirestorePermissionDenied()) return@retryWhen false
                    emit(PublicFeedIndexObservation.BlockedOrDenied)
                    waitForPublicAccessRetry(attempt)
                    true
                }
        }
        return combine(indexFlows) { indexes ->
            val sortedIndexes = indexes.mapNotNull { observation ->
                (observation as? PublicFeedIndexObservation.Available)?.index
            }
                .sortedWith(
                    compareByDescending<PublicFeedIndex> { it.updatedAt?.seconds ?: Long.MIN_VALUE }
                        .thenByDescending { it.updatedAt?.nanoseconds ?: -1 }
                        .thenBy { it.authorId }
                )
            buildList {
                repeat(PublicFeedIndex.MAX_POST_IDS) { postOffset ->
                    sortedIndexes.forEach { index -> index.postIds.getOrNull(postOffset)?.let(::add) }
                }
            }.distinct().take((pageSize * PUBLIC_FEED_MAX_BATCHES).coerceAtMost(PUBLIC_FEED_MAX_POST_IDS))
        }.flatMapLatest { postIds ->
            if (postIds.isEmpty()) {
                flowOf(emptyList())
            } else {
                flow {
                    val posts = mutableListOf<PublicPost>()
                    for (postId in postIds) {
                        val snapshot = try {
                            db.collection(PUBLIC_POSTS_COLLECTION)
                                .document(postId)
                                .get(Source.SERVER)
                                .await()
                        } catch (error: Exception) {
                            if (error.isFirestorePermissionDenied()) continue
                            throw error
                        }
                        if (snapshot.exists()) {
                            val post = snapshot.toValidPublicPost(postId)
                            if (post.authorId in authors) posts += post
                        }
                    }
                    emit(posts.sortedWith(publicPostNewestFirstComparator).take(pageSize * PUBLIC_FEED_MAX_BATCHES))
                    }
                }
            }
    }

    suspend fun sharePublicPostAsStory(
        postId: String,
        userId: String = requireUserId()
    ): Result<Unit> {
        return try {
            val cleanUserId = requireValidSocialDocumentId(userId, "La cuenta no es válida")
            val cleanPostId = requireValidPublicPostDocumentId(postId)
            check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            val postRef = db.collection(PUBLIC_POSTS_COLLECTION).document(cleanPostId)
            val storyRef = db.collection(PublicStoryShare.COLLECTION).document(cleanUserId)
            var previousMediaPath = ""
            db.runTransaction { transaction ->
                check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
                val post = transaction.get(postRef).toValidPublicPost(cleanPostId)
                check(post.authorId == cleanUserId) {
                    "Solo puedes compartir una publicación pública propia como historia"
                }
                val previousStory = transaction.get(storyRef)
                previousMediaPath = previousStory.takeIf { it.exists() }
                    ?.let { runCatching { it.toValidPublicStoryShare(cleanUserId) }.getOrNull() }
                    ?.takeIf { it.isMediaStory }
                    ?.mediaPath.orEmpty()
                transaction.set(storyRef, PublicStoryShare.toCreateMap(cleanUserId, post))
            }.await()
            cleanupPublicStoryMedia(previousMediaPath)
            check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            handleFirestoreError(error, OperationType.WRITE, PublicStoryShare.COLLECTION)
            Result.failure(error)
        }
    }

    suspend fun createPublicTextStory(
        text: String,
        userId: String = requireUserId()
    ): Result<Unit> {
        return try {
            val cleanUserId = requireValidSocialDocumentId(userId, "La cuenta no es válida")
            val cleanText = text.trim()
            require(cleanText.isNotBlank() && cleanText.length <= PublicStoryShare.MAX_TEXT_LENGTH) {
                "La historia debe tener entre 1 y ${PublicStoryShare.MAX_TEXT_LENGTH} caracteres"
            }
            check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            val profileRef = db.collection(PUBLIC_PROFILES_COLLECTION).document(cleanUserId)
            val storyRef = db.collection(PublicStoryShare.COLLECTION).document(cleanUserId)
            var previousMediaPath = ""
            db.runTransaction { transaction ->
                check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
                val profile = transaction.get(profileRef).toObject(
                    PublicProfile::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )?.takeIf { it.belongsTo(cleanUserId) }
                    ?: error("Activa un perfil público para crear una historia")
                val previousStory = transaction.get(storyRef)
                previousMediaPath = previousStory.takeIf { it.exists() }
                    ?.let { runCatching { it.toValidPublicStoryShare(cleanUserId) }.getOrNull() }
                    ?.takeIf { it.isMediaStory }
                    ?.mediaPath.orEmpty()
                transaction.set(storyRef, PublicStoryShare.toTextCreateMap(cleanUserId, profile, cleanText))
            }.await()
            cleanupPublicStoryMedia(previousMediaPath)
            check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            handleFirestoreError(error, OperationType.WRITE, PublicStoryShare.COLLECTION)
            Result.failure(error)
        }
    }

    suspend fun createPublicMediaStory(
        userId: String = requireUserId(),
        image: PublicPostImagePayload? = null,
        video: PublicPostVideoPayload? = null
    ): Result<Unit> {
        return try {
            require((image != null) xor (video != null)) {
                "Una historia solo puede incluir una foto o un vídeo"
            }
            val cleanUserId = requireValidSocialDocumentId(userId, "La cuenta no es válida")
            check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            val mediaId = "public_story_${UUID.randomUUID().toString().replace("-", "") }"
            val mediaType = if (image != null) PublicStoryShare.IMAGE_MEDIA_TYPE
                else PublicStoryShare.VIDEO_MEDIA_TYPE
            val mediaPath = PublicStoryShare.mediaStoragePath(cleanUserId, mediaId, mediaType)
            val mediaRef = FirebaseStorage.getInstance().reference.child(mediaPath)
            val profileRef = db.collection(PUBLIC_PROFILES_COLLECTION).document(cleanUserId)
            val storyRef = db.collection(PublicStoryShare.COLLECTION).document(cleanUserId)
            var uploadTask: UploadTask? = null
            var storyCommitted = false
            var previousMediaPath = ""
            try {
                uploadTask = if (image != null) {
                    mediaRef.putBytes(
                        image.bytes,
                        StorageMetadata.Builder().setContentType(image.contentType).build()
                    )
                } else {
                    mediaRef.putFile(
                        checkNotNull(video).uri,
                        StorageMetadata.Builder().setContentType(video.contentType).build()
                    )
                }
                uploadTask.await()
                db.runTransaction { transaction ->
                    check(requireUserId() == cleanUserId) {
                        "La cuenta autenticada cambió; vuelve a intentarlo"
                    }
                    val profileSnapshot = transaction.get(profileRef)
                    val previousStory = transaction.get(storyRef)
                    val profile = profileSnapshot.toObject(
                        PublicProfile::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )?.takeIf { it.belongsTo(cleanUserId) }
                        ?: error("Activa tu perfil público para crear una historia")
                    previousMediaPath = previousStory.takeIf { it.exists() }
                        ?.let { runCatching { it.toValidPublicStoryShare(cleanUserId) }.getOrNull() }
                        ?.takeIf { it.isMediaStory }
                        ?.mediaPath.orEmpty()
                    val payload = if (image != null) {
                        PublicStoryShare.toImageCreateMap(cleanUserId, profile, mediaId)
                    } else {
                        PublicStoryShare.toVideoCreateMap(
                            cleanUserId,
                            profile,
                            mediaId,
                            checkNotNull(video).durationMillis
                        )
                    }
                    transaction.set(storyRef, payload)
                }.await()
                storyCommitted = true
            } catch (cancelled: CancellationException) {
                uploadTask?.cancel()
                if (!storyCommitted) cleanupUncommittedPublicStoryMedia(mediaRef, storyRef, mediaPath)
                throw cancelled
            } catch (error: Exception) {
                if (!storyCommitted) cleanupUncommittedPublicStoryMedia(mediaRef, storyRef, mediaPath)
                throw error
            }
            cleanupPublicStoryMedia(previousMediaPath)
            check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            handleFirestoreError(error, OperationType.WRITE, PublicStoryShare.COLLECTION)
            Result.failure(error)
        }
    }

    suspend fun deletePublicStoryShare(userId: String = requireUserId()): Result<Unit> {
        return try {
            val cleanUserId = requireValidSocialDocumentId(userId, "La cuenta no es válida")
            check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            val storyRef = db.collection(PublicStoryShare.COLLECTION).document(cleanUserId)
            val initialSnapshot = storyRef.get(Source.SERVER).await()
            val previousMediaPath = initialSnapshot.takeIf { it.exists() }
                ?.let { runCatching { it.toValidPublicStoryShare(cleanUserId) }.getOrNull() }
                ?.takeIf { it.isMediaStory }
                ?.mediaPath.orEmpty()
            cleanupPublicStoryMedia(previousMediaPath, failOnError = true)
            db.runTransaction { transaction ->
                val currentSnapshot = transaction.get(storyRef)
                if (initialSnapshot.exists() && currentSnapshot.exists() &&
                    initialSnapshot.data == currentSnapshot.data
                ) {
                    transaction.delete(storyRef)
                }
            }.await()
            check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            handleFirestoreError(error, OperationType.DELETE, PublicStoryShare.COLLECTION)
            Result.failure(error)
        }
    }

    private suspend fun cleanupPublicStoryMedia(mediaPath: String, failOnError: Boolean = false) {
        if (mediaPath.isBlank()) return
        try {
            FirebaseStorage.getInstance().reference.child(mediaPath).delete().await()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: StorageException) {
            if (error.errorCode == StorageException.ERROR_OBJECT_NOT_FOUND) return
            if (failOnError) throw error
            Log.w("SocialRepository", "No se pudo limpiar el medio antiguo de una historia pública", error)
        } catch (error: Exception) {
            if (failOnError) throw error
            Log.w("SocialRepository", "No se pudo limpiar el medio antiguo de una historia pública", error)
        }
    }

    private suspend fun cleanupUncommittedPublicStoryMedia(
        mediaRef: StorageReference,
        storyRef: com.google.firebase.firestore.DocumentReference,
        mediaPath: String
    ) = withContext(NonCancellable) {
        val storySnapshot = runCatching { storyRef.get(Source.SERVER).await() }.getOrNull()
            ?: return@withContext
        if (storySnapshot.exists() && storySnapshot.getString("mediaPath") == mediaPath) return@withContext
        runCatching { mediaRef.delete().await() }
    }

    suspend fun createPublicPost(
        text: String,
        userId: String = requireUserId(),
        image: PublicPostImagePayload? = null,
        video: PublicPostVideoPayload? = null
    ): Result<String> {
        return try {
            require(image == null || video == null) { "Una publicación solo puede incluir una foto o un vídeo" }
            val cleanUserId = requireValidSocialDocumentId(userId, "La cuenta no es válida")
            check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            val profileRef = db.collection(PUBLIC_PROFILES_COLLECTION).document(cleanUserId)
            val postId = "public_post_${UUID.randomUUID().toString().replace("-", "") }"
            val postRef = db.collection(PUBLIC_POSTS_COLLECTION).document(postId)
            val feedIndexRef = db.collection(PUBLIC_FEED_INDEXES_COLLECTION).document(cleanUserId)
            val imagePath = image?.let { PublicPost.imageStoragePath(cleanUserId, postId) }.orEmpty()
            val videoPath = video?.let { PublicPost.videoStoragePath(cleanUserId, postId) }.orEmpty()
            val mediaPath = imagePath.ifBlank { videoPath }
            var mediaRef: StorageReference? = null
            var uploadTask: UploadTask? = null
            var postCommitted = false
            try {
                if (image != null) {
                    mediaRef = FirebaseStorage.getInstance().reference.child(imagePath)
                    uploadTask = mediaRef.putBytes(
                        image.bytes,
                        StorageMetadata.Builder().setContentType(image.contentType).build()
                    )
                    uploadTask.await()
                } else if (video != null) {
                    mediaRef = FirebaseStorage.getInstance().reference.child(videoPath)
                    uploadTask = mediaRef.putFile(
                        video.uri,
                        StorageMetadata.Builder().setContentType(video.contentType).build()
                    )
                    uploadTask.await()
                }
                db.runTransaction { tx ->
                    val profileSnapshot = tx.get(profileRef)
                    val feedIndexSnapshot = tx.get(feedIndexRef)
                    val profile = profileSnapshot.toObject(
                        PublicProfile::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )?.takeIf { it.belongsTo(cleanUserId) }
                        ?: error("Activa tu perfil público antes de publicar")
                    val feedIndex = if (feedIndexSnapshot.exists()) {
                        feedIndexSnapshot.toPublicFeedIndexOrNull(cleanUserId)
                            ?: error("El índice del feed público no es válido")
                    } else PublicFeedIndex(id = cleanUserId, authorId = cleanUserId)
                    val nextPostIds = (listOf(postId) + feedIndex.postIds.filterNot { it == postId })
                        .take(PublicFeedIndex.MAX_POST_IDS)
                    tx.set(
                        postRef,
                        PublicPost(id = postId).toCreateMap(
                            cleanUserId, profile, text, imagePath, videoPath, video?.durationMillis ?: 0L
                        )
                    )
                    tx.set(
                        feedIndexRef,
                        PublicFeedIndex.toCreateMap(cleanUserId, nextPostIds, feedIndex.accessGeneration)
                    )
                }.await()
                postCommitted = true
            } catch (e: CancellationException) {
                uploadTask?.cancel()
                if (!postCommitted && mediaRef != null) {
                    cleanupUncommittedPublicPostMedia(mediaRef, postRef, mediaPath)
                }
                throw e
            } catch (e: Exception) {
                if (!postCommitted && mediaRef != null) {
                    cleanupUncommittedPublicPostMedia(mediaRef, postRef, mediaPath)
                }
                throw e
            }
            Result.success(postId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, PUBLIC_POSTS_COLLECTION)
            Result.failure(e)
        }
    }

    private suspend fun cleanupUncommittedPublicPostMedia(
        mediaRef: StorageReference,
        postRef: com.google.firebase.firestore.DocumentReference,
        mediaPath: String
    ) = withContext(NonCancellable) {
        val postSnapshot = runCatching { postRef.get(Source.SERVER).await() }.getOrNull()
        if (postSnapshot == null ||
            (postSnapshot.exists() &&
                (postSnapshot.getString("imagePath") == mediaPath || postSnapshot.getString("videoPath") == mediaPath))
        ) return@withContext
        runCatching { mediaRef.delete().await() }
    }

    suspend fun editPublicPost(postId: String, text: String, userId: String = requireUserId()): Result<PublicPost> {
        return try {
            val cleanUserId = requireValidSocialDocumentId(userId, "La cuenta no es válida")
            val cleanPostId = postId.trim()
            require(isValidPublicPostId(cleanPostId)) { "La publicación no es válida" }
            check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            val cleanText = text.trim()
            require(cleanText.length <= PublicPost.MAX_TEXT_LENGTH) {
                "El texto no puede superar ${PublicPost.MAX_TEXT_LENGTH} caracteres"
            }
            val postRef = db.collection(PUBLIC_POSTS_COLLECTION).document(cleanPostId)
            // Tombstones are intentionally unreadable; the post update rule checks their existence atomically.
            db.runTransaction { tx ->
                val snapshot = tx.get(postRef)
                val existing = snapshot.toValidPublicPost(cleanPostId)
                check(existing.authorId == cleanUserId) {
                    "Solo puedes editar tus propias publicaciones públicas disponibles"
                }
                tx.update(
                    postRef,
                    existing.toEditUpdateMap(cleanText, allowBlank = existing.imagePath.isNotBlank() || existing.videoPath.isNotBlank())
                )
            }.await()
            val updatedSnapshot = postRef.get(Source.SERVER).await()
            val updatedPost = updatedSnapshot.toValidPublicPost(cleanPostId)
            check(updatedPost.authorId == cleanUserId) { "No se pudo confirmar la publicación editada" }
            Result.success(updatedPost)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, "$PUBLIC_POSTS_COLLECTION/$postId")
            Result.failure(e)
        }
    }

    suspend fun deletePublicPost(postId: String, userId: String = requireUserId()): Result<Unit> {
        return try {
            val cleanUserId = requireValidSocialDocumentId(userId, "La cuenta no es válida")
            val cleanPostId = requireValidSocialDocumentId(postId, "La publicación no es válida")
            check(requireUserId() == cleanUserId) { "La cuenta autenticada cambió; vuelve a intentarlo" }
            val postRef = db.collection(PUBLIC_POSTS_COLLECTION).document(cleanPostId)
            val tombstoneRef = db.collection(PUBLIC_POST_TOMBSTONES_COLLECTION).document(cleanPostId)
            val feedIndexRef = db.collection(PUBLIC_FEED_INDEXES_COLLECTION).document(cleanUserId)
            val storyRef = db.collection(PublicStoryShare.COLLECTION).document(cleanUserId)
            var imagePathToDelete = ""
            var videoPathToDelete = ""
            db.runTransaction { tx ->
                val snapshot = tx.get(postRef)
                val feedIndexSnapshot = tx.get(feedIndexRef)
                val storySnapshot = tx.get(storyRef)
                if (!snapshot.exists()) return@runTransaction
                check(snapshot.exists()) { "La publicación no es válida" }
                val post = snapshot.toValidPublicPost(cleanPostId)
                check(post.authorId == cleanUserId) {
                    "Solo puedes borrar tus propias publicaciones públicas"
                }
                imagePathToDelete = post.imagePath
                videoPathToDelete = post.videoPath
                val feedIndex = if (feedIndexSnapshot.exists()) {
                    feedIndexSnapshot.toPublicFeedIndexOrNull(cleanUserId)
                        ?: error("El índice del feed público no es válido")
                } else null
                tx.delete(postRef)
                tx.set(tombstoneRef, mapOf("postId" to cleanPostId))
                if (storySnapshot.exists() && storySnapshot.getString("postId") == cleanPostId) {
                    tx.delete(storyRef)
                }
                if (feedIndex != null) {
                    tx.set(
                        feedIndexRef,
                        PublicFeedIndex.toCreateMap(
                            cleanUserId,
                            feedIndex.postIds.filterNot { it == cleanPostId },
                            feedIndex.accessGeneration
                        )
                    )
                }
            }.await()
            if (imagePathToDelete.isNotBlank()) {
                try {
                    FirebaseStorage.getInstance().reference.child(imagePathToDelete).delete().await()
                } catch (error: StorageException) {
                    if (error.errorCode != StorageException.ERROR_OBJECT_NOT_FOUND) throw error
                }
            }
            if (videoPathToDelete.isNotBlank()) {
                try {
                    FirebaseStorage.getInstance().reference.child(videoPathToDelete).delete().await()
                } catch (error: StorageException) {
                    if (error.errorCode != StorageException.ERROR_OBJECT_NOT_FOUND) throw error
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, "$PUBLIC_POSTS_COLLECTION/$postId")
            Result.failure(e)
        }
    }

    // --- 2. Outings (Salidas y Quedadas) ---
    fun observeOutings(userId: String = requireUserId()): Flow<List<Outing>> {
        return db.collection(OUTINGS_COLLECTION)
            .whereEqualTo("ownerId", userId)
            .snapshots()
            .map { querySnapshot ->
                querySnapshot.toObjects(
                    Outing::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                ).sortedBy { it.dateIso + " " + it.time }
            }
    }

    fun observeGroupOutings(groupId: String): Flow<List<Outing>> {
        return observeGroup(groupId).flatMapLatest { group ->
            if (group == null) return@flatMapLatest emptyFlow()
            val generationId = requireCurrentGroupGenerationId(groupId, group.generationId)
            db.collection(OUTINGS_COLLECTION)
                .whereEqualTo("groupId", groupId)
                .whereEqualTo("groupGenerationId", generationId)
                .snapshots()
                .map { querySnapshot ->
                    querySnapshot.toObjects(
                        Outing::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedBy { it.dateIso + " " + it.time }
                }
            }
    }

    fun observeGroupOutingRsvps(
        groupId: String,
        groupGenerationId: String,
        memberIds: List<String>
    ): Flow<List<OutingRsvp>> {
        val generationId = requireCurrentGroupGenerationId(groupId, groupGenerationId)
        val currentMemberIds = memberIds.map(String::trim).filter(String::isNotBlank).distinct()
        return observeGroupOutings(groupId).flatMapLatest { outings ->
            val responseFlows = outings
                .filter { it.groupId == groupId && it.groupGenerationId == generationId && it.id.isNotBlank() }
                .flatMap { outing ->
                    currentMemberIds.map { memberId ->
                        db.collection(OUTINGS_COLLECTION)
                            .document(outing.id)
                            .collection(OUTING_RSVPS_SUBCOLLECTION)
                            .document(memberId)
                            .snapshots()
                            .map { snapshot ->
                                snapshot.toObject(
                                    OutingRsvp::class.java,
                                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                                )?.takeIf { response ->
                                    response.id == memberId && response.userId == memberId &&
                                        response.outingId == outing.id &&
                                        response.belongsToCurrentGroup(groupId, generationId)
                                }
                            }
                    }
                }
            if (responseFlows.isEmpty()) {
                flowOf(emptyList())
            } else {
                combine(responseFlows) { responsesByOuting ->
                    responsesByOuting.filterNotNull()
                }
            }
        }
    }

    suspend fun getUserOutings(userId: String = requireUserId()): Result<List<Outing>> = runCatching {
        try {
            val snapshot = db.collection(OUTINGS_COLLECTION)
                .whereEqualTo("ownerId", userId)
                .get()
                .await()
            snapshot.toObjects(
                Outing::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, OUTINGS_COLLECTION)
            throw e
        }
    }

    suspend fun getOutingById(outingId: String): Result<Outing?> = runCatching {
        val docRef = db.collection(OUTINGS_COLLECTION).document(outingId)
        try {
            val snapshot = docRef.get().await()
            snapshot.toObject(Outing::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, docRef.path)
            throw e
        }
    }

    suspend fun createOuting(outing: Outing, userId: String = requireUserId()): Result<String> = runCatching {
        val groupGenerationId = resolveGroupGenerationId(outing.groupId)
        val currentOuting = outing.copy(groupGenerationId = groupGenerationId)
        val docId = outing.id.ifBlank { "outing_${UUID.randomUUID().toString().replace("-", "").take(16)}" }
        val docRef = db.collection(OUTINGS_COLLECTION).document(docId)
        try {
            docRef.set(currentOuting.toCreateMap(userId)).await()
            docId
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docRef.path)
            throw e
        }
    }

    suspend fun upsertOuting(outing: Outing, userId: String = requireUserId()): Result<String> = runCatching {
        val groupGenerationId = resolveGroupGenerationId(outing.groupId)
        val currentOuting = outing.copy(groupGenerationId = groupGenerationId)
        val docId = outing.id.ifBlank { "outing_${UUID.randomUUID().toString().replace("-", "").take(16)}" }
        val docRef = db.collection(OUTINGS_COLLECTION).document(docId)
        try {
            db.runTransaction { tx ->
                val snap = tx.get(docRef)
                if (snap.exists()) {
                    tx.update(docRef, currentOuting.toUpdateMap())
                } else {
                    tx.set(docRef, currentOuting.copy(id = docId).toCreateMap(userId))
                }
            }.await()
            docId
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            throw e
        }
    }

    suspend fun updateOuting(outing: Outing): Result<Unit> = runCatching {
        require(outing.id.isNotBlank()) { "Outing ID must not be blank for update" }
        val groupGenerationId = resolveGroupGenerationId(outing.groupId)
        val currentOuting = outing.copy(groupGenerationId = groupGenerationId)
        val docRef = db.collection(OUTINGS_COLLECTION).document(outing.id)
        try {
            docRef.update(currentOuting.toUpdateMap()).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docRef.path)
            throw e
        }
    }

    suspend fun updateOutingRsvpTransactional(
        outingId: String,
        userId: String = requireUserId(),
        choice: RsvpChoice
    ): Result<Unit> = runCatching {
        val authUid = requireUserId()
        check(userId == authUid) { "Solo se puede guardar la respuesta del usuario autenticado" }
        val docRef = db.collection(OUTINGS_COLLECTION).document(outingId)
        try {
            db.runTransaction { tx ->
                val snap = tx.get(docRef)
                if (!snap.exists()) return@runTransaction
                val current = snap.toObject(Outing::class.java) ?: return@runTransaction
                check(current.ownerId == authUid) { "Solo el propietario puede editar esta salida" }
                check(current.groupId.startsWith("personal_")) {
                    "Las respuestas de salidas de grupo deben guardarse en el documento RSVP propio"
                }
                val updatedMap = current.rsvpByUser.toMutableMap()
                if (choice == RsvpChoice.NONE) {
                    updatedMap.remove(userId)
                } else {
                    updatedMap[userId] = choice.name
                }
                val yesCount = updatedMap.values.count { it == RsvpChoice.YES.name }.toLong()
                val maybeCount = updatedMap.values.count { it == RsvpChoice.MAYBE.name }.toLong()
                val noCount = updatedMap.values.count { it == RsvpChoice.NO.name }.toLong()
                tx.update(
                    docRef,
                    mapOf(
                "rsvpByUser" to updatedMap,
                        "rsvpYesCount" to yesCount,
                        "rsvpMaybeCount" to maybeCount,
                        "rsvpNoCount" to noCount,
                        "myRsvp" to choice.name,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docRef.path)
            throw e
        }
    }

    suspend fun updateGroupOutingRsvpTransactional(
        outingId: String,
        groupId: String,
        groupGenerationId: String,
        choice: RsvpChoice,
        userId: String = requireUserId()
    ): Result<Unit> = runCatching {
        val authUid = requireUserId()
        check(userId == authUid) { "Solo se puede guardar la respuesta del usuario autenticado" }
        check(groupId.isNotBlank() && !groupId.startsWith("personal_")) {
            "La salida no pertenece a un grupo compartido"
        }
        val generationId = requireCurrentGroupGenerationId(groupId, groupGenerationId)
        val groupRef = db.collection(GROUPS_COLLECTION).document(groupId)
        val memberRef = groupRef.collection(MEMBERS_SUBCOLLECTION).document(authUid)
        val outingRef = db.collection(OUTINGS_COLLECTION).document(outingId)
        val responseRef = outingRef.collection(OUTING_RSVPS_SUBCOLLECTION).document(authUid)

        try {
            db.runTransaction { tx ->
                val groupSnap = tx.get(groupRef)
                val memberSnap = tx.get(memberRef)
                val outingSnap = tx.get(outingRef)
                val responseSnap = tx.get(responseRef)

                val groupCreatedAt = groupSnap.getTimestamp("createdAt")
                val memberJoinedAt = memberSnap.getTimestamp("joinedAt")
                check(groupSnap.exists() && groupSnap.getString("generationId") == generationId) {
                    "La generación del grupo ya no es la actual"
                }
                check(
                    memberSnap.exists() &&
                        memberSnap.getString("userId") == authUid &&
                        memberSnap.getString("groupId") == groupId &&
                        memberSnap.getString("groupGenerationId") == generationId &&
                        groupCreatedAt != null && memberJoinedAt != null && memberJoinedAt >= groupCreatedAt
                ) { "Se necesita una membresía v2 vigente para responder" }
                check(
                    outingSnap.exists() &&
                        outingSnap.getString("groupId") == groupId &&
                        outingSnap.getString("groupGenerationId") == generationId
                ) { "La salida no pertenece a esta generación del grupo" }
                if (responseSnap.exists()) {
                    val existingChoice = responseSnap.getString("choice")
                    check(
                        responseSnap.getString("outingId") == outingId &&
                            responseSnap.getString("userId") == authUid &&
                            responseSnap.getString("groupId") == groupId &&
                            responseSnap.getString("groupGenerationId") == generationId &&
                            (existingChoice == RsvpChoice.YES.name ||
                                existingChoice == RsvpChoice.MAYBE.name ||
                                existingChoice == RsvpChoice.NO.name)
                    ) { "La respuesta RSVP existente no es válida para esta salida" }
                }

                when {
                    choice == RsvpChoice.NONE && responseSnap.exists() -> tx.delete(responseRef)
                    choice == RsvpChoice.NONE -> Unit
                    responseSnap.exists() -> tx.update(
                        responseRef,
                        mapOf(
                            "choice" to choice.name,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    else -> tx.set(
                        responseRef,
                        OutingRsvp(
                            outingId = outingId,
                            userId = authUid,
                            groupId = groupId,
                            groupGenerationId = generationId,
                            choice = choice.name
                        ).toCreateMap()
                    )
                }
            }.await()
            Unit
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, responseRef.path)
            throw e
        }
    }

    suspend fun deleteOuting(outingId: String): Result<Unit> = runCatching {
        val authUid = requireUserId()
        val docRef = db.collection(OUTINGS_COLLECTION).document(outingId)
        try {
            db.runTransaction { tx ->
                val snap = tx.get(docRef)
                check(snap.exists()) { "La salida no existe" }
                val current = snap.toObject(Outing::class.java)
                    ?: error("No se pudo leer la salida")
                check(current.ownerId == authUid) { "Solo el propietario puede borrar esta salida" }
                check(current.groupId.startsWith("personal_")) {
                    "Las salidas grupales se cancelan; no se borran físicamente"
                }
                tx.delete(docRef)
            }.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            throw e
        }
    }

    // --- 3. Group Chat Messages ---
    fun observeChatMessages(userId: String = requireUserId()): Flow<List<GroupChatMessage>> {
        return db.collection(CHAT_COLLECTION)
            .whereEqualTo("senderId", userId)
            .snapshots()
            .map { snapshot ->
                snapshot.toObjects(
                    GroupChatMessage::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                ).sortedBy { it.createdAt?.seconds ?: 0L }
            }
    }

    fun observeGroupChatMessages(groupId: String): Flow<List<GroupChatMessage>> {
        return observeGroup(groupId).flatMapLatest { group ->
            if (group == null) return@flatMapLatest emptyFlow()
            val generationId = requireCurrentGroupGenerationId(groupId, group.generationId)
            db.collection(CHAT_COLLECTION)
                .whereEqualTo("groupId", groupId)
                .whereEqualTo("groupGenerationId", generationId)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        GroupChatMessage::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedBy { it.createdAt?.seconds ?: 0L }
                }
            }
    }

    suspend fun sendChatMessage(message: GroupChatMessage, userId: String = requireUserId()): Result<String> = runCatching {
        val groupGenerationId = resolveGroupGenerationId(message.groupId)
        val currentMessage = message.copy(groupGenerationId = groupGenerationId)
        val docId = message.id.ifBlank { "msg_${UUID.randomUUID().toString().replace("-", "").take(16)}" }
        val docRef = db.collection(CHAT_COLLECTION).document(docId)
        try {
            docRef.set(currentMessage.toCreateMap(userId)).await()
            docId
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docRef.path)
            throw e
        }
    }

    suspend fun updateMessageReactions(messageId: String, reactions: List<String>): Result<Unit> = runCatching {
        val docRef = db.collection(CHAT_COLLECTION).document(messageId)
        try {
            docRef.update(
                mapOf(
                    "reactions" to reactions.take(10),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docRef.path)
            throw e
        }
    }

    // --- 4. Instantaneas (Stories) ---
    fun observeStories(userId: String = requireUserId()): Flow<List<OutingStory>> {
        return db.collection(STORIES_COLLECTION)
            .whereEqualTo("authorId", userId)
            .snapshots()
            .map { snapshot ->
                snapshot.toObjects(
                    OutingStory::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                ).sortedByDescending { it.createdAt?.seconds ?: 0L }
            }
    }

    fun observeGroupStories(groupId: String): Flow<List<OutingStory>> {
        return observeGroup(groupId).flatMapLatest { group ->
            if (group == null) return@flatMapLatest emptyFlow()
            val generationId = requireCurrentGroupGenerationId(groupId, group.generationId)
            db.collection(STORIES_COLLECTION)
                .whereEqualTo("groupId", groupId)
                .whereEqualTo("groupGenerationId", generationId)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        OutingStory::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.createdAt?.seconds ?: 0L }
                }
            }
    }

    suspend fun createStory(story: OutingStory, userId: String = requireUserId()): Result<String> = runCatching {
        val groupGenerationId = resolveGroupGenerationId(story.groupId)
        val currentStory = story.copy(groupGenerationId = groupGenerationId)
        val docId = story.id.ifBlank { "story_${UUID.randomUUID().toString().replace("-", "").take(16)}" }
        val docRef = db.collection(STORIES_COLLECTION).document(docId)
        try {
            docRef.set(currentStory.toCreateMap(userId)).await()
            docId
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docRef.path)
            throw e
        }
    }

    suspend fun likeStory(storyId: String, newLikesCount: Long): Result<Unit> = runCatching {
        val docRef = db.collection(STORIES_COLLECTION).document(storyId)
        try {
            docRef.update(
                mapOf(
                    "likesCount" to newLikesCount.coerceAtLeast(0L),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docRef.path)
            throw e
        }
    }

    private suspend fun resolveGroupGenerationId(groupId: String): String {
        val cleanGroupId = groupId.trim()
        if (cleanGroupId.isBlank() || cleanGroupId.startsWith("personal_")) return ""
        val snapshot = try {
            db.collection(GROUPS_COLLECTION).document(cleanGroupId).get(Source.SERVER).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException("No se pudo verificar la generación actual del grupo", e)
        }
        check(snapshot.exists()) { "El grupo ya no existe o no es accesible" }
        return requireCurrentGroupGenerationId(cleanGroupId, snapshot.getString("generationId").orEmpty())
    }

    internal fun requireCurrentGroupGenerationId(groupId: String, generationId: String): String {
        val cleanGenerationId = generationId.trim()
        check(groupId.isNotBlank() && cleanGenerationId.matches(Regex("^[a-f0-9]{32}$"))) {
            "El grupo no tiene una generación actual verificable; requiere migración antes de mostrar su contenido social"
        }
        return cleanGenerationId
    }

    private fun requireValidSocialDocumentId(value: String, message: String): String {
        val cleanValue = value.trim()
        require(cleanValue.matches(Regex("^[a-zA-Z0-9_-]{1,128}$"))) { message }
        return cleanValue
    }

    private fun requireValidSocialParentId(value: String): String {
        val cleanValue = value.trim()
        require(cleanValue.isEmpty() || cleanValue.matches(Regex("^[a-zA-Z0-9_-]{1,128}$"))) {
            "El comentario al que respondes no es válido"
        }
        return cleanValue
    }

    companion object {
        const val GROUPS_COLLECTION = "groups"
        const val GROUP_ID_REGISTRY_COLLECTION = "groups_id_registry"
        const val MEMBERS_SUBCOLLECTION = "members"
        const val GROUP_INVITES_COLLECTION = "group_invites"
        const val USERS_COLLECTION = "users"
        const val OUTINGS_COLLECTION = "outings"
        const val OUTING_RSVPS_SUBCOLLECTION = "rsvps"
        const val CHAT_COLLECTION = "chat_messages"
        const val STORIES_COLLECTION = "stories"
        const val GROUP_POSTS_COLLECTION = "group_posts"
        const val GROUP_POST_REACTIONS_SUBCOLLECTION = "reactions"
        const val GROUP_POST_COMMENTS_SUBCOLLECTION = "comments"
        const val GROUP_POST_COMMENT_REPLIES_SUBCOLLECTION = "replies"
        const val PUBLIC_PROFILES_COLLECTION = "public_profiles"
        const val PUBLIC_PROFILE_HANDLES_COLLECTION = "public_profile_handles"
        const val SOCIAL_GRAPH_COLLECTION = "social_graph"
        const val FOLLOWING_SUBCOLLECTION = "following"
        const val BLOCKED_SUBCOLLECTION = "blocked"
        const val FEED_PREFERENCES_SUBCOLLECTION = "feed_preferences"
        const val PUBLIC_POSTS_COLLECTION = "public_posts"
        const val PUBLIC_POST_TOMBSTONES_COLLECTION = "public_post_tombstones"
        const val PUBLIC_POST_LIKES_SUBCOLLECTION = "likes"
        const val PRIVATE_SAVES_COLLECTION = "private_saves"
        const val PRIVATE_SAVED_PUBLIC_POSTS_SUBCOLLECTION = "public_posts"
        const val PUBLIC_FEED_INDEXES_COLLECTION = "public_feed_indexes"
        const val PUBLIC_STORY_SHARES_COLLECTION = PublicStoryShare.COLLECTION
        const val PUBLIC_PROFILE_SEARCH_LIMIT = 20
        private const val PUBLIC_SOCIAL_ACTIVITY_READ_BATCH_SIZE = 100
        const val PUBLIC_FEED_PAGE_SIZE = PublicFollowingFeedPaging.PAGE_SIZE
        const val PUBLIC_FEED_MAX_BATCHES = PublicFollowingFeedPaging.MAX_SNAPSHOT_POSTS / PublicFollowingFeedPaging.PAGE_SIZE
        const val PUBLIC_FEED_MAX_POST_IDS = PublicFollowingFeedPaging.MAX_SNAPSHOT_POSTS
        const val PUBLIC_POST_COMMENTS_SUBCOLLECTION = "public_comments"
        const val PUBLIC_POST_COMMENT_REPLIES_SUBCOLLECTION = "public_replies"
        const val PUBLIC_POST_COMMENT_INDEXES_SUBCOLLECTION = "public_comment_indexes"
        const val PUBLIC_POST_COMMENT_INDEX_ENTRIES_SUBCOLLECTION = "comments"
        const val PUBLIC_POST_COMMENT_ROOT_CONVERSATION_ID = "root"

        private val PUBLIC_PROFILE_FIELDS = setOf(
            "schemaVersion", "userId", "username", "usernameLower", "bio", "avatarUrl",
            "discoverable", "createdAt", "updatedAt"
        )
        private val PUBLIC_POST_FIELDS = setOf(
            "schemaVersion", "authorId", "authorName", "authorAvatarUrl", "text", "visibility",
            "createdAt", "updatedAt"
        )
        private val PUBLIC_POST_IMAGE_FIELDS = PUBLIC_POST_FIELDS + "imagePath"
        private val PUBLIC_POST_VIDEO_FIELDS = PUBLIC_POST_FIELDS + setOf("videoPath", "videoDurationMillis")
        private val PRIVATE_SAVED_PUBLIC_POST_FIELDS = setOf(
            "schemaVersion", "userId", "postId", "savedAt"
        )
    }
}
