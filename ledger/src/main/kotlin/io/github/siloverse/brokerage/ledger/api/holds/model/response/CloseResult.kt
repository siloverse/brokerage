package io.github.siloverse.brokerage.ledger.api.holds.model.response

import java.util.UUID

sealed interface CloseResult {

    data class Released(
        val holdUuid: UUID,
        val releasedAmount: Long
    ) : CloseResult

    data object ClosedWithoutHold : CloseResult

    data object AlreadyClosed : CloseResult
}
