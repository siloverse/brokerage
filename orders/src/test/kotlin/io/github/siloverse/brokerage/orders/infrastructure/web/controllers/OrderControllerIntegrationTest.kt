package io.github.siloverse.brokerage.orders.infrastructure.web.controllers

import io.github.siloverse.brokerage.ledger.api.holds.model.enums.HoldAsset
import io.github.siloverse.brokerage.ledger.api.holds.model.enums.HoldRefusalReason
import io.github.siloverse.brokerage.ledger.api.holds.model.request.HoldFunds
import io.github.siloverse.brokerage.ledger.api.holds.model.response.CloseResult
import io.github.siloverse.brokerage.ledger.api.holds.model.response.HoldResult
import io.github.siloverse.brokerage.orders.BaseIntegrationTest
import io.github.siloverse.brokerage.orders.domain.order.model.enums.AbandonReason
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import io.github.siloverse.brokerage.orders.domain.order.repositories.OrderRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.PessimisticLockingFailureException
import org.springframework.http.MediaType
import org.springframework.jdbc.UncategorizedSQLException
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import java.sql.SQLException
import java.util.UUID

class OrderControllerIntegrationTest : BaseIntegrationTest() {

    @Autowired
    private lateinit var orderRepository: OrderRepository

    private fun placeOrder(
        user: UUID,
        key: UUID?,
        side: String = "BUY",
        quantity: Long = 10,
        limitPriceMinor: Long = 15_000,
    ): MvcResult {
        val request = post("/api/orders")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"userUuid":"$user","instrument":"ACME","side":"$side","quantity":$quantity,"limitPriceMinor":$limitPriceMinor}""")
        if (key != null) request.header("Idempotency-Key", key.toString())
        return mvc.perform(request).andReturn()
    }

    private fun field(result: MvcResult, name: String): String =
        Regex("\"$name\":\"?([^\",}]+)\"?").find(result.response.contentAsString)!!.groupValues[1]

    private fun holdPlaced() {
        whenever(holds.hold(any())).thenReturn(HoldResult.Placed(UUID.randomUUID(), replayed = false))
    }

    @Test
    fun `a new buy order is created, pending submission, with a cash hold of price times quantity plus the max fee`() {
        holdPlaced()
        val user = UUID.randomUUID()

        val result = placeOrder(user, UUID.randomUUID(), quantity = 10, limitPriceMinor = 15_000)

        assertEquals(201, result.response.status)
        assertEquals(OrderStatus.PENDING_SUBMISSION.name, field(result, "status"))
        val orderUuid = UUID.fromString(field(result, "uuid"))
        assertEquals(OrderStatus.PENDING_SUBMISSION, orderRepository.findByUuid(orderUuid)!!.status)
        val captor = argumentCaptor<HoldFunds>()
        verify(holds).hold(captor.capture())
        assertEquals(
            HoldFunds(
                reference = orderUuid,
                userUuid = user,
                holdAsset = HoldAsset.CASH,
                assetCode = "EUR",
                amount = 150_100,
            ),
            captor.firstValue,
        )
    }

    @Test
    fun `a sell order holds the shares of the instrument`() {
        holdPlaced()
        val user = UUID.randomUUID()

        val result = placeOrder(user, UUID.randomUUID(), side = "SELL", quantity = 7)

        assertEquals(201, result.response.status)
        val captor = argumentCaptor<HoldFunds>()
        verify(holds).hold(captor.capture())
        assertEquals(HoldAsset.POSITION, captor.firstValue.holdAsset)
        assertEquals("ACME", captor.firstValue.assetCode)
        assertEquals(7, captor.firstValue.amount)
    }

    @Test
    fun `the same key a second time answers 200 with the first order and asks for no second hold`() {
        holdPlaced()
        val user = UUID.randomUUID()
        val key = UUID.randomUUID()

        val first = placeOrder(user, key)
        val second = placeOrder(user, key)

        assertEquals(201, first.response.status)
        assertEquals(200, second.response.status)
        assertEquals(field(first, "uuid"), field(second, "uuid"))
        verify(holds, times(1)).hold(any())
    }

    @Test
    fun `a refused hold answers 409 with the reason, closes the reference and keeps the order as abandoned`() {
        whenever(holds.hold(any())).thenReturn(HoldResult.Refused(HoldRefusalReason.INSUFFICIENT_BALANCE))
        whenever(holds.releaseAndClose(any())).thenReturn(CloseResult.ClosedWithoutHold)
        val user = UUID.randomUUID()
        val key = UUID.randomUUID()

        val result = placeOrder(user, key)

        assertEquals(409, result.response.status)
        assertEquals(AbandonReason.INSUFFICIENT_BALANCE.name, field(result, "reason"))
        val order = orderRepository.findByIdempotencyKey(user, key)!!
        assertEquals(order.uuid.toString(), field(result, "orderUuid"))
        assertEquals(OrderStatus.ABANDONED, order.status)
        assertEquals(AbandonReason.INSUFFICIENT_BALANCE, order.abandonReason)
        verify(holds).releaseAndClose(order.uuid)
    }

    @Test
    fun `the same key after a refusal answers 409 again and asks the ledger nothing more`() {
        whenever(holds.hold(any())).thenReturn(HoldResult.Refused(HoldRefusalReason.INSUFFICIENT_BALANCE))
        whenever(holds.releaseAndClose(any())).thenReturn(CloseResult.ClosedWithoutHold)
        val user = UUID.randomUUID()
        val key = UUID.randomUUID()

        val first = placeOrder(user, key)
        val second = placeOrder(user, key)

        assertEquals(409, second.response.status)
        assertEquals(field(first, "orderUuid"), field(second, "orderUuid"))
        assertEquals(AbandonReason.INSUFFICIENT_BALANCE.name, field(second, "reason"))
        verify(holds, times(1)).hold(any())
        verify(holds, times(1)).releaseAndClose(any())
    }

    @Test
    fun `the same key while the order is still reserving answers 202 and asks for no second hold`() {
        whenever(holds.hold(any())).thenThrow(PessimisticLockingFailureException("deadlock detected"))
        val user = UUID.randomUUID()
        val key = UUID.randomUUID()

        val first = placeOrder(user, key)
        val second = placeOrder(user, key)

        assertEquals(503, first.response.status)
        assertEquals(202, second.response.status)
        assertEquals(OrderStatus.RESERVING.name, field(second, "status"))
        verify(holds, times(1)).hold(any())
    }

    @Test
    fun `the same key with a different order answers 422 and changes nothing`() {
        holdPlaced()
        val user = UUID.randomUUID()
        val key = UUID.randomUUID()

        val first = placeOrder(user, key, quantity = 10)
        val second = placeOrder(user, key, quantity = 11)

        assertEquals(422, second.response.status)
        val order = orderRepository.findByIdempotencyKey(user, key)!!
        assertEquals(field(first, "uuid"), order.uuid.toString())
        assertEquals(10, order.quantity.shares)
        verify(holds, times(1)).hold(any())
    }

    @Test
    fun `a zero quantity is a bad request and asks the ledger for nothing`() {
        val result = placeOrder(UUID.randomUUID(), UUID.randomUUID(), quantity = 0)

        assertEquals(400, result.response.status)
        verify(holds, never()).hold(any())
    }

    @Test
    fun `an order without an idempotency key is a bad request`() {
        val result = placeOrder(UUID.randomUUID(), key = null)

        assertEquals(400, result.response.status)
        verify(holds, never()).hold(any())
    }

    @Test
    fun `a deadlock in the ledger answers 503 with Retry-After and leaves the order reserving for the sweeper`() {
        whenever(holds.hold(any())).thenThrow(PessimisticLockingFailureException("deadlock detected"))
        val user = UUID.randomUUID()
        val key = UUID.randomUUID()

        val result = placeOrder(user, key)

        assertEquals(503, result.response.status)
        assertEquals("1", result.response.getHeader("Retry-After"))
        assertEquals(OrderStatus.RESERVING, orderRepository.findByIdempotencyKey(user, key)!!.status)
    }

    @Test
    fun `a lock timeout in the ledger answers 503`() {
        whenever(holds.hold(any()))
            .thenThrow(UncategorizedSQLException("hold", "select", SQLException("lock timeout", "55P03")))

        val result = placeOrder(UUID.randomUUID(), UUID.randomUUID())

        assertEquals(503, result.response.status)
    }

    @Test
    fun `no free database connection answers 503`() {
        whenever(holds.hold(any())).thenThrow(CannotCreateTransactionException("no connection"))

        val result = placeOrder(UUID.randomUUID(), UUID.randomUUID())

        assertEquals(503, result.response.status)
    }
}
