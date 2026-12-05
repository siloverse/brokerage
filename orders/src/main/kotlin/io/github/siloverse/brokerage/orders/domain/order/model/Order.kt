package io.github.siloverse.brokerage.orders.domain.order.model

import io.github.siloverse.brokerage.orders.domain.Instrument
import io.github.siloverse.brokerage.orders.domain.Price
import io.github.siloverse.brokerage.orders.domain.Quantity
import io.github.siloverse.brokerage.orders.domain.Side
import io.github.siloverse.brokerage.orders.domain.order.model.enums.AbandonReason
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import java.util.UUID

data class Order(
    val uuid: UUID,
    val userUuid: UUID,
    val idempotencyKey: UUID,
    val instrument: Instrument,
    val side: Side,
    val quantity: Quantity,
    val limitPrice: Price,
    val status: OrderStatus,
    val abandonReason: AbandonReason? = null,
) {
    fun after(outcome: HoldOutcome): Order {
        return when (status) {
            OrderStatus.RESERVING if outcome is HoldOutcome.HoldPlaced ->
                copy(status = OrderStatus.PENDING_SUBMISSION)

            OrderStatus.RESERVING if outcome is HoldOutcome.HoldRefused ->
                copy(status = OrderStatus.RELEASING, abandonReason = outcome.reason)

            OrderStatus.RELEASING if outcome is HoldOutcome.HoldClosed ->
                copy(status = OrderStatus.ABANDONED)

            else -> throw IllegalStateException("Order $uuid in status $status cannot take outcome $outcome")
        }
    }
}
