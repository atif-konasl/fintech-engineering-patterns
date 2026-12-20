package io.fintech.patterns.common.web

import io.fintech.patterns.common.error.DomainException
import io.fintech.patterns.common.money.CurrencyMismatchException
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import java.net.URI

@RestControllerAdvice
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class GlobalExceptionHandler {

    @ExceptionHandler(DomainException::class)
    fun handleDomainException(ex: DomainException): ProblemDetail =
        ProblemDetail.forStatusAndDetail(ex.status, ex.message).apply {
            type = URI.create("urn:fintech:error:${ex.errorCode.lowercase()}")
            title = ex.errorCode
            setProperty("errorCode", ex.errorCode)
        }

    @ExceptionHandler(CurrencyMismatchException::class)
    fun handleCurrencyMismatch(ex: CurrencyMismatchException): ProblemDetail =
        ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, ex.message ?: "Currency mismatch").apply {
            type = URI.create("urn:fintech:error:currency_mismatch")
            title = "CURRENCY_MISMATCH"
            setProperty("errorCode", "CURRENCY_MISMATCH")
        }

    @ExceptionHandler(IllegalArgumentException::class)
    fun handleIllegalArgument(ex: IllegalArgumentException): ProblemDetail =
        ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.message ?: "Invalid request").apply {
            type = URI.create("urn:fintech:error:invalid_argument")
            title = "INVALID_ARGUMENT"
            setProperty("errorCode", "INVALID_ARGUMENT")
        }

    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun handleValidation(ex: MethodArgumentNotValidException): ProblemDetail {
        val fieldErrors = ex.bindingResult.fieldErrors.associate { it.field to (it.defaultMessage ?: "invalid") }
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Request validation failed").apply {
            type = URI.create("urn:fintech:error:validation_failed")
            title = "VALIDATION_FAILED"
            setProperty("errorCode", "VALIDATION_FAILED")
            setProperty("errors", fieldErrors)
        }
    }
}
