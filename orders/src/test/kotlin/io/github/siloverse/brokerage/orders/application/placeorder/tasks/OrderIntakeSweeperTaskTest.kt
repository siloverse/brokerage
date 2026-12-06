package io.github.siloverse.brokerage.orders.application.placeorder.tasks

import io.github.siloverse.brokerage.orders.application.placeorder.services.OrderIntakeSweeper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.mock
import org.mockito.kotlin.timeout
import org.mockito.kotlin.verify
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.scheduling.annotation.SchedulingConfiguration

class OrderIntakeSweeperTaskTest {

    private val sweeper = mock<OrderIntakeSweeper>()

    private val runner = ApplicationContextRunner()
        .withBean(OrderIntakeSweeper::class.java, { sweeper })
        .withUserConfiguration(SchedulingConfiguration::class.java, OrderIntakeSweeperTask::class.java)
        .withPropertyValues("brokerage.orders.intake-sweeper.interval=20ms")

    @Test
    fun `the task exists and sweeps on its schedule when the sweeper is enabled`() {
        runner.withPropertyValues("brokerage.orders.intake-sweeper.enabled=true").run { context ->
            assertThat(context).hasSingleBean(OrderIntakeSweeperTask::class.java)
            verify(sweeper, timeout(2_000).atLeast(2)).sweep()
        }
    }

    @Test
    fun `there is no task when the sweeper is disabled`() {
        runner.withPropertyValues("brokerage.orders.intake-sweeper.enabled=false").run { context ->
            assertThat(context).doesNotHaveBean(OrderIntakeSweeperTask::class.java)
        }
    }

    @Test
    fun `there is no task when the switch is missing`() {
        runner.run { context ->
            assertThat(context).doesNotHaveBean(OrderIntakeSweeperTask::class.java)
        }
    }
}
