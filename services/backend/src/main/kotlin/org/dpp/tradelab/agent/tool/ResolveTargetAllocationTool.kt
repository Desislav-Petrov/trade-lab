package org.dpp.tradelab.agent.tool

import com.google.adk.tools.FunctionTool
import com.google.adk.tools.ToolContext
import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import org.dpp.tradelab.agent.exception.InsufficientHoldingsForRecommendationException
import org.dpp.tradelab.agent.exception.InvalidTargetAllocationException
import org.dpp.tradelab.agent.service.RebalanceProposalService.AllocationMode
import org.dpp.tradelab.agent.service.TargetAllocationService
import org.dpp.tradelab.portfolio.exception.PortfolioAccountAccessDeniedException
import org.dpp.tradelab.portfolio.exception.PortfolioAccountNotFoundException
import org.dpp.tradelab.portfolio.exception.PortfolioBalanceUnavailableException
import org.dpp.tradelab.portfolio.exception.PortfolioPriceUnavailableException
import org.springframework.stereotype.Component
import java.util.Locale

@Component
class ResolveTargetAllocationTool(private val allocations: TargetAllocationService) {
    data class WeightInput @JsonCreator constructor(
        @JsonProperty("ticker") val ticker: String,
        @JsonProperty("percent") val percent: String
    )
    data class WeightResult(val ticker: String, val weight: String)
    data class Error(val type: String, val message: String)
    data class Result(
        val status: String,
        val allocationMode: String? = null,
        val targetAllocation: List<WeightResult> = emptyList(),
        val error: Error? = null
    )

    fun asFunctionTool(): FunctionTool = FunctionTool.create(this, "resolveTargetAllocation")

    fun resolveTargetAllocation(toolContext: ToolContext, allocationMode: String, weights: List<WeightInput>?): Result {
        val scope = TradeToolScope.from(toolContext)
        return try {
            val resolved = when (allocationMode.trim().uppercase(Locale.ROOT).replace(' ', '_')) {
                AllocationMode.USER_SPECIFIED.name -> allocations.resolveUserSpecified(
                    (weights ?: emptyList()).map { TargetAllocationService.UserWeight(it.ticker, it.percent.toBigDecimalOrNull()) }
                )
                AllocationMode.PLATFORM_RECOMMENDED.name -> allocations.resolvePlatformRecommended(scope.accountId, scope.userId)
                else -> return error("unsupported_allocation_mode", "Choose Platform Recommended or User Specified.")
            }
            Result("ok", resolved.allocationMode.name, resolved.targetAllocation.map { WeightResult(it.ticker, it.weight.toPlainString()) })
        } catch (ex: InvalidTargetAllocationException) {
            error(ex.violation.name.lowercase(Locale.ROOT), ex.message ?: "Invalid target allocation.")
        } catch (ex: InsufficientHoldingsForRecommendationException) {
            error("insufficient_holdings", ex.message ?: "At least two holdings are needed.")
        } catch (ex: PortfolioAccountNotFoundException) {
            error("account_not_found", "Account not found.")
        } catch (ex: PortfolioAccountAccessDeniedException) {
            error("account_access_denied", "Access to the account was denied.")
        } catch (ex: PortfolioPriceUnavailableException) {
            error("price_unavailable", "Portfolio prices are unavailable.")
        } catch (ex: PortfolioBalanceUnavailableException) {
            error("balance_unavailable", "The account balance is unavailable.")
        }
    }

    private fun error(type: String, message: String) = Result("error", error = Error(type, message))
}
