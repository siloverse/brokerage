package io.github.siloverse.brokerage.orders.domain.order.model

import io.github.siloverse.brokerage.orders.domain.Instrument
import io.github.siloverse.brokerage.orders.domain.Price
import io.github.siloverse.brokerage.orders.domain.Quantity
import io.github.siloverse.brokerage.orders.domain.Side
import io.github.siloverse.brokerage.orders.domain.order.model.enums.AbandonReason
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.UUID

class OrderTest {

    private val reserving = Order(
        uuid = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"),
        userUuid = UUID.fromString("11111111-1111-1111-1111-111111111111"),
        idempotencyKey = UUID.fromString("22222222-2222-2222-2222-222222222222"),
        instrument = Instrument("ACME"),
        side = Side.BUY,
        quantity = Quantity(10),
        limitPrice = Price(15_000),
        status = OrderStatus.RESERVING,
        abandonReason = null,
    )

    private val releasing = reserving.copy(
        status = OrderStatus.RELEASING,
        abandonReason = AbandonReason.INSUFFICIENT_BALANCE,
    )

    private val allowed = setOf(
        OrderStatus.RESERVING to HoldOutcome.HoldPlaced::class,
        OrderStatus.RESERVING to HoldOutcome.HoldRefused::class,
        OrderStatus.RELEASING to HoldOutcome.HoldClosed::class,
    )

    private val outcomes = listOf(
        HoldOutcome.HoldPlaced,
        HoldOutcome.HoldRefused(AbandonReason.INSUFFICIENT_BALANCE),
        HoldOutcome.HoldClosed,
    )

    @Test
    fun `a placed hold moves a reserving order to pending submission without a reason`() {
        assertEquals(
            reserving.copy(status = OrderStatus.PENDING_SUBMISSION),
            reserving.after(HoldOutcome.HoldPlaced),
        )
    }

    @Test
    fun `a refused hold moves a reserving order to releasing and keeps the reason`() {
        assertEquals(
            reserving.copy(status = OrderStatus.RELEASING, abandonReason = AbandonReason.REFERENCE_CLOSED),
            reserving.after(HoldOutcome.HoldRefused(AbandonReason.REFERENCE_CLOSED)),
        )
    }

    @Test
    fun `a closed hold moves a releasing order to abandoned and keeps the reason from the refusal`() {
        assertEquals(
            releasing.copy(status = OrderStatus.ABANDONED),
            releasing.after(HoldOutcome.HoldClosed),
        )
    }

    @Test
    fun `every other status and outcome pair is refused`() {
        val illegal = OrderStatus.entries
            .flatMap { status -> outcomes.map { outcome -> status to outcome } }
            .filterNot { (status, outcome) -> (status to outcome::class) in allowed }

        assertEquals(9, illegal.size)
        illegal.forEach { (status, outcome) ->
            val order = reserving.copy(status = status)
            val error = assertThrows<IllegalStateException> { order.after(outcome) }
            assertEquals("Order ${order.uuid} in status $status cannot take outcome $outcome", error.message)
        }
    }
}
