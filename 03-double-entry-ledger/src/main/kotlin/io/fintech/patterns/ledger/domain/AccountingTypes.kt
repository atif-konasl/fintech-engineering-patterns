package io.fintech.patterns.ledger.domain

enum class AccountType {
    ASSET,
    LIABILITY,
    EQUITY,
    REVENUE,
    EXPENSE,
    ;

    val isDebitNormal: Boolean
        get() = this == ASSET || this == EXPENSE

    /**
     * Computes signed account balance according to standard double-entry normal balance rules:
     * - ASSET / EXPENSE (debit-normal): debits - credits
     * - LIABILITY / EQUITY / REVENUE (credit-normal): credits - debits
     */
    fun normalBalance(totalDebitsMinor: Long, totalCreditsMinor: Long): Long =
        if (isDebitNormal) {
            Math.subtractExact(totalDebitsMinor, totalCreditsMinor)
        } else {
            Math.subtractExact(totalCreditsMinor, totalDebitsMinor)
        }
}

enum class PostingDirection {
    DEBIT,
    CREDIT,
    ;

    fun opposite(): PostingDirection = when (this) {
        DEBIT -> CREDIT
        CREDIT -> DEBIT
    }
}
