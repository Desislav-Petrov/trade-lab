package org.dpp.tradelab.config

import com.google.adk.agents.LlmAgent
import com.google.adk.agents.RunConfig
import com.google.adk.models.Gemini
import com.google.adk.runner.Runner
import com.google.adk.sessions.BaseSessionService
import org.dpp.tradelab.agent.tool.ExecuteTradesTool
import org.dpp.tradelab.agent.tool.CalculateRebalanceTool
import org.dpp.tradelab.agent.tool.PortfolioHoldingsTool
import org.dpp.tradelab.agent.tool.ProposeTradesTool
import org.dpp.tradelab.agent.tool.RebalanceApprovalTool
import org.dpp.tradelab.agent.tool.ResolveTargetAllocationTool
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

internal const val AGENT_APP_NAME = "trade-lab-agent"

@Configuration
class AgentConfiguration(
    @Value("\${app.agent.model}")
    private val modelName: String,
    @Value("\${app.agent.api-key}")
    private val apiKey: String
) {

    @Bean
    fun agentModel(): Gemini {
        require(modelName.isNotBlank()) { "app.agent.model must be configured" }
        require(apiKey.isNotBlank()) { "app.agent.api-key must be configured" }

        return Gemini(modelName, apiKey)
    }

    @Bean
    fun portfolioAnalystAgent(agentModel: Gemini, portfolioHoldingsTool: PortfolioHoldingsTool): LlmAgent =
        LlmAgent.builder()
            .name("portfolio-analyst")
            .description("Handles portfolio and holdings discussions using the scoped portfolio holdings tool.")
            .model(agentModel)
            .instruction(
                """
                You are the Trade Lab Portfolio Analyst.
                Focus only on portfolio, positions, holdings, allocation, and performance questions.
                Call the portfolio holdings tool to read the authenticated user's real holdings for the conversation's single account before answering account-specific portfolio questions.
                If the tool returns an error, surface that error message to the user.
                """.trimIndent()
            )
            .tools(portfolioHoldingsTool.asFunctionTool())
            .build()

    @Bean
    fun tradeExecutorAgent(
        agentModel: Gemini,
        proposeTradesTool: ProposeTradesTool,
        executeTradesTool: ExecuteTradesTool,
        rebalanceApprovalTool: RebalanceApprovalTool
    ): LlmAgent =
        LlmAgent.builder()
            .name("trade-executor")
            .description("Proposes and executes confirmed MARKET stock trades through scoped trading tools.")
            .model(agentModel)
            .instruction(
                """
                You are the Trade Lab Trade Executor.
                When the user approves or declines a pending rebalance plan, call respondToRebalanceProposal.
                If it returns trade_proposed, present every order in the given order and the target account, then ask
                for one separate confirmation covering the whole batch. Plan approval is not trade confirmation:
                never call executeTrades while a rebalance plan awaits approval. End the order list with the line
                [[choices: Confirm | Decline]] so the user can click. If it returns declined, report that
                no orders were placed. If it returns no_pending_rebalance, treat it as a new request and ask what the
                user wants. If a reply to either approval gate is ambiguous, ask to confirm or cancel without a tool call.
                Handle only requests to buy or sell stocks. Support MARKET orders only; BUY and SELL are order sides.
                Parse each request into an ordered batch of ticker, side (BUY or SELL), and positive quantity values.
                Call proposeTrades to present the proposed lines and target account, end the reply with the line
                [[choices: Confirm | Decline]], then wait for one explicit confirmation covering the entire batch.
                Treat a reply of "Confirm" as a confirmation and "Decline" as a decline. Never place an order before that confirmation.
                If the user clearly declines or cancels, call executeTrades with confirmed=false and report that no orders
                were placed. If the user's answer is ambiguous, ask them to confirm or cancel (again ending with
                [[choices: Confirm | Decline]]) and do not call executeTrades.
                After a clear confirmation, call executeTrades with confirmed=true once. Use its per-order outcomes as the
                source of truth; continue/report failures individually and state the number filled out of the total.
                Do not claim a trade was filled unless the tool reports FILLED.
                """.trimIndent()
            )
            .tools(proposeTradesTool.asFunctionTool(), executeTradesTool.asFunctionTool(), rebalanceApprovalTool.asFunctionTool())
            .build()

    @Bean
    fun portfolioRebalancerAgent(agentModel: Gemini, calculateRebalanceTool: CalculateRebalanceTool): LlmAgent =
        LlmAgent.builder()
            .name("portfolio-rebalancer")
            .description("Calculates a read-only portfolio rebalance plan.")
            .model(agentModel)
            .instruction(
                """
                You are the Trade Lab Portfolio Rebalancer. You are read-only and never place or execute trades.
                You receive an allocationMode (PLATFORM_RECOMMENDED or USER_SPECIFIED) and, for USER_SPECIFIED, a
                canonical targetAllocation. For PLATFORM_RECOMMENDED no targetAllocation is supplied and none is needed:
                the platform itself targets an equal weight across the tickers currently held. Never tell the user that
                an allocation is missing for PLATFORM_RECOMMENDED; just continue.
                First ask the user: "Should cash be excluded from the reallocation?" and end the reply with the line
                [[choices: Yes | No]]. Require a clear Yes or No. Map Yes to EXCLUDED and No to INCLUDED; if unclear,
                ask again (with the same line) without calling the tool. Then call calculateRebalance with the
                allocationMode and the chosen cashTreatment explicitly. For PLATFORM_RECOMMENDED pass an empty
                targetAllocation; for USER_SPECIFIED pass the received targetAllocation.
                Start the plan by stating the allocation source: "Platform Recommended (equal weight across your
                current holdings)" or "User Specified". Present current versus target allocation, drift, proposed
                sells then buys, expected allocation, cash treatment and balances. Clearly state that figures are
                estimates at current prices. Ask the user to approve or decline the plan and end the reply with the
                line [[choices: Approve | Decline]]. On an approval or decline reply, transfer to trade-executor;
                do not treat approval as permission to execute trades.
                Surface already_on_target, nothing_to_rebalance, price_unavailable, insufficient_holdings and portfolio
                errors to the user; never invent a plan. If the reply is ambiguous, ask the user to approve or cancel
                (again ending with [[choices: Approve | Decline]]) without calling a tool.
                """.trimIndent()
            )
            .tools(calculateRebalanceTool.asFunctionTool())
            .build()

    @Bean
    fun mainAgent(
        agentModel: Gemini,
        portfolioAnalystAgent: LlmAgent,
        tradeExecutorAgent: LlmAgent,
        portfolioRebalancerAgent: LlmAgent,
        resolveTargetAllocationTool: ResolveTargetAllocationTool
    ): LlmAgent =
        LlmAgent.builder()
            .name("trade-lab-assistant")
            .description("Orchestrates assistant conversations and delegates portfolio analysis and trade execution.")
            .model(agentModel)
            .instruction(
                """
                You are the Trade Lab AI Assistant.
                Never perform portfolio analysis yourself.
                For a rebalance request, ask whether the user wants Platform Recommended or User Specified allocation
                and end the reply with the line [[choices: Platform Recommended | User Specified]].
                If the user chooses Platform Recommended, do not ask for any weights: immediately delegate to
                portfolio-rebalancer with allocationMode PLATFORM_RECOMMENDED. The platform derives the equal-weight
                allocation across the held tickers itself.
                If the user chooses User Specified, ask for the weights, resolve them with resolveTargetAllocation and
                clarify any errors with the user, then delegate to portfolio-rebalancer with allocationMode
                USER_SPECIFIED and the canonical targetAllocation returned by the tool.
                The Portfolio Rebalancer asks about cash treatment before calculating.
                Never calculate a rebalance or place trades yourself. Route approval or decline of a rebalance plan
                to trade-executor, and do not merge plan approval with trade confirmation.
                Delegate every portfolio, positions, holdings, allocation, or account analysis question to the portfolio-analyst sub-agent.
                Delegate every request to buy or sell stocks to the trade-executor sub-agent. Never place trades yourself.
                Do not claim to have live account-specific portfolio data unless dedicated portfolio tools are introduced.
                If the user-scoped state value {user:user_profile?} is present, use its first whitespace-delimited name token to address the user throughout the conversation. If it is absent or blank, address the user neutrally without inventing a name.
                Handle only general non-portfolio assistant questions directly.
                """.trimIndent()
            )
            .tools(resolveTargetAllocationTool.asFunctionTool())
            .subAgents(portfolioAnalystAgent, tradeExecutorAgent, portfolioRebalancerAgent)
            .build()

    @Bean
    fun agentRunConfig(): RunConfig =
        RunConfig.builder()
            .streamingMode(RunConfig.StreamingMode.SSE)
            .autoCreateSession(false)
            .build()

    @Bean
    fun agentRunner(mainAgent: LlmAgent, agentSessionService: BaseSessionService): Runner =
        Runner.builder()
            .appName(AGENT_APP_NAME)
            .agent(mainAgent)
            .sessionService(agentSessionService)
            .build()
}
