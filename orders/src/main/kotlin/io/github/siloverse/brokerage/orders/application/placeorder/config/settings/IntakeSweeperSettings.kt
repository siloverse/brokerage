package io.github.siloverse.brokerage.orders.application.placeorder.config.settings

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties("brokerage.orders.intake-sweeper")
data class IntakeSweeperSettings(
    val enabled: Boolean,
    val age: Duration,
    val interval: Duration,
    val batchSize: Int,
) {
    init {
        require(!age.isNegative && !age.isZero) { "age must be positive, was $age" }
        require(!interval.isNegative && !interval.isZero) { "interval must be positive, was $interval" }
        require(batchSize >= 1) { "batch size must be 1 or more, was $batchSize" }
    }
}