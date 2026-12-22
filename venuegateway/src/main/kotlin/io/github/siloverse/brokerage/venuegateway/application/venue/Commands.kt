package io.github.siloverse.brokerage.venuegateway.application.venue

import io.github.siloverse.brokerage.venuegateway.domain.Price
import io.github.siloverse.brokerage.venuegateway.domain.Quantity
import io.github.siloverse.brokerage.venuegateway.domain.Side
import io.github.siloverse.brokerage.venuegateway.domain.TimeInForce
import io.github.siloverse.brokerage.venuegateway.domain.ClientOrderId
import io.github.siloverse.brokerage.venuegateway.domain.VenueOrderId
import io.github.siloverse.brokerage.venuegateway.domain.Instrument

data class NewOrder(
    val clientOrderId: ClientOrderId,
    val instrument: Instrument,
    val side: Side,
    val limitPrice: Price,
    val quantity: Quantity,
    val timeInForce: TimeInForce = TimeInForce.DAY,
)

data class CancelOrder(
    val clientOrderId: ClientOrderId,
    /** Known once the submit receipt arrived; null when cancelling an order still in flight. */
    val venueOrderId: VenueOrderId?,
)
