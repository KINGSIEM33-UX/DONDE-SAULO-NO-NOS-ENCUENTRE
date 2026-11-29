package com.example.ui

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PublicPostLikeStateContractTest {
    @Test
    fun loadingState_isBusyAndNotActionableUntilTheLikeReadCompletes() {
        val loading = PublicPostLikeState(
            status = PublicPostLikeStatus.LOADING,
            isLiked = true
        )

        assertThat(loading.status).isEqualTo(PublicPostLikeStatus.LOADING)
        assertThat(loading.isSaving).isFalse()
        assertThat(loading.isLiked).isTrue()
    }

    @Test
    fun savingState_preservesCurrentReactionWhileWriteIsBusy() {
        val saving = PublicPostLikeState(
            status = PublicPostLikeStatus.READY,
            isLiked = false,
            isSaving = true
        )

        assertThat(saving.status).isEqualTo(PublicPostLikeStatus.READY)
        assertThat(saving.isSaving).isTrue()
        assertThat(saving.isLiked).isFalse()
    }

    @Test
    fun errorState_retainsReactionAndExposesRetryMessage() {
        val error = PublicPostLikeState(
            status = PublicPostLikeStatus.ERROR,
            isLiked = true,
            message = "No se pudo guardar tu reacción. Toca para reintentar."
        )

        assertThat(error.status).isEqualTo(PublicPostLikeStatus.ERROR)
        assertThat(error.isLiked).isTrue()
        assertThat(error.message).contains("reintentar")
    }

    @Test
    fun readyState_distinguishesLikedAndNotLikedWithoutBusyFlags() {
        val liked = PublicPostLikeState(status = PublicPostLikeStatus.READY, isLiked = true)
        val notLiked = PublicPostLikeState(status = PublicPostLikeStatus.READY, isLiked = false)

        assertThat(liked.isSaving).isFalse()
        assertThat(notLiked.isSaving).isFalse()
        assertThat(liked.isLiked).isTrue()
        assertThat(notLiked.isLiked).isFalse()
    }
}
