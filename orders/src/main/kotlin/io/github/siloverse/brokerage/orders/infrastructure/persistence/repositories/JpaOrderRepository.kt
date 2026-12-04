package io.github.siloverse.brokerage.orders.infrastructure.persistence.repositories

import io.github.siloverse.brokerage.orders.domain.order.exception.DuplicateOrderException
import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.domain.order.repositories.OrderRepository
import io.github.siloverse.brokerage.orders.infrastructure.persistence.mapper.OrderEntityMapper
import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Repository
import java.util.UUID

@Repository
class JpaOrderRepository(
    private val springData: SpringDataOrderRepository,
    private val mapper: OrderEntityMapper,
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

    private fun violated(e: DataIntegrityViolationException): String? {
        return generateSequence<Throwable>(e) { it.cause }
            .filterIsInstance<ConstraintViolationException>()
            .firstOrNull()
            ?.constraintName
    }
}
