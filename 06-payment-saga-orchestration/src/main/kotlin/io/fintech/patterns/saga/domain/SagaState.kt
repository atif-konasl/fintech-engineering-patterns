package io.fintech.patterns.saga.domain

enum class SagaState {
    STARTED,
    FUNDS_RESERVED,
    FRAUD_APPROVED,
    PSP_CAPTURED,
    COMPLETED,
    COMPENSATING_REFUND_PSP,
    COMPENSATING_RELEASE_HOLD,
    FAILED,
    ;

    val isTerminal: Boolean
        get() = this == COMPLETED || this == FAILED

    val isCompensating: Boolean
        get() = this == COMPENSATING_REFUND_PSP || this == COMPENSATING_RELEASE_HOLD

    fun allowedNextStates(): Set<SagaState> = ALLOWED_TRANSITIONS.getValue(this)

    fun canTransitionTo(target: SagaState): Boolean = target in allowedNextStates()

    fun requireValidTransition(target: SagaState) {
        check(canTransitionTo(target)) {
            "Illegal SagaState transition: $this -> $target (allowed: ${allowedNextStates()})"
        }
    }

    companion object {
        private val ALLOWED_TRANSITIONS: Map<SagaState, Set<SagaState>> = mapOf(
            STARTED to setOf(FUNDS_RESERVED, FAILED),
            FUNDS_RESERVED to setOf(FRAUD_APPROVED, COMPENSATING_RELEASE_HOLD),
            FRAUD_APPROVED to setOf(PSP_CAPTURED, COMPENSATING_RELEASE_HOLD),
            PSP_CAPTURED to setOf(COMPLETED, COMPENSATING_REFUND_PSP),
            COMPENSATING_REFUND_PSP to setOf(COMPENSATING_RELEASE_HOLD),
            COMPENSATING_RELEASE_HOLD to setOf(FAILED),
            COMPLETED to emptySet(),
            FAILED to emptySet(),
        )
    }
}

enum class WalletHoldStatus {
    HELD,
    CAPTURED,
    RELEASED,
}
