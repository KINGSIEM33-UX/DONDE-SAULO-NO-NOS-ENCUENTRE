package com.example.data

import com.google.common.truth.Truth.assertThat
import com.google.firebase.Timestamp
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PublicStoryExpiryFlowTest {
    @Test
    fun expiresAtDeadlineAndReplacesCancelledTimerWhenSnapshotChanges() = runTest {
        val baseTimeMillis = 1_700_000_000_000L
        val soonExpiryStory = story("soon_author", baseTimeMillis + 1_000L)
        val laterExpiryStory = story("later_author", baseTimeMillis + 1_500L)
        val snapshots = MutableSharedFlow<List<PublicStoryShare>>(replay = 1)
        val observedAuthors = mutableListOf<List<String>>()

        val collection = backgroundScope.launch {
            snapshots.withPublicStoryExpiry(
                nowMillis = { baseTimeMillis + testScheduler.currentTime },
                waitForExpiry = { duration -> delay(duration) }
            ).collect { shares -> observedAuthors += shares.map(PublicStoryShare::authorId) }
        }
        runCurrent()

        snapshots.emit(listOf(soonExpiryStory))
        runCurrent()
        assertThat(observedAuthors).containsExactly(listOf("soon_author")).inOrder()

        advanceTimeBy(500L)
        snapshots.emit(listOf(laterExpiryStory))
        runCurrent()
        assertThat(observedAuthors)
            .containsExactly(listOf("soon_author"), listOf("later_author"))
            .inOrder()

        advanceTimeBy(500L)
        runCurrent()
        assertThat(observedAuthors).hasSize(2)

        advanceTimeBy(500L)
        runCurrent()
        assertThat(observedAuthors)
            .containsExactly(listOf("soon_author"), listOf("later_author"), emptyList<String>())
            .inOrder()

        collection.cancel()
    }

    private fun story(authorId: String, expiresAtMillis: Long) = PublicStoryShare(
        id = authorId,
        authorId = authorId,
        authorName = "Author",
        postId = "public_post_${"a".repeat(32)}",
        createdAt = Timestamp(
            expiresAtMillis / 1_000L - PublicStoryShare.DURATION_MILLIS / 1_000L,
            (expiresAtMillis % 1_000L * 1_000_000L).toInt()
        )
    )
}
