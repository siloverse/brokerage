package io.github.siloverse.brokerage.ledger.infrastructure.persistence.repositories

import io.github.siloverse.brokerage.ledger.domain.hold.model.enums.HoldReferenceState
import io.github.siloverse.brokerage.ledger.domain.hold.repositories.HoldReferenceRepository
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.util.UUID

@Repository
class JdbcHoldReferenceRepository(@Qualifier("ledgerJdbc") private val jdbc: JdbcClient) : HoldReferenceRepository {

    override fun ensureOpen(reference: UUID) {
        jdbc.sql(
            """
               insert into hold_references (reference, state)
               values (:reference, 'OPEN')
               on conflict (reference) do nothing
            """.trimIndent()
        )
            .param("reference", reference)
            .update()
    }

    override fun insertClosed(reference: UUID): Boolean {
        return jdbc.sql(
            """
               insert into hold_references (reference, state, closed_at)
               values (:reference, 'CLOSED', now())
               on conflict (reference) do nothing
               returning reference
            """.trimIndent()
        )
            .param("reference", reference)
            .query(UUID::class.java)
            .optional()
            .isPresent
    }

    override fun lockState(reference: UUID): HoldReferenceState {
        val state = jdbc.sql(
            """
               select state
               from hold_references
               where reference = :reference
               for no key update
            """.trimIndent()
        )
            .param("reference", reference)
            .query(String::class.java)
            .single()
        return HoldReferenceState.valueOf(state)
    }

    override fun close(reference: UUID) {
        jdbc.sql(
            """
               update hold_references
               set state = 'CLOSED', closed_at = now()
               where reference = :reference
                 and state = 'OPEN'
            """.trimIndent()
        )
            .param("reference", reference)
            .update()
    }
}
