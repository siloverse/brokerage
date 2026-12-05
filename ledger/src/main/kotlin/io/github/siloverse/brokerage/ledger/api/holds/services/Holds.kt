package io.github.siloverse.brokerage.ledger.api.holds.services

import io.github.siloverse.brokerage.ledger.api.holds.model.request.HoldFunds
import io.github.siloverse.brokerage.ledger.api.holds.model.response.CloseResult
import io.github.siloverse.brokerage.ledger.api.holds.model.response.HoldResult
import java.util.UUID

interface Holds {
    fun hold(holdFunds: HoldFunds): HoldResult
    fun releaseAndClose(reference: UUID): CloseResult
}
