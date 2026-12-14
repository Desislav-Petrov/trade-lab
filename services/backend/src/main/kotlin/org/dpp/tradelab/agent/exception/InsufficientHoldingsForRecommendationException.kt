package org.dpp.tradelab.agent.exception

class InsufficientHoldingsForRecommendationException :
    RuntimeException("At least two holdings are needed for a recommended allocation.")
