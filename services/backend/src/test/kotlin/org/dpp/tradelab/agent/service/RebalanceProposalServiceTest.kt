package org.dpp.tradelab.agent.service

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.dpp.tradelab.agent.service.RebalanceProposalService.AllocationDrift
import org.dpp.tradelab.agent.service.RebalanceProposalService.AllocationMode
import org.dpp.tradelab.agent.service.RebalanceProposalService.CashTreatment
import org.dpp.tradelab.agent.service.RebalanceProposalService.CurrentAllocation
import org.dpp.tradelab.agent.service.RebalanceProposalService.ExpectedAllocation
import org.dpp.tradelab.agent.service.RebalanceProposalService.RebalanceProposal
import org.dpp.tradelab.agent.service.RebalanceProposalService.RebalanceStatus
import org.dpp.tradelab.agent.service.RebalanceProposalService.TargetWeight
import org.dpp.tradelab.agent.service.RebalanceProposalService.Trade
import org.dpp.tradelab.agent.service.RebalanceProposalService.TradeSide
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

class RebalanceProposalServiceTest : FunSpec({
    val service = RebalanceProposalService()
    val state = mutableMapOf<String, Any>()
    val conversationId = UUID.randomUUID()
    val userId = UUID.randomUUID()
    val accountId = UUID.randomUUID()
    val now = Instant.parse("2026-01-01T00:00:00Z")
    val proposal = RebalanceProposal(
        conversationId, userId, accountId, AllocationMode.USER_SPECIFIED, CashTreatment.EXCLUDED,
        listOf(TargetWeight("AAPL", BigDecimal("0.5000000000"))), BigDecimal("10.0000"),
        listOf(CurrentAllocation("AAPL", BigDecimal("1.2345"), BigDecimal("8.0000"), BigDecimal("9.8760"), BigDecimal("0.9876"))),
        listOf(AllocationDrift("AAPL", BigDecimal("0.9876"), BigDecimal("0.5"), BigDecimal("0.4876"))),
        listOf(
            Trade("MSFT", TradeSide.BUY, BigDecimal("0.1234"), BigDecimal("1.00"), BigDecimal("0.123400")),
            Trade("AAPL", TradeSide.SELL, BigDecimal("0.1000"), BigDecimal("8.00"), BigDecimal("0.800000"))
        ),
        listOf(ExpectedAllocation("AAPL", BigDecimal("0.9"))), BigDecimal("1.0000"),
        BigDecimal("1.676600"), "USD", RebalanceStatus.SUPERSEDED, now, now
    )

    beforeEach { state.clear() }

    test("create_plan_roundTripsAndOrdersSellsFirst") {
        val created = service.create(state, proposal)
        created.status shouldBe RebalanceStatus.AWAITING_APPROVAL
        created.trades.map { it.side } shouldBe listOf(TradeSide.SELL, TradeSide.BUY)
        service.getProposal(state) shouldBe created
        service.getPending(state, conversationId, userId, accountId) shouldBe created
        val stored = state[RebalanceProposalService.PROPOSAL_STATE_KEY] as Map<*, *>
        stored["baseValue"] shouldBe "10.0000"
        (stored["targetAllocation"] as List<*>).first() shouldBe mapOf("ticker" to "AAPL", "weight" to "0.5000000000")
    }

    test("create_existingPending_supersedesPreviousProposal") {
        service.create(state, proposal)
        service.create(state, proposal.copy(currency = "EUR"))
        val superseded = state[RebalanceProposalService.SUPERSEDED_PROPOSAL_STATE_KEY] as Map<*, *>
        superseded["status"] shouldBe "SUPERSEDED"
        superseded["currency"] shouldBe "USD"
        service.getProposal(state)?.currency shouldBe "EUR"
    }

    test("approve_pendingProposal_isIdempotent") {
        service.create(state, proposal)
        val approved = service.approve(state)
        approved.status shouldBe RebalanceStatus.APPROVED
        service.approve(state) shouldBe approved
        service.getPending(state, conversationId, userId, accountId) shouldBe null
        shouldThrow<IllegalStateException> { service.decline(state) }
    }

    test("decline_pendingProposal_isIdempotent") {
        service.create(state, proposal)
        val declined = service.decline(state)
        declined.status shouldBe RebalanceStatus.DECLINED
        service.decline(state) shouldBe declined
        shouldThrow<IllegalStateException> { service.approve(state) }
    }

    test("getPending_mismatchedScope_failsClosed") {
        service.create(state, proposal)
        shouldThrow<IllegalStateException> { service.getPending(state, UUID.randomUUID(), userId, accountId) }
        shouldThrow<IllegalStateException> { service.getPending(state, conversationId, UUID.randomUUID(), accountId) }
        shouldThrow<IllegalStateException> { service.getPending(state, conversationId, userId, UUID.randomUUID()) }
    }

    test("supersedePending_pendingAndCompleted_onlyChangesPending") {
        service.supersedePending(state)
        state.isEmpty() shouldBe true
        service.create(state, proposal)
        service.supersedePending(state)
        service.getProposal(state)?.status shouldBe RebalanceStatus.SUPERSEDED
        service.create(state, proposal)
        val approved = service.approve(state)
        service.supersedePending(state)
        service.getProposal(state) shouldBe approved
    }
})
