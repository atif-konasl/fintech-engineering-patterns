package io.fintech.patterns.locking.service

import io.fintech.patterns.common.error.LockAcquisitionTimeoutException
import jakarta.persistence.EntityManager
import org.hibernate.PessimisticLockException
import org.springframework.dao.CannotAcquireLockException
import org.springframework.dao.PessimisticLockingFailureException
import org.springframework.stereotype.Component
import java.sql.SQLException
import java.time.Duration

/**
 * Sets PostgreSQL's transaction-scoped `lock_timeout`.
 *
 * Why not `@QueryHint("jakarta.persistence.lock.timeout", "2000")`?
 * PostgreSQL's `SELECT ... FOR UPDATE` syntax only supports `NOWAIT` (timeout = 0) and
 * `SKIP LOCKED` (timeout = -2); Hibernate ignores positive millisecond hints on PostgreSQL.
 * Executing `SET LOCAL lock_timeout` guarantees real bounded waits scoped strictly to the
 * active transaction.
 */
@Component
class PostgresLockTimeout(
    private val entityManager: EntityManager,
) {
    fun apply(timeout: Duration) {
        val millis = timeout.toMillis()
        require(millis in 1L..60_000L) { "lock_timeout must be between 1ms and 60000ms, got ${millis}ms" }
        entityManager.createNativeQuery("SET LOCAL lock_timeout = '${millis}ms'").executeUpdate()
    }

    fun <T> translateLockTimeout(block: () -> T): T =
        try {
            block()
        } catch (ex: PessimisticLockingFailureException) {
            if (isLockTimeout(ex)) {
                throw LockAcquisitionTimeoutException("Timed out waiting to acquire PostgreSQL row lock", ex)
            }
            throw ex
        } catch (ex: CannotAcquireLockException) {
            if (isLockTimeout(ex)) {
                throw LockAcquisitionTimeoutException("Timed out waiting to acquire PostgreSQL row lock", ex)
            }
            throw ex
        } catch (ex: PessimisticLockException) {
            if (isLockTimeout(ex)) {
                throw LockAcquisitionTimeoutException("Timed out waiting to acquire PostgreSQL row lock", ex)
            }
            throw ex
        }

    private fun isLockTimeout(ex: Throwable): Boolean {
        var current: Throwable? = ex
        while (current != null) {
            if (current is SQLException && current.sqlState == PG_LOCK_NOT_AVAILABLE) {
                return true
            }
            current = current.cause
        }
        return false
    }

    companion object {
        // PostgreSQL SQLSTATE 55P03: lock_not_available (triggered by NOWAIT or lock_timeout)
        private const val PG_LOCK_NOT_AVAILABLE = "55P03"
    }
}
