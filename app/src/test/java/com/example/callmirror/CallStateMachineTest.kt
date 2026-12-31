package com.example.callmirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class CallStateMachineTest {

    private fun newMachine(): CallStateMachine {
        var counter = 0
        return CallStateMachine { "call-${++counter}" }
    }

    @Test
    fun answeredCall_transitionsRingingToAnsweredToEndedWithSameCallId() {
        val sm = newMachine()

        val ringing = sm.onStateChanged("RINGING")!!
        assertEquals(CallPayload.STATUS_RINGING, ringing.status)
        assertEquals("call-1", ringing.callId)

        val answered = sm.onStateChanged("OFFHOOK")!!
        assertEquals(CallPayload.STATUS_ANSWERED, answered.status)
        assertEquals("call-1", answered.callId)

        val ended = sm.onStateChanged("IDLE")!!
        assertEquals(CallPayload.STATUS_ENDED, ended.status)
        assertEquals("call-1", ended.callId)
    }

    @Test
    fun missedCall_transitionsRingingToIdleAsMissed() {
        val sm = newMachine()

        val ringing = sm.onStateChanged("RINGING")!!
        assertEquals(CallPayload.STATUS_RINGING, ringing.status)

        val missed = sm.onStateChanged("IDLE")!!
        assertEquals(CallPayload.STATUS_MISSED, missed.status)
        assertEquals(ringing.callId, missed.callId)
    }

    @Test
    fun consecutiveCalls_receiveDistinctCallIds() {
        val sm = newMachine()

        val first = sm.onStateChanged("RINGING")!!
        assertNotNull(sm.onStateChanged("IDLE"))

        val second = sm.onStateChanged("RINGING")!!
        assertNotEquals(first.callId, second.callId)
    }

    @Test
    fun outgoingCall_doesNotEmitAnsweredOrEnded() {
        val sm = newMachine()
        org.junit.Assert.assertNull(sm.onStateChanged("OFFHOOK"))
        org.junit.Assert.assertNull(sm.onStateChanged("IDLE"))
    }
}
