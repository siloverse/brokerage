package io.github.siloverse.brokerage.ledger.api.holds.model.request

import io.github.siloverse.brokerage.ledger.api.holds.model.enums.HoldAsset
import java.util.UUID

data class HoldFunds(
    val reference: UUID,
    val userUuid: UUID,
    val holdAsset: HoldAsset,
    val assetCode: String,
    val amount: Long,
)