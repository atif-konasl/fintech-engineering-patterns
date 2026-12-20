package io.fintech.patterns.fencing

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication(scanBasePackages = ["io.fintech.patterns.common", "io.fintech.patterns.fencing"])
class DistributedLocksFencingApplication

fun main(args: Array<String>) {
    runApplication<DistributedLocksFencingApplication>(*args)
}
