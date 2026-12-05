package io.github.siloverse.brokerage.orders.application.placeorder.services

import io.github.siloverse.brokerage.ledger.api.holds.model.response.HoldResult
import io.github.siloverse.brokerage.orders.application.placeorder.mapper.OrdersMapper
import io.github.siloverse.brokerage.orders.application.placeorder.model.PlaceOrderInstruction
import io.github.siloverse.brokerage.orders.application.placeorder.model.PlaceOrderReceipt
import io.github.siloverse.brokerage.orders.domain.order.exception.DuplicateOrderException
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import io.github.siloverse.brokerage.orders.domain.order.repositories.OrderRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

@Service
class PlaceOrderService(
    private val orderRepository: OrderRepository,
    private val holdService: OrderHoldService,
    private val ordersMapper: OrdersMapper
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    fun placeOrder(instruction: PlaceOrderInstruction): PlaceOrderReceipt {
        val existingOrder = orderRepository.findByIdempotencyKey(instruction.userUuid, instruction.idempotencyKey)
        if (existingOrder != null) {
            return PlaceOrderReceipt.Placed(
                replayed = true,
                order = existingOrder,
            )
        }

        val newOrder = ordersMapper.map(instruction, OrderStatus.RESERVING)
        try {
            orderRepository.add(newOrder)
        } catch (_: DuplicateOrderException) {
            val existingOrder = orderRepository.findByIdempotencyKey(instruction.userUuid, instruction.idempotencyKey)!!
            return PlaceOrderReceipt.Placed(
                replayed = true,
                order = existingOrder,
            )
        }

        val holdResult = holdService.holdFunds(newOrder)
        if (holdResult is HoldResult.Refused) {
            logger.info(
                "Order {} of user {} refused by the ledger ({}): {} {} x {} at {} minor units; deleting it",
                newOrder.uuid, newOrder.userUuid, holdResult.holdRefusalReason,
                newOrder.side, newOrder.quantity.shares, newOrder.instrument.symbol, newOrder.limitPrice.minorUnits,
            )
            orderRepository.deleteInStatus(newOrder.uuid, OrderStatus.RESERVING)
            return PlaceOrderReceipt.Refused(
                reason = holdResult.holdRefusalReason
            )
        }

        val statusChanged = orderRepository.changeStatus(
            uuid = newOrder.uuid,
            from = OrderStatus.RESERVING,
            to = OrderStatus.PENDING_SUBMISSION
        )

        if (!statusChanged) {
            logger.warn(
                "Order {} of user {} was no longer {} when moving it to {}; someone else changed it first.",
                newOrder.uuid, newOrder.userUuid, OrderStatus.RESERVING, OrderStatus.PENDING_SUBMISSION
            )
        }
        val order = orderRepository.findByUuid(newOrder.uuid)
            ?: throw IllegalStateException("Order ${newOrder.uuid} vanished after its hold was placed")

        return PlaceOrderReceipt.Placed(order = order, replayed = false)
    }

}