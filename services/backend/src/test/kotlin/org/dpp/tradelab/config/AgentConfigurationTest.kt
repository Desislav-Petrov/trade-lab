package org.dpp.tradelab.config

import com.google.adk.agents.RunConfig
import com.google.adk.runner.Runner
import com.google.adk.sessions.BaseSessionService
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.dpp.tradelab.agent.repository.AgentEventRepository
import org.dpp.tradelab.agent.repository.AgentSessionRepository
import org.dpp.tradelab.agent.repository.AgentUserStateRepository
import org.dpp.tradelab.agent.service.AdkJsonSerializer
import org.dpp.tradelab.agent.service.PersistentSessionService
import org.dpp.tradelab.agent.service.TradeProposalService
import org.dpp.tradelab.agent.service.TargetAllocationService
import org.dpp.tradelab.agent.service.RebalancePlanningService
import org.dpp.tradelab.agent.service.RebalanceApprovalService
import org.dpp.tradelab.agent.tool.CalculateRebalanceTool
import org.dpp.tradelab.agent.tool.ExecuteTradesTool
import org.dpp.tradelab.agent.tool.PortfolioHoldingsTool
import org.dpp.tradelab.agent.tool.ProposeTradesTool
import org.dpp.tradelab.agent.tool.RebalanceApprovalTool
import org.dpp.tradelab.agent.tool.ResolveTargetAllocationTool
import org.dpp.tradelab.stocktrading.api.StockTradingApi
import org.dpp.tradelab.portfolio.api.PortfolioApi
import org.mockito.kotlin.mock

class AgentConfigurationTest : FunSpec({
    val configuration = AgentConfiguration(
        modelName = "gemini-test-model",
        apiKey = "test-api-key"
    )
    val portfolioHoldingsTool = PortfolioHoldingsTool(mock<PortfolioApi>())
    val tradeProposalService = TradeProposalService()
    val proposeTradesTool = ProposeTradesTool(tradeProposalService, org.dpp.tradelab.agent.service.RebalanceProposalService())
    val executeTradesTool = ExecuteTradesTool(tradeProposalService, mock<StockTradingApi>())
    val resolveTool = ResolveTargetAllocationTool(mock<TargetAllocationService>())
    val calculateTool = CalculateRebalanceTool(mock<RebalancePlanningService>())
    val approvalTool = RebalanceApprovalTool(mock<RebalanceApprovalService>())
    val persistentSessionService = PersistentSessionService(
        mock<AgentSessionRepository>(),
        mock<AgentEventRepository>(),
        mock<AgentUserStateRepository>(),
        AdkJsonSerializer(),
        mock()
    )

    test("agentRunConfig_streamingModeSse_returnsSseConfig") {
        val runConfig = configuration.agentRunConfig()

        runConfig.streamingMode() shouldBe RunConfig.StreamingMode.SSE
    }

    test("agentRunner_usesPersistentSessionService") {
        val model = configuration.agentModel()
        val portfolioAnalyst = configuration.portfolioAnalystAgent(model, portfolioHoldingsTool)
        val tradeExecutor = configuration.tradeExecutorAgent(model, proposeTradesTool, executeTradesTool, approvalTool)
        val rebalancer = configuration.portfolioRebalancerAgent(model, calculateTool)
        val runner = configuration.agentRunner(
            configuration.mainAgent(model, portfolioAnalyst, tradeExecutor, rebalancer, resolveTool),
            persistentSessionService
        )

        runner.shouldBeInstanceOf<Runner>()
        runner.sessionService() shouldBe persistentSessionService
        runner.sessionService().shouldBeInstanceOf<BaseSessionService>()
    }

    test("portfolioAnalystAgent_registersHoldingsTool_andHasPortfolioInstruction") {
        val agent = configuration.portfolioAnalystAgent(configuration.agentModel(), portfolioHoldingsTool)

        agent.tools().blockingGet() shouldHaveSize 1
        agent.instruction().toString() shouldContain "Call the portfolio holdings tool"
        agent.instruction().toString() shouldContain "surface that error message"
    }

    test("tradeExecutorAgent_registersProposalAndExecutionTools_andRequiresConfirmation") {
        val model = configuration.agentModel()
        val tradeExecutor = configuration.tradeExecutorAgent(model, proposeTradesTool, executeTradesTool, approvalTool)

        tradeExecutor.name() shouldBe "trade-executor"
        tradeExecutor.tools().blockingGet().map { it.name() } shouldBe listOf(
            "proposeTrades", "executeTrades", "respondToRebalanceProposal"
        )
        tradeExecutor.instruction().toString() shouldContain "Plan approval is not trade confirmation"
        tradeExecutor.instruction().toString() shouldContain "no_pending_rebalance"
        tradeExecutor.instruction().toString() shouldContain "wait for one explicit confirmation"
        tradeExecutor.instruction().toString() shouldContain "continue/report failures individually"
        tradeExecutor.instruction().toString() shouldContain "[[choices: Confirm | Decline]]"
    }

    test("portfolioRebalancerAgent_registersOnlyCalculationTool_andRoutesApproval") {
        val rebalancer = configuration.portfolioRebalancerAgent(configuration.agentModel(), calculateTool)
        rebalancer.name() shouldBe "portfolio-rebalancer"
        rebalancer.tools().blockingGet().map { it.name() } shouldBe listOf("calculateRebalance")
        rebalancer.instruction().toString() shouldContain "transfer to trade-executor"
        rebalancer.instruction().toString() shouldContain "estimates at current prices"
        rebalancer.instruction().toString() shouldContain "Should cash be excluded"
        rebalancer.instruction().toString() shouldContain "Map Yes to EXCLUDED"
        rebalancer.instruction().toString() shouldContain "No to INCLUDED"
        rebalancer.instruction().toString() shouldContain "[[choices: Yes | No]]"
        rebalancer.instruction().toString() shouldContain "[[choices: Approve | Decline]]"
        rebalancer.instruction().toString() shouldContain "Never tell the user that"
        rebalancer.instruction().toString() shouldContain "Platform Recommended (equal weight across your"
    }

    test("mainAgent_registersSubAgents_andDelegatesTradesAndPortfolioAnalysis") {
        val model = configuration.agentModel()
        val portfolioAnalystAgent = configuration.portfolioAnalystAgent(model, portfolioHoldingsTool)
        val tradeExecutor = configuration.tradeExecutorAgent(model, proposeTradesTool, executeTradesTool, approvalTool)
        val rebalancer = configuration.portfolioRebalancerAgent(model, calculateTool)
        val mainAgent = configuration.mainAgent(model, portfolioAnalystAgent, tradeExecutor, rebalancer, resolveTool)

        mainAgent.subAgents() shouldHaveSize 3
        mainAgent.subAgents().map { it.name() } shouldBe listOf("portfolio-analyst", "trade-executor", "portfolio-rebalancer")
        mainAgent.tools().blockingGet().map { it.name() } shouldBe listOf("resolveTargetAllocation")
        mainAgent.instruction().toString() shouldContain "asks about cash treatment"
        mainAgent.instruction().toString() shouldNotContain "Should cash be excluded from the reallocation?"
        mainAgent.instruction().toString() shouldContain "[[choices: Platform Recommended | User Specified]]"
        mainAgent.instruction().toString() shouldContain "do not ask for any weights"
        mainAgent.instruction().toString() shouldContain "Never perform portfolio analysis yourself"
        mainAgent.instruction().toString() shouldContain "Delegate every portfolio"
        mainAgent.instruction().toString() shouldContain "Delegate every request to buy or sell stocks"
        mainAgent.instruction().toString() shouldContain "{user:user_profile?}"
        mainAgent.instruction().toString() shouldContain "address the user neutrally"
    }
})
