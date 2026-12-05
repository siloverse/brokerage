package io.github.siloverse.brokerage.orders.infrastructure.web.controllers

import org.slf4j.LoggerFactory
import org.springframework.dao.PessimisticLockingFailureException
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.UncategorizedSQLException
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

@RestControllerAdvice(basePackageClasses = [OrdersBusyAdvice::class])
class OrdersBusyAdvice {

    private val logger = LoggerFactory.getLogger(javaClass)

    @ExceptionHandler(UncategorizedSQLException::class)
    fun lockTimeout(e: UncategorizedSQLException): ResponseEntity<Map<String, String?>> {
        if (e.sqlException?.sqlState != LOCK_NOT_AVAILABLE) throw e
        logger.warn("orders busy: a statement gave up waiting for a lock")
        return busy()
    }

    @ExceptionHandler(CannotCreateTransactionException::class)
    fun noConnection(e: CannotCreateTransactionException): ResponseEntity<Map<String, String?>> {
        logger.warn("orders busy: no database connection was free: {}", e.mostSpecificCause.message)
        return busy()
    }

    @ExceptionHandler(PessimisticLockingFailureException::class)
    fun lostTransaction(e: PessimisticLockingFailureException): ResponseEntity<Map<String, String?>> {
        logger.warn("orders busy: a transaction lost against others: {}", e.mostSpecificCause.message)
        return busy()
    }

    private fun busy(): ResponseEntity<Map<String, String?>> =
        ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
            .header(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS)
            .body(mapOf("error" to "busy, try again with the same Idempotency-Key"))

    companion object {
        const val LOCK_NOT_AVAILABLE = "55P03"
        const val RETRY_AFTER_SECONDS = "1"
    }
}
