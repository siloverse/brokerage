package io.github.siloverse.brokerage.orders.domain.order.model

import io.github.siloverse.brokerage.orders.domain.Instrument
import io.github.siloverse.brokerage.orders.domain.Price
import io.github.siloverse.brokerage.orders.domain.Quantity
import io.github.siloverse.brokerage.orders.domain.Side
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
)
