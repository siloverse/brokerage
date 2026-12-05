package io.github.siloverse.brokerage.orders.application.placeorder.services

import io.github.siloverse.brokerage.ledger.api.holds.model.enums.HoldRefusalReason
import io.github.siloverse.brokerage.ledger.api.holds.model.response.HoldResult
import io.github.siloverse.brokerage.orders.BaseUnitTest
import io.github.siloverse.brokerage.orders.application.placeorder.mapper.OrdersMapper
import io.github.siloverse.brokerage.orders.application.placeorder.model.PlaceOrderInstruction
import io.github.siloverse.brokerage.orders.application.placeorder.model.PlaceOrderReceipt
import io.github.siloverse.brokerage.orders.domain.Instrument
import io.github.siloverse.brokerage.orders.domain.Price
import io.github.siloverse.brokerage.orders.domain.Quantity
import io.github.siloverse.brokerage.orders.domain.Side
import io.github.siloverse.brokerage.orders.domain.order.exception.DuplicateOrderException
import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import io.github.siloverse.brokerage.orders.domain.order.repositories.OrderRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.InjectMocks
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.UUID

class PlaceOrderServiceTest : BaseUnitTest() {

    @Mock
    lateinit var orderRepository: OrderRepository

    @Mock
    lateinit var orderHoldService: OrderHoldService

    @Mock
    lateinit var ordersMapper: OrdersMapper

    @InjectMocks
    lateinit var service: PlaceOrderService

    private val user = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val key = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val orderUuid = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
    private val holdUuid = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")

    private val instruction = PlaceOrderInstruction(
        userUuid = user,
        idempotencyKey = key,
        instrument = Instrument("ACME"),
        side = Side.BUY,
        quantity = Quantity(10),
        limitPrice = Price(15_000),
    )

    private val reserving = Order(
        uuid = orderUuid,
        userUuid = user,
        idempotencyKey = key,
        instrument = Instrument("ACME"),
        side = Side.BUY,
        quantity = Quantity(10),
        limitPrice = Price(15_000),
        status = OrderStatus.RESERVING,
    )

    private val pendingSubmission = reserving.copy(status = OrderStatus.PENDING_SUBMISSION)

    private fun newOrderMapped() {
        whenever(orderRepository.findByIdempotencyKey(user, key)).thenReturn(null)
        whenever(ordersMapper.map(instruction, OrderStatus.RESERVING)).thenReturn(reserving)
    }

    private fun holdPlaced() {
        whenever(orderHoldService.holdFunds(reserving)).thenReturn(HoldResult.Placed(holdUuid, replayed = false))
    }

    @Test
    fun `a known key returns the existing order as a replay and touches nothing else`() {
        whenever(orderRepository.findByIdempotencyKey(user, key)).thenReturn(pendingSubmission)

        val receipt = service.placeOrder(instruction)

        assertEquals(PlaceOrderReceipt.Placed(pendingSubmission, replayed = true), receipt)
        verify(orderRepository, never()).add(any())
        verify(orderHoldService, never()).holdFunds(any())
    }

    @Test
    fun `a new order is added as reserving, held, moved to pending submission and read back`() {
        newOrderMapped()
        holdPlaced()
        whenever(orderRepository.changeStatus(orderUuid, OrderStatus.RESERVING, OrderStatus.PENDING_SUBMISSION))
            .thenReturn(true)
        whenever(orderRepository.findByUuid(orderUuid)).thenReturn(pendingSubmission)

        val receipt = service.placeOrder(instruction)

        assertEquals(PlaceOrderReceipt.Placed(pendingSubmission, replayed = false), receipt)
        verify(orderRepository).add(reserving)
        verify(orderHoldService).holdFunds(reserving)
    }

    @Test
    fun `losing the insert race to the same key returns the winner's order as a replay and asks for no hold`() {
        whenever(orderRepository.findByIdempotencyKey(user, key)).thenReturn(null, pendingSubmission)
        whenever(ordersMapper.map(instruction, OrderStatus.RESERVING)).thenReturn(reserving)
        whenever(orderRepository.add(reserving)).thenThrow(DuplicateOrderException(user, key))

        val receipt = service.placeOrder(instruction)

        assertEquals(PlaceOrderReceipt.Placed(pendingSubmission, replayed = true), receipt)
        verify(orderHoldService, never()).holdFunds(any())
    }

    @Test
    fun `a refused hold deletes the reserving order and returns the reason`() {
        newOrderMapped()
        whenever(orderHoldService.holdFunds(reserving))
            .thenReturn(HoldResult.Refused(HoldRefusalReason.INSUFFICIENT_BALANCE))

        val receipt = service.placeOrder(instruction)

        assertEquals(PlaceOrderReceipt.Refused(HoldRefusalReason.INSUFFICIENT_BALANCE), receipt)
        verify(orderRepository).deleteInStatus(orderUuid, OrderStatus.RESERVING)
        verify(orderRepository, never()).changeStatus(any(), any(), any())
    }

    @Test
    fun `a status change lost to someone else still returns the order as it now stands`() {
        newOrderMapped()
        holdPlaced()
        whenever(orderRepository.changeStatus(orderUuid, OrderStatus.RESERVING, OrderStatus.PENDING_SUBMISSION))
            .thenReturn(false)
        whenever(orderRepository.findByUuid(orderUuid)).thenReturn(pendingSubmission)

        val receipt = service.placeOrder(instruction)

        assertEquals(PlaceOrderReceipt.Placed(pendingSubmission, replayed = false), receipt)
    }

    @Test
    fun `an order that vanished after its hold was placed fails loudly`() {
        newOrderMapped()
        holdPlaced()
        whenever(orderRepository.changeStatus(orderUuid, OrderStatus.RESERVING, OrderStatus.PENDING_SUBMISSION))
            .thenReturn(false)
        whenever(orderRepository.findByUuid(orderUuid)).thenReturn(null)

        val error = assertThrows<IllegalStateException> { service.placeOrder(instruction) }

        assertEquals("Order $orderUuid vanished after its hold was placed", error.message)
    }

    @Test
    fun `losing the insert race to an order that was then refused and deleted fails loudly`() {
        whenever(orderRepository.findByIdempotencyKey(user, key)).thenReturn(null, null)
        whenever(ordersMapper.map(instruction, OrderStatus.RESERVING)).thenReturn(reserving)
        whenever(orderRepository.add(reserving)).thenThrow(DuplicateOrderException(user, key))

        val error = assertThrows<IllegalStateException> { service.placeOrder(instruction) }

        assertEquals("Order with key $key of user $user vanished after a duplicate insert", error.message)
        verify(orderHoldService, never()).holdFunds(any())
    }
}
