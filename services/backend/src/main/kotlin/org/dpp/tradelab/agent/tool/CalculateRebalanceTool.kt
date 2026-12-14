package org.dpp.tradelab.agent.tool

import com.google.adk.tools.FunctionTool
import com.google.adk.tools.ToolContext
import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import org.dpp.tradelab.agent.exception.InsufficientHoldingsForRecommendationException
import org.dpp.tradelab.agent.exception.InvalidTargetAllocationException
import org.dpp.tradelab.agent.exception.NothingToRebalanceException
import org.dpp.tradelab.agent.exception.RebalancePriceUnavailableException
import org.dpp.tradelab.agent.service.RebalancePlanningService
import org.dpp.tradelab.agent.service.RebalancePlanningService.PlanningOutcome
import org.dpp.tradelab.agent.service.RebalanceProposalService
import org.dpp.tradelab.agent.service.RebalanceProposalService.AllocationMode
import org.dpp.tradelab.agent.service.RebalanceProposalService.CashTreatment
import org.dpp.tradelab.agent.service.RebalanceProposalService.TargetWeight
import org.dpp.tradelab.portfolio.exception.PortfolioAccountAccessDeniedException
import org.dpp.tradelab.portfolio.exception.PortfolioAccountNotFoundException
import org.dpp.tradelab.portfolio.exception.PortfolioBalanceUnavailableException
import org.dpp.tradelab.portfolio.exception.PortfolioPriceUnavailableException
import org.springframework.stereotype.Component

@Component
class CalculateRebalanceTool(private val planning: RebalancePlanningService) {
    data class WeightInput @JsonCreator constructor(
        @JsonProperty("ticker") val ticker: String,
        @JsonProperty("weight") val weight: String
    )
    data class Error(val type: String, val message: String, val violation: String? = null)
    data class Plan(
        val allocationMode: AllocationMode,
        val cashTreatment: CashTreatment,
        val targetAllocation: List<TargetWeight>,
        val currency: String,
        val baseValue: String,
        val currentAllocation: List<RebalanceProposalService.CurrentAllocation>,
        val allocationDrift: List<RebalanceProposalService.AllocationDrift>,
        val trades: List<RebalanceProposalService.Trade>,
        val expectedAllocation: List<RebalanceProposalService.ExpectedAllocation>,
        val cashBalanceBefore: String,
        val cashBalanceAfter: String,
        val figuresAreEstimates: Boolean = true
    )
    data class Result(val status: String, val plan: Plan? = null, val error: Error? = null)

    fun asFunctionTool(): FunctionTool = FunctionTool.create(this, "calculateRebalance")

    fun calculateRebalance(
        toolContext: ToolContext,
        allocationMode: String,
        cashTreatment: String?,
        targetAllocation: List<WeightInput>?
    ): Result {
        val scope = TradeToolScope.from(toolContext)
        val cash = CashTreatment.entries.find { it.name == cashTreatment }
            ?: return error("invalid_cash_treatment", "Choose whether cash is included or excluded.")
        val mode = AllocationMode.entries.find { it.name == allocationMode.trim().uppercase().replace(' ', '_') }
            ?: return error("invalid_target_allocation", "Choose a valid allocation mode.")
        val allocation = targetAllocation?.map {
            TargetWeight(it.ticker, it.weight.toBigDecimalOrNull()
                ?: return error("invalid_target_allocation", "Provide a valid weight for each ticker.", "INCOMPLETE_ALLOCATION"))
        }
        return try {
            when (val outcome = planning.plan(
                toolContext.state(), scope.conversationId, scope.userId, scope.accountId, mode, cash, allocation
            )) {
                PlanningOutcome.AlreadyOnTarget -> Result("already_on_target")
                is PlanningOutcome.Proposed -> {
                    val p = outcome.proposal
                    Result("proposed", Plan(p.allocationMode, p.cashTreatment, p.targetAllocation, p.currency,
                        p.baseValue.toPlainString(), p.currentAllocation, p.allocationDrift, p.trades,
                        p.expectedAllocation, p.cashBalanceBefore.toPlainString(), p.cashBalanceAfter.toPlainString()))
                }
            }
        } catch (ex: InvalidTargetAllocationException) {
            error("invalid_target_allocation", ex.message ?: "Invalid target allocation.", ex.violation.name)
        } catch (ex: InsufficientHoldingsForRecommendationException) {
            error("insufficient_holdings", ex.message ?: "At least two holdings are needed.")
        } catch (ex: NothingToRebalanceException) {
            error("nothing_to_rebalance", "There is nothing to rebalance.")
        } catch (ex: RebalancePriceUnavailableException) {
            error("price_unavailable", ex.message ?: "Prices are unavailable.")
        } catch (ex: PortfolioPriceUnavailableException) {
            error("price_unavailable", "Portfolio prices are unavailable.")
        } catch (ex: PortfolioAccountNotFoundException) {
            error("account_not_found", "Account not found.")
        } catch (ex: PortfolioAccountAccessDeniedException) {
            error("account_access_denied", "Access to the account was denied.")
        } catch (ex: PortfolioBalanceUnavailableException) {
            error("balance_unavailable", "The account balance is unavailable.")
        }
    }

    private fun error(type: String, message: String, violation: String? = null) =
        Result("error", error = Error(type, message, violation))
}
