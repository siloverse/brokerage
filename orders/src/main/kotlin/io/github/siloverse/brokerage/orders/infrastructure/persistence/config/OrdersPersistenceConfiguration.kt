package io.github.siloverse.brokerage.orders.infrastructure.persistence.config

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import jakarta.persistence.EntityManagerFactory
import org.flywaydb.core.Flyway
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.DependsOn
import org.springframework.data.jpa.repository.config.EnableJpaRepositories
import org.springframework.orm.jpa.JpaTransactionManager
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter
import org.springframework.transaction.PlatformTransactionManager
import javax.sql.DataSource

@Configuration
@EnableConfigurationProperties(OrdersDataSourceProperties::class)
@EnableJpaRepositories(
    basePackages = ["io.github.siloverse.brokerage.orders.infrastructure.persistence.repositories"],
    entityManagerFactoryRef = "ordersEntityManagerFactory",
    transactionManagerRef = "ordersTransactionManager",
)
class OrdersPersistenceConfiguration {

    @Bean
    fun ordersDataSource(properties: OrdersDataSourceProperties): DataSource {
        return HikariDataSource(HikariConfig().apply {
            jdbcUrl = properties.url
            username = properties.username
            password = properties.password
            maximumPoolSize = properties.poolSize
            connectionTimeout = properties.connectionTimeoutMillis
            connectionInitSql = "set lock_timeout = ${properties.lockTimeoutMillis}"
            transactionIsolation = properties.jdbcIsolation
            poolName = "orders"
            schema = "orders"
        })
    }

    @Bean(initMethod = "migrate")
    fun ordersFlyway(@Qualifier("ordersDataSource") ds: DataSource): Flyway {
        return Flyway
            .configure()
            .dataSource(ds)
            .schemas("orders")
            .locations("classpath:db/migration/orders").load()
    }

    @Bean
    @DependsOn("ordersFlyway")
    fun ordersEntityManagerFactory(@Qualifier("ordersDataSource") ds: DataSource): LocalContainerEntityManagerFactoryBean {
        return LocalContainerEntityManagerFactoryBean().apply {
            dataSource = ds
            persistenceUnitName = "orders"
            setPackagesToScan("io.github.siloverse.brokerage.orders.infrastructure.persistence.entities")
            jpaVendorAdapter = HibernateJpaVendorAdapter()
            setJpaPropertyMap(
                mapOf(
                    "hibernate.hbm2ddl.auto" to "validate",
                    "hibernate.physical_naming_strategy" to
                        "org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy",
                )
            )
        }
    }

    @Bean
    fun ordersTransactionManager(@Qualifier("ordersEntityManagerFactory") emf: EntityManagerFactory): PlatformTransactionManager {
        return JpaTransactionManager(emf)
    }
}
