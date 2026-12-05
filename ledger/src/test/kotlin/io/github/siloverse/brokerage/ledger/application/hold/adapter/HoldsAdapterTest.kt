package io.github.siloverse.brokerage.ledger.application.hold.adapter

import io.github.siloverse.brokerage.ledger.BaseUnitTest
import io.github.siloverse.brokerage.ledger.api.holds.model.enums.HoldAsset
import io.github.siloverse.brokerage.ledger.api.holds.model.enums.HoldRefusalReason
import io.github.siloverse.brokerage.ledger.api.holds.model.request.HoldFunds
import io.github.siloverse.brokerage.ledger.api.holds.model.response.HoldResult
import io.github.siloverse.brokerage.ledger.application.hold.adapter.mapper.HoldsMapper
import io.github.siloverse.brokerage.ledger.application.hold.model.HoldInstruction
import io.github.siloverse.brokerage.ledger.application.hold.model.HoldReceipt
import io.github.siloverse.brokerage.ledger.application.hold.services.HoldService
import io.github.siloverse.brokerage.ledger.domain.account.exception.InsufficientFundsException
import io.github.siloverse.brokerage.ledger.domain.account.model.enums.AssetType
import io.github.siloverse.brokerage.ledger.api.holds.model.response.CloseResult
import io.github.siloverse.brokerage.ledger.application.hold.model.HoldCloseReceipt
import io.github.siloverse.brokerage.ledger.domain.hold.exception.HoldReferenceClosedException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.InjectMocks
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.UUID

class HoldsAdapterTest : BaseUnitTest() {

    @Mock
    lateinit var holdService: HoldService

    @Mock
    lateinit var holdsMapper: HoldsMapper

    @InjectMocks
    lateinit var adapter: HoldsAdapter

    private val reference = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
    private val user = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val holdUuid = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
    private val accountUuid = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc")

    private val funds = HoldFunds(reference, user, HoldAsset.CASH, "EUR", 50_500)
    private val instruction = HoldInstruction(reference, user, AssetType.CASH, "EUR", 50_500)

    private fun mapped() {
        whenever(holdsMapper.map(funds)).thenReturn(instruction)
    }

    @Test
    fun `a placed hold is answered with the mapped result`() {
        mapped()
        val receipt = HoldReceipt(holdUuid, replayed = false)
        val placed = HoldResult.Placed(holdUuid, replayed = false)
        whenever(holdService.hold(instruction)).thenReturn(receipt)
        whenever(holdsMapper.map(receipt)).thenReturn(placed)

        val result = adapter.hold(funds)

        assertSame(placed, result)
        verify(holdService).hold(instruction)
    }

    @Test
    fun `a replayed hold is answered as placed and replayed`() {
        mapped()
        val receipt = HoldReceipt(holdUuid, replayed = true)
        val placed = HoldResult.Placed(holdUuid, replayed = true)
        whenever(holdService.hold(instruction)).thenReturn(receipt)
        whenever(holdsMapper.map(receipt)).thenReturn(placed)

        val result = adapter.hold(funds)

        assertEquals(HoldResult.Placed(holdUuid, replayed = true), result)
    }

    @Test
    fun `not enough balance is an answer, not an exception`() {
        mapped()
        whenever(holdService.hold(instruction)).thenThrow(InsufficientFundsException(accountUuid, user, 50_500))

        val result = adapter.hold(funds)

        assertEquals(HoldResult.Refused(HoldRefusalReason.INSUFFICIENT_BALANCE), result)
        verify(holdsMapper, never()).map(any<HoldReceipt>())
    }

    @Test
    fun `an instruction the ledger rejects is a caller's bug and is not turned into a refusal`() {
        whenever(holdsMapper.map(funds)).thenThrow(IllegalArgumentException("unknown currency"))

        assertThrows<IllegalArgumentException> { adapter.hold(funds) }
        verify(holdService, never()).hold(any())
    }

    @Test
    fun `any other failure of the service reaches the caller`() {
        mapped()
        whenever(holdService.hold(instruction)).thenThrow(IllegalStateException("lock timeout"))

        assertThrows<IllegalStateException> { adapter.hold(funds) }
    }

    @Test
    fun `a closed reference is an answer, not an exception`() {
        mapped()
        whenever(holdService.hold(instruction)).thenThrow(HoldReferenceClosedException(reference, user))

        val result = adapter.hold(funds)

        assertEquals(HoldResult.Refused(HoldRefusalReason.REFERENCE_CLOSED), result)
        verify(holdsMapper, never()).map(any<HoldReceipt>())
    }

    @Test
    fun `release and close is answered with the mapped close result`() {
        val receipt = HoldCloseReceipt.Released(holdUuid, 30_300)
        val released = CloseResult.Released(holdUuid, 30_300)
        whenever(holdService.releaseAndClose(reference)).thenReturn(receipt)
        whenever(holdsMapper.map(receipt)).thenReturn(released)

        val result = adapter.releaseAndClose(reference)

        assertSame(released, result)
    }
}
