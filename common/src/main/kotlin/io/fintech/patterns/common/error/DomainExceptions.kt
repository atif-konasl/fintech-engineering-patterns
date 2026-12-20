package io.fintech.patterns.common.error

import org.springframework.http.HttpStatus

sealed class DomainException(
    val status: HttpStatus,
    val errorCode: String,
    override val message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

class ResourceNotFoundException(
    message: String,
) : DomainException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", message)

class InsufficientFundsException(
    message: String,
) : DomainException(HttpStatus.UNPROCESSABLE_ENTITY, "INSUFFICIENT_FUNDS", message)

class ConflictException(
    message: String,
    errorCode: String = "CONFLICT",
    cause: Throwable? = null,
) : DomainException(HttpStatus.CONFLICT, errorCode, message, cause)

class PreconditionFailedException(
    message: String,
) : DomainException(HttpStatus.PRECONDITION_FAILED, "PRECONDITION_FAILED", message)

class PreconditionRequiredException(
    message: String,
) : DomainException(HttpStatus.PRECONDITION_REQUIRED, "PRECONDITION_REQUIRED", message)

class UnprocessableEntityException(
    message: String,
    errorCode: String = "UNPROCESSABLE_ENTITY",
) : DomainException(HttpStatus.UNPROCESSABLE_ENTITY, errorCode, message)

class LockAcquisitionTimeoutException(
    message: String,
    cause: Throwable? = null,
) : DomainException(HttpStatus.SERVICE_UNAVAILABLE, "LOCK_TIMEOUT", message, cause)

class StaleFencingTokenException(
    message: String,
) : DomainException(HttpStatus.CONFLICT, "STALE_FENCING_TOKEN", message)
