package io.github.siloverse.brokerage.orders.infrastructure.persistence.repositories

import io.github.siloverse.brokerage.orders.BaseIntegrationTest
import io.github.siloverse.brokerage.orders.domain.Instrument
import io.github.siloverse.brokerage.orders.domain.Price
import io.github.siloverse.brokerage.orders.domain.Quantity
import io.github.siloverse.brokerage.orders.domain.Side
import io.github.siloverse.brokerage.orders.domain.order.exception.DuplicateOrderException
import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import io.github.siloverse.brokerage.orders.domain.order.repositories.OrderRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.transaction.PlatformTransactionManager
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
    fun `the table lives in the orders schema and was created by flyway`() {
        dataSource.connection.use { connection ->
            val rows = connection.createStatement().executeQuery(
                "select count(*) from orders.flyway_schema_history where success and version = '1'"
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
