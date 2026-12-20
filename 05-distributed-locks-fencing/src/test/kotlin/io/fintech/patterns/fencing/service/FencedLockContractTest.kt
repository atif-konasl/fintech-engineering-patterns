package io.fintech.patterns.fencing.service

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Duration

class FencedLockContractTest {

    @Test
    fun `loads all atomic Redis Lua scripts cleanly from classpath`() {
        val acquire = RedisFencedLockService.loadLongScript(RedisFencedLockService.ACQUIRE_SCRIPT_PATH)
        val extend = RedisFencedLockService.loadLongScript(RedisFencedLockService.EXTEND_SCRIPT_PATH)
        val release = RedisFencedLockService.loadLongScript(RedisFencedLockService.RELEASE_SCRIPT_PATH)

        assertThat(acquire.scriptAsString).contains("SET", "NX", "PX", "INCR")
        assertThat(extend.scriptAsString).contains("GET", "PEXPIRE")
        assertThat(release.scriptAsString).contains("GET", "DEL")
    }

    @Test
    fun `validates FencedLockLease invariants`() {
        val lease = FencedLockLease(
            resourceKey = "batch-1",
            lockKey = RedisFencedLockService.lockKeyFor("batch-1"),
            ownerToken = "owner-1",
            fencingToken = 1L,
            ttl = Duration.ofSeconds(5),
        )
        assertThat(lease.lockKey).isEqualTo("lock:batch-1")
        assertThat(RedisFencedLockService.fencingSequenceKeyFor("batch-1")).isEqualTo("fencing-seq:batch-1")

        assertThatThrownBy {
            FencedLockLease("batch-1", "lock:batch-1", "owner-1", fencingToken = 0L, ttl = Duration.ofSeconds(5))
        }.isInstanceOf(IllegalArgumentException::class.java)

        assertThatThrownBy {
            FencedLockLease("batch-1", "lock:batch-1", "owner-1", fencingToken = 1L, ttl = Duration.ZERO)
        }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
