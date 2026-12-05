package io.github.siloverse.brokerage.ledger.application.hold.services

import io.github.siloverse.brokerage.ledger.application.hold.model.HoldCloseReceipt
import io.github.siloverse.brokerage.ledger.application.hold.model.HoldInstruction
import io.github.siloverse.brokerage.ledger.application.hold.model.HoldReceipt
import io.github.siloverse.brokerage.ledger.domain.account.exception.InsufficientFundsException
import io.github.siloverse.brokerage.ledger.domain.account.model.enums.AccountType
import io.github.siloverse.brokerage.ledger.domain.account.repositories.AccountRepository
import io.github.siloverse.brokerage.ledger.domain.hold.exception.HoldReferenceClosedException
import io.github.siloverse.brokerage.ledger.domain.hold.model.enums.HoldReferenceState
import io.github.siloverse.brokerage.ledger.domain.hold.repositories.HoldReferenceRepository
import io.github.siloverse.brokerage.ledger.domain.hold.repositories.HoldRepository
import io.github.siloverse.identifiers.core.UuidV7
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.*

@Service
class HoldService(
    private val accountRepository: AccountRepository,
    private val holdRepository: HoldRepository,
    private val holdReferenceRepository: HoldReferenceRepository
) {

    private val logger = LoggerFactory.getLogger(javaClass)

    @Transactional(transactionManager = "ledgerTransactionManager")
    fun hold(holdInstruction: HoldInstruction): HoldReceipt {

        holdReferenceRepository.ensureOpen(holdInstruction.reference)
        if (holdReferenceRepository.lockState(holdInstruction.reference) == HoldReferenceState.CLOSED) {
            throw HoldReferenceClosedException(
                reference = holdInstruction.reference,
                userUuid = holdInstruction.userUuid,
            )
        }

        val accountIdentifier = accountRepository.ensureAccount(
            accountType = AccountType.USER,
            assetType = holdInstruction.assetType,
            assetCode = holdInstruction.assetCode,
            userUuid = holdInstruction.userUuid
        )

        val holdUuid = UuidV7.next()
        val holdId = holdRepository.insert(
            uuid = holdUuid,
            accountId = accountIdentifier.id,
            reference = holdInstruction.reference,
            amount = holdInstruction.amount
        )

        if (holdId == null) {
            logger.info("Hold is already created { HoldInstruction = $holdInstruction")
            val existingHoldUuid = holdRepository.getUuidByReference(holdInstruction.reference)
            return HoldReceipt(
                holdUuid = existingHoldUuid,
                replayed = true
            )
        }

        val result = accountRepository.reserve(
            accountId = accountIdentifier.id,
            amount = holdInstruction.amount
        )

        if (result == 0) {
            throw InsufficientFundsException(
                accountUuid = accountIdentifier.uuid,
                userUuid = holdInstruction.userUuid,
                amount = holdInstruction.amount,
            )
        }

        return HoldReceipt(
            holdUuid = holdUuid,
            replayed = false
        )
    }

    @Transactional(transactionManager = "ledgerTransactionManager")
    fun releaseAndClose(reference: UUID): HoldCloseReceipt {

        if (holdReferenceRepository.insertClosed(reference)) {
            return HoldCloseReceipt.ClosedWithoutHold
        }

        if (holdReferenceRepository.lockState(reference) == HoldReferenceState.CLOSED) {
            return HoldCloseReceipt.AlreadyClosed
        }

        holdReferenceRepository.close(reference)

        val releasedHold = holdRepository.release(reference)

        if (releasedHold != null) {
            accountRepository.release(accountId = releasedHold.accountId, amount = releasedHold.released)
            return HoldCloseReceipt.Released(holdUuid = releasedHold.uuid, releasedAmount = releasedHold.released)
        }
        val holdUuid = holdRepository.findUuidByReference(reference)
            ?: return HoldCloseReceipt.ClosedWithoutHold
        return HoldCloseReceipt.Released(holdUuid = holdUuid, releasedAmount = 0)
    }
}