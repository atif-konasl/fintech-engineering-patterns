package io.fintech.patterns.reconciliation

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication(scanBasePackages = ["io.fintech.patterns.common", "io.fintech.patterns.reconciliation"])
class ReconciliationEngineApplication

fun main(args: Array<String>) {
    runApplication<ReconciliationEngineApplication>(*args)
}
