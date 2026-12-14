# Tasks: Rebalance Portfolio via the AI Assistant

**Use case:** `domain/usecases/rebalance-portfolio-via-assistant.md`
**Flows:** `domain/flows/agent-rebalance-portfolio.md` (A–E), reusing `domain/flows/agent-execute-trades.md` (B–E), transported over `domain/flows/agent-assistant-chat.md` (Flow B)
**Decision:** `decisions/2026-12-13-portfolio-rebalancer-sub-agent.md` (including its Amendment)
**Issue:** #248

---

## Context the implementer must know

- The **agent domain is ADK-based**. Sub-agents are `LlmAgent` beans wired in `config/AgentConfiguration.kt`; tools are `@Component` classes in `agent/tool/` exposing a `FunctionTool` (reference patterns: `agent/tool/PortfolioHoldingsTool.kt`, `agent/tool/ProposeTradesTool.kt`, `agent/tool/ExecuteTradesTool.kt`; scope helper `agent/tool/TradeToolScope.kt`).
- `TradeProposal` already exists as ADK session state in `agent/service/TradeProposalService.kt`. `RebalanceProposal` follows the same pattern: **ADK session state, not a JPA entity**, so there are **no DB or REPO tasks**.
- Cross-domain reads use existing `api/` interfaces — **no new `api/` interfaces are needed**:
  - `portfolio.api.PortfolioApi.getHoldings(accountId, userId)` returns priced holdings (`currentPrice`, `quantity`) and cash (`balance`, `currency`). It throws `PortfolioAccountNotFoundException`, `PortfolioAccountAccessDeniedException`, `PortfolioPriceUnavailableException`, `PortfolioBalanceUnavailableException`.
  - `marketdata.api.MarketDataApi.isTickerSupported(ticker)` and `getPrices(tickers)` (tickers missing from the cache are omitted from the map).
- Order placement is untouched. Rebalance `TradeProposal`s (`source = REBALANCE`) are executed by the existing `ExecuteTradesTool` / `StockTradingApi`. That tool already sets the `pendingTradeRefreshAccountId` marker that drives the existing `trade-executed` SSE signal, so the frontend balance/holdings refresh works with **no frontend or controller change**.
- `Order.quantity` and `Position.quantity` are stored with **scale 4**, so all rebalance trade quantities are rounded to 4 dp (see SVC-4).

## Design decisions locked in (Phase 1 spar + decomposition)

1. A third read-only sub-agent, `portfolio-rebalancer`, calculates the plan. It never places orders.
2. The Main Agent asks for the allocation mode and resolves the canonical allocation **before** invoking the rebalancer. The Portfolio Rebalancer asks the cash-treatment question itself.
3. Two approval gates: the user approves the `RebalanceProposal`, then confirms the resulting single `TradeProposal` as a whole. Execution is sequential and non-atomic (unchanged).
4. Platform Recommended = equal weight across currently held tickers, needs at least two held tickers, never adds assets.
5. A held ticker absent from a user-specified target is sold in full; a target ticker not held is bought as a new position.
6. Cash: `EXCLUDED` = cash untouched; `INCLUDED` = all cash deployed at the latest available price. Cash is never a target asset.
7. Trade quantities: BUY truncated down to 4 dp; partial SELL rounded up to 4 dp but capped at the held quantity; a full sell uses the exact held quantity; zero-quantity trades are dropped. This guarantees total buy cost never exceeds sell proceeds (plus cash when `INCLUDED`). "Already on target" = no trade remains after rounding.
8. Newer intent wins (supersede rules): creating a `RebalanceProposal` supersedes a pending `TradeProposal`; a user-request `TradeProposal` supersedes a pending `RebalanceProposal`; "already on target" and "nothing to rebalance" supersede a pending `RebalanceProposal`.

## Notes & deviations

- **Layers used: EXCEPTION and SVC only**, all in the `agent` domain.
- **No DB, REPO, CONTROLLER, API-CONTRACT, EVT, CLI, STATE, COMP or SCREEN tasks.** There is no new REST endpoint, no new persistence and no new event; the journey is chat text over the existing `POST /api/v1/agent/query`. No `*-openapi.yaml` change.
- **No frontend work**, so no FE tasks and no FE pull request.
- **Prerequisite PRE-1 is already done:** the domain docs and decision log were updated for the 4 dp quantity rule and the supersede rules before this task list was handed over. Read the updated docs; do not re-derive behaviour.
- **Routing risk:** after a sub-agent replies, the ADK runner may route the user's next message back to that same sub-agent. The "yes" that approves the plan could land on the rebalancer instead of the Trade Executor. SVC-11 and SVC-12 contain acceptance criteria to handle this; verify it manually.
- Each task is one focused pass. Tests: KoTest + mockito-kotlin, named `methodName_scenario_expectedOutcome`; every error case from the referenced flow has a test.

---

## EXCEPTION

### [EXCEPTION-1] — Define rebalance domain exceptions

**Layer:** Exception
**Domain:** agent
**Use case:** rebalance-portfolio-via-assistant
**Implements:** agent-rebalance-portfolio — Flow A error cases (weights ≠ 100%, unsupported ticker, duplicate ticker, incomplete allocation, fewer than two held tickers); Flow C error cases (nothing to rebalance, price unavailable)
**Inputs:** violation kind and context (offending tickers, reason string)
**Outputs:** in `agent.exception`, one class per file:
- `InvalidTargetAllocationException(violation, message)`, with nested enum `Violation { WEIGHTS_NOT_100, UNSUPPORTED_TICKER, DUPLICATE_TICKER, INCOMPLETE_ALLOCATION }`
- `InsufficientHoldingsForRecommendationException`
- `NothingToRebalanceException`
- `RebalancePriceUnavailableException(tickers: List<String>)`

**Acceptance criteria:**
- [ ] All four are runtime exceptions in `org.dpp.tradelab.agent.exception`, with messages safe to show to a user (no internals).
- [ ] `InvalidTargetAllocationException` exposes `violation` and the offending ticker(s) where applicable.
- [ ] `RebalancePriceUnavailableException` exposes the missing tickers.
- [ ] No test file is needed beyond a compile check, since the classes carry no logic.

**Depends on:** none

---

## SVC

### [SVC-1] — Add `source` and `supersedePending` to `TradeProposalService`

**Layer:** Service
**Domain:** agent
**Use case:** rebalance-portfolio-via-assistant
**Implements:** agent-rebalance-portfolio — Flow E step 1; `trade-proposal.md` (`source` field); supersede rules
**Inputs:** existing `propose(...)` parameters plus `source: TradeProposalSource`; session `state: MutableMap<String, Any>`
**Outputs:**
- new enum `TradeProposalSource { USER_REQUEST, REBALANCE }`
- `TradeProposal.source`
- `propose(..., source = USER_REQUEST)`
- `supersedePending(state)`, which marks an `AWAITING_CONFIRMATION` proposal `SUPERSEDED`

**Acceptance criteria:**
- [ ] `source` defaults to `USER_REQUEST`, so existing callers and tests are unchanged.
- [ ] `source` is written to and read from session state; a stored proposal with no `source` field deserialises as `USER_REQUEST`.
- [ ] `supersedePending` only affects an `AWAITING_CONFIRMATION` proposal and is a no-op otherwise.
- [ ] `propose` still supersedes an earlier pending proposal.
- [ ] Unit tests cover: both sources round-trip, backward-compatible read, `supersedePending` with and without a pending proposal.

**Depends on:** none

### [SVC-2] — `RebalanceProposalService`: proposal types and session-state lifecycle

**Layer:** Service
**Domain:** agent
**Use case:** rebalance-portfolio-via-assistant
**Implements:** `rebalance-proposal.md` (properties, Calculate/Approve/Decline/Supersede behaviours, business rules); Flow C step 8; Flow D steps 2a/2b
**Inputs:** session `state`, scope (`conversationId`, `userId`, `accountId`), plan values
**Outputs:** `@Service RebalanceProposalService` in `agent.service`, which owns the shared types:
- `AllocationMode { PLATFORM_RECOMMENDED, USER_SPECIFIED }`
- `CashTreatment { INCLUDED, EXCLUDED }`
- `RebalanceStatus { AWAITING_APPROVAL, APPROVED, DECLINED, SUPERSEDED }`
- `TargetWeight(ticker, weight)`
- the `RebalanceProposal` model and its line types (`currentAllocation`, `allocationDrift`, `trades`, `expectedAllocation`)

Operations: `create`, `getPending(scope)`, `approve`, `decline`, `supersedePending`.

**Acceptance criteria:**
- [ ] The proposal is stored under its own session-state key, separate from `tradeProposal`, with all fields from `rebalance-proposal.md`, including `cashBalanceBefore`, `cashBalanceAfter` and `currency`. No `@Entity`, no repository.
- [ ] `create` sets `AWAITING_APPROVAL` and supersedes an existing `AWAITING_APPROVAL` proposal; at most one is pending at a time.
- [ ] `approve` and `decline` only act on a pending proposal; repeating either is idempotent and returns the stored result.
- [ ] `getPending` fails if `conversationId`, `userId` or `accountId` don't match the scope.
- [ ] `trades` is stored with all SELL lines before all BUY lines.
- [ ] Decimals are stored as plain strings and round-trip without loss.
- [ ] Unit tests cover create, supersede, approve, decline, idempotent repeats, scope mismatch and serialisation round-trip.

**Depends on:** none

### [SVC-3] — `TargetAllocationService`: validate and produce canonical target allocations

**Layer:** Service
**Domain:** agent
**Use case:** rebalance-portfolio-via-assistant
**Implements:** agent-rebalance-portfolio — Flow A steps 3a, 3b, 4, 5 and all Flow A error cases
**Inputs:**
- `resolveUserSpecified(weights: List<UserWeight(ticker: String, percent: BigDecimal?)>)`
- `resolvePlatformRecommended(accountId: UUID, userId: UUID)`
- `validateCanonical(targetAllocation: List<TargetWeight>)`

**Outputs:** `ResolvedAllocation(allocationMode, targetAllocation: List<TargetWeight>)`, or the exceptions from EXCEPTION-1.

**Acceptance criteria:**
- [ ] User-specified tickers are trimmed and upper-cased before checks.
- [ ] Violations are checked in this order: empty, missing or non-positive percent → `INCOMPLETE_ALLOCATION`; duplicates → `DUPLICATE_TICKER`; `MarketDataApi.isTickerSupported` false → `UNSUPPORTED_TICKER` (names the ticker); percent total ≠ exactly 100 → `WEIGHTS_NOT_100`.
- [ ] Weights are `percent / 100`, exact, and sum to exactly `1`.
- [ ] Platform Recommended reads holdings via `PortfolioApi.getHoldings` only, using tickers with `quantity > 0`.
- [ ] Platform Recommended with fewer than two tickers throws `InsufficientHoldingsForRecommendationException`.
- [ ] Platform Recommended gives each ticker `1/n` truncated to 10 dp, with the remainder added to the last ticker in ticker-ascending order, so weights total exactly `1`. For example, three tickers give `0.3333333333`, `0.3333333333`, `0.3333333334`.
- [ ] Platform Recommended never includes a ticker that isn't held.
- [ ] Portfolio exceptions (account not found, access denied, price unavailable, balance unavailable) propagate unchanged.
- [ ] `validateCanonical` enforces weights total exactly 1, each `0 < weight ≤ 1`, unique and supported tickers.
- [ ] Unit tests cover each violation, the order of checks, the 3-way and 2-way splits, fewer than two holdings, and propagation of portfolio exceptions.

**Depends on:** SVC-2, EXCEPTION-1

### [SVC-4] — `RebalanceCalculationService`: deterministic rebalance maths

**Layer:** Service
**Domain:** agent
**Use case:** rebalance-portfolio-via-assistant
**Implements:** agent-rebalance-portfolio — Flow C steps 3–7; Flow C error case "Nothing to rebalance"; quantity rule
**Inputs:** `held: List<(ticker, quantity, price)>` (quantity > 0), `cashBalance: BigDecimal`, `targetAllocation: List<TargetWeight>`, `unheldPrices: Map<String, BigDecimal>`, `cashTreatment`
**Outputs:** `RebalanceCalculation(baseValue, currentAllocation, allocationDrift, trades, expectedAllocation, cashBalanceAfter)`. It is pure: no I/O and no state.

**Acceptance criteria:**
- [ ] `baseValue` = total stock value when `EXCLUDED`; stock value + cash when `INCLUDED`. `baseValue = 0` throws `NothingToRebalanceException`.
- [ ] For every ticker in the union of held and target: `targetValue = targetWeight × baseValue` (0 if absent from the target) and `delta = targetValue − currentValue`.
- [ ] `currentAllocation.weight = currentValue / baseValue`.
- [ ] `drift = currentWeight − targetWeight`, for every ticker in the union, with 0 for a missing side.
- [ ] Negative delta → SELL; positive delta → BUY. A held ticker absent from the target is sold in full, using the exact held quantity. A target ticker not held is bought as a new position.
- [ ] BUY quantity is truncated down to 4 dp. Partial SELL quantity is rounded up to 4 dp and capped at the held quantity. Divisions use `MathContext.DECIMAL128` before scaling.
- [ ] Any trade whose quantity is 0 after rounding is dropped, so no trade ever has quantity ≤ 0.
- [ ] Trades are ordered all SELLs first, then all BUYs, each group by ticker ascending.
- [ ] `EXCLUDED`: total buy cost ≤ total sell proceeds, so `cashBalanceAfter ≥ cashBefore`. `INCLUDED`: total buy cost ≤ proceeds + cash, so `cashBalanceAfter ≥ 0`, near zero.
- [ ] `cashBalanceAfter = cashBefore − buyCost + sellProceeds`.
- [ ] `expectedAllocation` weights are `newValue / baseValue` at the estimated prices, and exclude fully-sold tickers.
- [ ] Cash is never a target and never appears in the trades.
- [ ] An empty `trades` list is a valid result ("already on target").
- [ ] Unit tests cover: both cash treatments, new-position buy, full sell of an omitted ticker, truncation and rounding rules, dropped zero-quantity trades, the EXCLUDED invariant over several inputs, zero base value, and already on target.

**Depends on:** SVC-2, EXCEPTION-1

### [SVC-5] — `RebalancePlanningService`: orchestrate data retrieval, calculation and proposal creation

**Layer:** Service
**Domain:** agent
**Use case:** rebalance-portfolio-via-assistant
**Implements:** agent-rebalance-portfolio — Flow C steps 1, 2, 8 and all Flow C error cases; supersede rules
**Inputs:** session `state`, scope, `allocationMode`, `cashTreatment`, `targetAllocation`
**Outputs:** `plan(...)` returns `PlanningOutcome.Proposed(RebalanceProposal)` or `PlanningOutcome.AlreadyOnTarget`. It throws the exceptions from EXCEPTION-1 or Portfolio exceptions.

**Acceptance criteria:**
- [ ] It re-validates the allocation with `TargetAllocationService.validateCanonical` and fails with `InvalidTargetAllocationException` before any retrieval.
- [ ] Holdings and cash come from `PortfolioApi.getHoldings(accountId, userId)`, so ownership is enforced as for REST. Portfolio exceptions propagate unchanged.
- [ ] Target tickers not held are priced with `MarketDataApi.getPrices`. If any are missing from the result it throws `RebalancePriceUnavailableException` with the missing tickers.
- [ ] Held tickers use the `currentPrice` from holdings.
- [ ] A non-empty `trades` list creates a `RebalanceProposal`, which supersedes a pending one. It also calls `TradeProposalService.supersedePending(state)`.
- [ ] An empty `trades` list returns `AlreadyOnTarget`, creates no proposal, and supersedes any pending `RebalanceProposal`.
- [ ] `NothingToRebalanceException` also supersedes a pending `RebalanceProposal`, then propagates.
- [ ] Price-unavailable and portfolio data errors do not supersede anything.
- [ ] No `StockTradingApi` call is made, and no `Order` or ledger effect is possible.
- [ ] Unit tests (mocking `PortfolioApi`, `MarketDataApi`, the calculator and the proposal services) cover each outcome and each supersede rule above.

**Depends on:** SVC-1, SVC-2, SVC-3, SVC-4, EXCEPTION-1

### [SVC-6] — `RebalanceApprovalService`: approve/decline the plan and build the `REBALANCE` `TradeProposal`

**Layer:** Service
**Domain:** agent
**Use case:** rebalance-portfolio-via-assistant
**Implements:** agent-rebalance-portfolio — Flow D steps 1, 2a, 2b and error case "No pending proposal"; Flow E step 1
**Inputs:** session `state`, scope, `approved: Boolean`
**Outputs:** a result of `NoPendingRebalance`, `Declined`, or `TradeProposed(tradeProposal)`

**Acceptance criteria:**
- [ ] With no pending (`AWAITING_APPROVAL`) rebalance proposal in scope it returns `NoPendingRebalance` and changes nothing.
- [ ] Decline marks the `RebalanceProposal` `DECLINED`, creates no `TradeProposal`, and places no orders.
- [ ] Approve builds exactly one `TradeProposal` via `TradeProposalService.propose(source = REBALANCE)`. It has one order per plan trade, in plan order (sells before buys), with `quantity` as a plain string and a freshly generated `idempotencyKey` per order. It uses the proposal's scope (`accountId`, `userId`, `conversationId`), and any earlier pending `TradeProposal` is superseded.
- [ ] The `TradeProposal` is built before the `RebalanceProposal` is marked `APPROVED`. If building fails, the plan stays `AWAITING_APPROVAL`.
- [ ] A second approve after `APPROVED` returns `NoPendingRebalance` and does not create another `TradeProposal`.
- [ ] No `StockTradingApi` call is made.
- [ ] Unit tests cover approve, decline, no pending, repeat approve, build failure leaving the plan pending, and order mapping.

**Depends on:** SVC-1, SVC-2

### [SVC-7] — `ProposeTradesTool` supersedes a pending `RebalanceProposal`

**Layer:** Service
**Domain:** agent
**Use case:** rebalance-portfolio-via-assistant
**Implements:** supersede rule (newer intent wins); `agent-execute-trades` Flow A step 4
**Inputs:** the existing `proposeTrades` inputs
**Outputs:** `ProposeTradesTool` calls `RebalanceProposalService.supersedePending(state)` whenever it stores a new `TradeProposal`.

**Acceptance criteria:**
- [ ] A pending `RebalanceProposal` becomes `SUPERSEDED` when a `USER_REQUEST` `TradeProposal` is created.
- [ ] Nothing is superseded when there are no valid orders (`no_valid_orders`).
- [ ] The existing `proposeTrades` behaviour and result shape are otherwise unchanged.
- [ ] Existing tests pass, with new tests for both cases.

**Depends on:** SVC-2

### [SVC-8] — `ResolveTargetAllocationTool` (Main Agent tool)

**Layer:** Service (`agent.tool`)
**Domain:** agent
**Use case:** rebalance-portfolio-via-assistant
**Implements:** agent-rebalance-portfolio — Flow A steps 3–5 and error cases
**Inputs:** `ToolContext`; LLM-supplied `allocationMode: String`; `weights: List<{ticker: String, percent: String}>?` (percent values such as `"40"`)
**Outputs:** `@Component` exposing a function tool `resolveTargetAllocation`. It returns `Result(status: "ok"|"error", allocationMode, targetAllocation: [{ticker, weight}], error: {type, message}?)`.

**Acceptance criteria:**
- [ ] Scope (`userId`, `accountId`) comes only from the session via the existing scope helper. Neither is a tool argument, and `userId` is validated against the authenticated user.
- [ ] `USER_SPECIFIED` delegates to `resolveUserSpecified` and `PLATFORM_RECOMMENDED` to `resolvePlatformRecommended`. An unknown mode returns an `unsupported_allocation_mode` error. Percent strings that don't parse return `incomplete_allocation`.
- [ ] Domain exceptions map to structured errors, with no stack traces or internals: `weights_not_100`, `unsupported_ticker`, `duplicate_ticker`, `incomplete_allocation`, `insufficient_holdings`, `account_not_found`, `account_access_denied`, `price_unavailable`, `balance_unavailable`.
- [ ] Weights are returned as plain decimal strings.
- [ ] Unit tests cover both modes, each error mapping, and a scope mismatch.

**Depends on:** SVC-3

### [SVC-9] — `CalculateRebalanceTool` (Portfolio Rebalancer tool)

**Layer:** Service (`agent.tool`)
**Domain:** agent
**Use case:** rebalance-portfolio-via-assistant
**Implements:** agent-rebalance-portfolio — Flow B step 4; Flow C steps 1–9 and error cases; Input Contract
**Inputs:** `ToolContext`; LLM-supplied `allocationMode: String`, `cashTreatment: String`, `targetAllocation: List<{ticker, weight: String}>`
**Outputs:** `@Component` exposing a function tool `calculateRebalance`. It returns `Result(status: "proposed"|"already_on_target"|"error", plan?, error?)`. The plan carries all `RebalanceProposal` presentation fields: allocation mode, cash treatment, currency, base value, current allocation, drift, sells-then-buys trades with estimated price and value, expected allocation, `cashBalanceBefore` and `cashBalanceAfter`, and an explicit "figures are estimates" flag.

**Acceptance criteria:**
- [ ] `accountId` and `userId` come only from the session, and the tool has no argument for either. Output is scoped to the conversation account.
- [ ] `cashTreatment` must be exactly `INCLUDED` or `EXCLUDED`. Anything else, including null, returns an `invalid_cash_treatment` error. There is no default.
- [ ] It delegates to `RebalancePlanningService`. All domain and Portfolio exceptions map to structured error types: `invalid_target_allocation` (with violation), `nothing_to_rebalance`, `price_unavailable`, `account_not_found`, `account_access_denied`, `balance_unavailable`.
- [ ] `AlreadyOnTarget` maps to `already_on_target` with no plan.
- [ ] The tool never calls any order-placement API.
- [ ] Unit tests cover proposed, already on target, every error mapping, invalid cash treatment, and scope mismatch.

**Depends on:** SVC-5

### [SVC-10] — `RebalanceApprovalTool` (Trade Executor tool)

**Layer:** Service (`agent.tool`)
**Domain:** agent
**Use case:** rebalance-portfolio-via-assistant
**Implements:** agent-rebalance-portfolio — Flow D steps 1–2b and error cases; Flow E steps 1–2
**Inputs:** `ToolContext`; LLM-supplied `approved: Boolean`
**Outputs:** `@Component` exposing a function tool `respondToRebalanceProposal`. It returns `Result(status: "no_pending_rebalance"|"declined"|"trade_proposed", tradeProposalId?, targetAccountId?, orders?: [{ticker, side, quantity}])`.

**Acceptance criteria:**
- [ ] It delegates to `RebalanceApprovalService`, with scope from the session only.
- [ ] `trade_proposed` returns the full ordered order list for the agent to present, and no order has been placed.
- [ ] `declined` and `no_pending_rebalance` return an empty order list.
- [ ] It does not call `StockTradingApi` and does not interact with `ExecuteTradesTool`. Placement still requires the separate `executeTrades` confirmation.
- [ ] Unit tests cover all three statuses and a scope mismatch.

**Depends on:** SVC-6

### [SVC-11] — Register `portfolio-rebalancer` sub-agent and wire Main Agent coordination

**Layer:** Service (`config.AgentConfiguration`)
**Domain:** agent
**Use case:** rebalance-portfolio-via-assistant
**Implements:** `agent-assistant-chat` updated Agent Hierarchy and Delegation rule; agent-rebalance-portfolio — Flow A steps 1–2, Flow B steps 1–4, Flow C step 9
**Inputs:** `agentModel`, `ResolveTargetAllocationTool`, `CalculateRebalanceTool`
**Outputs:**
- a new `portfolioRebalancerAgent` named `portfolio-rebalancer`, with `calculateRebalance` as its only tool
- `mainAgent` gains the `resolveTargetAllocation` tool and the rebalancer in `subAgents`
- updated instructions for both agents

**Acceptance criteria:**
- [ ] The rebalancer's tool list is exactly `calculateRebalance`. It has no executor tools and no order-placement access.
- [ ] Rebalancer instruction: it is read-only and never places or executes trades; it presents current vs target allocation, drift, the proposed sells then buys, the expected allocation, the cash treatment, and a clear "estimates at current prices" caveat; it then asks the user to approve or decline the plan.
- [ ] Rebalancer instruction: it surfaces `already_on_target`, `nothing_to_rebalance`, `price_unavailable` and portfolio errors to the user and does not invent a plan.
- [ ] Rebalancer instruction: it routes the user's approve/decline reply to the `trade-executor`.
- [ ] Rebalancer instruction: it asks the Yes/No cash-exclusion question after receiving the canonical allocation, maps Yes → `EXCLUDED` and No → `INCLUDED`, and re-asks if unclear before calculating.
- [ ] Main Agent instruction: on a rebalance request it asks Platform Recommended vs User Specified, resolves via `resolveTargetAllocation`, and clarifies any error with the user.
- [ ] Main Agent instruction: after resolving the allocation, it delegates to `portfolio-rebalancer` with `allocationMode` and the canonical allocation; it does not ask about cash treatment.
- [ ] Main Agent instruction: it never calculates a rebalance or places trades itself.
- [ ] Existing `portfolio-analyst` and `trade-executor` wiring and behaviour are unchanged by this task.
- [ ] `AgentConfigurationTest` is extended to assert the new agent, its single tool, and the Main Agent wiring.

**Depends on:** SVC-8, SVC-9

### [SVC-12] — Extend `trade-executor` with the rebalance approval tool

**Layer:** Service (`config.AgentConfiguration`)
**Domain:** agent
**Use case:** rebalance-portfolio-via-assistant
**Implements:** agent-rebalance-portfolio — Flow D steps 1–2b; Flow E steps 1–4
**Inputs:** `RebalanceApprovalTool`; the existing `ProposeTradesTool` and `ExecuteTradesTool`
**Outputs:** `tradeExecutorAgent` gains `respondToRebalanceProposal` and updated instructions.

**Acceptance criteria:**
- [ ] Tools are exactly `proposeTrades`, `executeTrades` and `respondToRebalanceProposal`.
- [ ] Instruction: when the user's reply is an approval or decline of a pending rebalance plan, call `respondToRebalanceProposal`. On `trade_proposed`, present the ordered order list and target account and ask for one confirmation covering the whole batch.
- [ ] Instruction: after confirmation, execution, per-order reporting, decline handling and the "N of M filled" summary follow the existing executor rules unchanged.
- [ ] Instruction: an ambiguous reply to either gate gets a confirm-or-cancel question and no tool call.
- [ ] Instruction: a status of `no_pending_rebalance` is treated as a new request, and the agent asks what the user wants.
- [ ] The first gate (plan approval) and the second gate (trade confirmation) are never merged, and `executeTrades` is never called while the rebalance plan is still awaiting approval.
- [ ] `AgentConfigurationTest` is extended for the new tool.
- [ ] Manual verification note recorded for the implementer: confirm the ADK runner routes the "yes" reply to the plan to the agent holding `respondToRebalanceProposal` (see the routing risk above), and adjust the instructions or transfer wiring if it does not.

**Depends on:** SVC-10

---

## Dependency summary

| Task | Title | Depends on |
|---|---|---|
| EXCEPTION-1 | Rebalance domain exceptions | none |
| SVC-1 | `TradeProposalService`: `source` and `supersedePending` | none |
| SVC-2 | `RebalanceProposalService` (types and state) | none |
| SVC-3 | `TargetAllocationService` | SVC-2, EXCEPTION-1 |
| SVC-4 | `RebalanceCalculationService` (pure) | SVC-2, EXCEPTION-1 |
| SVC-5 | `RebalancePlanningService` | SVC-1, SVC-2, SVC-3, SVC-4, EXCEPTION-1 |
| SVC-6 | `RebalanceApprovalService` | SVC-1, SVC-2 |
| SVC-7 | `ProposeTradesTool` supersedes pending plan | SVC-2 |
| SVC-8 | `ResolveTargetAllocationTool` | SVC-3 |
| SVC-9 | `CalculateRebalanceTool` | SVC-5 |
| SVC-10 | `RebalanceApprovalTool` | SVC-6 |
| SVC-11 | Register `portfolio-rebalancer` and Main Agent wiring | SVC-8, SVC-9 |
| SVC-12 | Extend `trade-executor` with approval tool | SVC-10 |

**Build order:** EXCEPTION-1 → SVC-1, SVC-2 → SVC-3, SVC-4, SVC-6, SVC-7 → SVC-5 → SVC-8, SVC-9, SVC-10 → SVC-11 → SVC-12.
