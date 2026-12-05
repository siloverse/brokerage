package io.github.siloverse.brokerage.orders.application.placeorder.mapper

import io.github.siloverse.brokerage.orders.application.placeorder.model.PlaceOrderInstruction
import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.domain.order.model.enums.OrderStatus
import io.github.siloverse.identifiers.core.UuidV7
import org.springframework.stereotype.Component

@Component
class OrdersMapper {

    fun map(instruction: PlaceOrderInstruction, orderStatus: OrderStatus): Order {
        return Order(
            uuid = UuidV7.next(),
            userUuid = instruction.userUuid,
            idempotencyKey = instruction.idempotencyKey,
            instrument = instruction.instrument,
            side = instruction.side,
            quantity = instruction.quantity,
            limitPrice = instruction.limitPrice,
            status = orderStatus
        )
    }
}