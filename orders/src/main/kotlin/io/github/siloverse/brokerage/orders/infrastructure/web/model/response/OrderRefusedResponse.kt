package io.github.siloverse.brokerage.orders.infrastructure.web.model.response

import io.github.siloverse.brokerage.orders.domain.order.model.enums.AbandonReason
import java.util.UUID

data class OrderRefusedResponse(
    val orderUuid: UUID,
    val reason: AbandonReason,
)
