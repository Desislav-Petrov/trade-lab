package org.dpp.tradelab.agent.exception

class InvalidTargetAllocationException(
    val violation: Violation,
    message: String,
    val tickers: List<String> = emptyList()
) : RuntimeException(message) {
    enum class Violation {
        WEIGHTS_NOT_100,
        UNSUPPORTED_TICKER,
        DUPLICATE_TICKER,
        INCOMPLETE_ALLOCATION
    }
}
