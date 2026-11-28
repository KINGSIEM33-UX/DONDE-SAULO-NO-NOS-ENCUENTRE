package com.example.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class FirestoreErrorLoggingTest {

    @Test
    fun errorSummaryOmitsSensitiveExceptionMessageAndDocumentPath() {
        val summary = handleFirestoreError(
            exception = IllegalStateException("alice@example.com token=secret-invite-token"),
            operationType = OperationType.GET,
            path = "/users/private-user-id"
        )

        assertThat(summary).contains("operation=get")
        assertThat(summary).contains("errorType=IllegalStateException")
        assertThat(summary).doesNotContain("alice@example.com")
        assertThat(summary).doesNotContain("secret-invite-token")
        assertThat(summary).doesNotContain("private-user-id")
    }
}
