package io.github.siloverse.brokerage.orders.application.placeorder.model

import io.github.siloverse.brokerage.ledger.api.holds.model.enums.HoldRefusalReason
import io.github.siloverse.brokerage.orders.domain.order.model.Order


sealed interface PlaceOrderReceipt {
    data class Placed(val order: Order, val replayed: Boolean) : PlaceOrderReceipt
    data class Refused(val reason: HoldRefusalReason) : PlaceOrderReceipt
}
