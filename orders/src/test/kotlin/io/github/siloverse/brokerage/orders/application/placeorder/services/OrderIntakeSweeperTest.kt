package io.github.siloverse.brokerage.orders.application.placeorder.services

import io.github.siloverse.brokerage.orders.BaseUnitTest
import io.github.siloverse.brokerage.orders.application.placeorder.config.settings.IntakeSweeperSettings
import io.github.siloverse.brokerage.orders.application.placeorder.model.SweepReport
import io.github.siloverse.brokerage.orders.domain.Instrument
import io.github.siloverse.brokerage.orders.domain.Price
import io.github.siloverse.brokerage.orders.domain.Quantity
import io.github.siloverse.brokerage.orders.domain.Side
import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.domain.order.model.enums.AbandonReason
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import io.github.siloverse.brokerage.orders.domain.order.repositories.OrderRepository
import io.github.siloverse.pagination.core.offset.OffsetRequest
import io.github.siloverse.pagination.core.sort.SortOrder
import io.github.siloverse.pagination.core.sort.SortRequest
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.ObjectProvider
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import java.util.function.Consumer

class OrderIntakeSweeperTest : BaseUnitTest() {

    @Mock
    lateinit var orderRepository: OrderRepository

    @Mock
    lateinit var orderIntakeService: OrderIntakeService

    @Mock
    lateinit var meterRegistryProvider: ObjectProvider<MeterRegistry>

    private val registry = SimpleMeterRegistry()

    private val now = Instant.parse("2026-12-06T10:00:00Z")

    private val settings = IntakeSweeperSettings(
        enabled = true,
        age = Duration.ofSeconds(60),
        interval = Duration.ofSeconds(10),
        batchSize = 100,
    )

    private val sweeper by lazy {
        OrderIntakeSweeper(
            orderRepository = orderRepository,
            orderIntakeService = orderIntakeService,
            settings = settings,
            ordersClock = Clock.fixed(now, ZoneOffset.UTC),
            meterRegistry = meterRegistryProvider,
        )
    }

    private val cutoff = OffsetDateTime.ofInstant(now.minusSeconds(60), ZoneOffset.UTC)

    private val request = OffsetRequest(page = 0, size = 100, sort = SortRequest(listOf(SortOrder("updatedAt"))))

    private fun anOrder(status: OrderStatus = OrderStatus.RESERVING) = Order(
        uuid = UUID.randomUUID(),
        userUuid = UUID.randomUUID(),
        idempotencyKey = UUID.randomUUID(),
        instrument = Instrument("ACME"),
        side = Side.BUY,
        quantity = Quantity(10),
        limitPrice = Price(15_000),
        status = status,
        abandonReason = if (status == OrderStatus.RELEASING) AbandonReason.INSUFFICIENT_BALANCE else null,
    )

    private fun stuck(vararg orders: Order) {
        whenever(orderRepository.findStuckInIntake(cutoff, request)).thenReturn(orders.toList())
    }

    private fun countersAvailable() {
        whenever(meterRegistryProvider.ifAvailable(any())).doAnswer {
            it.getArgument<Consumer<MeterRegistry>>(0).accept(registry)
        }
    }

    private fun counted(outcome: String): Double =
        registry.find("orders.intake.sweeper.rows").tag("outcome", outcome).counter()?.count() ?: 0.0

    @Test
    fun `asks for the oldest orders not updated within the age, one page of the batch size`() {
        stuck()

        assertEquals(SweepReport(placed = 0, abandoned = 0, failed = 0), sweeper.sweep())
        verify(orderRepository).findStuckInIntake(cutoff, request)
        verify(orderIntakeService, never()).finish(any())
    }

    @Test
    fun `finishes every stuck order and counts where each ended`() {
        val reserving = anOrder()
        val releasing = anOrder(OrderStatus.RELEASING)
        stuck(reserving, releasing)
        whenever(orderIntakeService.finish(reserving)).thenReturn(reserving.copy(status = OrderStatus.PENDING_SUBMISSION))
        whenever(orderIntakeService.finish(releasing)).thenReturn(releasing.copy(status = OrderStatus.ABANDONED))
        countersAvailable()

        assertEquals(SweepReport(placed = 1, abandoned = 1, failed = 0), sweeper.sweep())
        assertEquals(1.0, counted("placed"))
        assertEquals(1.0, counted("abandoned"))
        assertEquals(0.0, counted("failed"))
    }

    @Test
    fun `an order that fails does not stop the orders behind it`() {
        val first = anOrder()
        val failing = anOrder()
        val last = anOrder()
        stuck(first, failing, last)
        whenever(orderIntakeService.finish(first)).thenReturn(first.copy(status = OrderStatus.PENDING_SUBMISSION))
        whenever(orderIntakeService.finish(failing)).thenThrow(IllegalStateException("ledger down"))
        whenever(orderIntakeService.finish(last)).thenReturn(last.copy(status = OrderStatus.PENDING_SUBMISSION))
        countersAvailable()

        assertEquals(SweepReport(placed = 2, abandoned = 0, failed = 1), sweeper.sweep())
        inOrder(orderIntakeService) {
            verify(orderIntakeService).finish(first)
            verify(orderIntakeService).finish(failing)
            verify(orderIntakeService).finish(last)
        }
        assertEquals(1.0, counted("failed"))
    }

    @Test
    fun `an order that comes back unfinished is counted as failed`() {
        val order = anOrder()
        stuck(order)
        whenever(orderIntakeService.finish(order)).thenReturn(order)
        countersAvailable()

        assertEquals(SweepReport(placed = 0, abandoned = 0, failed = 1), sweeper.sweep())
        assertEquals(1.0, counted("failed"))
    }
}
