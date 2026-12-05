package io.github.siloverse.brokerage.orders.infrastructure.web.model.response

import io.github.siloverse.brokerage.orders.domain.Side
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import java.util.UUID

data class OrderResponse(
    val uuid: UUID,
    val userUuid: UUID,
    val instrument: String,
    val side: Side,
    val quantity: Long,
    val limitPriceMinor: Long,
    val status: OrderStatus,
)
