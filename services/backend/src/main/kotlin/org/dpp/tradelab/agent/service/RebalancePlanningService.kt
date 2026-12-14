package org.dpp.tradelab.agent.service

import org.dpp.tradelab.agent.exception.InvalidTargetAllocationException
import org.dpp.tradelab.agent.exception.NothingToRebalanceException
import org.dpp.tradelab.agent.exception.RebalancePriceUnavailableException
import org.dpp.tradelab.agent.service.RebalanceCalculationService.Holding
import org.dpp.tradelab.agent.service.RebalanceProposalService.AllocationMode
import org.dpp.tradelab.agent.service.RebalanceProposalService.CashTreatment
import org.dpp.tradelab.agent.service.RebalanceProposalService.RebalanceProposal
import org.dpp.tradelab.agent.service.RebalanceProposalService.RebalanceStatus
import org.dpp.tradelab.agent.service.RebalanceProposalService.TargetWeight
import org.dpp.tradelab.marketdata.api.MarketDataApi
import org.dpp.tradelab.portfolio.api.PortfolioApi
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@Service
class RebalancePlanningService(
    private val allocations: TargetAllocationService,
    private val portfolio: PortfolioApi,
    private val marketData: MarketDataApi,
    private val calculator: RebalanceCalculationService,
    private val rebalanceProposals: RebalanceProposalService,
    private val tradeProposals: TradeProposalService
) {
    sealed interface PlanningOutcome {
        data object AlreadyOnTarget : PlanningOutcome
        data class Proposed(val proposal: RebalanceProposal) : PlanningOutcome
    }

    fun plan(
        state: MutableMap<String, Any>,
        conversationId: UUID,
        userId: UUID,
        accountId: UUID,
        allocationMode: AllocationMode,
        cashTreatment: CashTreatment,
        requestedAllocation: List<TargetWeight>?
    ): PlanningOutcome {
        val targetAllocation = when (allocationMode) {
            AllocationMode.PLATFORM_RECOMMENDED -> allocations.resolvePlatformRecommended(accountId, userId).targetAllocation
            AllocationMode.USER_SPECIFIED -> requestedAllocation?.takeIf { it.isNotEmpty() }
                ?: throw InvalidTargetAllocationException(
                    InvalidTargetAllocationException.Violation.INCOMPLETE_ALLOCATION,
                    "A target allocation is required for a user-specified rebalance."
                )
        }
        allocations.validateCanonical(targetAllocation)
        val portfolioView = portfolio.getHoldings(accountId, userId)
        val holdings = portfolioView.holdings.filter { it.quantity > BigDecimal.ZERO }
            .map { Holding(it.ticker, it.quantity, it.currentPrice) }
        val unpricedHoldings = holdings.filter { it.price <= BigDecimal.ZERO }.map { it.ticker }
        if (unpricedHoldings.isNotEmpty()) throw RebalancePriceUnavailableException(unpricedHoldings)
        val heldTickers = holdings.map { it.ticker }.toSet()
        val unheldTickers = targetAllocation.map { it.ticker }.filterNot { it in heldTickers }
        val prices = if (unheldTickers.isEmpty()) emptyMap() else marketData.getPrices(unheldTickers)
        val missing = unheldTickers.filter { ticker -> prices[ticker]?.let { it > BigDecimal.ZERO } != true }
        if (missing.isNotEmpty()) throw RebalancePriceUnavailableException(missing)
        val calculation = try {
            calculator.calculate(holdings, portfolioView.cash.balance, targetAllocation, prices, cashTreatment)
        } catch (ex: NothingToRebalanceException) {
            rebalanceProposals.supersedePending(state)
            throw ex
        }
        if (calculation.trades.isEmpty()) {
            rebalanceProposals.supersedePending(state)
            return PlanningOutcome.AlreadyOnTarget
        }
        val now = Instant.now()
        val proposal = rebalanceProposals.create(
            state,
            RebalanceProposal(
                conversationId, userId, accountId, allocationMode, cashTreatment, targetAllocation,
                calculation.baseValue, calculation.currentAllocation, calculation.allocationDrift, calculation.trades,
                calculation.expectedAllocation, portfolioView.cash.balance, calculation.cashBalanceAfter,
                portfolioView.cash.currency, RebalanceStatus.AWAITING_APPROVAL, now, now
            )
        )
        tradeProposals.supersedePending(state)
        return PlanningOutcome.Proposed(proposal)
    }
}
