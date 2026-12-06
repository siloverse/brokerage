package io.github.siloverse.brokerage.orders.application.placeorder.services

import io.github.siloverse.brokerage.orders.BaseUnitTest
import io.github.siloverse.brokerage.orders.domain.Instrument
import io.github.siloverse.brokerage.orders.domain.Price
import io.github.siloverse.brokerage.orders.domain.Quantity
import io.github.siloverse.brokerage.orders.domain.Side
import io.github.siloverse.brokerage.orders.domain.order.model.HoldOutcome
import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.domain.order.model.enums.AbandonReason
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import io.github.siloverse.brokerage.orders.domain.order.repositories.OrderRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.InjectMocks
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.UUID

class OrderIntakeServiceTest : BaseUnitTest() {

    @Mock
    lateinit var orderRepository: OrderRepository

    @Mock
    lateinit var orderHoldService: OrderHoldService

    @InjectMocks
    lateinit var orderIntakeService: OrderIntakeService

    private val orderUuid = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")

    private val reserving = Order(
        uuid = orderUuid,
        userUuid = UUID.fromString("11111111-1111-1111-1111-111111111111"),
        idempotencyKey = UUID.fromString("22222222-2222-2222-2222-222222222222"),
        instrument = Instrument("ACME"),
        side = Side.BUY,
        quantity = Quantity(10),
        limitPrice = Price(15_000),
        status = OrderStatus.RESERVING,
        abandonReason = null,
    )

    private val pendingSubmission = reserving.copy(status = OrderStatus.PENDING_SUBMISSION)

    private val releasing = reserving.copy(
        status = OrderStatus.RELEASING,
        abandonReason = AbandonReason.INSUFFICIENT_BALANCE,
    )

    private val abandoned = releasing.copy(status = OrderStatus.ABANDONED)

    private fun moves(from: OrderStatus, to: OrderStatus, reason: AbandonReason?, wins: Boolean = true) {
        whenever(orderRepository.changeStatus(orderUuid, from, to, reason)).thenReturn(wins)
    }

    @Test
    fun `a placed hold ends the intake in pending submission`() {
        whenever(orderHoldService.holdFunds(reserving)).thenReturn(HoldOutcome.HoldPlaced)
        moves(OrderStatus.RESERVING, OrderStatus.PENDING_SUBMISSION, null)

        assertEquals(pendingSubmission, orderIntakeService.finish(reserving))
        verify(orderHoldService, never()).closeHold(any())
    }

    @Test
    fun `a refused hold goes through releasing, closes the reference and ends abandoned with the reason`() {
        whenever(orderHoldService.holdFunds(reserving))
            .thenReturn(HoldOutcome.HoldRefused(AbandonReason.INSUFFICIENT_BALANCE))
        moves(OrderStatus.RESERVING, OrderStatus.RELEASING, AbandonReason.INSUFFICIENT_BALANCE)
        whenever(orderHoldService.closeHold(releasing)).thenReturn(HoldOutcome.HoldClosed)
        moves(OrderStatus.RELEASING, OrderStatus.ABANDONED, AbandonReason.INSUFFICIENT_BALANCE)

        assertEquals(abandoned, orderIntakeService.finish(reserving))
        inOrder(orderHoldService, orderRepository) {
            verify(orderHoldService).holdFunds(reserving)
            verify(orderRepository).changeStatus(
                orderUuid, OrderStatus.RESERVING, OrderStatus.RELEASING, AbandonReason.INSUFFICIENT_BALANCE
            )
            verify(orderHoldService).closeHold(releasing)
            verify(orderRepository).changeStatus(
                orderUuid, OrderStatus.RELEASING, OrderStatus.ABANDONED, AbandonReason.INSUFFICIENT_BALANCE
            )
        }
    }

    @Test
    fun `a releasing order found by the sweeper only closes the reference`() {
        whenever(orderHoldService.closeHold(releasing)).thenReturn(HoldOutcome.HoldClosed)
        moves(OrderStatus.RELEASING, OrderStatus.ABANDONED, AbandonReason.INSUFFICIENT_BALANCE)

        assertEquals(abandoned, orderIntakeService.finish(releasing))
        verify(orderHoldService, never()).holdFunds(any())
    }

    @Test
    fun `an order already at the end of its intake calls nothing`() {
        assertEquals(pendingSubmission, orderIntakeService.finish(pendingSubmission))
        assertEquals(abandoned, orderIntakeService.finish(abandoned))
        verify(orderHoldService, never()).holdFunds(any())
        verify(orderHoldService, never()).closeHold(any())
        verify(orderRepository, never()).changeStatus(any(), any(), any(), anyOrNull())
    }

    @Test
    fun `losing the move to someone who placed the order ends there and releases nothing`() {
        whenever(orderHoldService.holdFunds(reserving)).thenReturn(HoldOutcome.HoldPlaced)
        moves(OrderStatus.RESERVING, OrderStatus.PENDING_SUBMISSION, null, wins = false)
        whenever(orderRepository.findByUuid(orderUuid)).thenReturn(pendingSubmission)

        assertEquals(pendingSubmission, orderIntakeService.finish(reserving))
        verify(orderHoldService, never()).closeHold(any())
    }

    @Test
    fun `a placed hold that lost the move to releasing is released by going on from releasing`() {
        whenever(orderHoldService.holdFunds(reserving)).thenReturn(HoldOutcome.HoldPlaced)
        moves(OrderStatus.RESERVING, OrderStatus.PENDING_SUBMISSION, null, wins = false)
        whenever(orderRepository.findByUuid(orderUuid)).thenReturn(releasing)
        whenever(orderHoldService.closeHold(releasing)).thenReturn(HoldOutcome.HoldClosed)
        moves(OrderStatus.RELEASING, OrderStatus.ABANDONED, AbandonReason.INSUFFICIENT_BALANCE)

        assertEquals(abandoned, orderIntakeService.finish(reserving))
        verify(orderHoldService).closeHold(releasing)
    }

    @Test
    fun `a refused hold that lost the move to a placed order answers placed and closes nothing`() {
        whenever(orderHoldService.holdFunds(reserving))
            .thenReturn(HoldOutcome.HoldRefused(AbandonReason.INSUFFICIENT_BALANCE))
        moves(OrderStatus.RESERVING, OrderStatus.RELEASING, AbandonReason.INSUFFICIENT_BALANCE, wins = false)
        whenever(orderRepository.findByUuid(orderUuid)).thenReturn(pendingSubmission)

        assertEquals(pendingSubmission, orderIntakeService.finish(reserving))
        verify(orderHoldService, never()).closeHold(any())
    }

    @Test
    fun `a failing ledger call leaves the order where it was`() {
        whenever(orderHoldService.holdFunds(reserving)).thenThrow(IllegalStateException("ledger down"))

        assertThrows<IllegalStateException> { orderIntakeService.finish(reserving) }
        verify(orderRepository, never()).changeStatus(any(), any(), any(), anyOrNull())
    }

    @Test
    fun `a lost move with the row still in the old status fails instead of calling the ledger again`() {
        whenever(orderHoldService.holdFunds(reserving)).thenReturn(HoldOutcome.HoldPlaced)
        moves(OrderStatus.RESERVING, OrderStatus.PENDING_SUBMISSION, null, wins = false)
        whenever(orderRepository.findByUuid(orderUuid)).thenReturn(reserving)

        val error = assertThrows<IllegalStateException> { orderIntakeService.finish(reserving) }

        assertEquals(
            "Order $orderUuid is still RESERVING but moving it to PENDING_SUBMISSION changed no row",
            error.message,
        )
        verify(orderHoldService).holdFunds(reserving)
    }

    @Test
    fun `a lost move to a row that is gone fails loudly`() {
        whenever(orderHoldService.holdFunds(reserving)).thenReturn(HoldOutcome.HoldPlaced)
        moves(OrderStatus.RESERVING, OrderStatus.PENDING_SUBMISSION, null, wins = false)
        whenever(orderRepository.findByUuid(orderUuid)).thenReturn(null)

        val error = assertThrows<IllegalStateException> { orderIntakeService.finish(reserving) }

        assertEquals("Order $orderUuid vanished during its intake", error.message)
    }
}
