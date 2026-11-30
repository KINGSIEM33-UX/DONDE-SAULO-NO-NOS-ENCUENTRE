package com.example.data

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

/** A user's private save of a public post. Stored at private_saves/{uid}/public_posts/{postId}. */
@IgnoreExtraProperties
data class PublicSavedPost(
    @DocumentId val id: String = "",
    val schemaVersion: Long = CURRENT_SCHEMA_VERSION,
    val userId: String = "",
    val postId: String = "",
    @ServerTimestamp val savedAt: Timestamp? = null
) {
    /**
     * Checks that a Firestore document belongs to the authenticated user and path.
     * A non-null client timestamp is only a shape/integrity check, not a security proof.
     */
    fun belongsTo(uid: String, docId: String): Boolean {
        val cleanUid = uid.trim()
        val cleanDocId = docId.trim()
        return isValidSavedPostsUid(cleanUid) && isValidSavedPublicPostId(cleanDocId) &&
            schemaVersion == CURRENT_SCHEMA_VERSION &&
            id == cleanDocId && userId == cleanUid && postId == cleanDocId && savedAt != null
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1L
        const val COLLECTION = "private_saves"
        const val SUBCOLLECTION = "public_posts"

        fun toCreateMap(uid: String, postId: String): Map<String, Any> {
            val cleanUid = uid.trim()
            val cleanPostId = postId.trim()
            require(isValidSavedPostsUid(cleanUid)) { "La cuenta autenticada no es válida" }
            require(isValidSavedPublicPostId(cleanPostId)) { "La publicación pública no es válida" }
            return mapOf(
                "schemaVersion" to CURRENT_SCHEMA_VERSION,
                "userId" to cleanUid,
                "postId" to cleanPostId,
                "savedAt" to FieldValue.serverTimestamp()
            )
        }
    }
}

enum class SavedPostsStatus { SIGNED_OUT, LOADING, READY, EMPTY, ERROR }

data class SavedPostItem(
    val postId: String,
    val post: PublicPost? = null
)

class SavedPostsCursor internal constructor(
    internal val userId: String,
    internal val pageSize: Int,
    internal val lastDocument: DocumentSnapshot
)

data class SavedPostsPage(
    val items: List<SavedPostItem>,
    val nextCursor: SavedPostsCursor?,
    val hasMore: Boolean
)

data class SavedPostsState(
    val status: SavedPostsStatus = SavedPostsStatus.SIGNED_OUT,
    val items: List<SavedPostItem> = emptyList(),
    val message: String? = null,
    val isLoadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val cursor: SavedPostsCursor? = null
)

internal data class SavedPostsLivePageMerge(
    val state: SavedPostsState,
    val recentPageIds: List<String>,
    val pageBoundaryChanged: Boolean
)

internal fun mergeLiveSavedPostsPage(
    currentState: SavedPostsState,
    page: SavedPostsPage,
    previousRecentPageIds: List<String>,
    hasLoadedOlderPage: Boolean,
    isLoadMoreInFlight: Boolean
): SavedPostsLivePageMerge {
    val recentPageIds = page.items.map { it.postId }
    val pageBoundaryChanged = previousRecentPageIds.isNotEmpty() &&
        previousRecentPageIds != recentPageIds
    val previousRecentSet = previousRecentPageIds.toSet()
    val olderItems = if (pageBoundaryChanged) {
        emptyList()
    } else {
        currentState.items.filterNot { it.postId in previousRecentSet }
    }
    val mergedItems = (page.items + olderItems).distinctBy { it.postId }
    val preservePagination = !pageBoundaryChanged && (hasLoadedOlderPage || isLoadMoreInFlight)
    val nextState = currentState.copy(
        status = if (mergedItems.isEmpty()) SavedPostsStatus.EMPTY else SavedPostsStatus.READY,
        items = mergedItems,
        message = if (pageBoundaryChanged) null else currentState.message,
        isLoadingMore = !pageBoundaryChanged && currentState.isLoadingMore,
        cursor = if (preservePagination) currentState.cursor else page.nextCursor,
        hasMore = if (preservePagination) currentState.hasMore else page.hasMore
    )
    return SavedPostsLivePageMerge(nextState, recentPageIds, pageBoundaryChanged)
}

internal fun hideSavedPostsByAuthor(
    state: SavedPostsState,
    blockedAuthorIds: Set<String>
): SavedPostsState {
    if (blockedAuthorIds.isEmpty()) return state
    val filtered = state.items.map { item ->
        if (item.post?.authorId in blockedAuthorIds) item.copy(post = null) else item
    }
    return if (filtered == state.items) state else state.copy(items = filtered)
}

internal fun mergeOlderSavedPostsPage(
    existingItems: List<SavedPostItem>,
    olderPageItems: List<SavedPostItem>
): List<SavedPostItem> {
    val freshById = olderPageItems.associateBy { it.postId }
    val merged = existingItems.map { old -> freshById[old.postId] ?: old }.toMutableList()
    val existingIds = existingItems.mapTo(mutableSetOf()) { it.postId }
    olderPageItems.filterNot { it.postId in existingIds }.forEach(merged::add)
    return merged.distinctBy { it.postId }
}

object SavedPostsPaging {
    const val PAGE_SIZE = 20
}

internal fun isValidSavedPostsUid(value: String): Boolean =
    value.matches(Regex("^[a-zA-Z0-9_\\-]{1,128}$"))

internal fun isValidSavedPublicPostId(value: String): Boolean =
    value.matches(Regex("^public_post_[a-f0-9]{32}$"))
