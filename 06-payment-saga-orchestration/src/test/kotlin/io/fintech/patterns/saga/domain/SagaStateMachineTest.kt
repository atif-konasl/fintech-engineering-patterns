package io.fintech.patterns.saga.domain

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class SagaStateMachineTest {

    @Test
    fun `allows valid forward and compensating transitions`() {
        assertThatCode { SagaState.STARTED.requireValidTransition(SagaState.FUNDS_RESERVED) }.doesNotThrowAnyException()
        assertThatCode { SagaState.FUNDS_RESERVED.requireValidTransition(SagaState.FRAUD_APPROVED) }.doesNotThrowAnyException()
        assertThatCode { SagaState.FRAUD_APPROVED.requireValidTransition(SagaState.PSP_CAPTURED) }.doesNotThrowAnyException()
        assertThatCode { SagaState.PSP_CAPTURED.requireValidTransition(SagaState.COMPLETED) }.doesNotThrowAnyException()

        // Compensation chain
        assertThatCode { SagaState.PSP_CAPTURED.requireValidTransition(SagaState.COMPENSATING_REFUND_PSP) }.doesNotThrowAnyException()
        assertThatCode { SagaState.COMPENSATING_REFUND_PSP.requireValidTransition(SagaState.COMPENSATING_RELEASE_HOLD) }.doesNotThrowAnyException()
        assertThatCode { SagaState.COMPENSATING_RELEASE_HOLD.requireValidTransition(SagaState.FAILED) }.doesNotThrowAnyException()
    }

    @Test
    fun `rejects illegal state jumps and terminal state mutations`() {
        assertThatThrownBy { SagaState.STARTED.requireValidTransition(SagaState.PSP_CAPTURED) }
            .isInstanceOf(IllegalStateException::class.java)

        assertThatThrownBy { SagaState.COMPLETED.requireValidTransition(SagaState.FAILED) }
            .isInstanceOf(IllegalStateException::class.java)

        assertThatThrownBy { SagaState.FAILED.requireValidTransition(SagaState.STARTED) }
            .isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun `classifies terminal and compensating states accurately`() {
        assertThat(SagaState.COMPLETED.isTerminal).isTrue()
        assertThat(SagaState.FAILED.isTerminal).isTrue()
        assertThat(SagaState.FUNDS_RESERVED.isTerminal).isFalse()

        assertThat(SagaState.COMPENSATING_REFUND_PSP.isCompensating).isTrue()
        assertThat(SagaState.COMPENSATING_RELEASE_HOLD.isCompensating).isTrue()
        assertThat(SagaState.PSP_CAPTURED.isCompensating).isFalse()
    }
}
