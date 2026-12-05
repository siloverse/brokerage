package io.github.siloverse.brokerage.ledger.infrastructure.web.model

import java.util.UUID

data class HoldCloseResponse(
    val outcome: String,
    val holdUuid: UUID?,
    val releasedAmount: Long,
)
