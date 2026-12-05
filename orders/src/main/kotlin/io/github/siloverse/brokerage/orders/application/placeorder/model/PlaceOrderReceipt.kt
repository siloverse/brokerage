package io.github.siloverse.brokerage.orders.application.placeorder.model

import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.domain.order.model.enums.AbandonReason

sealed interface PlaceOrderReceipt {
    data class Placed(val order: Order, val replayed: Boolean) : PlaceOrderReceipt
    data class Abandoned(val order: Order, val reason: AbandonReason) : PlaceOrderReceipt
    data class InProgress(val order: Order) : PlaceOrderReceipt
}
