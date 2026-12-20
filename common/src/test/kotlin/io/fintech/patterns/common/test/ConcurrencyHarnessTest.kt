package io.fintech.patterns.common.test

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class ConcurrencyHarnessTest {

    @Test
    fun `executes all threads concurrently and aggregates mixed outcomes`() {
        val started = AtomicInteger(0)

        val result = ConcurrencyHarness.runConcurrently(threads = 16) { idx ->
            started.incrementAndGet()
            if (idx % 4 == 0) {
                throw IllegalStateException("simulated conflict $idx")
            }
            idx * 2
        }

        assertThat(started.get()).isEqualTo(16)
        assertThat(result.totalCount).isEqualTo(16)
        assertThat(result.successCount).isEqualTo(12)
        assertThat(result.failureCount).isEqualTo(4)
        assertThat(result.failuresOf<IllegalStateException>()).hasSize(4)
    }
}
