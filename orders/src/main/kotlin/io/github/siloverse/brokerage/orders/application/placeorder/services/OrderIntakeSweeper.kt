package io.github.siloverse.brokerage.orders.application.placeorder.services

import io.github.siloverse.brokerage.orders.application.placeorder.config.settings.IntakeSweeperSettings
import io.github.siloverse.brokerage.orders.application.placeorder.model.SweepReport
import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import io.github.siloverse.brokerage.orders.domain.order.repositories.OrderRepository
import io.github.siloverse.pagination.core.offset.OffsetRequest
import io.github.siloverse.pagination.core.sort.SortOrder
import io.github.siloverse.pagination.core.sort.SortRequest
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.OffsetDateTime

@Service
class OrderIntakeSweeper(
    private val orderRepository: OrderRepository,
    private val orderIntakeService: OrderIntakeService,
    private val settings: IntakeSweeperSettings,
    private val ordersClock: Clock,
    private val meterRegistry: ObjectProvider<MeterRegistry>,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    private companion object {
        val OLDEST_FIRST = SortRequest(listOf(SortOrder("updatedAt")))
    }

    fun sweep(): SweepReport {
        val cutoff = OffsetDateTime.now(ordersClock).minus(settings.age)
        val stuck = orderRepository.findStuckInIntake(
            updatedBefore = cutoff,
            offsetRequest = OffsetRequest(
                page = 0,
                size = settings.batchSize,
                sort = OLDEST_FIRST,
            ),
        )
        val swept = stuck.map(::finish)
        val report = SweepReport(
            placed = swept.count { it == Swept.PLACED },
            abandoned = swept.count { it == Swept.ABANDONED },
            failed = swept.count { it == Swept.FAILED },
        )
        if (stuck.isNotEmpty()) {
            logger.info(
                "Intake sweep found {} orders not updated since {}: {} placed, {} abandoned, {} failed",
                stuck.size, cutoff, report.placed, report.abandoned, report.failed,
            )
        }
        return report
    }

    private fun finish(order: Order): Swept {
        val swept = try {
            when (orderIntakeService.finish(order).status) {
                OrderStatus.PENDING_SUBMISSION -> Swept.PLACED
                OrderStatus.ABANDONED -> Swept.ABANDONED
                OrderStatus.RESERVING, OrderStatus.RELEASING ->
                    throw IllegalStateException("Order ${order.uuid} came back from its intake unfinished")
            }
        } catch (e: Exception) {
            logger.error(
                "Intake sweep could not finish order {} of user {} in status {}; the next sweep tries again",
                order.uuid, order.userUuid, order.status, e,
            )
            Swept.FAILED
        }
        logger.info(
            "Intake sweep finished order {} of user {} from {}: {}",
            order.uuid,
            order.userUuid,
            order.status,
            swept.tag
        )
        meterRegistry.ifAvailable { it.counter("orders.intake.sweeper.rows", "outcome", swept.tag).increment() }
        return swept
    }

    private enum class Swept(val tag: String) {
        PLACED("placed"),
        ABANDONED("abandoned"),
        FAILED("failed"),
    }
}