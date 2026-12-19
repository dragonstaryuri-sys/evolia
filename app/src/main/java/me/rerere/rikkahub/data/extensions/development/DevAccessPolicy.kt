package me.rerere.rikkahub.data.extensions.development

import kotlin.uuid.Uuid

/** Assigned by the host entry point. A NORMAL message can also be a scheduled task. */
enum class DevOrigin {
    UNKNOWN, USER_CHAT, USER_EXPLICIT_RESUME, REGENERATION, SCHEDULED, BACKGROUND_CALLBACK, CALL,
}

data class DevGrant(
    val mainId: Uuid? = null,
    val enabled: Boolean = false,
    val epoch: Long = 0,
    val storageError: Boolean = false,
)

data class DevEnvironment(
    val mainId: Uuid?,
    val conversationOwner: Uuid?,
    val temporary: Boolean,
    val inCall: Boolean,
    val supportsTools: Boolean,
    val runtimeReady: Boolean,
)

/** Captured before debouncing. A later grant must never authorize a queued request. */
data class DevRequest(val origin: DevOrigin, val grant: DevGrant = DevGrant())

data class DevTurn(
    val assistantId: Uuid,
    val conversationId: Uuid,
    val turnId: String,
    val request: DevRequest,
)

object DevAccessPolicy {
    fun permits(turn: DevTurn, current: DevGrant, environment: DevEnvironment): Boolean {
        val origin = turn.request.origin
        return (origin == DevOrigin.USER_CHAT || origin == DevOrigin.USER_EXPLICIT_RESUME) &&
            turn.turnId.isNotBlank() && current == turn.request.grant &&
            current.enabled && !current.storageError && current.mainId == turn.assistantId &&
            environment.mainId == turn.assistantId && environment.conversationOwner == turn.assistantId &&
            !environment.temporary && !environment.inCall && environment.supportsTools && environment.runtimeReady
    }
}
