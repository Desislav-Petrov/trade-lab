# Decision: Portfolio Rebalancer sub-agent with two-step user approval

**Date:** 2026-12-13  
**Status:** accepted

## Context

GitHub issue #248 asks for a dedicated `portfolio-rebalancer` sub-agent that calculates portfolio rebalancing proposals. The issue calls the root agent `trade-lab-assistant`; in our domain docs this is the existing **Main Agent**. Rebalancing was previously listed as **out of scope** in `domain/usecases/execute-trades-via-assistant.md`, and the agent hierarchy in `domain/flows/agent-assistant-chat.md` had exactly two sub-agents (Portfolio Analyst, Trade Executor — see `decisions/2026-10-24-agent-trade-execution.md`).

The issue body is partly truncated (it ends mid-example). The points below were settled with the product owner during Phase 1 sparring; where the issue was silent or inconsistent, the sparring answer wins.

## Decision

1. **Third sub-agent.** Add the **Portfolio Rebalancer** under the Main Agent. It is **read-only**: it calculates a proposal and never places orders. The Main Agent coordinates the journey (asks the questions, resolves the allocation, invokes the rebalancer, relays results). Execution remains solely the Trade Executor's responsibility.
2. **Allocation is resolved before the rebalancer is invoked**, via extensible allocation strategies, so the rebalancer is independent of how the target was produced. Initial strategies:
   - `PLATFORM_RECOMMENDED`: equal weight across the tickers currently held in the account. Never introduces new assets. Not available when fewer than two tickers are held.
   - `USER_SPECIFIED`: user-supplied weights; must total 100%, tickers must be supported, duplicates are rejected and clarified, incomplete or invalid input is clarified with the user.
3. **Canonical rebalancer input** uses `accountId` (from the conversation), `allocationMode`, `cashTreatment`, and `targetAllocation[{ticker, weight}]`. The issue's `portfolioId` is **replaced by `accountId`** because the domain has no Portfolio entity (positions are keyed by `userId + accountId + ticker`). The issue's `symbol` field is named `ticker` to match the domain.
4. **Cash treatment is asked explicitly** (Yes = exclude cash, No = include cash) and passed to the rebalancer as `EXCLUDED` / `INCLUDED`:
   - `EXCLUDED`: cash is never touched; total buys never exceed total sell proceeds.
   - `INCLUDED`: all cash is deployed, up to the latest available price.
   - Cash never becomes a target asset.
5. **User-specified allocation semantics:** a held ticker absent from the target is **sold in full**; a target ticker not currently held is **bought as a new position**.
6. **Two approval gates.** The rebalancer's output is modelled as a new transient concept, `RebalanceProposal`, which the user approves first. On approval the Trade Executor builds **one** `TradeProposal` (new `source: REBALANCE`) from the plan's trades, which the user must accept or decline **as a whole** before execution. There is no partial acceptance.
7. **Execution semantics are unchanged:** orders still execute sequentially and non-atomically, a rejected or failed order does not stop the rest, and each outcome is reported (see `domain/flows/agent-execute-trades.md`). Atomic batches remain out of scope. Because of this, the trades in a rebalance proposal are ordered **sells before buys** so sell proceeds fund buys.
8. **Post-trade allocation is an estimate** based on prices at proposal time; market orders fill at execution-time prices.

## Consequences

- New docs: `domain/model/rebalance-proposal.md`, `domain/flows/agent-rebalance-portfolio.md`, `domain/usecases/rebalance-portfolio-via-assistant.md`.
- Updated docs: `domain/flows/agent-assistant-chat.md` (three-sub-agent hierarchy, delegation rule), `domain/flows/agent-execute-trades.md` (second entry path into Flow A), `domain/model/trade-proposal.md` (`source` field), `domain/model/agent-conversation.md` (relationship), `domain/usecases/execute-trades-via-assistant.md` and `domain/usecases/chat-with-ai-assistant.md` (out-of-scope lines).
- "Portfolio rebalancing is out of scope" in `domain/usecases/execute-trades-via-assistant.md` is **superseded**. Scheduled/recurring/conditional orders remain out of scope.
- The invariant "the Trade Executor is the only sub-agent that mutates state" still holds; the Portfolio Rebalancer is read-only like the Portfolio Analyst.
- The same trades are confirmed twice (rebalance plan, then trade proposal). This friction is accepted deliberately; collapsing the gates would need a new decision.
- No change to `standards/architecture.md`: the `agent` domain reads holdings via the Portfolio `api/` interface and prices via the Market Data `api/` interface, and places trades only through the Trade Executor and the Stock Trading `api/` interface.
- **Open implementation details (left to decomposition):** (a) the rebalance arithmetic should run deterministically in code exposed to the agent as a tool, not be computed by the language model; (b) pricing a not-yet-held target ticker and validating supported tickers require a Market Data `api/` lookup; the decomposer must verify the existing `marketdata.api` covers this and, if not, extend it; (c) the mechanism that carries the approved plan from the rebalancer to the Trade Executor (session state key, tool contract) is not prescribed.
- Out of date: any statement that the assistant has two sub-agents.

## Amendment (2026-12-13, decomposition)

### Context

Decomposing issue #248 found that `Order.quantity` and `Position.quantity` are stored at scale 4 (precision 19, scale 4), so "computed without rounding" cannot hold, and that overlapping pending proposals (a `RebalanceProposal` and a `TradeProposal`) made a bare "yes" ambiguous between the two approval gates. Two product rulings follow.

### Decision

9. **Trade quantities are rounded to 4 dp.** This supersedes "computed without rounding" in `domain/model/rebalance-proposal.md`.
   - `BUY` quantity is truncated down to 4 decimal places.
   - A partial `SELL` quantity is rounded up to 4 dp but capped at the held quantity.
   - A full sell (held ticker absent from the target, target weight 0) uses the exact held quantity.
   - A trade whose quantity is 0 after rounding is dropped. Quantities are therefore always > 0 and never exceed the held quantity.
   - Together this guarantees total buy cost never exceeds total sell proceeds (`EXCLUDED`) or sell proceeds plus cash (`INCLUDED`).
   - "Already on target" now means no trade remains after rounding (the `trades` list is empty), not that every delta is exactly zero.
   - Intermediate divisions use high-precision `BigDecimal` (`MathContext.DECIMAL128`) before the final scale-4 rounding.
10. **Newer intent wins.** Within one conversation:
    - (a) Creating a `RebalanceProposal` (`AWAITING_APPROVAL`) supersedes any pending `TradeProposal` (`AWAITING_CONFIRMATION`), in addition to superseding an earlier pending `RebalanceProposal`.
    - (b) A recalculation that ends in "already on target" or "nothing to rebalance" supersedes any pending `RebalanceProposal` (no new proposal is created).
    - (c) Creating a user-request `TradeProposal` (`source: USER_REQUEST`) supersedes any pending `RebalanceProposal`.
    - Data-unavailable errors (prices, holdings, or cash unavailable) supersede nothing.
    - Consequence: a bare "yes" is never ambiguous between the two approval gates.

### Consequences

- Updated docs: `domain/model/rebalance-proposal.md`, `domain/flows/agent-rebalance-portfolio.md`, `domain/model/trade-proposal.md`, `domain/flows/agent-execute-trades.md`.
- `TradeProposalService` gains `supersedePending` and a `source` field.
- `ProposeTradesTool` supersedes a pending `RebalanceProposal`.

## Amendment (2026-12-14, cash-treatment ownership)

### Context

Review feedback requested that the cash inclusion/exclusion question belong to the Portfolio Rebalancer rather than the Main Agent.

### Decision

11. **The Portfolio Rebalancer owns the cash-treatment prompt.** The Main Agent asks for and resolves the allocation mode, then delegates with `allocationMode` and canonical `targetAllocation`. The Portfolio Rebalancer asks whether cash should be excluded, maps a clear Yes to `EXCLUDED` and No to `INCLUDED`, and re-asks on an unclear answer before calling `calculateRebalance`. The calculation tool still requires the resulting `cashTreatment` explicitly and has no default.

This supersedes Decision 1's statement that the Main Agent asks all journey questions and the cash-question ownership in Decision 4. Cash valuation and trade calculation semantics are unchanged.
