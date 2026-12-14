package org.dpp.tradelab.agent.service

import org.dpp.tradelab.agent.exception.InsufficientHoldingsForRecommendationException
import org.dpp.tradelab.agent.exception.InvalidTargetAllocationException
import org.dpp.tradelab.agent.exception.InvalidTargetAllocationException.Violation
import org.dpp.tradelab.agent.service.RebalanceProposalService.AllocationMode
import org.dpp.tradelab.agent.service.RebalanceProposalService.TargetWeight
import org.dpp.tradelab.marketdata.api.MarketDataApi
import org.dpp.tradelab.portfolio.api.PortfolioApi
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import java.util.UUID

@Service
class TargetAllocationService(
    private val portfolioApi: PortfolioApi,
    private val marketDataApi: MarketDataApi
) {
    data class UserWeight(val ticker: String, val percent: BigDecimal?)
    data class ResolvedAllocation(val allocationMode: AllocationMode, val targetAllocation: List<TargetWeight>)

    fun resolveUserSpecified(weights: List<UserWeight>): ResolvedAllocation {
        val normalized = weights.map { it.copy(ticker = it.ticker.trim().uppercase(Locale.ROOT)) }
        if (normalized.isEmpty() || normalized.any { it.ticker.isEmpty() || it.percent == null || it.percent <= BigDecimal.ZERO }) {
            throw InvalidTargetAllocationException(Violation.INCOMPLETE_ALLOCATION, "Provide a ticker and a positive percentage for each allocation.")
        }
        checkTickers(normalized.map { it.ticker })
        if (normalized.sumOf { it.percent!! }.compareTo(BigDecimal("100")) != 0) {
            throw InvalidTargetAllocationException(Violation.WEIGHTS_NOT_100, "Allocation percentages must total 100%.")
        }
        return ResolvedAllocation(
            AllocationMode.USER_SPECIFIED,
            normalized.map { TargetWeight(it.ticker, it.percent!!.movePointLeft(2)) }
        )
    }

    fun resolvePlatformRecommended(accountId: UUID, userId: UUID): ResolvedAllocation {
        val tickers = portfolioApi.getHoldings(accountId, userId).holdings
            .filter { it.quantity > BigDecimal.ZERO }
            .map { it.ticker }
            .sorted()
        if (tickers.size < 2) throw InsufficientHoldingsForRecommendationException()
        val weight = BigDecimal.ONE.divide(BigDecimal.valueOf(tickers.size.toLong()), 10, RoundingMode.DOWN)
        val remainder = BigDecimal.ONE.subtract(weight.multiply(BigDecimal.valueOf(tickers.size.toLong())))
        return ResolvedAllocation(
            AllocationMode.PLATFORM_RECOMMENDED,
            tickers.mapIndexed { index, ticker ->
                TargetWeight(ticker, if (index == tickers.lastIndex) weight.add(remainder) else weight)
            }
        )
    }

    fun validateCanonical(targetAllocation: List<TargetWeight>) {
        if (targetAllocation.isEmpty() || targetAllocation.any {
                it.ticker.isBlank() || it.ticker != it.ticker.trim().uppercase(Locale.ROOT) ||
                    it.weight <= BigDecimal.ZERO || it.weight > BigDecimal.ONE
            }) {
            throw InvalidTargetAllocationException(Violation.INCOMPLETE_ALLOCATION, "Provide canonical tickers and a valid positive weight for each allocation.")
        }
        checkTickers(targetAllocation.map { it.ticker })
        if (targetAllocation.sumOf { it.weight }.compareTo(BigDecimal.ONE) != 0) {
            throw InvalidTargetAllocationException(Violation.WEIGHTS_NOT_100, "Allocation weights must total 100%.")
        }
    }

    private fun checkTickers(tickers: List<String>) {
        val duplicates = tickers.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.toList()
        if (duplicates.isNotEmpty()) {
            throw InvalidTargetAllocationException(Violation.DUPLICATE_TICKER, "Each ticker must appear only once.", duplicates)
        }
        val unsupported = tickers.filterNot(marketDataApi::isTickerSupported)
        if (unsupported.isNotEmpty()) {
            throw InvalidTargetAllocationException(
                Violation.UNSUPPORTED_TICKER, "Unsupported ticker: ${unsupported.joinToString(", ")}.", unsupported
            )
        }
    }
}
