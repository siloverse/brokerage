package io.github.siloverse.brokerage.orders.application.placeorder.services

import io.github.siloverse.brokerage.orders.BaseUnitTest
import io.github.siloverse.brokerage.orders.application.placeorder.mapper.OrdersMapper
import io.github.siloverse.brokerage.orders.application.placeorder.model.PlaceOrderInstruction
import io.github.siloverse.brokerage.orders.application.placeorder.model.PlaceOrderReceipt
import io.github.siloverse.brokerage.orders.domain.Instrument
import io.github.siloverse.brokerage.orders.domain.Price
import io.github.siloverse.brokerage.orders.domain.Quantity
import io.github.siloverse.brokerage.orders.domain.Side
import io.github.siloverse.brokerage.orders.domain.order.exception.DuplicateOrderException
import io.github.siloverse.brokerage.orders.domain.order.exception.IdempotencyKeyReusedException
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
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.UUID

class PlaceOrderServiceTest : BaseUnitTest() {

    @Mock
    lateinit var orderRepository: OrderRepository

    @Mock
    lateinit var orderIntakeService: OrderIntakeService

    @Mock
    lateinit var ordersMapper: OrdersMapper

    @InjectMocks
    lateinit var service: PlaceOrderService

    private val user = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val key = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val orderUuid = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")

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
        abandonReason = null,
    )

    private val pendingSubmission = reserving.copy(status = OrderStatus.PENDING_SUBMISSION)

    private val releasing = reserving.copy(
        status = OrderStatus.RELEASING,
        abandonReason = AbandonReason.INSUFFICIENT_BALANCE,
    )

    private val abandoned = releasing.copy(status = OrderStatus.ABANDONED)

    private fun stored(order: Order) {
        whenever(orderRepository.findByIdempotencyKey(user, key)).thenReturn(order)
    }

    private fun newOrderMapped() {
        whenever(orderRepository.findByIdempotencyKey(user, key)).thenReturn(null)
        whenever(ordersMapper.map(instruction, OrderStatus.RESERVING)).thenReturn(reserving)
    }

    @Test
    fun `a new order is added as reserving and the intake's placed result answers placed`() {
        newOrderMapped()
        whenever(orderIntakeService.finish(reserving)).thenReturn(pendingSubmission)

        assertEquals(PlaceOrderReceipt.Placed(pendingSubmission, replayed = false), service.placeOrder(instruction))
        verify(orderRepository).add(reserving)
    }

    @Test
    fun `a new order the intake abandoned answers abandoned with its reason`() {
        newOrderMapped()
        whenever(orderIntakeService.finish(reserving)).thenReturn(abandoned)

        assertEquals(
            PlaceOrderReceipt.Abandoned(abandoned, AbandonReason.INSUFFICIENT_BALANCE),
            service.placeOrder(instruction),
        )
    }

    @Test
    fun `a replay of a placed order answers placed and finishes no intake`() {
        stored(pendingSubmission)

        assertEquals(PlaceOrderReceipt.Placed(pendingSubmission, replayed = true), service.placeOrder(instruction))
        verify(orderRepository, never()).add(any())
        verify(orderIntakeService, never()).finish(any())
    }

    @Test
    fun `a replay of an abandoned order answers abandoned again and finishes no intake`() {
        stored(abandoned)

        assertEquals(
            PlaceOrderReceipt.Abandoned(abandoned, AbandonReason.INSUFFICIENT_BALANCE),
            service.placeOrder(instruction),
        )
        verify(orderIntakeService, never()).finish(any())
    }

    @Test
    fun `a replay of an order still in its intake answers in progress and leaves it to the sweeper`() {
        listOf(reserving, releasing).forEach { order ->
            stored(order)

            assertEquals(PlaceOrderReceipt.InProgress(order), service.placeOrder(instruction))
        }
        verify(orderIntakeService, never()).finish(any())
    }

    @Test
    fun `the same key with a different order is refused before its status is read`() {
        listOf(
            instruction.copy(instrument = Instrument("OTHER")),
            instruction.copy(side = Side.SELL),
            instruction.copy(quantity = Quantity(11)),
            instruction.copy(limitPrice = Price(15_001)),
        ).forEach { different ->
            stored(reserving)

            val error = assertThrows<IdempotencyKeyReusedException> { service.placeOrder(different) }

            assertEquals("User [$user] already used idempotency key [$key] for a different order", error.message)
        }
        verify(orderRepository, never()).add(any())
        verify(orderIntakeService, never()).finish(any())
    }

    @Test
    fun `losing the insert race answers with the winner's order as a replay and finishes no intake`() {
        whenever(orderRepository.findByIdempotencyKey(user, key)).thenReturn(null, reserving)
        whenever(ordersMapper.map(instruction, OrderStatus.RESERVING)).thenReturn(reserving)
        whenever(orderRepository.add(reserving)).thenThrow(DuplicateOrderException(user, key))

        assertEquals(PlaceOrderReceipt.InProgress(reserving), service.placeOrder(instruction))
        verify(orderIntakeService, never()).finish(any())
    }

    @Test
    fun `losing the insert race to a different order with the same key is refused`() {
        val winner = reserving.copy(quantity = Quantity(99))
        whenever(orderRepository.findByIdempotencyKey(user, key)).thenReturn(null, winner)
        whenever(ordersMapper.map(instruction, OrderStatus.RESERVING)).thenReturn(reserving)
        whenever(orderRepository.add(reserving)).thenThrow(DuplicateOrderException(user, key))

        assertThrows<IdempotencyKeyReusedException> { service.placeOrder(instruction) }
        verify(orderIntakeService, never()).finish(any())
    }

    @Test
    fun `losing the insert race to an order that cannot be read back fails loudly`() {
        whenever(orderRepository.findByIdempotencyKey(user, key)).thenReturn(null, null)
        whenever(ordersMapper.map(instruction, OrderStatus.RESERVING)).thenReturn(reserving)
        whenever(orderRepository.add(reserving)).thenThrow(DuplicateOrderException(user, key))

        val error = assertThrows<IllegalStateException> { service.placeOrder(instruction) }

        assertEquals("Order with key $key of user $user vanished after a duplicate insert", error.message)
    }

    @Test
    fun `an abandoned order without a reason fails loudly`() {
        stored(abandoned.copy(abandonReason = null))

        val error = assertThrows<IllegalStateException> { service.placeOrder(instruction) }

        assertEquals("Order $orderUuid is ABANDONED without a reason", error.message)
    }
}
