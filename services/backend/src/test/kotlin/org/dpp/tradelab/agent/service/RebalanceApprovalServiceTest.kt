package org.dpp.tradelab.agent.service

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.dpp.tradelab.agent.service.RebalanceApprovalService.ApprovalOutcome
import org.dpp.tradelab.agent.service.RebalanceProposalService.AllocationMode
import org.dpp.tradelab.agent.service.RebalanceProposalService.CashTreatment
import org.dpp.tradelab.agent.service.RebalanceProposalService.RebalanceProposal
import org.dpp.tradelab.agent.service.RebalanceProposalService.RebalanceStatus
import org.dpp.tradelab.agent.service.RebalanceProposalService.TargetWeight
import org.dpp.tradelab.agent.service.RebalanceProposalService.Trade
import org.dpp.tradelab.agent.service.RebalanceProposalService.TradeSide
import org.dpp.tradelab.agent.service.TradeProposalService.ProposalStatus
import org.dpp.tradelab.agent.service.TradeProposalService.TradeProposalSource
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

class RebalanceApprovalServiceTest : FunSpec({
    val plans = RebalanceProposalService()
    val trades = TradeProposalService()
    val service = RebalanceApprovalService(plans, trades)
    val state = mutableMapOf<String, Any>()
    val conversationId = UUID.randomUUID()
    val userId = UUID.randomUUID()
    val accountId = UUID.randomUUID()
    val now = Instant.now()
    val plan = RebalanceProposal(
        conversationId, userId, accountId, AllocationMode.USER_SPECIFIED, CashTreatment.EXCLUDED,
        listOf(TargetWeight("B", BigDecimal.ONE)), BigDecimal.TEN, emptyList(), emptyList(),
        listOf(
            Trade("A", TradeSide.SELL, BigDecimal("1.2345"), BigDecimal.TEN, BigDecimal("12.3450")),
            Trade("B", TradeSide.BUY, BigDecimal("2.0000"), BigDecimal.ONE, BigDecimal("2.0000"))
        ),
        emptyList(), BigDecimal.ZERO, BigDecimal.ZERO, "USD", RebalanceStatus.AWAITING_APPROVAL, now, now
    )
    beforeEach { state.clear() }

    test("respond_noPending_changesNothing") {
        service.respond(state, conversationId, userId, accountId, true) shouldBe ApprovalOutcome.NoPendingRebalance
        state.isEmpty() shouldBe true
    }

    test("respond_decline_marksDeclinedWithoutTradeProposal") {
        plans.create(state, plan)
        service.respond(state, conversationId, userId, accountId, false) shouldBe ApprovalOutcome.Declined
        plans.getProposal(state)?.status shouldBe RebalanceStatus.DECLINED
        trades.getProposal(state) shouldBe null
    }

    test("respond_approve_buildsOneOrderedTradeProposal") {
        val old = trades.propose(state, conversationId, userId, accountId, listOf(TradeOrderInput("X", "BUY", "1")))
        plans.create(state, plan)
        val result = service.respond(state, conversationId, userId, accountId, true) as ApprovalOutcome.TradeProposed
        result.tradeProposal.source shouldBe TradeProposalSource.PORTFOLIO_REBALANCE
        result.tradeProposal.status shouldBe ProposalStatus.AWAITING_CONFIRMATION
        result.tradeProposal.conversationId shouldBe conversationId
        result.tradeProposal.userId shouldBe userId
        result.tradeProposal.accountId shouldBe accountId
        result.tradeProposal.orders.map { it.ticker to it.side } shouldBe listOf("A" to "SELL", "B" to "BUY")
        result.tradeProposal.orders.map { it.quantity.toPlainString() } shouldBe listOf("1.2345", "2.0000")
        result.tradeProposal.orders.map { it.idempotencyKey }.distinct() shouldHaveSize 2
        trades.getSupersededProposal(state)?.proposalId shouldBe old.proposalId
        plans.getProposal(state)?.status shouldBe RebalanceStatus.APPROVED
        service.respond(state, conversationId, userId, accountId, true) shouldBe ApprovalOutcome.NoPendingRebalance
        trades.getProposal(state) shouldBe result.tradeProposal
    }

    test("respond_tradeProposalFails_planRemainsPending") {
        plans.create(state, plan.copy(trades = emptyList()))
        shouldThrow<IllegalArgumentException> { service.respond(state, conversationId, userId, accountId, true) }
        plans.getPending(state, conversationId, userId, accountId)?.status shouldBe RebalanceStatus.AWAITING_APPROVAL
        trades.getProposal(state) shouldBe null
    }

    test("respond_wrongScope_failsClosed") {
        plans.create(state, plan)
        shouldThrow<IllegalStateException> { service.respond(state, conversationId, UUID.randomUUID(), accountId, true) }
        plans.getProposal(state)?.status shouldBe RebalanceStatus.AWAITING_APPROVAL
        trades.getProposal(state) shouldBe null
    }
})
