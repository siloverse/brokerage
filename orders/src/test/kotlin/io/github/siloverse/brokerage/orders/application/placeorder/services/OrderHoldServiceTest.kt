package io.github.siloverse.brokerage.orders.application.placeorder.services

import io.github.siloverse.brokerage.ledger.api.holds.model.enums.HoldAsset
import io.github.siloverse.brokerage.ledger.api.holds.model.enums.HoldRefusalReason
import io.github.siloverse.brokerage.ledger.api.holds.model.request.HoldFunds
import io.github.siloverse.brokerage.ledger.api.holds.model.response.CloseResult
import io.github.siloverse.brokerage.ledger.api.holds.model.response.HoldResult
import io.github.siloverse.brokerage.ledger.api.holds.services.Holds
import io.github.siloverse.brokerage.orders.BaseUnitTest
import io.github.siloverse.brokerage.orders.application.placeorder.config.settings.FeeSettings
import io.github.siloverse.brokerage.orders.domain.Instrument
import io.github.siloverse.brokerage.orders.domain.Price
import io.github.siloverse.brokerage.orders.domain.Quantity
import io.github.siloverse.brokerage.orders.domain.Side
import io.github.siloverse.brokerage.orders.domain.order.model.HoldOutcome
import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.domain.order.model.enums.AbandonReason
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import java.util.UUID

class OrderHoldServiceTest : BaseUnitTest() {

    @Mock
    lateinit var holds: Holds

    private val service by lazy { OrderHoldService(holds, FeeSettings(maxFeeMinor = 100)) }

    private val orderUuid = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
    private val user = UUID.fromString("11111111-1111-1111-1111-111111111111")

    private val buy = Order(
        uuid = orderUuid,
        userUuid = user,
        idempotencyKey = UUID.fromString("22222222-2222-2222-2222-222222222222"),
        instrument = Instrument("ACME"),
        side = Side.BUY,
        quantity = Quantity(10),
        limitPrice = Price(15_000),
        status = OrderStatus.RESERVING,
        abandonReason = null,
    )

    @Test
    fun `a buy holds cash of price times quantity plus the max fee and a placed hold is HoldPlaced`() {
        val expected = HoldFunds(
            reference = orderUuid,
            userUuid = user,
            holdAsset = HoldAsset.CASH,
            assetCode = "EUR",
            amount = 150_100,
        )
        whenever(holds.hold(expected)).thenReturn(HoldResult.Placed(UUID.randomUUID(), replayed = false))

        assertEquals(HoldOutcome.HoldPlaced, service.holdFunds(buy))
    }

    @Test
    fun `a sell holds the shares of the instrument`() {
        val expected = HoldFunds(
            reference = orderUuid,
            userUuid = user,
            holdAsset = HoldAsset.POSITION,
            assetCode = "ACME",
            amount = 10,
        )
        whenever(holds.hold(expected)).thenReturn(HoldResult.Placed(UUID.randomUUID(), replayed = true))

        assertEquals(HoldOutcome.HoldPlaced, service.holdFunds(buy.copy(side = Side.SELL)))
    }

    @Test
    fun `every ledger refusal reason becomes the same abandon reason`() {
        val pairs = mapOf(
            HoldRefusalReason.INSUFFICIENT_BALANCE to AbandonReason.INSUFFICIENT_BALANCE,
            HoldRefusalReason.REFERENCE_CLOSED to AbandonReason.REFERENCE_CLOSED,
        )
        assertEquals(HoldRefusalReason.entries.toSet(), pairs.keys)

        pairs.forEach { (ledgerReason, orderReason) ->
            whenever(holds.hold(any())).thenReturn(HoldResult.Refused(ledgerReason))

            assertEquals(HoldOutcome.HoldRefused(orderReason), service.holdFunds(buy))
        }
    }

    @Test
    fun `every close result means the hold is closed`() {
        val results = listOf(
            CloseResult.Released(UUID.randomUUID(), releasedAmount = 150_100),
            CloseResult.ClosedWithoutHold,
            CloseResult.AlreadyClosed,
        )

        results.forEach { result ->
            whenever(holds.releaseAndClose(orderUuid)).thenReturn(result)

            assertEquals(HoldOutcome.HoldClosed, service.closeHold(buy))
        }
    }
}
