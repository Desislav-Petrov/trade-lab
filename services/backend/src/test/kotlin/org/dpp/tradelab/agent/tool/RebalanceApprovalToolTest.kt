package org.dpp.tradelab.agent.tool

import com.google.adk.agents.InvocationContext
import com.google.adk.agents.RunConfig
import com.google.adk.events.EventActions
import com.google.adk.sessions.InMemorySessionService
import com.google.adk.sessions.Session
import com.google.adk.tools.ToolContext
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.dpp.tradelab.agent.service.RebalanceApprovalService
import org.dpp.tradelab.agent.service.RebalanceApprovalService.ApprovalOutcome
import org.dpp.tradelab.agent.service.TradeOrderInput
import org.dpp.tradelab.agent.service.TradeProposalService
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.UUID

class RebalanceApprovalToolTest : FunSpec({
    val approvals = mock<RebalanceApprovalService>()
    val tool = RebalanceApprovalTool(approvals)
    val userId = UUID.randomUUID()
    val accountId = UUID.randomUUID()
    val conversationId = UUID.randomUUID()
    fun context(authenticatedUser: UUID = userId): ToolContext {
        val session = Session.Builder(conversationId.toString()).appName("trade-lab-agent")
            .userId(authenticatedUser.toString())
            .state(mapOf("userId" to userId.toString(), "accountId" to accountId.toString())).build()
        val invocation = InvocationContext.builder().invocationId("id").agent(mock()).session(session)
            .sessionService(InMemorySessionService()).runConfig(RunConfig.builder().build())
            .callbackContextData(emptyMap()).build()
        return ToolContext.builder(invocation).actions(EventActions.builder().build()).eventId("id").build()
    }
    beforeEach { org.mockito.Mockito.reset(approvals) }

    test("respondToRebalanceProposal_noPending_returnsEmptyOrders") {
        doReturn(ApprovalOutcome.NoPendingRebalance).whenever(approvals).respond(any(), any(), any(), any(), any())
        val result = tool.respondToRebalanceProposal(context(), true)
        result.status shouldBe "no_pending_rebalance"
        result.orders shouldBe emptyList()
    }

    test("respondToRebalanceProposal_declined_returnsEmptyOrders") {
        doReturn(ApprovalOutcome.Declined).whenever(approvals).respond(any(), any(), any(), any(), any())
        val result = tool.respondToRebalanceProposal(context(), false)
        result.status shouldBe "declined"
        result.orders shouldBe emptyList()
    }

    test("respondToRebalanceProposal_approved_returnsOrderedProposal") {
        val proposal = TradeProposalService().propose(mutableMapOf(), conversationId, userId, accountId,
            listOf(TradeOrderInput("A", "SELL", "1.2000"), TradeOrderInput("B", "BUY", "2.3000")))
        doReturn(ApprovalOutcome.TradeProposed(proposal)).whenever(approvals).respond(any(), any(), any(), any(), any())
        val result = tool.respondToRebalanceProposal(context(), true)
        result.status shouldBe "trade_proposed"
        result.tradeProposalId shouldBe proposal.proposalId
        result.targetAccountId shouldBe accountId
        result.orders shouldBe listOf(
            RebalanceApprovalTool.Order("A", "SELL", "1.2000"),
            RebalanceApprovalTool.Order("B", "BUY", "2.3000")
        )
        tool.asFunctionTool().declaration().get().name().orElseThrow() shouldBe "respondToRebalanceProposal"
    }

    test("respondToRebalanceProposal_scopeMismatch_failsClosed") {
        shouldThrow<IllegalStateException> { tool.respondToRebalanceProposal(context(UUID.randomUUID()), true) }
    }
})
