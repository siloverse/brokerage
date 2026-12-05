package io.github.siloverse.brokerage.ledger.application.hold.adapter

import io.github.siloverse.brokerage.ledger.api.holds.model.enums.HoldRefusalReason
import io.github.siloverse.brokerage.ledger.api.holds.model.request.HoldFunds
import io.github.siloverse.brokerage.ledger.api.holds.model.response.CloseResult
import io.github.siloverse.brokerage.ledger.api.holds.model.response.HoldResult
import io.github.siloverse.brokerage.ledger.api.holds.services.Holds
import io.github.siloverse.brokerage.ledger.application.hold.adapter.mapper.HoldsMapper
import io.github.siloverse.brokerage.ledger.application.hold.services.HoldService
import io.github.siloverse.brokerage.ledger.domain.account.exception.InsufficientFundsException
import io.github.siloverse.brokerage.ledger.domain.hold.exception.HoldReferenceClosedException
import org.springframework.stereotype.Service
import java.util.UUID

@Service
class HoldsAdapter(
    private val holdService: HoldService,
    private val holdsMapper: HoldsMapper
) : Holds {
    override fun hold(holdFunds: HoldFunds): HoldResult {
        val instruction = holdsMapper.map(holdFunds)
        try {
            val holdReceipt = holdService.hold(instruction)
            return holdsMapper.map(holdReceipt)
        } catch (_: InsufficientFundsException) {
            return HoldResult.Refused(
                holdRefusalReason = HoldRefusalReason.INSUFFICIENT_BALANCE
            )
        } catch (_: HoldReferenceClosedException) {
            return HoldResult.Refused(
                holdRefusalReason = HoldRefusalReason.REFERENCE_CLOSED
            )
        }
    }

    override fun releaseAndClose(reference: UUID): CloseResult {
        val holdCloseReceipt = holdService.releaseAndClose(reference)
        return holdsMapper.map(holdCloseReceipt)
    }
}
