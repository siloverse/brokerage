package io.github.siloverse.brokerage.orders.application.config

import io.github.siloverse.brokerage.orders.application.placeorder.config.settings.FeeSettings
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

@Configuration
@EnableConfigurationProperties(FeeSettings::class)
class DefaultConfiguration {
    @Bean
    fun ordersClock(): Clock {
        return Clock.systemUTC()
    }
}