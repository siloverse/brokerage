package io.github.siloverse.brokerage.orders.domain.order.repositories

import io.github.siloverse.brokerage.orders.domain.order.model.Order
import java.util.UUID

interface OrderRepository {

    fun add(order: Order)

    fun findByUuid(uuid: UUID): Order?

    fun findByIdempotencyKey(userUuid: UUID, idempotencyKey: UUID): Order?
}
