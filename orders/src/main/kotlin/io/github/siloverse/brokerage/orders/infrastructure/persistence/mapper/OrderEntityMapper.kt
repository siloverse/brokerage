package io.github.siloverse.brokerage.orders.infrastructure.persistence.mapper

import io.github.siloverse.brokerage.orders.domain.Instrument
import io.github.siloverse.brokerage.orders.domain.Price
import io.github.siloverse.brokerage.orders.domain.Quantity
import io.github.siloverse.brokerage.orders.domain.order.model.Order
import io.github.siloverse.brokerage.orders.infrastructure.persistence.entities.OrderEntity
import org.springframework.stereotype.Component

@Component
class OrderEntityMapper {

    fun toEntity(order: Order): OrderEntity {
        return OrderEntity(
            uuid = order.uuid,
            userUuid = order.userUuid,
            idempotencyKey = order.idempotencyKey,
            instrument = order.instrument.symbol,
            side = order.side,
            quantity = order.quantity.shares,
            limitPriceMinor = order.limitPrice.minorUnits,
            status = order.status,
            abandonReason = order.abandonReason,
        )
    }

    fun toDomain(entity: OrderEntity): Order {
        return Order(
            uuid = entity.uuid,
            userUuid = entity.userUuid,
            idempotencyKey = entity.idempotencyKey,
            instrument = Instrument(entity.instrument),
            side = entity.side,
            quantity = Quantity(entity.quantity),
            limitPrice = Price(entity.limitPriceMinor),
            status = entity.status,
            abandonReason = entity.abandonReason,
        )
    }
}
