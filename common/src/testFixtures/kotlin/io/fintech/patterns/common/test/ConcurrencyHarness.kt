package io.fintech.patterns.common.test

import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Deterministic multi-threaded concurrency test runner.
 *
 * Uses a [CyclicBarrier] so all [threads] park at the starting line and release simultaneously,
 * maximizing contention against real PostgreSQL/Redis locks instead of serializing thread startup.
 */
object ConcurrencyHarness {

    fun <T> runConcurrently(
        threads: Int,
        timeout: Duration = Duration.ofSeconds(30),
        action: (threadIndex: Int) -> T,
    ): ConcurrencyResult<T> {
        require(threads > 0) { "threads must be > 0" }
        val pool = Executors.newFixedThreadPool(threads)
        val startBarrier = CyclicBarrier(threads)
        val startNanos = System.nanoTime()

        return try {
            val futures = (0 until threads).map { idx ->
                pool.submit(
                    Callable {
                        startBarrier.await(timeout.toMillis(), TimeUnit.MILLISECONDS)
                        runCatching { action(idx) }
                    },
                )
            }
            val outcomes = futures.map { it.get(timeout.toMillis(), TimeUnit.MILLISECONDS) }
            ConcurrencyResult(
                outcomes = outcomes,
                elapsed = Duration.ofNanos(System.nanoTime() - startNanos),
            )
        } finally {
            pool.shutdownNow()
        }
    }
}

data class ConcurrencyResult<T>(
    val outcomes: List<Result<T>>,
    val elapsed: Duration,
) {
    val totalCount: Int get() = outcomes.size
    val successCount: Int get() = outcomes.count { it.isSuccess }
    val failureCount: Int get() = outcomes.count { it.isFailure }

    fun successes(): List<T> = outcomes.mapNotNull { it.getOrNull() }

    fun failures(): List<Throwable> = outcomes.mapNotNull { it.exceptionOrNull() }

    inline fun <reified E : Throwable> failuresOf(): List<E> =
        failures().filterIsInstance<E>()
}
