package io.github.siloverse.brokerage.orders.application.placeorder.services

import io.github.siloverse.brokerage.ledger.api.holds.model.response.HoldResult
import io.github.siloverse.brokerage.orders.application.placeorder.mapper.OrdersMapper
import io.github.siloverse.brokerage.orders.application.placeorder.model.PlaceOrderInstruction
import io.github.siloverse.brokerage.orders.application.placeorder.model.PlaceOrderReceipt
import io.github.siloverse.brokerage.orders.domain.order.exception.DuplicateOrderException
import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import io.github.siloverse.brokerage.orders.domain.order.repositories.OrderRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

@Service
class PlaceOrderService(
    private val orderRepository: OrderRepository,
    private val orderHoldService: OrderHoldService,
    private val ordersMapper: OrdersMapper
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    fun placeOrder(instruction: PlaceOrderInstruction): PlaceOrderReceipt {
        replay(instruction)?.let { return it }

        val newOrder = ordersMapper.map(instruction, OrderStatus.RESERVING)
        if (!added(newOrder)) {
            return replay(instruction)
                ?: throw IllegalStateException(
                    "Order with key ${instruction.idempotencyKey} of user ${instruction.userUuid} vanished after a duplicate insert"
                )
        }

        return when (val holdResult = orderHoldService.holdFunds(newOrder)) {
            is HoldResult.Refused -> refuse(newOrder, holdResult)
            is HoldResult.Placed -> confirm(newOrder, holdResult)
        }
    }

    private fun replay(instruction: PlaceOrderInstruction): PlaceOrderReceipt.Placed? =
        orderRepository.findByIdempotencyKey(instruction.userUuid, instruction.idempotencyKey)
            ?.let { PlaceOrderReceipt.Placed(order = it, replayed = true) }

    private fun added(order: Order): Boolean =
        try {
            orderRepository.add(order)
            true
        } catch (_: DuplicateOrderException) {
            false
        }

    private fun refuse(order: Order, refused: HoldResult.Refused): PlaceOrderReceipt.Refused {
        logger.info(
            "Order {} of user {} refused by the ledger ({}): {} {} x {} at {} minor units; deleting it",
            order.uuid, order.userUuid, refused.holdRefusalReason,
            order.side, order.quantity.shares, order.instrument.symbol, order.limitPrice.minorUnits,
        )
        orderRepository.deleteInStatus(order.uuid, OrderStatus.RESERVING)
        return PlaceOrderReceipt.Refused(reason = refused.holdRefusalReason)
    }

    private fun confirm(order: Order, placed: HoldResult.Placed): PlaceOrderReceipt.Placed {
        val statusChanged = orderRepository.changeStatus(
            uuid = order.uuid,
            from = OrderStatus.RESERVING,
            to = OrderStatus.PENDING_SUBMISSION
        )
        if (!statusChanged) {
            logger.warn(
                "Order {} of user {} was no longer {} when moving it to {}; someone else changed it first.",
                order.uuid, order.userUuid, OrderStatus.RESERVING, OrderStatus.PENDING_SUBMISSION
            )
        }
        val confirmed = orderRepository.findByUuid(order.uuid)
            ?: throw IllegalStateException("Order ${order.uuid} vanished after its hold was placed")
        logger.info(
            "Order {} of user {} placed ({}): {} {} x {} at {} minor units; hold {}",
            confirmed.uuid, confirmed.userUuid, confirmed.status,
            confirmed.side, confirmed.quantity.shares, confirmed.instrument.symbol, confirmed.limitPrice.minorUnits,
            placed.holdUuid,
        )
        return PlaceOrderReceipt.Placed(order = confirmed, replayed = false)
    }
}
