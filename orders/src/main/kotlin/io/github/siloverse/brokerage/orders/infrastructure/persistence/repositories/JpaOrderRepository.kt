package io.github.siloverse.brokerage.orders.infrastructure.persistence.repositories

import io.github.siloverse.brokerage.orders.domain.order.exception.DuplicateOrderException
import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.domain.order.model.enums.AbandonReason
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import io.github.siloverse.brokerage.orders.domain.order.repositories.OrderRepository
import io.github.siloverse.brokerage.orders.infrastructure.persistence.mapper.OrderEntityMapper
import io.github.siloverse.pagination.core.offset.OffsetRequest
import io.github.siloverse.pagination.spring.util.toPageable
import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.OffsetDateTime
import java.util.UUID

@Repository
class JpaOrderRepository(
    private val springData: SpringDataOrderRepository,
    private val mapper: OrderEntityMapper,
    private val ordersClock: Clock
) : OrderRepository {

    override fun add(order: Order) {
        try {
            springData.saveAndFlush(mapper.toEntity(order))
        } catch (e: DataIntegrityViolationException) {
            if (violated(e) == "orders_idempotency_key_once") {
                throw DuplicateOrderException(order.userUuid, order.idempotencyKey)
            }
            throw e
        }
    }

    override fun findByUuid(uuid: UUID): Order? {
        return springData.findByUuid(uuid)?.let(mapper::toDomain)
    }

    override fun findByIdempotencyKey(userUuid: UUID, idempotencyKey: UUID): Order? {
        return springData.findByUserUuidAndIdempotencyKey(userUuid, idempotencyKey)?.let(mapper::toDomain)
    }

    override fun changeStatus(
        uuid: UUID,
        from: OrderStatus,
        to: OrderStatus,
        abandonReason: AbandonReason?
    ): Boolean {
        return springData.changeStatus(
            uuid = uuid,
            from = from,
            to = to,
            now = OffsetDateTime.now(ordersClock),
            abandonReason = abandonReason
        ) == 1
    }

    override fun findStuckInIntake(updatedBefore: OffsetDateTime, offsetRequest: OffsetRequest): List<Order> {
        return springData.findByStatusInAndUpdatedAtBefore(
            statuses = IN_INTAKE,
            updatedBefore = updatedBefore,
            pageable = offsetRequest.toPageable()
        ).map(mapper::toDomain)
    }

    private fun violated(e: DataIntegrityViolationException): String? {
        return generateSequence<Throwable>(e) { it.cause }
            .filterIsInstance<ConstraintViolationException>()
            .firstOrNull()
            ?.constraintName
    }

    private companion object {
        val IN_INTAKE = listOf(OrderStatus.RESERVING, OrderStatus.RELEASING)
    }
}
