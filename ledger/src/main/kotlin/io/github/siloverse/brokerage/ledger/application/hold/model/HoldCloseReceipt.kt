package io.github.siloverse.brokerage.ledger.application.hold.model

import java.util.UUID

sealed interface HoldCloseReceipt {
    data class Released(val holdUuid: UUID, val releasedAmount: Long) : HoldCloseReceipt
    data object ClosedWithoutHold : HoldCloseReceipt
    data object AlreadyClosed : HoldCloseReceipt
}