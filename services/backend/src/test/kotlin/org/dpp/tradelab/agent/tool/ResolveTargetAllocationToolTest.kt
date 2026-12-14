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
import org.dpp.tradelab.agent.exception.InsufficientHoldingsForRecommendationException
import org.dpp.tradelab.agent.exception.InvalidTargetAllocationException
import org.dpp.tradelab.agent.exception.InvalidTargetAllocationException.Violation
import org.dpp.tradelab.agent.service.RebalanceProposalService.AllocationMode
import org.dpp.tradelab.agent.service.RebalanceProposalService.TargetWeight
import org.dpp.tradelab.agent.service.TargetAllocationService
import org.dpp.tradelab.agent.service.TargetAllocationService.ResolvedAllocation
import org.dpp.tradelab.portfolio.exception.PortfolioAccountAccessDeniedException
import org.dpp.tradelab.portfolio.exception.PortfolioAccountNotFoundException
import org.dpp.tradelab.portfolio.exception.PortfolioBalanceUnavailableException
import org.dpp.tradelab.portfolio.exception.PortfolioPriceUnavailableException
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.math.BigDecimal
import java.util.UUID

class ResolveTargetAllocationToolTest : FunSpec({
    val allocations = mock<TargetAllocationService>()
    val tool = ResolveTargetAllocationTool(allocations)
    val userId = UUID.randomUUID()
    val accountId = UUID.randomUUID()
    fun context(authenticatedUser: UUID = userId): ToolContext {
        val session = Session.Builder(UUID.randomUUID().toString()).appName("trade-lab-agent")
            .userId(authenticatedUser.toString())
            .state(mapOf("userId" to userId.toString(), "accountId" to accountId.toString())).build()
        val invocation = InvocationContext.builder().invocationId("id").agent(mock()).session(session)
            .sessionService(InMemorySessionService()).runConfig(RunConfig.builder().build())
            .callbackContextData(emptyMap()).build()
        return ToolContext.builder(invocation).actions(EventActions.builder().build()).eventId("id").build()
    }

    beforeEach { org.mockito.Mockito.reset(allocations) }

    test("resolveTargetAllocation_bothModes_returnsPlainWeights") {
        whenever(allocations.resolveUserSpecified(any())).thenReturn(
            ResolvedAllocation(AllocationMode.USER_SPECIFIED, listOf(TargetWeight("A", BigDecimal("1.0000"))))
        )
        whenever(allocations.resolvePlatformRecommended(accountId, userId)).thenReturn(
            ResolvedAllocation(AllocationMode.PLATFORM_RECOMMENDED, listOf(TargetWeight("B", BigDecimal("1.0000"))))
        )
        tool.resolveTargetAllocation(context(), "USER_SPECIFIED", listOf(ResolveTargetAllocationTool.WeightInput("A", "100")))
            .targetAllocation.single().weight shouldBe "1.0000"
        tool.resolveTargetAllocation(context(), "PLATFORM_RECOMMENDED", null).allocationMode shouldBe "PLATFORM_RECOMMENDED"
        tool.asFunctionTool().declaration().get().name().orElseThrow() shouldBe "resolveTargetAllocation"
    }

    test("resolveTargetAllocation_domainErrors_mapsEachViolation") {
        for (violation in Violation.entries) {
            doThrow(InvalidTargetAllocationException(violation, "Invalid allocation."))
                .whenever(allocations).resolveUserSpecified(any())
            tool.resolveTargetAllocation(context(), "USER_SPECIFIED", null).error?.type shouldBe violation.name.lowercase()
        }
    }

    test("resolveTargetAllocation_portfolioErrors_areStructured") {
        val cases = listOf(
            InsufficientHoldingsForRecommendationException() to "insufficient_holdings",
            PortfolioAccountNotFoundException("internal") to "account_not_found",
            PortfolioAccountAccessDeniedException("internal") to "account_access_denied",
            PortfolioPriceUnavailableException("internal") to "price_unavailable",
            PortfolioBalanceUnavailableException("internal") to "balance_unavailable"
        )
        for ((exception, type) in cases) {
            doThrow(exception).whenever(allocations).resolvePlatformRecommended(accountId, userId)
            val result = tool.resolveTargetAllocation(context(), "PLATFORM_RECOMMENDED", null)
            result.error?.type shouldBe type
            (result.error?.message == "internal") shouldBe false
        }
    }

    test("resolveTargetAllocation_unknownMode_returnsError") {
        tool.resolveTargetAllocation(context(), "unknown", null).error?.type shouldBe "unsupported_allocation_mode"
    }

    test("asFunctionTool_structuredInput_isConverted") {
        whenever(allocations.resolveUserSpecified(any())).thenReturn(
            ResolvedAllocation(AllocationMode.USER_SPECIFIED, listOf(TargetWeight("A", BigDecimal.ONE)))
        )
        val result = tool.asFunctionTool().runAsync(mapOf(
            "allocationMode" to "USER_SPECIFIED",
            "weights" to listOf(mapOf("ticker" to "A", "percent" to "100"))
        ), context()).blockingGet()
        result["status"] shouldBe "ok"
        verify(allocations).resolveUserSpecified(listOf(TargetAllocationService.UserWeight("A", BigDecimal("100"))))
    }

    test("resolveTargetAllocation_unparseablePercent_passesIncompleteWeight") {
        doThrow(InvalidTargetAllocationException(Violation.INCOMPLETE_ALLOCATION, "Incomplete allocation."))
            .whenever(allocations).resolveUserSpecified(any())
        tool.resolveTargetAllocation(context(), "USER_SPECIFIED", listOf(ResolveTargetAllocationTool.WeightInput("A", "not a number")))
            .error?.type shouldBe "incomplete_allocation"
        verify(allocations).resolveUserSpecified(listOf(TargetAllocationService.UserWeight("A", null)))
    }

    test("resolveTargetAllocation_wrongScope_failsClosed") {
        shouldThrow<IllegalStateException> { tool.resolveTargetAllocation(context(UUID.randomUUID()), "USER_SPECIFIED", null) }
    }
})
