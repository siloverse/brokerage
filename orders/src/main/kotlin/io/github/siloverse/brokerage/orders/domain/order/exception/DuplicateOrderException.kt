package io.github.siloverse.brokerage.orders.domain.order.exception

import java.util.UUID

class DuplicateOrderException(
    userUuid: UUID,
    idempotencyKey: UUID,
) : RuntimeException("User [$userUuid] already placed an order with idempotency key [$idempotencyKey]")
