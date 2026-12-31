package com.example.callmirror

import java.util.UUID

/**
 * Pure Kotlin state machine that maps TelephonyManager states
 * (RINGING, OFFHOOK, IDLE) to accurate CallPayload statuses with a stable callId.
 */
class CallStateMachine(
    private val idGenerator: () -> String = { UUID.randomUUID().toString().take(8) }
) {
    data class Transition(val status: String, val callId: String)

    @Volatile var currentCallId: String? = null
        private set
    @Volatile private var wasRinging = false
    @Volatile private var wasAnswered = false

    @Synchronized
    fun onStateChanged(stateStr: String): Transition? {
        return when (stateStr) {
            "RINGING" -> {
                val id = currentCallId ?: idGenerator().also { currentCallId = it }
                wasRinging = true
                wasAnswered = false
                Transition(CallPayload.STATUS_RINGING, id)
            }
            "OFFHOOK" -> {
                if (!wasRinging || currentCallId == null) return null
                val id = currentCallId ?: return null
                wasAnswered = true
                Transition(CallPayload.STATUS_ANSWERED, id)
            }
            "IDLE" -> {
                if (!wasRinging && currentCallId == null) {
                    reset()
                    return null
                }
                val id = currentCallId ?: return null
                val status = if (wasRinging && !wasAnswered) {
                    CallPayload.STATUS_MISSED
                } else {
                    CallPayload.STATUS_ENDED
                }
                reset()
                Transition(status, id)
            }
            else -> null
        }
    }

    @Synchronized
    fun reset() {
        currentCallId = null
        wasRinging = false
        wasAnswered = false
    }
}
