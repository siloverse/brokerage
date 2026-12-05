package io.github.siloverse.brokerage.ledger.domain.hold.repositories

import io.github.siloverse.brokerage.ledger.domain.hold.model.enums.HoldReferenceState
import java.util.UUID

interface HoldReferenceRepository {
    fun ensureOpen(reference: UUID)
    fun insertClosed(reference: UUID): Boolean
    fun lockState(reference: UUID): HoldReferenceState
    fun close(reference: UUID)
}