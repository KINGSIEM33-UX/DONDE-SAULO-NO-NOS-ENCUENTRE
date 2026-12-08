package com.example.data

import com.google.firebase.firestore.FieldValue

/** A public post, root comment, or one-level reply that can be reported. */
data class PublicContentReportTarget(
    val postId: String,
    val commentId: String? = null,
    val parentCommentId: String = ""
) {
    val isComment: Boolean get() = commentId != null

    fun isValid(): Boolean {
        val validPost = postId.matches(Regex("^public_post_[a-f0-9]{32}$"))
        if (!validPost) return false
        val comment = commentId
        return if (comment == null) {
            parentCommentId.isEmpty()
        } else {
            comment.matches(PUBLIC_COMMENT_ID) &&
                (parentCommentId.isEmpty() || parentCommentId.matches(PUBLIC_COMMENT_ID)) &&
                (parentCommentId.isEmpty() || parentCommentId != comment)
        }
    }

    companion object {
        private val PUBLIC_COMMENT_ID = Regex("^public_comment_[a-f0-9]{32}$")

        fun post(postId: String) = PublicContentReportTarget(postId = postId)

        fun comment(postId: String, commentId: String, parentCommentId: String = "") =
            PublicContentReportTarget(postId, commentId, parentCommentId)
    }
}

/** A discoverable account that can be reported from its loaded public profile. */
data class PublicAccountReportTarget(val accountId: String) {
    fun isValid(): Boolean = accountId.matches(Regex("^[a-zA-Z0-9_\\-]{1,128}$"))
}

enum class PublicContentReportReason(val label: String) {
    SPAM("Spam o publicidad"),
    HARASSMENT("Acoso"),
    HATE("Odio o discriminación"),
    VIOLENCE("Violencia"),
    SEXUAL_CONTENT("Contenido sexual"),
    SELF_HARM("Autolesión o suicidio"),
    OTHER("Otro motivo");

    companion object {
        fun fromWireValue(value: String): PublicContentReportReason? =
            entries.firstOrNull { it.name == value }
    }
}

enum class PublicContentReportSubmission {
    SUBMITTED,
    ALREADY_SUBMITTED
}

data class PublicContentReportState(
    val target: PublicContentReportTarget? = null,
    val reason: PublicContentReportReason? = null,
    val isSubmitting: Boolean = false,
    val submission: PublicContentReportSubmission? = null,
    val errorMessage: String? = null
)

data class PublicAccountReportState(
    val target: PublicAccountReportTarget? = null,
    val reason: PublicContentReportReason? = null,
    val isSubmitting: Boolean = false,
    val submission: PublicContentReportSubmission? = null,
    val errorMessage: String? = null
)

internal object PublicContentReport {
    const val CURRENT_SCHEMA_VERSION = 1L
    const val COLLECTION = "moderation_reports"
    const val POSTS_SUBCOLLECTION = "posts"
    const val ACCOUNTS_SUBCOLLECTION = "accounts"
    const val COMMENTS_SUBCOLLECTION = "comments"
    const val REPLIES_SUBCOLLECTION = "replies"

    fun toCreateMap(reporterId: String, reason: PublicContentReportReason): Map<String, Any> {
        require(reporterId.matches(Regex("^[a-zA-Z0-9_\\-]{1,128}$"))) {
            "La cuenta no es válida para enviar un reporte"
        }
        return mapOf(
            "schemaVersion" to CURRENT_SCHEMA_VERSION,
            "reporterId" to reporterId,
            "reason" to reason.name,
            "createdAt" to FieldValue.serverTimestamp()
        )
    }
}
