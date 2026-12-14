package org.dpp.tradelab.agent.exception

class RebalancePriceUnavailableException(val tickers: List<String>) :
    RuntimeException("Prices are unavailable for: ${tickers.joinToString(", ")}.")
