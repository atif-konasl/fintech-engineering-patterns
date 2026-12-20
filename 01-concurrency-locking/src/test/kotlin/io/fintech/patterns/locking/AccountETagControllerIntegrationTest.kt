package io.fintech.patterns.locking

import io.fintech.patterns.common.test.PostgresTestContainerConfig
import io.fintech.patterns.locking.domain.AccountEntity
import io.fintech.patterns.locking.repository.AccountRepository
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Clock

@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresTestContainerConfig::class)
class AccountETagControllerIntegrationTest {

    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var accountRepository: AccountRepository

    @Autowired
    private lateinit var clock: Clock

    @BeforeEach
    fun cleanUp() {
        accountRepository.deleteAllInBatch()
    }

    @Test
    fun `enforces HTTP ETag and If-Match optimistic concurrency on daily limit updates`() {
        val account = accountRepository.saveAndFlush(
            AccountEntity(
                ownerId = "merchant-1",
                balanceMinor = 50_000L,
                dailyLimitMinor = 100_000L,
                currency = "EUR",
                createdAt = clock.instant(),
            ),
        )

        // 1. GET returns ETag matching current @Version ("0")
        mockMvc.perform(get("/api/v1/accounts/${account.id}"))
            .andExpect(status().isOk)
            .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
            .andExpect(jsonPath("$.dailyLimitMinor").value(100_000))

        // 2. PATCH without If-Match returns 428 Precondition Required
        mockMvc.perform(
            patch("/api/v1/accounts/${account.id}/daily-limit")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"dailyLimitMinor": 250000}"""),
        )
            .andExpect(status().isPreconditionRequired)
            .andExpect(jsonPath("$.errorCode").value("PRECONDITION_REQUIRED"))

        // 3. PATCH with matching If-Match succeeds and bumps ETag to "1"
        mockMvc.perform(
            patch("/api/v1/accounts/${account.id}/daily-limit")
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"dailyLimitMinor": 250000}"""),
        )
            .andExpect(status().isOk)
            .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
            .andExpect(jsonPath("$.dailyLimitMinor").value(250_000))
            .andExpect(jsonPath("$.version").value(1))

        // 4. Stale client retrying with old ETag "0" receives 412 Precondition Failed
        mockMvc.perform(
            patch("/api/v1/accounts/${account.id}/daily-limit")
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"dailyLimitMinor": 500000}"""),
        )
            .andExpect(status().isPreconditionFailed)
            .andExpect(jsonPath("$.errorCode").value("PRECONDITION_FAILED"))
    }
}
