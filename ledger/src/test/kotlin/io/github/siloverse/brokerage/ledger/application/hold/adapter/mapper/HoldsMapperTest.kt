package io.github.siloverse.brokerage.ledger.application.hold.adapter.mapper

import io.github.siloverse.brokerage.ledger.BaseUnitTest
import io.github.siloverse.brokerage.ledger.api.holds.model.enums.HoldAsset
import io.github.siloverse.brokerage.ledger.api.holds.model.request.HoldFunds
import io.github.siloverse.brokerage.ledger.api.holds.model.response.HoldResult
import io.github.siloverse.brokerage.ledger.application.hold.model.HoldInstruction
import io.github.siloverse.brokerage.ledger.application.hold.model.HoldReceipt
import io.github.siloverse.brokerage.ledger.domain.account.model.enums.AssetType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.util.UUID

class HoldsMapperTest : BaseUnitTest() {

    private val mapper = HoldsMapper()

    private val reference = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
    private val user = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val holdUuid = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")

    @Test
    fun `cash funds become a cash instruction with every field copied`() {
        val instruction = mapper.map(HoldFunds(reference, user, HoldAsset.CASH, "EUR", 50_500))

        assertEquals(HoldInstruction(reference, user, AssetType.CASH, "EUR", 50_500), instruction)
    }

    @Test
    fun `position funds become a position instruction with every field copied`() {
        val instruction = mapper.map(HoldFunds(reference, user, HoldAsset.POSITION, "AAPL", 10))

        assertEquals(HoldInstruction(reference, user, AssetType.POSITION, "AAPL", 10), instruction)
    }

    @ParameterizedTest
    @EnumSource(HoldAsset::class)
    fun `every public asset maps to the ledger asset of the same meaning`(asset: HoldAsset) {
        val code = if (asset == HoldAsset.CASH) "EUR" else "AAPL"

        val instruction = mapper.map(HoldFunds(reference, user, asset, code, 1))

        assertEquals(asset.name, instruction.assetType.name)
    }

    @Test
    fun `funds the ledger cannot accept fail before reaching the service`() {
        assertThrows<IllegalArgumentException> {
            mapper.map(HoldFunds(reference, user, HoldAsset.CASH, "XYZ", 100))
        }
        assertThrows<IllegalArgumentException> {
            mapper.map(HoldFunds(reference, user, HoldAsset.CASH, "EUR", 0))
        }
    }

    @Test
    fun `a new receipt becomes a placed result`() {
        val result = mapper.map(HoldReceipt(holdUuid, replayed = false))

        assertEquals(HoldResult.Placed(holdUuid, replayed = false), result)
    }

    @Test
    fun `a replayed receipt keeps the replayed flag`() {
        val result = mapper.map(HoldReceipt(holdUuid, replayed = true))

        assertEquals(HoldResult.Placed(holdUuid, replayed = true), result)
    }
}
