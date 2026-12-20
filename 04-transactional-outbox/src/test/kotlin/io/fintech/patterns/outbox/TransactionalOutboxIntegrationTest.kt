package io.fintech.patterns.outbox

import io.fintech.patterns.common.money.Money
import io.fintech.patterns.common.test.ConcurrencyHarness
import io.fintech.patterns.common.test.PostgresTestContainerConfig
import io.fintech.patterns.common.test.RedpandaTestContainerConfig
import io.fintech.patterns.outbox.domain.OutboxEventEntity
import io.fintech.patterns.outbox.domain.OutboxEventStatus
import io.fintech.patterns.outbox.repository.OutboxEventRepository
import io.fintech.patterns.outbox.repository.OutboxPaymentRepository
import io.fintech.patterns.outbox.repository.PaymentNotificationRepository
import io.fintech.patterns.outbox.service.KafkaOutboxEventPublisher
import io.fintech.patterns.outbox.service.OutboxEventPublisher
import io.fintech.patterns.outbox.service.OutboxPaymentService
import io.fintech.patterns.outbox.service.OutboxRelay
import org.awaitility.kotlin.atMost
import org.awaitility.kotlin.await
import org.awaitility.kotlin.untilAsserted
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.test.context.TestPropertySource
import java.time.Clock
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

@SpringBootTest
@Import(
    PostgresTestContainerConfig::class,
    RedpandaTestContainerConfig::class,
    TransactionalOutboxIntegrationTest.FaultInjectionConfig::class,
)
@TestPropertySource(
    properties = [
        "outbox.relay-enabled=false",
        "outbox.max-attempts=3",
        "outbox.base-retry-delay=1s",
    ],
)
class TransactionalOutboxIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    class FaultInjectionConfig {
        @Bean
        @Primary
        fun faultInjectablePublisher(delegate: KafkaOutboxEventPublisher): FaultInjectableOutboxPublisher =
            FaultInjectableOutboxPublisher(delegate)
    }

    class FaultInjectableOutboxPublisher(
        private val delegate: KafkaOutboxEventPublisher,
    ) : OutboxEventPublisher {
        val simulateBrokerDown = AtomicBoolean(false)
        val failingEventIds: MutableSet<UUID> = ConcurrentHashMap.newKeySet()

        override fun publish(event: OutboxEventEntity) {
            if (simulateBrokerDown.get() || event.id in failingEventIds) {
                throw RuntimeException("Simulated Kafka broker outage for event ${event.id}")
            }
            delegate.publish(event)
        }

        fun reset() {
            simulateBrokerDown.set(false)
            failingEventIds.clear()
        }
    }

    @Autowired
    private lateinit var outboxPaymentService: OutboxPaymentService

    @Autowired
    private lateinit var outboxRelay: OutboxRelay

    @Autowired
    private lateinit var faultPublisher: FaultInjectableOutboxPublisher

    @Autowired
    private lateinit var kafkaPublisher: KafkaOutboxEventPublisher

    @Autowired
    private lateinit var paymentRepository: OutboxPaymentRepository

    @Autowired
    private lateinit var outboxEventRepository: OutboxEventRepository

    @Autowired
    private lateinit var notificationRepository: PaymentNotificationRepository

    @Autowired
    private lateinit var clock: Clock

    @BeforeEach
    fun resetState() {
        faultPublisher.reset()
        notificationRepository.deleteAllInBatch()
        outboxEventRepository.deleteAllInBatch()
        paymentRepository.deleteAllInBatch()
    }

    @Test
    fun `captures payment atomically, relays via Redpanda, and creates downstream notification`() {
        val captured = outboxPaymentService.capturePayment("merchant-e2e", Money.of(12_500L, "EUR"))

        assertThat(paymentRepository.findById(captured.payment.id)).isPresent
        assertThat(outboxEventRepository.findById(captured.outboxEvent.id).orElseThrow().status)
            .isEqualTo(OutboxEventStatus.PENDING)

        val stats = outboxRelay.relayDueBatch()
        assertThat(stats.published).isEqualTo(1)
        assertThat(stats.failed).isZero()
        assertThat(outboxEventRepository.findById(captured.outboxEvent.id).orElseThrow().status)
            .isEqualTo(OutboxEventStatus.PUBLISHED)

        await atMost Duration.ofSeconds(15) untilAsserted {
            val notifications = notificationRepository.findByPaymentId(captured.payment.id)
            assertThat(notifications).hasSize(1)
            assertThat(notifications.single().eventId).isEqualTo(captured.outboxEvent.id)
        }
    }

    @Test
    fun `broker outage during relay preserves payment and delivers cleanly once broker recovers`() {
        val captured = outboxPaymentService.capturePayment("merchant-outage", Money.of(5_000L, "USD"))
        faultPublisher.simulateBrokerDown.set(true)

        val firstAttemptAt = clock.instant()
        val failedStats = outboxRelay.relayDueBatch(now = firstAttemptAt)
        assertThat(failedStats.failed).isEqualTo(1)
        assertThat(paymentRepository.findById(captured.payment.id)).isPresent

        val afterFailure = outboxEventRepository.findById(captured.outboxEvent.id).orElseThrow()
        assertThat(afterFailure.status).isEqualTo(OutboxEventStatus.PENDING)
        assertThat(afterFailure.attempts).isEqualTo(1)
        assertThat(afterFailure.nextAttemptAt).isAfter(firstAttemptAt)

        // Broker recovers; relay runs once backoff elapses
        faultPublisher.simulateBrokerDown.set(false)
        val recoveredStats = outboxRelay.relayDueBatch(now = afterFailure.nextAttemptAt.plusSeconds(1))
        assertThat(recoveredStats.published).isEqualTo(1)

        await atMost Duration.ofSeconds(15) untilAsserted {
            assertThat(notificationRepository.findByPaymentId(captured.payment.id)).hasSize(1)
        }
    }

    @Test
    fun `poison event moves to DEAD_LETTER after maxAttempts without blocking healthy events`() {
        val poison = outboxPaymentService.capturePayment("merchant-poison", Money.of(1_000L, "USD"))
        val healthy = outboxPaymentService.capturePayment("merchant-healthy", Money.of(2_000L, "USD"))
        faultPublisher.failingEventIds.add(poison.outboxEvent.id)

        var simNow = clock.instant()
        // Attempt 1: poison fails, healthy publishes
        val firstStats = outboxRelay.relayDueBatch(now = simNow)
        assertThat(firstStats.published).isEqualTo(1)
        assertThat(firstStats.failed).isEqualTo(1)

        // Attempts 2 and 3 exhaust maxAttempts=3
        repeat(2) {
            simNow = simNow.plusSeconds(10)
            outboxRelay.relayDueBatch(now = simNow)
        }

        val finalPoison = outboxEventRepository.findById(poison.outboxEvent.id).orElseThrow()
        val finalHealthy = outboxEventRepository.findById(healthy.outboxEvent.id).orElseThrow()

        assertThat(finalPoison.status).isEqualTo(OutboxEventStatus.DEAD_LETTER)
        assertThat(finalPoison.attempts).isEqualTo(3)
        assertThat(finalHealthy.status).isEqualTo(OutboxEventStatus.PUBLISHED)
    }

    @Test
    fun `duplicate Kafka redeliveries are deduplicated by processed_events`() {
        val captured = outboxPaymentService.capturePayment("merchant-dup", Money.of(7_500L, "GBP"))
        val event = outboxEventRepository.findById(captured.outboxEvent.id).orElseThrow()

        // Simulate at-least-once broker/relay redelivery by publishing the identical event 5 times
        repeat(5) {
            kafkaPublisher.publish(event)
        }

        await atMost Duration.ofSeconds(15) untilAsserted {
            assertThat(notificationRepository.findByPaymentId(captured.payment.id)).hasSize(1)
        }

        // Give any remaining duplicate deliveries a moment and verify still strictly 1 notification
        Thread.sleep(500)
        assertThat(notificationRepository.findByPaymentId(captured.payment.id)).hasSize(1)
    }

    @Test
    fun `concurrent outbox relay workers process batch without duplicate claims via SKIP LOCKED`() {
        val count = 20
        repeat(count) { idx ->
            outboxPaymentService.capturePayment("merchant-$idx", Money.of(1_000L + idx, "EUR"))
        }

        val result = ConcurrencyHarness.runConcurrently(threads = 5) {
            var publishedByWorker = 0
            while (true) {
                val stats = outboxRelay.relayDueBatch(batchSize = 2)
                if (stats.claimed == 0) break
                publishedByWorker += stats.published
            }
            publishedByWorker
        }

        assertThat(result.failureCount).isZero()
        assertThat(result.successes().sum()).isEqualTo(count)
        assertThat(outboxEventRepository.findAll())
            .allSatisfy { assertThat(it.status).isEqualTo(OutboxEventStatus.PUBLISHED) }
    }
}
