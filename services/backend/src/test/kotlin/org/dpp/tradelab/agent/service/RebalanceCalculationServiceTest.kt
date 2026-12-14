package org.dpp.tradelab.agent.service

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.dpp.tradelab.agent.exception.NothingToRebalanceException
import org.dpp.tradelab.agent.service.RebalanceCalculationService.Holding
import org.dpp.tradelab.agent.service.RebalanceProposalService.CashTreatment
import org.dpp.tradelab.agent.service.RebalanceProposalService.TargetWeight
import org.dpp.tradelab.agent.service.RebalanceProposalService.TradeSide
import java.math.BigDecimal

class RebalanceCalculationServiceTest : FunSpec({
    val service = RebalanceCalculationService()
    fun n(value: String) = BigDecimal(value)
    fun holding(ticker: String, quantity: String, price: String) = Holding(ticker, n(quantity), n(price))
    fun target(ticker: String, weight: String) = TargetWeight(ticker, n(weight))

    test("calculate_excludedCash_sellsFirstAndLeavesCashUntouched") {
        val result = service.calculate(
            listOf(holding("B", "5", "10"), holding("A", "15", "10")), n("13"),
            listOf(target("A", "0.5"), target("B", "0.5")), emptyMap(), CashTreatment.EXCLUDED
        )
        result.baseValue.compareTo(n("200")) shouldBe 0
        result.trades.map { it.side } shouldBe listOf(TradeSide.SELL, TradeSide.BUY)
        result.trades.map { it.ticker } shouldBe listOf("A", "B")
        result.trades.map { it.quantity } shouldBe listOf(n("5.0000"), n("5.0000"))
        result.cashBalanceAfter.compareTo(n("13")) shouldBe 0
        result.allocationDrift.map { it.drift.compareTo(BigDecimal.ZERO) } shouldBe listOf(1, -1)
        result.expectedAllocation.map { it.weight.compareTo(n("0.5")) } shouldBe listOf(0, 0)
    }

    test("calculate_includedCash_buysNewPositionAndSellsOmittedHolding") {
        val result = service.calculate(
            listOf(holding("A", "2.1234", "10")), n("10"),
            listOf(target("B", "1")), mapOf("B" to n("3")), CashTreatment.INCLUDED
        )
        result.trades.map { it.side } shouldBe listOf(TradeSide.SELL, TradeSide.BUY)
        result.trades.first().quantity shouldBe n("2.1234")
        result.trades.last().quantity shouldBe n("10.4113")
        result.expectedAllocation.map { it.ticker } shouldBe listOf("B")
        result.cashBalanceAfter.compareTo(n("0.0001")) shouldBe 0
    }

    test("calculate_partialSellAndBuy_roundsInFundingSafeDirections") {
        val result = service.calculate(
            listOf(holding("A", "1", "3"), holding("B", "1", "7")), n("2"),
            listOf(target("A", "0.5"), target("B", "0.5")), emptyMap(), CashTreatment.EXCLUDED
        )
        result.trades.map { it.quantity } shouldBe listOf(n("0.2858"), n("0.6666"))
        (result.cashBalanceAfter >= n("2")) shouldBe true
    }

    test("calculate_smallBuyAfterRounding_dropsZeroTrade") {
        val result = service.calculate(
            listOf(holding("A", "1", "1")), n("0"),
            listOf(target("A", "0.99999"), target("B", "0.00001")), mapOf("B" to n("100")),
            CashTreatment.EXCLUDED
        )
        result.trades.map { it.ticker } shouldBe listOf("A")
        result.trades.all { it.quantity > BigDecimal.ZERO } shouldBe true
    }

    test("calculate_variousPrices_excludedNeverSpendsExistingCash") {
        for (price in listOf("0.3", "3", "19.99", "1000")) {
            val result = service.calculate(
                listOf(holding("A", "3.1234", price), holding("B", "9.9999", "7.13")), n("20"),
                listOf(target("A", "0.37"), target("B", "0.63")), emptyMap(), CashTreatment.EXCLUDED
            )
            (result.cashBalanceAfter >= n("20")) shouldBe true
        }
    }

    test("calculate_zeroBaseValue_throws") {
        shouldThrow<NothingToRebalanceException> {
            service.calculate(emptyList(), n("3"), listOf(target("A", "1")), mapOf("A" to n("1")), CashTreatment.EXCLUDED)
        }
        shouldThrow<NothingToRebalanceException> {
            service.calculate(emptyList(), n("0"), listOf(target("A", "1")), mapOf("A" to n("1")), CashTreatment.INCLUDED)
        }
    }

    test("calculate_alreadyOnTarget_returnsNoTrades") {
        val result = service.calculate(
            listOf(holding("A", "1", "10"), holding("B", "1", "10")), n("5"),
            listOf(target("A", "0.5"), target("B", "0.5")), emptyMap(), CashTreatment.EXCLUDED
        )
        result.trades shouldBe emptyList()
        result.cashBalanceAfter.compareTo(n("5")) shouldBe 0
    }

    test("calculate_decimal128Boundary_preservesFundingInvariant") {
        val result = service.calculate(
            emptyList(), n("0.99999999999999999999999999999999999"),
            listOf(target("A", "1")), mapOf("A" to n("1")), CashTreatment.INCLUDED
        )
        result.trades.single().quantity shouldBe n("0.9999")
        (result.cashBalanceAfter >= BigDecimal.ZERO) shouldBe true
    }
})
