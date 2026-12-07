package io.github.siloverse.brokerage.orders.application.placeorder.services

import io.github.siloverse.brokerage.orders.application.placeorder.mapper.OrdersMapper
import io.github.siloverse.brokerage.orders.application.placeorder.model.PlaceOrderInstruction
import io.github.siloverse.brokerage.orders.application.placeorder.model.PlaceOrderReceipt
import io.github.siloverse.brokerage.orders.domain.order.exception.DuplicateOrderException
import io.github.siloverse.brokerage.orders.domain.order.exception.IdempotencyKeyReusedException
import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import io.github.siloverse.brokerage.orders.domain.order.repositories.OrderRepository
import org.springframework.stereotype.Service

@Service
class PlaceOrderService(
    private val orderRepository: OrderRepository,
    private val orderIntakeService: OrderIntakeService,
    private val ordersMapper: OrdersMapper,
) {

    fun placeOrder(instruction: PlaceOrderInstruction): PlaceOrderReceipt {
        replay(instruction)?.let { return it }

        val newOrder = ordersMapper.map(instruction, OrderStatus.RESERVING)
        if (!added(newOrder)) {
            return replay(instruction)
                ?: throw IllegalStateException(
                    "Order with key ${instruction.idempotencyKey} of user ${instruction.userUuid} vanished after a duplicate insert"
                )
        }

        return answer(orderIntakeService.finish(newOrder), replayed = false)
    }

    private fun replay(instruction: PlaceOrderInstruction): PlaceOrderReceipt? {
        val stored = orderRepository.findByIdempotencyKey(instruction.userUuid, instruction.idempotencyKey)
            ?: return null
        if (!sameOrder(stored, instruction)) {
            throw IdempotencyKeyReusedException(instruction.userUuid, instruction.idempotencyKey)
        }
        return answer(stored, replayed = true)
    }

    private fun sameOrder(order: Order, instruction: PlaceOrderInstruction): Boolean =
        order.instrument == instruction.instrument &&
                order.side == instruction.side &&
                order.quantity == instruction.quantity &&
                order.limitPrice == instruction.limitPrice

    private fun added(order: Order): Boolean =
        try {
            orderRepository.add(order)
            true
        } catch (_: DuplicateOrderException) {
            false
        }

    private fun answer(order: Order, replayed: Boolean): PlaceOrderReceipt =
        when (order.status) {
            OrderStatus.PENDING_SUBMISSION -> PlaceOrderReceipt.Placed(order = order, replayed = replayed)
            OrderStatus.ABANDONED -> PlaceOrderReceipt.Abandoned(
                order = order,
                reason = checkNotNull(order.abandonReason) { "Order ${order.uuid} is ABANDONED without a reason" }
            )
            OrderStatus.RESERVING, OrderStatus.RELEASING -> PlaceOrderReceipt.InProgress(order = order)
        }
}
