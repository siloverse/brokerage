package io.github.siloverse.brokerage.orders.infrastructure.web.model.request

import io.github.siloverse.brokerage.orders.domain.Side
import java.util.UUID

data class PlaceOrderRequest(
    val userUuid: UUID,
    val instrument: String,
    val side: Side,
    val quantity: Long,
    val limitPriceMinor: Long,
)
