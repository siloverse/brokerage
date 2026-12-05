package io.github.siloverse.brokerage.ledger.domain.hold.exception

import java.util.UUID

class HoldReferenceClosedException(
    reference: UUID,
    userUuid: UUID,
) : RuntimeException(
    "Hold reference [$reference] is closed for user [$userUuid]"
)