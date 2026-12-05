package io.github.siloverse.brokerage.orders.infrastructure.web.model.response

import io.github.siloverse.brokerage.ledger.api.holds.model.enums.HoldRefusalReason

data class OrderRefusedResponse(
    val reason: HoldRefusalReason,
)
