package io.fintech.patterns.locking.repository

import io.fintech.patterns.locking.domain.AccountEntity
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface AccountRepository : JpaRepository<AccountEntity, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM AccountEntity a WHERE a.id = :id")
    fun findByIdForUpdate(@Param("id") id: UUID): AccountEntity?

    /**
     * Acquires row-level `FOR UPDATE` locks in deterministic primary-key order to eliminate
     * circular-wait deadlocks when concurrent transfers move funds in opposite directions (A->B and B->A).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM AccountEntity a WHERE a.id IN :ids ORDER BY a.id ASC")
    fun findAllByIdInForUpdateOrdered(@Param("ids") ids: Collection<UUID>): List<AccountEntity>

    /**
     * Deliberately bypasses Hibernate's `@Version` check to demonstrate the classic lost-update bug
     * present in unversioned read-modify-write codebases.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE AccountEntity a SET a.balanceMinor = :newBalance, a.updatedAt = :updatedAt WHERE a.id = :id")
    fun updateBalanceWithoutLocking(
        @Param("id") id: UUID,
        @Param("newBalance") newBalance: Long,
        @Param("updatedAt") updatedAt: Instant,
    ): Int
}
