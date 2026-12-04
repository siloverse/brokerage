package io.github.siloverse.brokerage.orders.infrastructure.persistence.config

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.transaction.annotation.Isolation

@ConfigurationProperties("brokerage.orders.datasource")
data class OrdersDataSourceProperties(
    val url: String,
    val username: String,
    val password: String,
    val poolSize: Int = 3,
    val connectionTimeoutMillis: Long = 3_000,
    val lockTimeoutMillis: Long = 2_000,
    val isolation: Isolation = Isolation.READ_COMMITTED,
) {
    val jdbcIsolation: String? = if (isolation == Isolation.DEFAULT) null else "TRANSACTION_${isolation.name}"
}