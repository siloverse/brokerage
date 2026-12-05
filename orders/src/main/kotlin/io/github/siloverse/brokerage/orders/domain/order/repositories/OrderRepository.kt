package io.github.siloverse.brokerage.orders.domain.order.repositories

import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import java.util.UUID

interface OrderRepository {

    fun add(order: Order)

    fun findByUuid(uuid: UUID): Order?

    fun findByIdempotencyKey(userUuid: UUID, idempotencyKey: UUID): Order?

    fun changeStatus(uuid: UUID, from: OrderStatus, to: OrderStatus): Boolean

    fun deleteInStatus(uuid: UUID, status: OrderStatus): Boolean
}
