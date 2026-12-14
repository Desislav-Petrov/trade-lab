# Agent Rebalance Portfolio

## Overview

This flow covers the **Portfolio Rebalancer** sub-agent and the rebalance journey coordinated by the Main Agent. From the same assistant popup and the same `POST /api/v1/agent/query` endpoint used for chat, a user can ask the assistant to rebalance their portfolio. The Main Agent asks how the **target allocation** should be determined, resolves a canonical target allocation, and invokes the Portfolio Rebalancer. The rebalancer asks whether cash is included before calculating. It is **read-only**: it calculates the trades needed to move the account towards the target and returns a `RebalanceProposal`. The user approves that plan; the Trade Executor then builds one `TradeProposal` from its trades, which the user must accept or decline as a whole before anything executes.

Three concerns are kept separate: (1) allocation selection (Main Agent), (2) cash treatment and rebalancing calculation (Portfolio Rebalancer), (3) trade execution (Trade Executor — `domain/flows/agent-execute-trades.md`). The target allocation is resolved *before* the rebalancer is invoked, so the rebalancer is independent of how the allocation was produced and reusable elsewhere. The rebalance applies to the single `accountId` carried on the conversation. See `decisions/2026-12-13-portfolio-rebalancer-sub-agent.md`.

Message transport, SSE streaming, and the widget lifecycle are inherited from `domain/flows/agent-assistant-chat.md` (Flow B); execution, outcome reporting, and decline handling for the resulting `TradeProposal` are inherited from `domain/flows/agent-execute-trades.md` (Flows B–E). This document covers only what is specific to rebalancing.

---

## Flow A — Choose and Resolve the Target Allocation

The user asks to rebalance. The Main Agent asks how to determine the target allocation and resolves it to a validated canonical `targetAllocation` before the rebalancer is invoked.

### Actors

- **Authenticated User**: A logged-in user asking to rebalance.
- **Guest Browser**: The React frontend sending the query and rendering the streamed reply.
- **System (Agent)**: The Main Agent and its allocation strategies.
- **System (Portfolio)**: The Portfolio backend, reached via its `api/` interface, to read holdings.
- **System (Market Data)**: The Market Data backend, reached via its `api/` interface, to validate supported tickers.

### Preconditions

- The assistant popup is open and the user has an active session (JWT).
- An account is selected in frontend state and carried on the conversation.

### Steps

| # | Actor | Action | Description |
|---|-------|--------|-------------|
| 1 | Authenticated User | Request a rebalance | Sends a message such as "rebalance my portfolio" via the normal query path (agent-assistant-chat Flow B). |
| 2 | System (Agent) | Delegate and ask for allocation mode | The Main Agent recognises a rebalance intent and asks how the target allocation should be determined, offering **Platform Recommended** or **User Specified** as choice buttons (`[[choices: Platform Recommended | User Specified]]`, see `domain/flows/agent-assistant-chat.md` Flow J). Any earlier `AWAITING_APPROVAL` `RebalanceProposal` for the conversation is `SUPERSEDED` as described in Flow C. |
| 3a | Authenticated User | Choose Platform Recommended | No further input is needed. The Main Agent delegates immediately with `allocationMode: PLATFORM_RECOMMENDED`; the platform generates equal weights across the tickers currently held in the account (`1 / n` each) when the rebalance is calculated (Flow C), regardless of any weights the model supplies. It never adds assets the user does not hold. |
| 3b | Authenticated User | Choose User Specified | Supplies target weights per ticker (e.g. VOO 40%, VXUS 30%, BND 30%). |
| 4 | System (Agent) | Validate the allocation | Weights must total 100%; every ticker must be supported; duplicate tickers are rejected and clarified; invalid or incomplete input is clarified with the user. |
| 5 | System (Agent) | Produce canonical targetAllocation | Resolves the chosen strategy to a list of `{ticker, weight}` (weights as decimals totalling `1`). Allocation strategies are pluggable so further modes can be added later without changing the rebalancer. |
| 6 | System (Agent) | Delegate allocation | Passes `allocationMode` and the canonical `targetAllocation` to the Portfolio Rebalancer, which asks about cash treatment (Flow B). |

### Postconditions

- A validated canonical `targetAllocation` and its `allocationMode` are held for the conversation. No rebalance has been calculated yet.

### Error Cases

| Scenario | Condition | Outcome |
|----------|-----------|---------|
| Weights do not total 100% | Sum of user weights ≠ 100% | No proposal; the agent explains and asks the user to correct. |
| Unsupported ticker | A user-specified ticker is not in the supported tickers configuration | No proposal; the agent names the ticker and asks the user to correct. |
| Duplicate ticker | The same ticker appears more than once | Rejected; the agent asks the user to clarify. |
| Incomplete or ambiguous allocation | A ticker or weight is missing or unclear | The agent asks for clarification before proceeding. |
| Platform Recommended with fewer than two held tickers | The account holds zero or one ticker | No proposal; the agent explains equal-weight diversification needs at least two holdings and offers User Specified. |
| Holdings unavailable | The Portfolio `api/` call fails | The agent tells the user it couldn't retrieve the portfolio and to try again; no proposal. |
| No account on conversation | No account selected in frontend state | Send is blocked upstream (agent-assistant-chat Flow B). |
| Unauthenticated request | No valid JWT | System returns HTTP 401. Frontend redirects to `/login`. |

---

## Flow B — Portfolio Rebalancer Chooses Cash Treatment

Before calculating, the Portfolio Rebalancer explicitly asks whether the user's cash balance should be excluded from the reallocation.

### Actors

- **Authenticated User**: A logged-in user answering the question.
- **System (Agent)**: The Portfolio Rebalancer sub-agent.

### Preconditions

- The Portfolio Rebalancer has received the validated `allocationMode` and `targetAllocation` from Flow A.

### Steps

| # | Actor | Action | Description |
|---|-------|--------|-------------|
| 1 | System (Agent) | Ask the cash question | The Portfolio Rebalancer asks explicitly whether cash should be excluded from the reallocation. Valid answers are **Yes** and **No**, offered as choice buttons (`[[choices: Yes | No]]`). |
| 2 | Authenticated User | Answer | Replies Yes or No. |
| 3 | System (Agent) | Map to cashTreatment | **Yes → `EXCLUDED`**: only the stock portion of the portfolio is considered; existing cash is not touched. **No → `INCLUDED`**: cash is part of the valuation and is deployed into the target assets. |
| 4 | System (Agent) | Invoke the calculation tool | The Portfolio Rebalancer calls `calculateRebalance` with `allocationMode`, the chosen `cashTreatment`, and `targetAllocation` (Flow C). `cashTreatment` is always passed explicitly. |

### Postconditions

- `cashTreatment` is recorded explicitly. Cash is never added to `targetAllocation` as an asset.

### Error Cases

| Scenario | Condition | Outcome |
|----------|-----------|---------|
| Unclear answer | The reply is neither a clear Yes nor No | The Portfolio Rebalancer re-asks; calculation is not invoked. |

---

## Flow C — Calculate the Rebalance Proposal

The Portfolio Rebalancer calculates the trades required to move the account towards the target and returns a `RebalanceProposal`. It never places orders. The Main Agent then presents the plan.

### Actors

- **System (Agent)**: The Portfolio Rebalancer sub-agent and the Main Agent.
- **System (Portfolio)**: Holdings and cash via the Portfolio `api/` interface (the same read path as `GET /api/v1/portfolio/holdings`).
- **System (Market Data)**: Latest prices for target tickers not yet held, via the Market Data `api/` interface.
- **Guest Browser**: The React frontend rendering the streamed proposal.

### Preconditions

- Flow A has supplied `accountId`, `allocationMode`, and `targetAllocation`; Flow B has produced `cashTreatment`.

### Input Contract

```json
{
  "accountId": "uuid",
  "allocationMode": "PLATFORM_RECOMMENDED",
  "cashTreatment": "EXCLUDED",
  "targetAllocation": [
    { "ticker": "AAPL", "weight": 0.3333333333 },
    { "ticker": "MSFT", "weight": 0.3333333333 },
    { "ticker": "TSLA", "weight": 0.3333333334 }
  ]
}
```

`allocationMode` is `PLATFORM_RECOMMENDED` \| `USER_SPECIFIED`; `targetAllocation` may be omitted for `PLATFORM_RECOMMENDED` (the platform derives it from current holdings) and is required for `USER_SPECIFIED`; `cashTreatment` is `INCLUDED` \| `EXCLUDED`. `userId` is resolved from the JWT and cannot be supplied or substituted by the agent.

### Steps

| # | Actor | Action | Description |
|---|-------|--------|-------------|
| 1 | System (Agent) | Retrieve holdings and valuations | Reads the account's priced holdings (`quantity > 0`) and cash balance via the Portfolio `api/` interface, scoped to the conversation's `accountId` and the JWT-resolved `userId`. Ownership is enforced as for the REST endpoint. |
| 2 | System (Agent) | Price all involved tickers | Uses `currentPrice` for held tickers and the latest available Market Data price for target tickers not held. |
| 3 | System (Agent) | Compute baseValue and current allocation | `baseValue` = total stock value (`EXCLUDED`) or total stock value + cash balance (`INCLUDED`). Each held ticker's `weight` = `currentValue / baseValue`. |
| 4 | System (Agent) | Compute targets and drift | For each ticker in the union of held and target tickers: `targetValue = targetWeight × baseValue` (a held ticker absent from the target has target weight 0); `drift = currentWeight − targetWeight`. |
| 5 | System (Agent) | Determine trades | `delta = targetValue − currentValue`. Negative delta → `SELL` of `|delta| / price` shares (a ticker with target weight 0 is sold in full). Positive delta → `BUY` of `delta / price` shares (a ticker not held is bought as a new position). Quantities are fractional and rounded to 4 decimal places (matching the scale-4 storage of `Order.quantity` / `Position.quantity`): `BUY` quantity is truncated down; a partial `SELL` quantity is rounded up but capped at the held quantity; a full sell uses the exact held quantity; a trade whose quantity is 0 after rounding is dropped. Quantities are therefore always > 0 and never exceed the held quantity. Intermediate divisions use high-precision `BigDecimal` (`MathContext.DECIMAL128`) before the final scale-4 rounding. Sells are ordered before buys. |
| 6 | System (Agent) | Apply cash rules | `EXCLUDED`: total buy value equals total sell proceeds, so cash is unchanged. `INCLUDED`: total buy value equals sell proceeds plus all existing cash, so cash ends near zero at the latest available price. Guaranteed by the rounding rule in step 5 (buys truncated down, partial sells rounded up capped at the holding). |
| 7 | System (Agent) | Compute expected allocation | Computes `expectedAllocation` and `cashBalanceAfter` assuming trades fill at the estimated prices. |
| 8 | System (Agent) | Build the proposal | Creates a `RebalanceProposal` (`status: AWAITING_APPROVAL`) keyed by `conversationId`; any earlier pending proposal is `SUPERSEDED`. Returns it as a structured result to the Main Agent. Creating the proposal also supersedes any pending `TradeProposal` (`AWAITING_CONFIRMATION`). |
| 9 | System (Agent) | Present the proposal | The Portfolio Rebalancer presents a readable summary: current vs. target allocation, drift, the proposed sells then buys, the expected allocation, and the cash treatment, then asks the user to approve (SSE, agent-assistant-chat Flow B). The summary opens by stating the allocation source (Platform Recommended: equal weight across the tickers currently held; or User Specified) and states that figures are estimates at current prices. The reply ends with `[[choices: Approve | Decline]]`. |

### Postconditions

- A `RebalanceProposal` exists with `status: AWAITING_APPROVAL`.
- No `TradeProposal`, `Order`, or `LedgerEntry` has been created.

### Error Cases

| Scenario | Condition | Outcome |
|----------|-----------|---------|
| Already on target | No trade remains after rounding trade quantities (every delta rounds to zero) | No trades; the agent tells the user the account already matches the target. No proposal is awaiting approval, and any pending `RebalanceProposal` is `SUPERSEDED`. |
| Nothing to rebalance | `baseValue` is zero (e.g. `EXCLUDED` with no stock holdings, or no stock and no cash) | No proposal; the agent explains there is nothing to rebalance. Any pending `RebalanceProposal` is `SUPERSEDED`. |
| Price unavailable | Price for any involved ticker cannot be obtained | No proposal; the agent tells the user prices are unavailable and to try again. |
| Account not owned / not found | Ownership check fails or `accountId` does not resolve | The agent surfaces the error rather than answering from general knowledge. |
| Holdings or cash unavailable | The Portfolio `api/` call fails | The agent tells the user the portfolio couldn't be retrieved; no proposal. |

Price, holdings, and cash data-unavailable errors do not supersede any pending proposal.

---

## Flow D — Approve or Decline the Rebalance Proposal

The user reviews the plan and approves or declines it (first approval gate).

### Actors

- **Authenticated User**: A logged-in user replying in the popup.
- **System (Agent)**: The Main Agent and the Trade Executor.

### Preconditions

- A `RebalanceProposal` for the conversation is `AWAITING_APPROVAL` (Flow C).

### Steps

| # | Actor | Action | Description |
|---|-------|--------|-------------|
| 1 | Authenticated User | Approve or decline | Replies affirmatively (e.g. "yes, go ahead") or negatively (e.g. "no", "cancel"). Approval is for the whole plan; there is no partial approval. |
| 2a | System (Agent) | On approval | The proposal transitions to `APPROVED` and the Trade Executor builds the `TradeProposal` (Flow E). |
| 2b | System (Agent) | On decline | The proposal transitions to `DECLINED`; the agent confirms nothing was placed. No `TradeProposal` is created. |

### Postconditions

- Approved: the proposal is `APPROVED` and Flow E runs. Declined: the proposal is `DECLINED`; nothing further happens.

### Error Cases

| Scenario | Condition | Outcome |
|----------|-----------|---------|
| Ambiguous reply | The reply is neither a clear yes nor no | The agent asks the user to approve or cancel; the proposal stays `AWAITING_APPROVAL`. |
| No pending proposal | A confirmation arrives with no `AWAITING_APPROVAL` proposal | Treated as a new request; the agent asks what the user wants to do. |
| User modifies the request | The user changes allocation or cash treatment instead of approving | The flow restarts from Flow A or B; the earlier proposal is `SUPERSEDED` once a new one is created. |

---

## Flow E — Build the TradeProposal (second approval gate)

On approval, the Trade Executor turns the plan's trades into one `TradeProposal`. From here the existing trade-execution flows apply unchanged.

### Actors

- **Authenticated User**: A logged-in user confirming the trade proposal.
- **System (Agent)**: The Trade Executor sub-agent.

### Preconditions

- The `RebalanceProposal` is `APPROVED` (Flow D).

### Steps

| # | Actor | Action | Description |
|---|-------|--------|-------------|
| 1 | System (Agent) | Build the TradeProposal | The Trade Executor creates **one** `TradeProposal` (`source: REBALANCE`, `status: AWAITING_CONFIRMATION`) whose orders are the plan's `trades` as `MARKET` orders in the same order (sells before buys), scoped to the conversation's `accountId` and JWT-resolved `userId`, with one backend-generated `idempotencyKey` per order. Any earlier pending `TradeProposal` is `SUPERSEDED`. A user-request `TradeProposal` created later likewise supersedes a pending `RebalanceProposal` (see `domain/flows/agent-execute-trades.md` Flow A step 4). |
| 2 | System (Agent) | Stream for confirmation | Streams the order list and asks the user to confirm. |
| 3 | Authenticated User | Accept or decline as a whole | Confirms or declines the entire proposal. |
| 4 | System (Agent) | Execute and report | On confirmation, follows `domain/flows/agent-execute-trades.md` Flows B–D: orders execute one at a time, non-atomically, a rejection or error does not stop the rest, and a per-order report is streamed (Flow C). On decline, Flow E of that document applies. |

### Postconditions

- A `TradeProposal` exists with `source: REBALANCE`. If confirmed, each order was attempted once and the outcomes are reported; stale balance and holdings views are refreshed as in `agent-execute-trades` Flow C.
- Because execution is non-atomic, a rejected order (for example a sell failure that leaves a later buy underfunded) can leave the account partly rebalanced. This is reported per order; the user can request a new rebalance.

### Error Cases

| Scenario | Condition | Outcome |
|----------|-----------|---------|
| Order rejected or errors | Any single order fails at execution (e.g. insufficient funds, quantity exceeds holding) | Reported per order; remaining orders still execute (`agent-execute-trades` Flow B). |
| Prices moved | Execution-time prices differ from the plan's estimates | Orders fill at execution-time prices; the resulting allocation may differ slightly from `expectedAllocation`. |
| User declines TradeProposal | Negative reply | `TradeProposal` becomes `DECLINED`; nothing is placed. The `RebalanceProposal` remains `APPROVED`. |

---

## Events Emitted

- None from the `agent` domain. Orders placed through the Trade Executor emit `OrderFilledEvent` / `OrderRejectedEvent` from the Stock Trading domain exactly as in `domain/flows/agent-execute-trades.md`.

---

## Domain Models Involved

- **RebalanceProposal**: Created in Flow C; approved or declined in Flow D. Transient agent session state. See `domain/model/rebalance-proposal.md`.
- **TradeProposal**: Created in Flow E with `source: REBALANCE`; confirmed, executed, and reported via `agent-execute-trades`. See `domain/model/trade-proposal.md`.
- **Position**: Read via the Portfolio `api/` interface in Flow C. Fields used: `ticker`, `quantity`, plus live `currentPrice`. Never shared as an entity. See `domain/model/position.md`.
- **Account**: Cash `balance` and `currency` read in Flow C; `accountId` from the conversation scopes the whole rebalance. Reference by ID only. See `domain/model/account.md`.
- **MarketDataSnapshot**: Latest prices for held and target tickers. See `domain/model/market-data-snapshot.md`.
- **Order**: One created per confirmed trade via the Stock Trading `api/` interface. See `domain/model/order.md`.
- **AgentConversation**: Provides `conversationId`, `accountId`, and the session holding both proposals. See `domain/model/agent-conversation.md`.
- **Session**: `userId` is resolved from the JWT and passed to every tool call; the agent cannot substitute another user or account.
