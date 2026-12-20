package io.fintech.patterns.ledger

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication(scanBasePackages = ["io.fintech.patterns.common", "io.fintech.patterns.ledger"])
class DoubleEntryLedgerApplication

fun main(args: Array<String>) {
    runApplication<DoubleEntryLedgerApplication>(*args)
}
