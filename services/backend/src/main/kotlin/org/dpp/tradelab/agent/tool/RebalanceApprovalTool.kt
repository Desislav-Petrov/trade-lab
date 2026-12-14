package org.dpp.tradelab.agent.tool

import com.google.adk.tools.FunctionTool
import com.google.adk.tools.ToolContext
import org.dpp.tradelab.agent.service.RebalanceApprovalService
import org.dpp.tradelab.agent.service.RebalanceApprovalService.ApprovalOutcome
import org.springframework.stereotype.Component
import java.util.UUID

@Component
class RebalanceApprovalTool(private val approvals: RebalanceApprovalService) {
    data class Order(val ticker: String, val side: String, val quantity: String)
    data class Result(
        val status: String,
        val tradeProposalId: UUID? = null,
        val targetAccountId: UUID? = null,
        val orders: List<Order> = emptyList()
    )

    fun asFunctionTool(): FunctionTool = FunctionTool.create(this, "respondToRebalanceProposal")

    fun respondToRebalanceProposal(toolContext: ToolContext, approved: Boolean): Result {
        val scope = TradeToolScope.from(toolContext)
        return when (val outcome = approvals.respond(
            toolContext.state(), scope.conversationId, scope.userId, scope.accountId, approved
        )) {
            ApprovalOutcome.NoPendingRebalance -> Result("no_pending_rebalance")
            ApprovalOutcome.Declined -> Result("declined")
            is ApprovalOutcome.TradeProposed -> {
                val proposal = outcome.tradeProposal
                Result("trade_proposed", proposal.proposalId, proposal.accountId,
                    proposal.orders.map { Order(it.ticker, it.side, it.quantity.toPlainString()) })
            }
        }
    }
}
