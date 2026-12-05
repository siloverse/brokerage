package io.github.siloverse.brokerage.ledger.application.hold.adapter.mapper

import io.github.siloverse.brokerage.ledger.api.holds.model.enums.HoldAsset
import io.github.siloverse.brokerage.ledger.api.holds.model.request.HoldFunds
import io.github.siloverse.brokerage.ledger.api.holds.model.response.CloseResult
import io.github.siloverse.brokerage.ledger.api.holds.model.response.HoldResult
import io.github.siloverse.brokerage.ledger.application.hold.model.HoldCloseReceipt
import io.github.siloverse.brokerage.ledger.application.hold.model.HoldInstruction
import io.github.siloverse.brokerage.ledger.application.hold.model.HoldReceipt
import io.github.siloverse.brokerage.ledger.domain.account.model.enums.AssetType
import org.springframework.stereotype.Service

@Service
class HoldsMapper {

    fun map(holdFunds: HoldFunds): HoldInstruction {
        return HoldInstruction(
            reference = holdFunds.reference,
            userUuid = holdFunds.userUuid,
            assetType = when (holdFunds.holdAsset) {
                HoldAsset.CASH -> AssetType.CASH
                HoldAsset.POSITION -> AssetType.POSITION
            },
            assetCode = holdFunds.assetCode,
            amount = holdFunds.amount
        )
    }

    fun map(holdReceipt: HoldReceipt): HoldResult {
        return HoldResult.Placed(
            holdUuid = holdReceipt.holdUuid,
            replayed = holdReceipt.replayed
        )
    }

    fun map(holdCloseReceipt: HoldCloseReceipt): CloseResult {
        return when (holdCloseReceipt) {
            is HoldCloseReceipt.Released -> CloseResult.Released(
                holdUuid = holdCloseReceipt.holdUuid,
                releasedAmount = holdCloseReceipt.releasedAmount
            )
            HoldCloseReceipt.ClosedWithoutHold -> CloseResult.ClosedWithoutHold
            HoldCloseReceipt.AlreadyClosed -> CloseResult.AlreadyClosed
        }
    }
}
