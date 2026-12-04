package io.github.siloverse.brokerage.ledger.api.holds.model.response

import io.github.siloverse.brokerage.ledger.api.holds.model.enums.HoldRefusalReason
import java.util.UUID

sealed interface HoldResult {

    data class Placed(
        val holdUuid: UUID,
        val replayed: Boolean
    ) : HoldResult

    data class Refused(
        val holdRefusalReason: HoldRefusalReason
    ) : HoldResult
}