package io.github.siloverse.brokerage.orders.domain.order.model

import io.github.siloverse.brokerage.orders.domain.order.model.enums.AbandonReason

sealed interface HoldOutcome {
    data object HoldPlaced : HoldOutcome
    data class HoldRefused(val reason: AbandonReason) : HoldOutcome
    data object HoldClosed : HoldOutcome
}
