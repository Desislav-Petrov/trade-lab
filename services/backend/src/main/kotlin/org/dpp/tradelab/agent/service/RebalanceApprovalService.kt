package org.dpp.tradelab.agent.service

import org.dpp.tradelab.agent.service.TradeProposalService.TradeProposal
import org.dpp.tradelab.agent.service.TradeProposalService.TradeProposalSource
import org.springframework.stereotype.Service
import java.util.UUID

@Service
class RebalanceApprovalService(
    private val rebalanceProposals: RebalanceProposalService,
    private val tradeProposals: TradeProposalService
) {
    sealed interface ApprovalOutcome {
        data object NoPendingRebalance : ApprovalOutcome
        data object Declined : ApprovalOutcome
        data class TradeProposed(val tradeProposal: TradeProposal) : ApprovalOutcome
    }

    fun respond(
        state: MutableMap<String, Any>,
        conversationId: UUID,
        userId: UUID,
        accountId: UUID,
        approved: Boolean
    ): ApprovalOutcome {
        val proposal = rebalanceProposals.getPending(state, conversationId, userId, accountId)
            ?: return ApprovalOutcome.NoPendingRebalance
        if (!approved) {
            rebalanceProposals.decline(state)
            return ApprovalOutcome.Declined
        }
        val trades = proposal.trades.map { TradeOrderInput(it.ticker, it.side.name, it.quantity.toPlainString()) }
        val tradeProposal = tradeProposals.propose(
            state,
            proposal.conversationId,
            proposal.userId,
            proposal.accountId,
            trades,
            TradeProposalSource.PORTFOLIO_REBALANCE
        )
        rebalanceProposals.approve(state)
        return ApprovalOutcome.TradeProposed(tradeProposal)
    }
}
