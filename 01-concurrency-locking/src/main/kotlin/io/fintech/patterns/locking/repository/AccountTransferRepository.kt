package io.fintech.patterns.locking.repository

import io.fintech.patterns.locking.domain.AccountTransferEntity
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface AccountTransferRepository : JpaRepository<AccountTransferEntity, UUID>
