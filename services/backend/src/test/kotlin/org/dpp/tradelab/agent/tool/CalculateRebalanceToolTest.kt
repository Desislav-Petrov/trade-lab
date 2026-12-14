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
import org.dpp.tradelab.agent.exception.InvalidTargetAllocationException
import org.dpp.tradelab.agent.exception.NothingToRebalanceException
import org.dpp.tradelab.agent.exception.RebalancePriceUnavailableException
import org.dpp.tradelab.agent.service.RebalancePlanningService
import org.dpp.tradelab.agent.service.RebalancePlanningService.PlanningOutcome
import org.dpp.tradelab.agent.service.RebalanceProposalService.AllocationMode
import org.dpp.tradelab.agent.service.RebalanceProposalService.CashTreatment
import org.dpp.tradelab.agent.service.RebalanceProposalService.RebalanceProposal
import org.dpp.tradelab.agent.service.RebalanceProposalService.RebalanceStatus
import org.dpp.tradelab.agent.service.RebalanceProposalService.TargetWeight
import org.dpp.tradelab.portfolio.exception.PortfolioAccountAccessDeniedException
import org.dpp.tradelab.portfolio.exception.PortfolioAccountNotFoundException
import org.dpp.tradelab.portfolio.exception.PortfolioBalanceUnavailableException
import org.dpp.tradelab.portfolio.exception.PortfolioPriceUnavailableException
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

class CalculateRebalanceToolTest : FunSpec({
    val planning = mock<RebalancePlanningService>()
    val tool = CalculateRebalanceTool(planning)
    val userId = UUID.randomUUID()
    val accountId = UUID.randomUUID()
    val conversationId = UUID.randomUUID()
    val weights = listOf(CalculateRebalanceTool.WeightInput("A", "1"))
    fun context(authenticatedUser: UUID = userId): ToolContext {
        val session = Session.Builder(conversationId.toString()).appName("trade-lab-agent")
            .userId(authenticatedUser.toString())
            .state(mapOf("userId" to userId.toString(), "accountId" to accountId.toString())).build()
        val invocation = InvocationContext.builder().invocationId("id").agent(mock()).session(session)
            .sessionService(InMemorySessionService()).runConfig(RunConfig.builder().build())
            .callbackContextData(emptyMap()).build()
        return ToolContext.builder(invocation).actions(EventActions.builder().build()).eventId("id").build()
    }
    val now = Instant.now()
    val proposal = RebalanceProposal(
        conversationId, userId, accountId, AllocationMode.USER_SPECIFIED, CashTreatment.INCLUDED,
        listOf(TargetWeight("A", BigDecimal.ONE)), BigDecimal("10.00"), emptyList(), emptyList(), emptyList(),
        emptyList(), BigDecimal("10.00"), BigDecimal.ZERO, "USD", RebalanceStatus.AWAITING_APPROVAL, now, now
    )
    fun call() = tool.calculateRebalance(context(), "USER_SPECIFIED", "INCLUDED", weights)

    beforeEach { org.mockito.Mockito.reset(planning) }

    test("calculateRebalance_proposed_returnsEstimatePlan") {
        doReturn(PlanningOutcome.Proposed(proposal)).whenever(planning).plan(any(), any(), any(), any(), any(), any(), any())
        val result = call()
        result.status shouldBe "proposed"
        result.plan?.figuresAreEstimates shouldBe true
        result.plan?.baseValue shouldBe "10.00"
        tool.asFunctionTool().declaration().get().name().orElseThrow() shouldBe "calculateRebalance"
    }

    test("calculateRebalance_platformRecommendedWithoutAllocation_isAccepted") {
        doReturn(PlanningOutcome.Proposed(proposal)).whenever(planning).plan(any(), any(), any(), any(), any(), any(), anyOrNull())
        tool.calculateRebalance(context(), "Platform Recommended", "INCLUDED", null).status shouldBe "proposed"
        tool.calculateRebalance(context(), "PLATFORM_RECOMMENDED", "EXCLUDED", emptyList()).status shouldBe "proposed"
    }

    test("calculateRebalance_insufficientHoldings_returnsStructuredError") {
        doThrow(org.dpp.tradelab.agent.exception.InsufficientHoldingsForRecommendationException())
            .whenever(planning).plan(any(), any(), any(), any(), any(), any(), anyOrNull())
        tool.calculateRebalance(context(), "PLATFORM_RECOMMENDED", "INCLUDED", null).error?.type shouldBe "insufficient_holdings"
    }

    test("calculateRebalance_alreadyOnTarget_hasNoPlan") {
        doReturn(PlanningOutcome.AlreadyOnTarget).whenever(planning).plan(any(), any(), any(), any(), any(), any(), any())
        call().status shouldBe "already_on_target"
        call().plan shouldBe null
    }

    test("asFunctionTool_structuredInput_isConverted") {
        doReturn(PlanningOutcome.AlreadyOnTarget).whenever(planning).plan(any(), any(), any(), any(), any(), any(), any())
        val result = tool.asFunctionTool().runAsync(mapOf(
            "allocationMode" to "USER_SPECIFIED",
            "cashTreatment" to "INCLUDED",
            "targetAllocation" to listOf(mapOf("ticker" to "A", "weight" to "1"))
        ), context()).blockingGet()
        result["status"] shouldBe "already_on_target"
    }

    test("calculateRebalance_invalidInputs_returnsError") {
        for (cash in listOf(null, "", "included")) {
            tool.calculateRebalance(context(), "USER_SPECIFIED", cash, weights).error?.type shouldBe "invalid_cash_treatment"
        }
        tool.calculateRebalance(context(), "invalid", "INCLUDED", weights).error?.type shouldBe "invalid_target_allocation"
        tool.calculateRebalance(context(), "USER_SPECIFIED", "INCLUDED",
            listOf(CalculateRebalanceTool.WeightInput("A", "invalid"))).error?.violation shouldBe "INCOMPLETE_ALLOCATION"
    }

    test("calculateRebalance_domainAndPortfolioFailures_returnsStructuredErrors") {
        val cases = listOf(
            InvalidTargetAllocationException(InvalidTargetAllocationException.Violation.DUPLICATE_TICKER, "duplicate") to "invalid_target_allocation",
            NothingToRebalanceException() to "nothing_to_rebalance",
            RebalancePriceUnavailableException(listOf("A")) to "price_unavailable",
            PortfolioPriceUnavailableException("internal") to "price_unavailable",
            PortfolioAccountNotFoundException("internal") to "account_not_found",
            PortfolioAccountAccessDeniedException("internal") to "account_access_denied",
            PortfolioBalanceUnavailableException("internal") to "balance_unavailable"
        )
        for ((exception, type) in cases) {
            doThrow(exception).whenever(planning).plan(any(), any(), any(), any(), any(), any(), any())
            val result = call()
            result.error?.type shouldBe type
            (result.error?.message == "internal") shouldBe false
        }
    }

    test("calculateRebalance_scopeMismatch_failsClosed") {
        shouldThrow<IllegalStateException> {
            tool.calculateRebalance(context(UUID.randomUUID()), "USER_SPECIFIED", "INCLUDED", weights)
        }
    }
})
