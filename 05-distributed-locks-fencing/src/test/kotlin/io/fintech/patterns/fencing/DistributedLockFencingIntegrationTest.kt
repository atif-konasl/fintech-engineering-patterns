package io.fintech.patterns.fencing

import io.fintech.patterns.common.error.StaleFencingTokenException
import io.fintech.patterns.common.money.Money
import io.fintech.patterns.common.test.ConcurrencyHarness
import io.fintech.patterns.common.test.PostgresTestContainerConfig
import io.fintech.patterns.common.test.RedisTestContainerConfig
import io.fintech.patterns.fencing.domain.SettlementBatchStatus
import io.fintech.patterns.fencing.repository.SettlementAuditLogRepository
import io.fintech.patterns.fencing.repository.SettlementBatchRepository
import io.fintech.patterns.fencing.service.FencedSettlementService
import io.fintech.patterns.fencing.service.RedisFencedLockService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import java.time.Duration
import java.util.UUID

@SpringBootTest
@Import(PostgresTestContainerConfig::class, RedisTestContainerConfig::class)
class DistributedLockFencingIntegrationTest {

    @Autowired
    private lateinit var lockService: RedisFencedLockService

    @Autowired
    private lateinit var settlementService: FencedSettlementService

    @Autowired
    private lateinit var batchRepository: SettlementBatchRepository

    @Autowired
    private lateinit var auditLogRepository: SettlementAuditLogRepository

    @BeforeEach
    fun cleanUp() {
        auditLogRepository.deleteAllInBatch()
        batchRepository.deleteAllInBatch()
    }

    @Test
    fun `Kleppmann GC-pause scenario - stale worker write is rejected by Postgres and cannot delete active lock`() {
        val batch = settlementService.createBatch("BATCH-${UUID.randomUUID().toString().take(8)}", "EUR")
        val resourceKey = "settlement-batch:${batch.id}"

        // 1. Worker A acquires lock with short 250ms TTL -> gets fencing token 1
        val leaseA = requireNotNull(lockService.tryAcquire(resourceKey, ttl = Duration.ofMillis(250), ownerToken = "worker-A"))
        assertThat(leaseA.fencingToken).isEqualTo(1L)

        // 2. Worker A experiences a simulated stop-the-world GC pause longer than lock TTL
        Thread.sleep(400)

        // 3. Redis expired Worker A's lock; Worker B legitimately acquires lock -> gets fencing token 2
        val leaseB = requireNotNull(lockService.tryAcquire(resourceKey, ttl = Duration.ofSeconds(10), ownerToken = "worker-B"))
        assertThat(leaseB.fencingToken).isEqualTo(2L)

        // 4. Worker B commits settlement to PostgreSQL with token 2
        val settledByB = settlementService.applyFencedSettlement(
            batchId = batch.id,
            settledAmount = Money.of(50_000L, "EUR"),
            workerId = "worker-B",
            fencingToken = leaseB.fencingToken,
        )
        assertThat(settledByB.lastFencingToken).isEqualTo(2L)
        assertThat(settledByB.updatedBy).isEqualTo("worker-B")

        // 5. Worker A wakes up from GC pause and tries to write with stale token 1 -> PostgreSQL rejects!
        assertThatThrownBy {
            settlementService.applyFencedSettlement(
                batchId = batch.id,
                settledAmount = Money.of(99_999L, "EUR"),
                workerId = "worker-A",
                fencingToken = leaseA.fencingToken,
            )
        }.isInstanceOf(StaleFencingTokenException::class.java)

        // 6. Worker A attempts to release lock -> owner-verified Lua script refuses to delete Worker B's lock!
        assertThat(lockService.release(leaseA)).isFalse()

        // Verify Worker B still owns the lock (Worker C cannot acquire) and DB state belongs to Worker B
        assertThat(lockService.tryAcquire(resourceKey, ttl = Duration.ofSeconds(5), ownerToken = "worker-C")).isNull()

        val persisted = settlementService.getBatch(batch.id)
        assertThat(persisted.status).isEqualTo(SettlementBatchStatus.SETTLED)
        assertThat(persisted.settledAmountMinor).isEqualTo(50_000L)
        assertThat(persisted.lastFencingToken).isEqualTo(2L)
        assertThat(persisted.updatedBy).isEqualTo("worker-B")
        assertThat(auditLogRepository.findAllByBatchIdOrderByCreatedAtAsc(batch.id))
            .extracting<String> { it.workerId }
            .containsExactly("worker-B")

        // 7. Worker B releases its own lock cleanly
        assertThat(lockService.release(leaseB)).isTrue()
    }

    @Test
    fun `owner-verified lease extension succeeds only for active owner`() {
        val resourceKey = "extend-test:${UUID.randomUUID()}"
        val lease = requireNotNull(lockService.tryAcquire(resourceKey, ttl = Duration.ofSeconds(2), ownerToken = "owner-1"))
        val forgedLease = lease.copy(ownerToken = "intruder-2")

        assertThat(lockService.extend(forgedLease, Duration.ofSeconds(10))).isFalse()
        assertThat(lockService.extend(lease, Duration.ofSeconds(10))).isTrue()
        assertThat(lockService.release(forgedLease)).isFalse()
        assertThat(lockService.release(lease)).isTrue()
    }

    @Test
    fun `enforces mutual exclusion across 20 concurrent workers contesting the same lock`() {
        val resourceKey = "contended-resource:${UUID.randomUUID()}"

        val result = ConcurrencyHarness.runConcurrently(threads = 20) { idx ->
            lockService.tryAcquire(resourceKey, ttl = Duration.ofSeconds(5), ownerToken = "worker-$idx")
        }

        val acquiredLeases = result.successes().filterNotNull()
        assertThat(result.failureCount).isZero()
        assertThat(acquiredLeases).hasSize(1)
        assertThat(lockService.release(acquiredLeases.single())).isTrue()
    }

    @Test
    fun `issues strictly increasing fencing tokens across sequential lock acquisitions`() {
        val batch = settlementService.createBatch("SEQ-${UUID.randomUUID().toString().take(8)}", "USD")

        val tokens = (1..3).map { step ->
            val updated = settlementService.settleBatchUnderLock(
                batchId = batch.id,
                settledAmount = Money.of(1_000L * step, "USD"),
                workerId = "worker-$step",
            )
            updated.lastFencingToken
        }

        assertThat(tokens).containsExactly(1L, 2L, 3L)
        assertThat(auditLogRepository.findAllByBatchIdOrderByCreatedAtAsc(batch.id)).hasSize(3)
    }
}
