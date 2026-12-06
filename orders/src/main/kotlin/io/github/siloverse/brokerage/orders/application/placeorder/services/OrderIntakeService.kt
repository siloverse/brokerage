package io.github.siloverse.brokerage.orders.application.placeorder.services

import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import io.github.siloverse.brokerage.orders.domain.order.repositories.OrderRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

@Service
class OrderIntakeService(
    private val orderRepository: OrderRepository,
    private val orderHoldService: OrderHoldService,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    private companion object {
        val INTAKE_ENDS = setOf(OrderStatus.PENDING_SUBMISSION, OrderStatus.ABANDONED)
    }

    fun finish(order: Order): Order {
        var current = order
        while (current.status !in INTAKE_ENDS) {
            current = step(current)
        }
        return current
    }

    private fun step(order: Order): Order {
        val outcome = when (order.status) {
            OrderStatus.RESERVING -> orderHoldService.holdFunds(order)
            OrderStatus.RELEASING -> orderHoldService.closeHold(order)
            OrderStatus.PENDING_SUBMISSION, OrderStatus.ABANDONED ->
                throw IllegalStateException("Order ${order.uuid} in status ${order.status} has no intake step")
        }
        val next = order.after(outcome)
        if (orderRepository.changeStatus(order.uuid, order.status, next.status, next.abandonReason)) {
            logger.info(
                "Order {} of user {} moved {} -> {} after {}",
                order.uuid, order.userUuid, order.status, next.status, outcome,
            )
            return next
        }
        val current = orderRepository.findByUuid(order.uuid)
            ?: throw IllegalStateException("Order ${order.uuid} vanished during its intake")
        check(current.status != order.status) {
            "Order ${order.uuid} is still ${order.status} but moving it to ${next.status} changed no row"
        }
        logger.warn(
            "Order {} of user {} was moved to {} by someone else while its intake had it in {}; going on from there",
            order.uuid, order.userUuid, current.status, order.status,
        )
        return current
    }
}
