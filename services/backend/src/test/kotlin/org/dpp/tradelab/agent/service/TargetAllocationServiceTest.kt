package org.dpp.tradelab.agent.service

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.dpp.tradelab.agent.exception.InsufficientHoldingsForRecommendationException
import org.dpp.tradelab.agent.exception.InvalidTargetAllocationException
import org.dpp.tradelab.agent.exception.InvalidTargetAllocationException.Violation
import org.dpp.tradelab.agent.service.RebalanceProposalService.AllocationMode
import org.dpp.tradelab.agent.service.RebalanceProposalService.TargetWeight
import org.dpp.tradelab.agent.service.TargetAllocationService.UserWeight
import org.dpp.tradelab.marketdata.api.MarketDataApi
import org.dpp.tradelab.portfolio.api.PortfolioApi
import org.dpp.tradelab.portfolio.api.PortfolioHoldingsView
import org.dpp.tradelab.portfolio.exception.PortfolioAccountAccessDeniedException
import org.dpp.tradelab.portfolio.exception.PortfolioAccountNotFoundException
import org.dpp.tradelab.portfolio.exception.PortfolioBalanceUnavailableException
import org.dpp.tradelab.portfolio.exception.PortfolioPriceUnavailableException
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.math.BigDecimal
import java.util.UUID

class TargetAllocationServiceTest : FunSpec({
    val portfolio = mock<PortfolioApi>()
    val market = mock<MarketDataApi>()
    val service = TargetAllocationService(portfolio, market)
    val accountId = UUID.randomUUID()
    val userId = UUID.randomUUID()
    fun number(value: String) = BigDecimal(value)
    fun holding(ticker: String, quantity: String) = PortfolioHoldingsView.StockHolding(
        ticker, number(quantity), number("1"), number("1"), number("1"), number("1"),
        number("1"), null, number("0")
    )
    fun view(vararg holdings: PortfolioHoldingsView.StockHolding) =
        PortfolioHoldingsView(holdings.toList(), PortfolioHoldingsView.CashHolding(number("0"), "USD", null))

    beforeEach {
        org.mockito.Mockito.reset(portfolio, market)
        whenever(market.isTickerSupported(any())).thenReturn(true)
    }

    test("resolveUserSpecified_validWeights_normalizesAndResolves") {
        val result = service.resolveUserSpecified(listOf(UserWeight(" aapl ", number("40")), UserWeight("msft", number("60"))))
        result.allocationMode shouldBe AllocationMode.USER_SPECIFIED
        result.targetAllocation shouldBe listOf(TargetWeight("AAPL", number("0.40")), TargetWeight("MSFT", number("0.60")))
    }

    test("resolveUserSpecified_incompleteInput_precedesOtherViolations") {
        for (input in listOf(
            emptyList(), listOf(UserWeight("", number("100"))),
            listOf(UserWeight("A", null), UserWeight("A", number("2"))),
            listOf(UserWeight("A", number("0"))), listOf(UserWeight("A", number("-1")))
        )) {
            shouldThrow<InvalidTargetAllocationException> { service.resolveUserSpecified(input) }.violation shouldBe Violation.INCOMPLETE_ALLOCATION
        }
    }

    test("resolveUserSpecified_duplicate_precedesUnsupportedAndTotal") {
        whenever(market.isTickerSupported("A")).thenReturn(false)
        val error = shouldThrow<InvalidTargetAllocationException> {
            service.resolveUserSpecified(listOf(UserWeight("a", number("20")), UserWeight(" A ", number("20"))))
        }
        error.violation shouldBe Violation.DUPLICATE_TICKER
        error.tickers shouldBe listOf("A")
    }

    test("resolveUserSpecified_unsupported_precedesTotal") {
        whenever(market.isTickerSupported("A")).thenReturn(false)
        val error = shouldThrow<InvalidTargetAllocationException> {
            service.resolveUserSpecified(listOf(UserWeight("a", number("20"))))
        }
        error.violation shouldBe Violation.UNSUPPORTED_TICKER
        error.tickers shouldBe listOf("A")
    }

    test("resolveUserSpecified_wrongTotal_rejects") {
        shouldThrow<InvalidTargetAllocationException> {
            service.resolveUserSpecified(listOf(UserWeight("A", number("99.999"))))
        }.violation shouldBe Violation.WEIGHTS_NOT_100
    }

    test("resolvePlatformRecommended_threeAndTwoHoldings_splitsExactly") {
        whenever(portfolio.getHoldings(accountId, userId)).thenReturn(
            view(holding("C", "1"), holding("A", "2"), holding("B", "1"), holding("D", "0")),
            view(holding("B", "1"), holding("A", "1"))
        )
        service.resolvePlatformRecommended(accountId, userId).targetAllocation shouldBe listOf(
            TargetWeight("A", number("0.3333333333")), TargetWeight("B", number("0.3333333333")),
            TargetWeight("C", number("0.3333333334"))
        )
        service.resolvePlatformRecommended(accountId, userId).targetAllocation shouldBe listOf(
            TargetWeight("A", number("0.5000000000")), TargetWeight("B", number("0.5000000000"))
        )
    }

    test("resolvePlatformRecommended_fewerThanTwo_throws") {
        whenever(portfolio.getHoldings(accountId, userId)).thenReturn(view(), view(holding("A", "1")))
        repeat(2) { shouldThrow<InsufficientHoldingsForRecommendationException> { service.resolvePlatformRecommended(accountId, userId) } }
    }

    test("resolvePlatformRecommended_portfolioErrors_propagate") {
        val exceptions = listOf(
            PortfolioAccountNotFoundException("not found"), PortfolioAccountAccessDeniedException("denied"),
            PortfolioPriceUnavailableException("price"), PortfolioBalanceUnavailableException("balance")
        )
        exceptions.forEach { exception ->
            doThrow(exception).whenever(portfolio).getHoldings(accountId, userId)
            shouldThrow<RuntimeException> { service.resolvePlatformRecommended(accountId, userId) } shouldBe exception
        }
    }

    test("validateCanonical_invalidWeightsAndTickers_rejects") {
        listOf(
            emptyList<TargetWeight>(), listOf(TargetWeight("", number("1"))),
            listOf(TargetWeight("A", number("0"))), listOf(TargetWeight("A", number("1.1"))),
            listOf(TargetWeight("a", number("1"))), listOf(TargetWeight(" A ", number("1")))
        ).forEach {
            shouldThrow<InvalidTargetAllocationException> { service.validateCanonical(it) }.violation shouldBe Violation.INCOMPLETE_ALLOCATION
        }
        shouldThrow<InvalidTargetAllocationException> {
            service.validateCanonical(listOf(TargetWeight("A", number("0.5")), TargetWeight("A", number("0.5"))))
        }.violation shouldBe Violation.DUPLICATE_TICKER
        whenever(market.isTickerSupported("X")).thenReturn(false)
        shouldThrow<InvalidTargetAllocationException> {
            service.validateCanonical(listOf(TargetWeight("X", number("1"))))
        }.violation shouldBe Violation.UNSUPPORTED_TICKER
        shouldThrow<InvalidTargetAllocationException> {
            service.validateCanonical(listOf(TargetWeight("A", number("0.5"))))
        }.violation shouldBe Violation.WEIGHTS_NOT_100
        service.validateCanonical(listOf(TargetWeight("A", number("1"))))
    }
})
