package io.github.siloverse.brokerage.orders.application.placeorder.services

import io.github.siloverse.brokerage.ledger.api.holds.model.enums.HoldAsset
import io.github.siloverse.brokerage.ledger.api.holds.model.request.HoldFunds
import io.github.siloverse.brokerage.ledger.api.holds.model.response.HoldResult
import io.github.siloverse.brokerage.ledger.api.holds.services.Holds
import io.github.siloverse.brokerage.orders.application.placeorder.config.settings.FeeSettings
import io.github.siloverse.brokerage.orders.domain.Side
import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.domain.order.model.enums.Currency
import org.springframework.stereotype.Service

@Service
class OrderHoldService(
    private val holds: Holds,
    private val feeSettings: FeeSettings,
) {
    fun holdFunds(newOrder: Order): HoldResult {
        val holdFunds = when (newOrder.side) {
            Side.BUY -> HoldFunds(
                reference = newOrder.uuid,
                userUuid = newOrder.userUuid,
                holdAsset = HoldAsset.CASH,
                assetCode = Currency.EUR.name,
                amount = Math.multiplyExact(
                    newOrder.limitPrice.minorUnits,
                    newOrder.quantity.shares
                ) + feeSettings.maxFeeMinor
            )

            Side.SELL -> HoldFunds(
                reference = newOrder.uuid,
                userUuid = newOrder.userUuid,
                holdAsset = HoldAsset.POSITION,
                assetCode = newOrder.instrument.symbol,
                amount = newOrder.quantity.shares
            )
        }


        val holdResult = holds.hold(holdFunds)
        return holdResult
    }
}