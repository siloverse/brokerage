package io.github.siloverse.brokerage.orders.application.placeorder.services

import io.github.siloverse.brokerage.ledger.api.holds.model.enums.HoldRefusalReason
import io.github.siloverse.brokerage.ledger.api.holds.model.response.CloseResult
import io.github.siloverse.brokerage.ledger.api.holds.model.response.HoldResult
import io.github.siloverse.brokerage.orders.BaseIntegrationTest
import io.github.siloverse.brokerage.orders.domain.Instrument
import io.github.siloverse.brokerage.orders.domain.Price
import io.github.siloverse.brokerage.orders.domain.Quantity
import io.github.siloverse.brokerage.orders.domain.Side
import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.domain.order.model.enums.AbandonReason
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import io.github.siloverse.brokerage.orders.domain.order.repositories.OrderRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.dao.PessimisticLockingFailureException
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MvcResult
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import javax.sql.DataSource

class OrderIntakeSweeperIntegrationTest : BaseIntegrationTest() {

    @Autowired
    lateinit var sweeper: OrderIntakeSweeper

    @Autowired
    lateinit var orderRepository: OrderRepository

    @Autowired
    @Qualifier("ordersDataSource")
    lateinit var dataSource: DataSource

    private val longAgo = OffsetDateTime.of(1960, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)

    private fun placeOrder(user: UUID, key: UUID): MvcResult =
        mvc.perform(
            post("/api/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", key.toString())
                .content("""{"userUuid":"$user","instrument":"ACME","side":"BUY","quantity":10,"limitPriceMinor":15000}""")
        ).andReturn()

    private fun stuckSinceLongAgo(uuid: UUID) {
        dataSource.connection.use { connection ->
            connection.prepareStatement("update orders.orders set updated_at = ? where uuid = ?").use {
                it.setObject(1, longAgo)
                it.setObject(2, uuid)
                it.executeUpdate()
            }
        }
    }

    private fun anOrderLeftReserving(): Order {
        val user = UUID.randomUUID()
        val key = UUID.randomUUID()
        whenever(holds.hold(any())).thenThrow(PessimisticLockingFailureException("deadlock detected"))
        assertEquals(503, placeOrder(user, key).response.status)
        return orderRepository.findByIdempotencyKey(user, key)!!.also {
            assertEquals(OrderStatus.RESERVING, it.status)
        }
    }

    @Test
    fun `an order left reserving by a 503 is placed by the sweep, and its key then answers 200`() {
        val order = anOrderLeftReserving()
        stuckSinceLongAgo(order.uuid)
        doReturn(HoldResult.Placed(UUID.randomUUID(), replayed = false)).whenever(holds).hold(any())

        sweeper.sweep()

        assertEquals(OrderStatus.PENDING_SUBMISSION, orderRepository.findByUuid(order.uuid)!!.status)
        assertEquals(200, placeOrder(order.userUuid, order.idempotencyKey).response.status)
    }

    @Test
    fun `an order left reserving that the ledger now refuses is abandoned by the sweep, and its key then answers 409`() {
        val order = anOrderLeftReserving()
        stuckSinceLongAgo(order.uuid)
        doReturn(HoldResult.Refused(HoldRefusalReason.INSUFFICIENT_BALANCE)).whenever(holds).hold(any())
        whenever(holds.releaseAndClose(any())).thenReturn(CloseResult.ClosedWithoutHold)

        sweeper.sweep()

        val swept = orderRepository.findByUuid(order.uuid)!!
        assertEquals(OrderStatus.ABANDONED, swept.status)
        assertEquals(AbandonReason.INSUFFICIENT_BALANCE, swept.abandonReason)
        verify(holds).releaseAndClose(order.uuid)
        assertEquals(409, placeOrder(order.userUuid, order.idempotencyKey).response.status)
    }

    @Test
    fun `an order left releasing is closed and abandoned by the sweep without asking for a hold`() {
        val order = Order(
            uuid = UUID.randomUUID(),
            userUuid = UUID.randomUUID(),
            idempotencyKey = UUID.randomUUID(),
            instrument = Instrument("ACME"),
            side = Side.BUY,
            quantity = Quantity(10),
            limitPrice = Price(15_000),
            status = OrderStatus.RELEASING,
            abandonReason = AbandonReason.INSUFFICIENT_BALANCE,
        )
        orderRepository.add(order)
        stuckSinceLongAgo(order.uuid)
        whenever(holds.releaseAndClose(any())).thenReturn(CloseResult.ClosedWithoutHold)

        sweeper.sweep()

        assertEquals(OrderStatus.ABANDONED, orderRepository.findByUuid(order.uuid)!!.status)
        verify(holds).releaseAndClose(order.uuid)
        verify(holds, never()).hold(argThat { reference == order.uuid })
    }

    @Test
    fun `an order that is still young is left alone`() {
        val order = anOrderLeftReserving()
        doReturn(HoldResult.Placed(UUID.randomUUID(), replayed = false)).whenever(holds).hold(any())

        sweeper.sweep()

        assertEquals(OrderStatus.RESERVING, orderRepository.findByUuid(order.uuid)!!.status)
        assertEquals(202, placeOrder(order.userUuid, order.idempotencyKey).response.status)
    }
}
