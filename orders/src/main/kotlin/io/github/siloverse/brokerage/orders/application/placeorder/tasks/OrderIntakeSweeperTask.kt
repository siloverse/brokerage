package io.github.siloverse.brokerage.orders.application.placeorder.tasks

import io.github.siloverse.brokerage.orders.application.placeorder.services.OrderIntakeSweeper
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
@ConditionalOnBooleanProperty("brokerage.orders.intake-sweeper.enabled")
class OrderIntakeSweeperTask(private val orderIntakeSweeper: OrderIntakeSweeper) {

    @Scheduled(fixedDelayString = $$"${brokerage.orders.intake-sweeper.interval}")
    fun sweep() {
        orderIntakeSweeper.sweep()
    }
}