package io.github.siloverse.brokerage.orders.application.placeorder.model

import io.github.siloverse.brokerage.orders.domain.Instrument
import io.github.siloverse.brokerage.orders.domain.Price
import io.github.siloverse.brokerage.orders.domain.Quantity
import io.github.siloverse.brokerage.orders.domain.Side
import java.util.UUID

data class PlaceOrderInstruction(
    val userUuid: UUID,
    val idempotencyKey: UUID,
    val instrument: Instrument,
    val side: Side,
    val quantity: Quantity,
    val limitPrice: Price,
) {
    init {
        require(quantity.shares > 0) { "quantity must be positive" }
        require(limitPrice.minorUnits > 0) { "limit price must be positive" }
        require(instrument.symbol.isNotBlank()) { "instrument is not provided" }
    }
}
