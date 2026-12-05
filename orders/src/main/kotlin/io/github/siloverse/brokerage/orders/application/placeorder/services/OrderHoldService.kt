package io.github.siloverse.brokerage.orders.application.placeorder.services

import io.github.siloverse.brokerage.ledger.api.holds.model.enums.HoldAsset
import io.github.siloverse.brokerage.ledger.api.holds.model.enums.HoldRefusalReason
import io.github.siloverse.brokerage.ledger.api.holds.model.request.HoldFunds
import io.github.siloverse.brokerage.ledger.api.holds.model.response.CloseResult
import io.github.siloverse.brokerage.ledger.api.holds.model.response.HoldResult
import io.github.siloverse.brokerage.ledger.api.holds.services.Holds
import io.github.siloverse.brokerage.orders.application.placeorder.config.settings.FeeSettings
import io.github.siloverse.brokerage.orders.domain.Side
import io.github.siloverse.brokerage.orders.domain.order.model.HoldOutcome
import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.domain.order.model.enums.AbandonReason
import io.github.siloverse.brokerage.orders.domain.order.model.enums.Currency
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

@Service
class OrderHoldService(
    private val holds: Holds,
    private val feeSettings: FeeSettings,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    fun holdFunds(order: Order): HoldOutcome =
        when (val holdResult = holds.hold(holdFundsFor(order))) {
            is HoldResult.Placed -> {
                logger.info(
                    "Hold {} placed for order {} of user {} (replayed: {}): {} {} x {} at {} minor units",
                    holdResult.holdUuid, order.uuid, order.userUuid, holdResult.replayed,
                    order.side, order.quantity.shares, order.instrument.symbol, order.limitPrice.minorUnits,
                )
                HoldOutcome.HoldPlaced
            }

            is HoldResult.Refused -> {
                logger.info(
                    "Hold for order {} of user {} refused by the ledger ({}): {} {} x {} at {} minor units",
                    order.uuid, order.userUuid, holdResult.holdRefusalReason,
                    order.side, order.quantity.shares, order.instrument.symbol, order.limitPrice.minorUnits,
                )
                HoldOutcome.HoldRefused(abandonReason(holdResult.holdRefusalReason))
            }
        }

    fun closeHold(order: Order): HoldOutcome {
        when (val closeResult = holds.releaseAndClose(order.uuid)) {
            is CloseResult.Released -> logger.warn(
                "Closing order {} of user {} released a late hold {} of {}",
                order.uuid, order.userUuid, closeResult.holdUuid, closeResult.releasedAmount,
            )

            CloseResult.ClosedWithoutHold -> logger.info(
                "Closed hold reference of order {} of user {}; no hold existed", order.uuid, order.userUuid,
            )

            CloseResult.AlreadyClosed -> logger.info(
                "Hold reference of order {} of user {} was already closed", order.uuid, order.userUuid,
            )
        }
        return HoldOutcome.HoldClosed
    }

    private fun abandonReason(reason: HoldRefusalReason): AbandonReason =
        when (reason) {
            HoldRefusalReason.INSUFFICIENT_BALANCE -> AbandonReason.INSUFFICIENT_BALANCE
            HoldRefusalReason.REFERENCE_CLOSED -> AbandonReason.REFERENCE_CLOSED
        }

    private fun holdFundsFor(order: Order): HoldFunds =
        when (order.side) {
            Side.BUY -> HoldFunds(
                reference = order.uuid,
                userUuid = order.userUuid,
                holdAsset = HoldAsset.CASH,
                assetCode = Currency.EUR.name,
                amount = Math.multiplyExact(order.limitPrice.minorUnits, order.quantity.shares) + feeSettings.maxFeeMinor
            )

            Side.SELL -> HoldFunds(
                reference = order.uuid,
                userUuid = order.userUuid,
                holdAsset = HoldAsset.POSITION,
                assetCode = order.instrument.symbol,
                amount = order.quantity.shares
            )
        }
}
