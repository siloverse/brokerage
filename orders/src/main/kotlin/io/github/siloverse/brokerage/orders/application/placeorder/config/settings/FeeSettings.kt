package io.github.siloverse.brokerage.orders.application.placeorder.config.settings

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties("brokerage.orders.fee-settings")
data class FeeSettings(
    val maxFeeMinor: Long
)
