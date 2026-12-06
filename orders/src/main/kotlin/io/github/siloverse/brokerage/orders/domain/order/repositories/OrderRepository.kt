package io.github.siloverse.brokerage.orders.domain.order.repositories

import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.domain.order.model.enums.AbandonReason
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import io.github.siloverse.pagination.core.offset.OffsetRequest
import java.time.OffsetDateTime
import java.util.UUID

interface OrderRepository {

    fun add(order: Order)

    fun findByUuid(uuid: UUID): Order?

    fun findByIdempotencyKey(userUuid: UUID, idempotencyKey: UUID): Order?

    fun changeStatus(uuid: UUID, from: OrderStatus, to: OrderStatus, abandonReason: AbandonReason?): Boolean

    fun findStuckInIntake(updatedBefore: OffsetDateTime, offsetRequest: OffsetRequest): List<Order>
}
