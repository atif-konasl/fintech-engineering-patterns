package io.fintech.patterns.resilience.ratelimit

import com.fasterxml.jackson.databind.ObjectMapper
import io.fintech.patterns.resilience.config.RateLimitAlgorithm
import io.fintech.patterns.resilience.config.RateLimitProperties
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ProblemDetail
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.net.URI

/**
 * Servlet filter enforcing distributed per-client rate limits on `/api/v1/` endpoints.
 *
 * Emits standard `X-RateLimit-Limit`, `X-RateLimit-Remaining`, `X-RateLimit-Algorithm`, and
 * `Retry-After` headers with RFC 7807 `ProblemDetail` payloads on rejection (`429` or `503`).
 */
@Component
class RateLimitingFilter(
    private val rateLimiterService: RedisRateLimiterService,
    private val properties: RateLimitProperties,
    private val objectMapper: ObjectMapper,
) : OncePerRequestFilter() {

    override fun shouldNotFilter(request: HttpServletRequest): Boolean =
        !properties.enabled || !request.requestURI.startsWith("/api/v1/")

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val clientId = request.getHeader(HEADER_CLIENT_ID)?.takeIf { it.isNotBlank() }
            ?: request.remoteAddr
            ?: "anonymous"

        val algorithm = request.getHeader(HEADER_ALGORITHM)
            ?.takeIf { it.isNotBlank() }
            ?.let { raw -> runCatching { RateLimitAlgorithm.valueOf(raw.uppercase()) }.getOrNull() }
            ?: properties.defaultAlgorithm

        val decision = rateLimiterService.evaluate(clientKey = clientId, algorithm = algorithm)

        response.setHeader(HEADER_LIMIT, decision.limit.toString())
        response.setHeader(HEADER_REMAINING, decision.remaining.toString())
        response.setHeader(HEADER_ALGORITHM, decision.algorithm.name)

        if (!decision.allowed) {
            val status = if (decision.degradedFailClosed) {
                HttpStatus.SERVICE_UNAVAILABLE
            } else {
                HttpStatus.TOO_MANY_REQUESTS
            }
            val code = if (decision.degradedFailClosed) "RATE_LIMITER_UNAVAILABLE" else "RATE_LIMIT_EXCEEDED"
            val detail = if (decision.degradedFailClosed) {
                "Rate limiting backend unavailable (fail-closed policy)"
            } else {
                "Rate limit exceeded for client '$clientId' (${decision.algorithm}); retry after ${decision.retryAfterSeconds}s"
            }

            response.status = status.value()
            response.contentType = MediaType.APPLICATION_PROBLEM_JSON_VALUE
            response.setHeader(HttpHeaders.RETRY_AFTER, decision.retryAfterSeconds.toString())

            val problem = ProblemDetail.forStatusAndDetail(status, detail).apply {
                type = URI.create("urn:fintech:error:${code.lowercase()}")
                title = code
                setProperty("errorCode", code)
            }
            objectMapper.writeValue(response.writer, problem)
            return
        }

        filterChain.doFilter(request, response)
    }

    companion object {
        const val HEADER_CLIENT_ID = "X-Client-Id"
        const val HEADER_LIMIT = "X-RateLimit-Limit"
        const val HEADER_REMAINING = "X-RateLimit-Remaining"
        const val HEADER_ALGORITHM = "X-RateLimit-Algorithm"
    }
}
