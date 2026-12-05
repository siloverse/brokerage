package io.github.siloverse.brokerage.ledger.infrastructure.persistence.migration

import org.flywaydb.core.Flyway
import org.flywaydb.core.api.MigrationVersion
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.postgresql.PostgreSQLContainer
import java.util.UUID

class HoldReferencesMigrationIntegrationTest {

    private data class Reference(val state: String, val closedAt: Any?)

    private fun flyway(dataSource: DriverManagerDataSource, target: String): Flyway =
        Flyway.configure()
            .dataSource(dataSource)
            .schemas("ledger")
            .locations("classpath:db/migration/ledger")
            .target(MigrationVersion.fromVersion(target))
            .load()

    @Test
    fun `existing holds get a reference row, closed when they were released and open otherwise`() {
        PostgreSQLContainer("postgres:16").use { postgres ->
            postgres.start()
            val dataSource = DriverManagerDataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            val jdbc = JdbcClient.create(dataSource)
            flyway(dataSource, "3").migrate()

            val accountId = jdbc.sql(
                """
                   insert into ledger.accounts (uuid, user_uuid, type, asset_type, asset_code, booked, reserved)
                   values (:uuid, :user, 'USER', 'CASH', 'EUR', 100000, 20000)
                   returning id
                """.trimIndent()
            )
                .param("uuid", UUID.randomUUID())
                .param("user", UUID.randomUUID())
                .query(Long::class.java)
                .single()
            val released = UUID.randomUUID()
            val open = UUID.randomUUID()
            listOf(released to 30_000L, open to 0L).forEach { (reference, releasedAmount) ->
                jdbc.sql(
                    """
                       insert into ledger.holds (uuid, account_id, reference, amount, released)
                       values (:uuid, :account, :reference, :amount, :released)
                    """.trimIndent()
                )
                    .param("uuid", UUID.randomUUID())
                    .param("account", accountId)
                    .param("reference", reference)
                    .param("amount", if (releasedAmount > 0) releasedAmount else 20_000L)
                    .param("released", releasedAmount)
                    .update()
            }

            flyway(dataSource, "4").migrate()

            val references = jdbc.sql("select reference, state, closed_at from ledger.hold_references")
                .query { rs, _ -> rs.getObject("reference", UUID::class.java) to Reference(rs.getString("state"), rs.getObject("closed_at")) }
                .list()
                .toMap()
            assertEquals(2, references.size)
            assertEquals("CLOSED", references.getValue(released).state)
            assertNotNull(references.getValue(released).closedAt)
            assertEquals("OPEN", references.getValue(open).state)
            assertNull(references.getValue(open).closedAt)
        }
    }
}
