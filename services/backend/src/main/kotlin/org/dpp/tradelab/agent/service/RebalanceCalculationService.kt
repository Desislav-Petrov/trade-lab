package org.dpp.tradelab.agent.service

import org.dpp.tradelab.agent.exception.NothingToRebalanceException
import org.dpp.tradelab.agent.service.RebalanceProposalService.AllocationDrift
import org.dpp.tradelab.agent.service.RebalanceProposalService.CashTreatment
import org.dpp.tradelab.agent.service.RebalanceProposalService.CurrentAllocation
import org.dpp.tradelab.agent.service.RebalanceProposalService.ExpectedAllocation
import org.dpp.tradelab.agent.service.RebalanceProposalService.TargetWeight
import org.dpp.tradelab.agent.service.RebalanceProposalService.Trade
import org.dpp.tradelab.agent.service.RebalanceProposalService.TradeSide
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

@Service
class RebalanceCalculationService {
    data class Holding(val ticker: String, val quantity: BigDecimal, val price: BigDecimal)
    data class RebalanceCalculation(
        val baseValue: BigDecimal,
        val currentAllocation: List<CurrentAllocation>,
        val allocationDrift: List<AllocationDrift>,
        val trades: List<Trade>,
        val expectedAllocation: List<ExpectedAllocation>,
        val cashBalanceAfter: BigDecimal
    )

    fun calculate(
        held: List<Holding>,
        cashBalance: BigDecimal,
        targetAllocation: List<TargetWeight>,
        unheldPrices: Map<String, BigDecimal>,
        cashTreatment: CashTreatment
    ): RebalanceCalculation {
        val holdings = held.associateBy { it.ticker }
        val targets = targetAllocation.associate { it.ticker to it.weight }
        val stockValue = held.sumOf { it.quantity.multiply(it.price) }
        val baseValue = if (cashTreatment == CashTreatment.INCLUDED) stockValue.add(cashBalance) else stockValue
        if (baseValue.compareTo(BigDecimal.ZERO) == 0) throw NothingToRebalanceException()

        val current = held.sortedBy { it.ticker }.map {
            val value = it.quantity.multiply(it.price)
            CurrentAllocation(it.ticker, it.quantity, it.price, value, value.divide(baseValue, MathContext.DECIMAL128))
        }
        val tickers = (holdings.keys + targets.keys).sorted()
        val drift = mutableListOf<AllocationDrift>()
        val trades = mutableListOf<Trade>()
        for (ticker in tickers) {
            val holding = holdings[ticker]
            val price = holding?.price ?: requireNotNull(unheldPrices[ticker])
            val currentValue = holding?.let { it.quantity.multiply(price) } ?: BigDecimal.ZERO
            val currentWeight = currentValue.divide(baseValue, MathContext.DECIMAL128)
            val targetWeight = targets[ticker] ?: BigDecimal.ZERO
            drift.add(AllocationDrift(ticker, currentWeight, targetWeight, currentWeight.subtract(targetWeight)))
            val delta = targetWeight.multiply(baseValue).subtract(currentValue)
            val side = if (delta.signum() < 0) TradeSide.SELL else TradeSide.BUY
            var quantity = when {
                delta.signum() == 0 -> BigDecimal.ZERO
                side == TradeSide.SELL && targetWeight.signum() == 0 -> holding!!.quantity
                side == TradeSide.SELL -> delta.abs().divide(price, MathContext.DECIMAL128)
                    .setScale(4, RoundingMode.UP).min(holding!!.quantity)
                else -> delta.divide(price, MathContext.DECIMAL128).setScale(4, RoundingMode.DOWN)
            }
            if (side == TradeSide.BUY && quantity.multiply(price) > delta) {
                quantity = quantity.subtract(BigDecimal("0.0001"))
            } else if (side == TradeSide.SELL && targetWeight.signum() != 0 &&
                quantity.multiply(price) < delta.abs()
            ) {
                quantity = quantity.add(BigDecimal("0.0001")).min(holding!!.quantity)
            }
            if (quantity.signum() > 0) {
                trades.add(Trade(ticker, side, quantity, price, quantity.multiply(price)))
            }
        }
        val ordered = trades.sortedWith(compareBy<Trade> { it.side }.thenBy { it.ticker })
        val expected = tickers.mapNotNull { ticker ->
            val quantity = holdings[ticker]?.quantity ?: BigDecimal.ZERO
            val trade = ordered.find { it.ticker == ticker }
            val newQuantity = when (trade?.side) {
                TradeSide.SELL -> quantity.subtract(trade.quantity)
                TradeSide.BUY -> quantity.add(trade.quantity)
                null -> quantity
            }
            if (newQuantity.signum() == 0) null else {
                val price = holdings[ticker]?.price ?: requireNotNull(unheldPrices[ticker])
                ExpectedAllocation(ticker, newQuantity.multiply(price).divide(baseValue, MathContext.DECIMAL128))
            }
        }
        val cashAfter = ordered.fold(cashBalance) { cash, trade ->
            if (trade.side == TradeSide.SELL) cash.add(trade.estimatedValue) else cash.subtract(trade.estimatedValue)
        }
        return RebalanceCalculation(baseValue, current, drift, ordered, expected, cashAfter)
    }
}
