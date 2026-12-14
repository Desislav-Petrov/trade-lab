package org.dpp.tradelab.agent.service

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.dpp.tradelab.agent.exception.InvalidTargetAllocationException
import org.dpp.tradelab.agent.exception.NothingToRebalanceException
import org.dpp.tradelab.agent.exception.RebalancePriceUnavailableException
import org.dpp.tradelab.agent.service.RebalancePlanningService.PlanningOutcome
import org.dpp.tradelab.agent.service.RebalanceProposalService.AllocationMode
import org.dpp.tradelab.agent.service.RebalanceProposalService.CashTreatment
import org.dpp.tradelab.agent.service.RebalanceProposalService.RebalanceProposal
import org.dpp.tradelab.agent.service.RebalanceProposalService.RebalanceStatus
import org.dpp.tradelab.agent.service.RebalanceProposalService.TargetWeight
import org.dpp.tradelab.agent.service.TradeProposalService.ProposalStatus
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
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

class RebalancePlanningServiceTest : FunSpec({
    val market = mock<MarketDataApi>()
    val portfolio = mock<PortfolioApi>()
    val plans = RebalanceProposalService()
    val trades = TradeProposalService()
    val service = RebalancePlanningService(
        TargetAllocationService(portfolio, market), portfolio, market, RebalanceCalculationService(), plans, trades
    )
    val state = mutableMapOf<String, Any>()
    val conversationId = UUID.randomUUID()
    val userId = UUID.randomUUID()
    val accountId = UUID.randomUUID()
    val target = listOf(TargetWeight("B", BigDecimal.ONE))
    val holding = PortfolioHoldingsView.StockHolding(
        "A", BigDecimal.ONE, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN,
        BigDecimal.TEN, null, BigDecimal.ZERO
    )
    fun view(vararg holdings: PortfolioHoldingsView.StockHolding) =
        PortfolioHoldingsView(holdings.toList(), PortfolioHoldingsView.CashHolding(BigDecimal("5"), "USD", null))
    fun createPending() {
        val now = Instant.now()
        plans.create(state, RebalanceProposal(
            conversationId, userId, accountId, AllocationMode.USER_SPECIFIED, CashTreatment.EXCLUDED,
            target, BigDecimal.TEN, emptyList(), emptyList(), emptyList(), emptyList(), BigDecimal.ZERO,
            BigDecimal.ZERO, "USD", RebalanceStatus.AWAITING_APPROVAL, now, now
        ))
    }
    fun plan(allocation: List<TargetWeight> = target, cash: CashTreatment = CashTreatment.EXCLUDED) =
        service.plan(state, conversationId, userId, accountId, AllocationMode.USER_SPECIFIED, cash, allocation)

    beforeEach {
        state.clear()
        org.mockito.Mockito.reset(market, portfolio)
        whenever(market.isTickerSupported(any())).thenReturn(true)
        whenever(portfolio.getHoldings(accountId, userId)).thenReturn(view(holding))
        whenever(market.getPrices(listOf("B"))).thenReturn(mapOf("B" to BigDecimal.TEN))
    }

    test("plan_newTrades_createsPlanAndSupersedesTradeProposal") {
        createPending()
        val old = trades.propose(state, conversationId, userId, accountId, listOf(TradeOrderInput("A", "BUY", "1")))
        val result = plan() as PlanningOutcome.Proposed
        result.proposal.trades.map { it.ticker } shouldBe listOf("A", "B")
        result.proposal.cashBalanceBefore shouldBe BigDecimal("5")
        result.proposal.currency shouldBe "USD"
        plans.getProposal(state) shouldBe result.proposal
        trades.getProposal(state)?.status shouldBe ProposalStatus.SUPERSEDED
        trades.getSupersededProposal(state)?.proposalId shouldBe old.proposalId
        (state[RebalanceProposalService.SUPERSEDED_PROPOSAL_STATE_KEY] as Map<*, *>)["status"] shouldBe "SUPERSEDED"
    }

    test("plan_platformRecommended_derivesEqualWeightsFromHoldingsIgnoringSuppliedAllocation") {
        val second = PortfolioHoldingsView.StockHolding(
            "C", BigDecimal.ONE, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN,
            BigDecimal.TEN, null, BigDecimal.ZERO
        )
        whenever(portfolio.getHoldings(accountId, userId)).thenReturn(view(holding, second))
        val result = service.plan(
            state, conversationId, userId, accountId, AllocationMode.PLATFORM_RECOMMENDED,
            CashTreatment.INCLUDED, null
        ) as PlanningOutcome.Proposed
        result.proposal.allocationMode shouldBe AllocationMode.PLATFORM_RECOMMENDED
        result.proposal.targetAllocation.map { it.ticker to it.weight.compareTo(BigDecimal("0.5")) } shouldBe
            listOf("A" to 0, "C" to 0)
    }

    test("plan_platformRecommendedWithOneHolding_throwsInsufficientHoldings") {
        shouldThrow<org.dpp.tradelab.agent.exception.InsufficientHoldingsForRecommendationException> {
            service.plan(
                state, conversationId, userId, accountId, AllocationMode.PLATFORM_RECOMMENDED,
                CashTreatment.INCLUDED, null
            )
        }
    }

    test("plan_userSpecifiedWithoutAllocation_throwsIncomplete") {
        shouldThrow<InvalidTargetAllocationException> {
            service.plan(
                state, conversationId, userId, accountId, AllocationMode.USER_SPECIFIED,
                CashTreatment.INCLUDED, null
            )
        }
        verify(portfolio, never()).getHoldings(any(), any())
    }

    test("plan_alreadyOnTarget_supersedesOnlyRebalance") {
        createPending()
        trades.propose(state, conversationId, userId, accountId, listOf(TradeOrderInput("A", "BUY", "1")))
        plan(listOf(TargetWeight("A", BigDecimal.ONE))) shouldBe PlanningOutcome.AlreadyOnTarget
        plans.getProposal(state)?.status shouldBe RebalanceStatus.SUPERSEDED
        trades.getProposal(state)?.status shouldBe ProposalStatus.AWAITING_CONFIRMATION
        verify(market, never()).getPrices(any())
    }

    test("plan_nothingToRebalance_supersedesOnlyRebalance") {
        createPending()
        whenever(portfolio.getHoldings(accountId, userId)).thenReturn(view())
        shouldThrow<NothingToRebalanceException> { plan() }
        plans.getProposal(state)?.status shouldBe RebalanceStatus.SUPERSEDED
    }

    test("plan_invalidAllocation_failsBeforePortfolioRetrieval") {
        createPending()
        shouldThrow<InvalidTargetAllocationException> { plan(emptyList()) }
        verify(portfolio, never()).getHoldings(any(), any())
        plans.getProposal(state)?.status shouldBe RebalanceStatus.AWAITING_APPROVAL
    }

    test("plan_missingPrice_preservesPendingProposal") {
        createPending()
        whenever(market.getPrices(listOf("B"))).thenReturn(emptyMap())
        shouldThrow<RebalancePriceUnavailableException> { plan() }.tickers shouldBe listOf("B")
        plans.getProposal(state)?.status shouldBe RebalanceStatus.AWAITING_APPROVAL
    }

    test("plan_nonPositivePrices_preservePendingProposal") {
        createPending()
        for (price in listOf(BigDecimal.ZERO, BigDecimal("-1"))) {
            whenever(portfolio.getHoldings(accountId, userId)).thenReturn(view(holding.copy(currentPrice = price)))
            shouldThrow<RebalancePriceUnavailableException> { plan() }.tickers shouldBe listOf("A")
            plans.getProposal(state)?.status shouldBe RebalanceStatus.AWAITING_APPROVAL
        }
        whenever(portfolio.getHoldings(accountId, userId)).thenReturn(view(holding))
        for (price in listOf(BigDecimal.ZERO, BigDecimal("-1"))) {
            whenever(market.getPrices(listOf("B"))).thenReturn(mapOf("B" to price))
            shouldThrow<RebalancePriceUnavailableException> { plan() }.tickers shouldBe listOf("B")
            plans.getProposal(state)?.status shouldBe RebalanceStatus.AWAITING_APPROVAL
        }
    }

    test("plan_portfolioErrors_propagateWithoutSuperseding") {
        createPending()
        listOf(
            PortfolioAccountNotFoundException("not found"), PortfolioAccountAccessDeniedException("denied"),
            PortfolioPriceUnavailableException("price"), PortfolioBalanceUnavailableException("balance")
        ).forEach { exception ->
            doThrow(exception).whenever(portfolio).getHoldings(accountId, userId)
            shouldThrow<RuntimeException> { plan() } shouldBe exception
            plans.getProposal(state)?.status shouldBe RebalanceStatus.AWAITING_APPROVAL
        }
    }
})
