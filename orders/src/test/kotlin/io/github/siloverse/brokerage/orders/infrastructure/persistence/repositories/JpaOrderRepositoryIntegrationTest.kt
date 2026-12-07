package io.github.siloverse.brokerage.orders.infrastructure.persistence.repositories

import io.github.siloverse.brokerage.orders.BaseIntegrationTest
import io.github.siloverse.brokerage.orders.domain.Instrument
import io.github.siloverse.brokerage.orders.domain.Price
import io.github.siloverse.brokerage.orders.domain.Quantity
import io.github.siloverse.brokerage.orders.domain.Side
import io.github.siloverse.brokerage.orders.domain.order.exception.DuplicateOrderException
import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.domain.order.model.enums.AbandonReason
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import io.github.siloverse.brokerage.orders.domain.order.repositories.OrderRepository
import io.github.siloverse.pagination.core.offset.OffsetRequest
import io.github.siloverse.pagination.core.sort.SortOrder
import io.github.siloverse.pagination.core.sort.SortRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.transaction.PlatformTransactionManager
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import javax.sql.DataSource

class JpaOrderRepositoryIntegrationTest : BaseIntegrationTest() {

    @Autowired
    lateinit var repository: OrderRepository

    @Autowired
    @Qualifier("ordersDataSource")
    lateinit var dataSource: DataSource

    @Autowired
    @Qualifier("ordersTransactionManager")
    lateinit var transactionManager: PlatformTransactionManager

    private fun anOrder(user: UUID = UUID.randomUUID(), key: UUID = UUID.randomUUID()) = Order(
        uuid = UUID.randomUUID(),
        userUuid = user,
        idempotencyKey = key,
        instrument = Instrument("AAPL"),
        side = Side.BUY,
        quantity = Quantity(10),
        limitPrice = Price(15_050),
        status = OrderStatus.RESERVING,
        abandonReason = null,
    )

    @Test
    fun `an added order is found again by its uuid with every field intact`() {
        val order = anOrder()

        repository.add(order)

        assertEquals(order, repository.findByUuid(order.uuid))
    }

    @Test
    fun `an added order is found by the user's idempotency key`() {
        val order = anOrder()

        repository.add(order)

        assertEquals(order, repository.findByIdempotencyKey(order.userUuid, order.idempotencyKey))
    }

    @Test
    fun `nothing is found for an unknown uuid or key`() {
        assertNull(repository.findByUuid(UUID.randomUUID()))
        assertNull(repository.findByIdempotencyKey(UUID.randomUUID(), UUID.randomUUID()))
    }

    @Test
    fun `the same user and key a second time is refused as a duplicate order`() {
        val first = anOrder()
        repository.add(first)

        assertThrows<DuplicateOrderException> {
            repository.add(anOrder(user = first.userUuid, key = first.idempotencyKey))
        }
        assertEquals(first, repository.findByIdempotencyKey(first.userUuid, first.idempotencyKey))
    }

    @Test
    fun `the same key from another user is a different order`() {
        val first = anOrder()
        val second = anOrder(key = first.idempotencyKey)

        repository.add(first)
        repository.add(second)

        assertEquals(second, repository.findByIdempotencyKey(second.userUuid, second.idempotencyKey))
    }

    @Test
    fun `a move from the expected status changes the status and writes no reason`() {
        val order = anOrder()
        repository.add(order)

        assertTrue(repository.changeStatus(order.uuid, OrderStatus.RESERVING, OrderStatus.PENDING_SUBMISSION, null))

        assertEquals(order.copy(status = OrderStatus.PENDING_SUBMISSION), repository.findByUuid(order.uuid))
    }

    @Test
    fun `a move into releasing stores the reason and the move to abandoned keeps it`() {
        val order = anOrder()
        repository.add(order)

        assertTrue(
            repository.changeStatus(
                order.uuid, OrderStatus.RESERVING, OrderStatus.RELEASING, AbandonReason.INSUFFICIENT_BALANCE
            )
        )
        assertTrue(
            repository.changeStatus(
                order.uuid, OrderStatus.RELEASING, OrderStatus.ABANDONED, AbandonReason.INSUFFICIENT_BALANCE
            )
        )

        assertEquals(
            order.copy(status = OrderStatus.ABANDONED, abandonReason = AbandonReason.INSUFFICIENT_BALANCE),
            repository.findByUuid(order.uuid),
        )
    }

    @Test
    fun `a move from a status the order is no longer in changes nothing`() {
        val order = anOrder()
        repository.add(order)
        repository.changeStatus(order.uuid, OrderStatus.RESERVING, OrderStatus.PENDING_SUBMISSION, null)

        assertFalse(
            repository.changeStatus(
                order.uuid, OrderStatus.RESERVING, OrderStatus.RELEASING, AbandonReason.INSUFFICIENT_BALANCE
            )
        )
        assertEquals(order.copy(status = OrderStatus.PENDING_SUBMISSION), repository.findByUuid(order.uuid))
    }

    @Test
    fun `the database refuses a releasing order without a reason and a placed order with one`() {
        val order = anOrder()
        repository.add(order)

        assertThrows<DataIntegrityViolationException> {
            repository.changeStatus(order.uuid, OrderStatus.RESERVING, OrderStatus.RELEASING, null)
        }
        assertThrows<DataIntegrityViolationException> {
            repository.changeStatus(
                order.uuid, OrderStatus.RESERVING, OrderStatus.PENDING_SUBMISSION, AbandonReason.INSUFFICIENT_BALANCE
            )
        }
        assertEquals(order, repository.findByUuid(order.uuid))
    }

    private fun addUpdatedAt(order: Order, updatedAt: OffsetDateTime): Order {
        repository.add(order)
        dataSource.connection.use { connection ->
            connection.prepareStatement("update orders.orders set updated_at = ? where uuid = ?").use {
                it.setObject(1, updatedAt)
                it.setObject(2, order.uuid)
                it.executeUpdate()
            }
        }
        return order
    }

    private fun day(month: Int, day: Int) = OffsetDateTime.of(1971, month, day, 12, 0, 0, 0, ZoneOffset.UTC)

    private fun oldestFirst(size: Int) =
        OffsetRequest(page = 0, size = size, sort = SortRequest(listOf(SortOrder("updatedAt"))))

    @Test
    fun `orders stuck in intake before the cutoff come back oldest first, capped by the page size`() {
        val releasing = addUpdatedAt(
            anOrder().copy(status = OrderStatus.RELEASING, abandonReason = AbandonReason.INSUFFICIENT_BALANCE),
            day(1, 3),
        )
        val oldest = addUpdatedAt(anOrder(), day(1, 1))
        val reserving = addUpdatedAt(anOrder(), day(1, 2))
        addUpdatedAt(anOrder().copy(status = OrderStatus.PENDING_SUBMISSION), day(1, 4))
        addUpdatedAt(
            anOrder().copy(status = OrderStatus.ABANDONED, abandonReason = AbandonReason.INSUFFICIENT_BALANCE),
            day(1, 5),
        )
        addUpdatedAt(anOrder(), day(2, 1))
        val cutoff = day(1, 31)

        assertEquals(listOf(oldest, reserving, releasing), repository.findStuckInIntake(cutoff, oldestFirst(size = 10)))
        assertEquals(listOf(oldest, reserving), repository.findStuckInIntake(cutoff, oldestFirst(size = 2)))
    }

    @Test
    fun `an added order is stamped on insert, updated never before created`() {
        val order = anOrder()

        repository.add(order)

        dataSource.connection.use { connection ->
            connection.prepareStatement("select created_at, updated_at from orders.orders where uuid = ?").use {
                it.setObject(1, order.uuid)
                it.executeQuery().use { rows ->
                    rows.next()
                    val createdAt = rows.getObject(1, OffsetDateTime::class.java)
                    val updatedAt = rows.getObject(2, OffsetDateTime::class.java)
                    assertFalse(updatedAt.isBefore(createdAt))
                }
            }
        }
    }

    @Test
    fun `the table lives in the orders schema and was migrated to version 3 by flyway`() {
        dataSource.connection.use { connection ->
            val rows = connection.createStatement().executeQuery(
                "select count(*) from orders.flyway_schema_history where success and version = '3'"
            )
            rows.next()
            assertEquals(1, rows.getInt(1))
        }
    }

    @Test
    fun `the module's transaction manager is the jpa one`() {
        assertEquals("JpaTransactionManager", transactionManager::class.simpleName)
    }
}
