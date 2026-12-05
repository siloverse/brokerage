package io.github.siloverse.brokerage.orders.domain.order.exception

import java.util.UUID

class IdempotencyKeyReusedException(
    userUuid: UUID,
    idempotencyKey: UUID,
) : RuntimeException("User [$userUuid] already used idempotency key [$idempotencyKey] for a different order")
