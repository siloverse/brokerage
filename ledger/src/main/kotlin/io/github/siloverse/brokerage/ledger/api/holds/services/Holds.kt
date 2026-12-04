package io.github.siloverse.brokerage.ledger.api.holds.services

import io.github.siloverse.brokerage.ledger.api.holds.model.request.HoldFunds
import io.github.siloverse.brokerage.ledger.api.holds.model.response.HoldResult

interface Holds {
    fun hold(holdFunds: HoldFunds): HoldResult
}