package com.example.data

import com.example.base.FirestoreEmulatorTestBase
import com.google.common.truth.Truth.assertThat
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertThrows
import org.junit.Test

class SocialRepositoryRuleTest : FirestoreEmulatorTestBase() {

    @Test
    fun saveUserProfile_rejectsAnotherUsersIdBeforeStartingFirestoreWork() = runBlocking {
        val signedInUserId = signInTestUser(ALICE_EMAIL)
        val otherUserId = "another_user_123"
        val repository = SocialRepository(firestore)

        val result = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.saveUserProfile(UserProfile(username = "Bob"), otherUserId)
        }

        assertThat(signedInUserId).isNotEqualTo(otherUserId)
        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
        assertThat(result.exceptionOrNull()?.message).contains("La cuenta autenticada cambió")
    }

    @Test
    fun groupQueriesRequireAValidGenerationId() {
        val repository = SocialRepository(firestore)
        val validGeneration = "a".repeat(32)

        assertThat(repository.requireCurrentGroupGenerationId("group-1", validGeneration))
            .isEqualTo(validGeneration)
        assertThrows(IllegalStateException::class.java) {
            repository.requireCurrentGroupGenerationId("group-1", "")
        }
        assertThrows(IllegalStateException::class.java) {
            repository.requireCurrentGroupGenerationId("group-1", "z".repeat(32))
        }
        assertThrows(IllegalStateException::class.java) {
            repository.requireCurrentGroupGenerationId("", validGeneration)
        }
    }

    @Test
    fun groupFeedPages_useSnapshotCursorWithoutOmissionsOrDuplicatesWhenTimestampsTie() = runBlocking {
        val uid = signInTestUser(ALICE_EMAIL)
        val repository = SocialRepository(firestore)
        val group = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.createGroupAtomic("Grupo feed", uid, "Alice").getOrThrow()
        }
        val groupCreatedAt = withTimeout(DEFAULT_TIMEOUT_MS) {
            firestore.collection("groups").document(group.id).get().await()
                .getTimestamp("createdAt") ?: error("Falta createdAt del grupo")
        }
        val expectedIds = (0 until 45).map { "post_${group.id}_${it.toString().padStart(3, '0')}" }
        val batch = firestore.batch()
        expectedIds.forEach { postId ->
            val post = GroupPost(
                id = postId,
                authorId = uid,
                authorName = "Alice",
                groupId = group.id,
                groupGenerationId = group.generationId,
                text = "Publicación $postId",
                createdAt = groupCreatedAt
            )
            batch.set(
                firestore.collection("group_posts").document(postId),
                post.toCreateMap(uid)
            )
        }
        withTimeout(10_000L) { batch.commit().await() }

        val first = withTimeout(10_000L) {
            repository.observeGroupPosts(group.id, group.generationId).first {
                it.hasMore && it.nextCursor != null
            }
        }
        assertThat(first.posts).hasSize(GroupFeedPaging.PAGE_SIZE)
        assertThat(first.hasMore).isTrue()
        val second = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.fetchOlderGroupPostsPage(group.id, group.generationId, first.nextCursor).getOrThrow()
        }
        assertThat(second.posts).hasSize(GroupFeedPaging.PAGE_SIZE)
        assertThat(second.hasMore).isTrue()
        val third = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.fetchOlderGroupPostsPage(group.id, group.generationId, second.nextCursor).getOrThrow()
        }
        assertThat(third.posts).hasSize(5)
        assertThat(third.hasMore).isFalse()

        val merged = mergeGroupPostPages(first.posts, second.posts + third.posts)
        assertThat(merged.map { it.id }).containsExactlyElementsIn(expectedIds.sortedDescending()).inOrder()
        assertThat(merged.map { it.id }.toSet()).hasSize(expectedIds.size)
    }

    @Test
    fun groupFeedQueries_rejectNonMembersAndStaleGenerations() = runBlocking {
        val aliceUid = signInTestUser(ALICE_EMAIL)
        val aliceRepository = SocialRepository(firestore)
        val group = withTimeout(DEFAULT_TIMEOUT_MS) {
            aliceRepository.createGroupAtomic("Feed privado", aliceUid, "Alice").getOrThrow()
        }
        val groupCreatedAt = withTimeout(DEFAULT_TIMEOUT_MS) {
            firestore.collection("groups").document(group.id).get().await()
                .getTimestamp("createdAt") ?: error("Falta createdAt del grupo")
        }
        val post = GroupPost(
            authorId = aliceUid,
            authorName = "Alice",
            groupId = group.id,
            groupGenerationId = group.generationId,
            text = "Solo para miembros",
            createdAt = groupCreatedAt
        )
        val postRef = firestore.collection("group_posts").document()
        withTimeout(DEFAULT_TIMEOUT_MS) {
            postRef.set(post.toCreateMap(aliceUid)).await()
        }
        val alicePage = withTimeout(10_000L) {
            aliceRepository.observeGroupPosts(group.id, group.generationId).first { it.nextCursor != null }
        }
        assertThat(alicePage.nextCursor).isNotNull()

        signInTestUser(BOB_EMAIL)
        val bobRepository = SocialRepository(firestore)
        val crossUserCursorResult = withTimeout(DEFAULT_TIMEOUT_MS) {
            bobRepository.fetchOlderGroupPostsPage(group.id, group.generationId, alicePage.nextCursor)
        }
        assertThat(crossUserCursorResult.isFailure).isTrue()
        val nonMemberError = assertThrows(Exception::class.java) {
            runBlocking {
                withTimeout(10_000L) {
                    bobRepository.observeGroupPosts(group.id, group.generationId).first()
                }
            }
        }
        assertThat(nonMemberError.unwrapFirestoreException()?.code)
            .isEqualTo(FirebaseFirestoreException.Code.PERMISSION_DENIED)

        signInTestUser(ALICE_EMAIL)
        val staleGeneration = if (group.generationId == "0".repeat(32)) "1".repeat(32) else "0".repeat(32)
        val staleCursorResult = withTimeout(DEFAULT_TIMEOUT_MS) {
            aliceRepository.fetchOlderGroupPostsPage(group.id, staleGeneration, alicePage.nextCursor)
        }
        assertThat(staleCursorResult.isFailure).isTrue()
        val staleGenerationError = assertThrows(Exception::class.java) {
            runBlocking {
                withTimeout(10_000L) {
                    aliceRepository.observeGroupPosts(group.id, staleGeneration).first()
                }
            }
        }
        assertThat(staleGenerationError.unwrapFirestoreException()?.code)
            .isEqualTo(FirebaseFirestoreException.Code.PERMISSION_DENIED)
    }

    @Test
    fun editGroupPost_changesOnlyTextAndKeepsTheOriginalPostIdentity() = runBlocking {
        val aliceUid = signInTestUser(ALICE_EMAIL)
        val repository = SocialRepository(firestore)
        val group = withTimeout(30_000L) {
            repository.createGroupAtomic("Edición privada", aliceUid, "Alice").getOrThrow()
        }
        val postId = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.createGroupPost(
                GroupPost(
                    authorId = aliceUid,
                    authorName = "Alice",
                    groupId = group.id,
                    text = "Texto original"
                ),
                aliceUid
            ).getOrThrow()
        }
        val postRef = firestore.collection(SocialRepository.GROUP_POSTS_COLLECTION).document(postId)
        val before = withTimeout(DEFAULT_TIMEOUT_MS) { postRef.get().await() }
        val beforeCreatedAt = before.getTimestamp("createdAt")
            ?: error("Falta la fecha original")
        val beforeUpdatedAt = before.getTimestamp("updatedAt")
            ?: error("Falta la fecha de actualización original")

        val updated = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.editGroupPost(postId, group.id, group.generationId, "  Texto corregido  ", aliceUid)
                .getOrThrow()
        }
        assertThat(updated.text).isEqualTo("Texto corregido")
        assertThat(updated.authorId).isEqualTo(aliceUid)
        assertThat(updated.groupId).isEqualTo(group.id)
        assertThat(updated.groupGenerationId).isEqualTo(group.generationId)
        assertThat(updated.createdAt).isEqualTo(beforeCreatedAt)
        assertThat(updated.updatedAt?.toDate()?.time).isAtLeast(beforeUpdatedAt.toDate().time)

        val after = withTimeout(DEFAULT_TIMEOUT_MS) { postRef.get().await() }
        assertThat(after.data?.keys).containsExactlyElementsIn(
            setOf("authorId", "authorName", "groupId", "groupGenerationId", "text", "createdAt", "updatedAt")
        )
        assertThat(after.getString("text")).isEqualTo("Texto corregido")
        assertThat(after.getTimestamp("createdAt")).isEqualTo(beforeCreatedAt)

        assertThat(withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.editGroupPost(postId, group.id, group.generationId, "   ", aliceUid).isFailure
        }).isTrue()
        assertThat(withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.editGroupPost(postId, group.id, group.generationId, "x".repeat(2001), aliceUid).isFailure
        }).isTrue()
        val staleGeneration = if (group.generationId == "0".repeat(32)) "1".repeat(32) else "0".repeat(32)
        assertThat(withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.editGroupPost(postId, group.id, staleGeneration, "Edición antigua", aliceUid).isFailure
        }).isTrue()

        val bobUid = signInTestUser(BOB_EMAIL)
        val bobRepository = SocialRepository(firestore)
        assertThat(withTimeout(DEFAULT_TIMEOUT_MS) {
            bobRepository.editGroupPost(postId, group.id, group.generationId, "Edición ajena", bobUid).isFailure
        }).isTrue()
    }

    @Test
    fun ownGroupPostLike_isPrivateIdempotentAndBoundToTheCurrentGeneration() = runBlocking {
        val aliceUid = signInTestUser(ALICE_EMAIL)
        val aliceRepository = SocialRepository(firestore)
        val group = withTimeout(DEFAULT_TIMEOUT_MS) {
            aliceRepository.createGroupAtomic("Likes privados", aliceUid, "Alice").getOrThrow()
        }
        val postId = withTimeout(DEFAULT_TIMEOUT_MS) {
            aliceRepository.createGroupPost(
                GroupPost(
                    authorId = aliceUid,
                    authorName = "Alice",
                    groupId = group.id,
                    text = "Publicación para reaccionar"
                ),
                aliceUid
            ).getOrThrow()
        }

        assertThat(withTimeout(DEFAULT_TIMEOUT_MS) {
            aliceRepository.getOwnGroupPostLike(postId, group.id, group.generationId).getOrThrow()
        }).isFalse()
        withTimeout(DEFAULT_TIMEOUT_MS) {
            aliceRepository.setOwnGroupPostLike(postId, group.id, group.generationId, liked = true).getOrThrow()
        }
        withTimeout(DEFAULT_TIMEOUT_MS) {
            aliceRepository.setOwnGroupPostLike(postId, group.id, group.generationId, liked = true).getOrThrow()
        }
        assertThat(withTimeout(DEFAULT_TIMEOUT_MS) {
            aliceRepository.getOwnGroupPostLike(postId, group.id, group.generationId).getOrThrow()
        }).isTrue()
        withTimeout(DEFAULT_TIMEOUT_MS) {
            aliceRepository.setOwnGroupPostLike(postId, group.id, group.generationId, liked = false).getOrThrow()
        }
        withTimeout(DEFAULT_TIMEOUT_MS) {
            aliceRepository.setOwnGroupPostLike(postId, group.id, group.generationId, liked = false).getOrThrow()
        }
        assertThat(withTimeout(DEFAULT_TIMEOUT_MS) {
            aliceRepository.getOwnGroupPostLike(postId, group.id, group.generationId).getOrThrow()
        }).isFalse()

        val staleGeneration = if (group.generationId == "0".repeat(32)) "1".repeat(32) else "0".repeat(32)
        assertThat(withTimeout(DEFAULT_TIMEOUT_MS) {
            aliceRepository.getOwnGroupPostLike(postId, group.id, staleGeneration).isFailure
        }).isTrue()
        assertThat(withTimeout(DEFAULT_TIMEOUT_MS) {
            aliceRepository.getOwnGroupPostLike("missing-post", group.id, group.generationId).isFailure
        }).isTrue()

        signInTestUser(BOB_EMAIL)
        val bobRepository = SocialRepository(firestore)
        assertThat(withTimeout(DEFAULT_TIMEOUT_MS) {
            bobRepository.getOwnGroupPostLike(postId, group.id, group.generationId).isFailure
        }).isTrue()
        assertThat(withTimeout(DEFAULT_TIMEOUT_MS) {
            bobRepository.setOwnGroupPostLike(postId, group.id, group.generationId, liked = true).isFailure
        }).isTrue()
    }

    @Test
    fun groupPostComments_createRepliesEditAndSoftDeleteWithinTheActiveMemberScope() = runBlocking {
        val aliceUid = signInTestUser(ALICE_EMAIL)
        val repository = SocialRepository(firestore)
        val group = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.createGroupAtomic("Comentarios privados", aliceUid, "Alice").getOrThrow()
        }
        val postId = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.createGroupPost(
                GroupPost(
                    authorId = aliceUid,
                    authorName = "Alice",
                    groupId = group.id,
                    text = "Publicación con comentarios"
                ),
                aliceUid
            ).getOrThrow()
        }

        val rootId = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.createGroupPostComment(
                postId = postId,
                groupId = group.id,
                generationId = group.generationId,
                authorName = "Alice",
                text = "  Nos vemos allí  ",
                userId = aliceUid
            ).getOrThrow()
        }
        val replyId = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.createGroupPostComment(
                postId = postId,
                groupId = group.id,
                generationId = group.generationId,
                authorName = "Alice",
                text = "Perfecto",
                parentCommentId = rootId,
                userId = aliceUid
            ).getOrThrow()
        }
        val commentsRef = firestore.collection(SocialRepository.GROUP_POSTS_COLLECTION)
            .document(postId)
            .collection(SocialRepository.GROUP_POST_COMMENTS_SUBCOLLECTION)
        val root = withTimeout(DEFAULT_TIMEOUT_MS) {
            commentsRef.document(rootId).get().await().toObject(GroupPostComment::class.java)
        }
        assertThat(root?.schemaVersion).isEqualTo(GroupPostComment.CURRENT_SCHEMA_VERSION)
        assertThat(root?.text).isEqualTo("Nos vemos allí")
        assertThat(root?.parentCommentId).isEmpty()
        val reply = withTimeout(DEFAULT_TIMEOUT_MS) {
            commentsRef.document(rootId)
                .collection(SocialRepository.GROUP_POST_COMMENT_REPLIES_SUBCOLLECTION)
                .document(replyId).get().await().toObject(GroupPostComment::class.java)
        }
        assertThat(reply?.schemaVersion).isEqualTo(GroupPostComment.CURRENT_SCHEMA_VERSION)
        assertThat(reply?.parentCommentId).isEqualTo(rootId)

        withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.editGroupPostComment(
                postId,
                group.id,
                group.generationId,
                rootId,
                "",
                "Cambio de hora",
                aliceUid
            ).getOrThrow()
        }
        assertThat(withTimeout(DEFAULT_TIMEOUT_MS) {
            commentsRef.document(rootId).get().await().getString("text")
        }).isEqualTo("Cambio de hora")
        withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.softDeleteGroupPostComment(
                postId, group.id, group.generationId, rootId, "", aliceUid
            ).getOrThrow()
        }
        val deleted = withTimeout(DEFAULT_TIMEOUT_MS) {
            commentsRef.document(rootId).get().await()
        }
        assertThat(deleted.getBoolean("isDeleted")).isTrue()
        assertThat(deleted.getString("text")).isEmpty()
        val nestedReplyRef = commentsRef.document(rootId)
            .collection(SocialRepository.GROUP_POST_COMMENT_REPLIES_SUBCOLLECTION)
            .document(replyId)
        withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.editGroupPostComment(
                postId = postId,
                groupId = group.id,
                generationId = group.generationId,
                commentId = replyId,
                parentCommentId = rootId,
                text = "Respuesta editada",
                userId = aliceUid
            ).getOrThrow()
        }
        assertThat(withTimeout(DEFAULT_TIMEOUT_MS) {
            nestedReplyRef.get().await().getString("text")
        }).isEqualTo("Respuesta editada")
        withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.softDeleteGroupPostComment(
                postId = postId,
                groupId = group.id,
                generationId = group.generationId,
                commentId = replyId,
                parentCommentId = rootId,
                userId = aliceUid
            ).getOrThrow()
        }
        assertThat(withTimeout(DEFAULT_TIMEOUT_MS) {
            nestedReplyRef.get().await().getBoolean("isDeleted")
        }).isTrue()

        assertThat(withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.createGroupPostComment(
                postId,
                group.id,
                group.generationId,
                "Alice",
                "Respuesta inválida",
                parentCommentId = "missing_root",
                userId = aliceUid
            ).isFailure
        }).isTrue()
        assertThat(withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.createGroupPostComment(
                postId,
                group.id,
                group.generationId,
                "Alice",
                "   ",
                userId = aliceUid
            ).isFailure
        }).isTrue()

        signInTestUser(BOB_EMAIL)
        val bobRepository = SocialRepository(firestore)
        assertThat(withTimeout(DEFAULT_TIMEOUT_MS) {
            bobRepository.createGroupPostComment(
                postId,
                group.id,
                group.generationId,
                "Bob",
                "No soy miembro",
                userId = auth.currentUser?.uid.orEmpty()
            ).isFailure
        }).isTrue()
    }

    @Test
    fun groupPostComments_pagesTiesWithoutDuplicatesAndRejectsCrossUserCursorReuse() = runBlocking {
        val aliceUid = signInTestUser(ALICE_EMAIL)
        val repository = SocialRepository(firestore)
        val group = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.createGroupAtomic("Paginación comentarios", aliceUid, "Alice").getOrThrow()
        }
        val postId = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.createGroupPost(
                GroupPost(
                    authorId = aliceUid,
                    authorName = "Alice",
                    groupId = group.id,
                    text = "Publicación larga"
                ),
                aliceUid
            ).getOrThrow()
        }
        val expectedIds = (0 until 45).map { "comment_${it.toString().padStart(3, '0')}" }
        val commentsRef = firestore.collection(SocialRepository.GROUP_POSTS_COLLECTION)
            .document(postId)
            .collection(SocialRepository.GROUP_POST_COMMENTS_SUBCOLLECTION)
        val batch = firestore.batch()
        expectedIds.forEach { commentId ->
            batch.set(
                commentsRef.document(commentId),
                GroupPostComment().toCreateMap(
                    authenticatedUid = aliceUid,
                    authenticatedDisplayName = "Alice",
                    expectedPostId = postId,
                    expectedGroupId = group.id,
                    expectedGenerationId = group.generationId,
                    replyToCommentId = "",
                    commentText = "Comentario $commentId"
                )
            )
        }
        withTimeout(DEFAULT_TIMEOUT_MS) { batch.commit().await() }

        val first = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.observeGroupPostComments(postId, group.id, group.generationId).first {
                it.hasMore && it.nextCursor != null
            }
        }
        assertThat(first.comments).hasSize(GroupPostCommentsPaging.PAGE_SIZE)
        val second = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.fetchOlderGroupPostCommentsPage(
                postId,
                group.id,
                group.generationId,
                "",
                first.nextCursor
            ).getOrThrow()
        }
        assertThat(second.comments).hasSize(GroupPostCommentsPaging.PAGE_SIZE)
        val third = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.fetchOlderGroupPostCommentsPage(
                postId,
                group.id,
                group.generationId,
                "",
                second.nextCursor
            ).getOrThrow()
        }
        assertThat(third.comments).hasSize(5)
        assertThat(third.hasMore).isFalse()
        val merged = mergeGroupPostCommentPages(first.comments, second.comments + third.comments)
        assertThat(merged.map { it.id }).containsExactlyElementsIn(expectedIds.sortedDescending()).inOrder()
        assertThat(merged.map { it.id }.toSet()).hasSize(expectedIds.size)

        signInTestUser(BOB_EMAIL)
        val bobRepository = SocialRepository(firestore)
        assertThat(withTimeout(DEFAULT_TIMEOUT_MS) {
            bobRepository.fetchOlderGroupPostCommentsPage(
                postId,
                group.id,
                group.generationId,
                "",
                first.nextCursor
            ).isFailure
        }).isTrue()
    }

    @Test
    fun createOuting_validPayload_createsDocumentAndReturnsId() = runBlocking {
        val uid = signInTestUser(ALICE_EMAIL)
        val repository = SocialRepository(firestore)

        val outing = Outing(
            title = "Martes de Tapas y Cine",
            location = "Plaza Mayor",
            meetingPoint = "Fuente Central",
            dateIso = "2026-11-10",
            time = "20:00",
            status = OutingStatus.CONFIRMED.name,
            budgetPerPerson = "18 €",
            kitItems = "Entrada y paraguas"
        )

        val result = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.createOuting(outing, uid)
        }
        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrThrow()).isNotEmpty()
    }

    @Test
    fun observeOutings_authenticatedOwner_emitsRealtimeUpdates() = runBlocking {
        val uid = signInTestUser(ALICE_EMAIL)
        val repository = SocialRepository(firestore)

        val outingId = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.createOuting(
                Outing(
                    title = "Escapada a la Sierra",
                    location = "Puerto de Navacerrada",
                    dateIso = "2026-11-15",
                    time = "09:30",
                    status = OutingStatus.PLANNED.name
                ),
                uid
            ).getOrThrow()
        }

        val emitted = withTimeout(FLOW_TIMEOUT_MS) {
            repository.observeOutings(uid).first { list -> list.any { it.id == outingId } }
        }
        assertThat(emitted.map { it.id }).contains(outingId)
    }

    @Test
    fun getOutingById_crossUserAccess_failsWithPermissionDenied() = runBlocking {
        val aliceUid = signInTestUser(ALICE_EMAIL)
        val aliceRepo = SocialRepository(firestore)
        val outingId = withTimeout(DEFAULT_TIMEOUT_MS) {
            aliceRepo.createOuting(
                Outing(
                    title = "Salida Privada de Alice",
                    location = "Parque del Retiro",
                    dateIso = "2026-11-20",
                    time = "18:00"
                ),
                aliceUid
            ).getOrThrow()
        }

        signInTestUser(BOB_EMAIL)
        val bobRepo = SocialRepository(firestore)
        val result = withTimeout(DEFAULT_TIMEOUT_MS) {
            bobRepo.getOutingById(outingId)
        }
        assertThat(result.isFailure).isTrue()
        val exception = result.exceptionOrNull()?.unwrapFirestoreException()
        assertThat(exception?.code).isEqualTo(FirebaseFirestoreException.Code.PERMISSION_DENIED)
    }

    @Test
    fun groupRsvpObserver_readsEmptyCurrentMemberSlotsAndOtherMembersResponse() = runBlocking {
        val aliceUid = signInTestUser(ALICE_EMAIL)
        val repository = SocialRepository(firestore)
        val group = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.createGroupAtomic("Grupo RSVP", aliceUid, "Alice").getOrThrow()
        }
        val invite = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.createGroupInvite(group.id, group.name, aliceUid).getOrThrow()
        }

        val bobUid = signInTestUser(BOB_EMAIL)
        val joinOutcome = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.redeemInviteAndJoinGroupAtomic(invite.token, bobUid, "Bob")
        }
        assertThat(joinOutcome is InviteRedemptionOutcome.Joined).isTrue()

        signInTestUser(ALICE_EMAIL)
        val outingId = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.createOuting(
                Outing(
                    groupId = group.id,
                    title = "Prueba de respuesta individual",
                    location = "Madrid",
                    dateIso = "2026-12-05",
                    time = "19:00"
                ),
                aliceUid
            ).getOrThrow()
        }
        val responses = repository.observeGroupOutingRsvps(
            groupId = group.id,
            groupGenerationId = group.generationId,
            memberIds = listOf(aliceUid, bobUid)
        )

        val unanswered = withTimeout(DEFAULT_TIMEOUT_MS) { responses.first() }
        assertThat(unanswered).isEmpty()

        val bobWrite = withTimeout(DEFAULT_TIMEOUT_MS) {
            signInTestUser(BOB_EMAIL)
            repository.updateGroupOutingRsvpTransactional(
                outingId = outingId,
                groupId = group.id,
                groupGenerationId = group.generationId,
                choice = RsvpChoice.YES,
                userId = bobUid
            )
        }
        assertThat(bobWrite.isSuccess).isTrue()

        signInTestUser(ALICE_EMAIL)
        val observedBob = withTimeout(DEFAULT_TIMEOUT_MS) {
            responses.first { list -> list.any { it.userId == bobUid } }
        }
        assertThat(observedBob.single().rsvpChoice).isEqualTo(RsvpChoice.YES)
    }

    @Test
    fun updateOutingRsvpTransactional_rejectsAnotherUsersUid() = runBlocking {
        val aliceUid = signInTestUser(ALICE_EMAIL)
        val result = withTimeout(DEFAULT_TIMEOUT_MS) {
            SocialRepository(firestore).updateOutingRsvpTransactional(
                outingId = "unused_outing",
                userId = "${aliceUid}_forged",
                choice = RsvpChoice.YES
            )
        }

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()?.message).contains("usuario autenticado")
    }

    @Test
    fun observeOutings_unauthenticatedUser_failsWithPermissionDenied() = runBlocking {
        auth.signOut()
        val repository = SocialRepository(firestore)

        val thrown = assertThrows(Exception::class.java) {
            runBlocking {
                withTimeout(FLOW_TIMEOUT_MS) {
                    repository.observeOutings("unauth_user_123").first()
                }
            }
        }
        val firestoreException = checkNotNull(thrown.unwrapFirestoreException()) {
            "Expected nested FirebaseFirestoreException, got $thrown"
        }
        assertThat(firestoreException.code).isEqualTo(FirebaseFirestoreException.Code.PERMISSION_DENIED)
    }

    private companion object {
        const val ALICE_EMAIL = "alice@quedadas.test"
        const val BOB_EMAIL = "bob@quedadas.test"
        const val DEFAULT_TIMEOUT_MS = 5000L
        const val FLOW_TIMEOUT_MS = 3000L
    }
}
