# RebalanceProposal

## Overview

Represents a portfolio rebalancing plan that the Portfolio Rebalancer sub-agent has calculated for one account and presented to the user for approval. It is the first of two approval gates in the rebalance journey: the user approves the *plan* (current vs. target allocation, drift, and the trades needed to close it). Only after approval does the Trade Executor turn the plan's trades into a `TradeProposal`, which the user must confirm separately before any order is placed. A `RebalanceProposal` never places orders.

It is held as agent session state within the `agent` domain, keyed by the conversation's `conversationId` (the same ADK session that carries `TradeProposal`). It is transient: created when the rebalancer returns its result, consumed when the user approves or declines, and superseded if the user requests a new rebalance. It is never exposed to other domains. See `domain/flows/agent-rebalance-portfolio.md` and `decisions/2026-12-13-portfolio-rebalancer-sub-agent.md`.

## Properties

| Field | Type | Required | Description |
|-------|------|:--------:|-------------|
| conversationId | uuid | yes | The conversation this proposal belongs to; the session key. |
| userId | uuid | yes | The authenticated user. Resolved server-side from the JWT — never from the request body. |
| accountId | uuid | yes | The single account carried on the conversation. The rebalance applies to this account only. |
| allocationMode | enum | yes | `PLATFORM_RECOMMENDED` \| `USER_SPECIFIED`. Records how `targetAllocation` was produced; the calculation itself does not depend on it. Extensible with future strategies. |
| cashTreatment | enum | yes | `INCLUDED` \| `EXCLUDED`. `EXCLUDED`: cash is untouched. `INCLUDED`: all cash is deployed. Cash is never a target asset. |
| targetAllocation | list | yes | Validated target: items of `ticker` and `weight` (decimal, `0 < weight ≤ 1`). Weights total exactly `1` (100%). Tickers are unique and supported. |
| baseValue | decimal | yes | The value the weights apply to: total current stock value when `EXCLUDED`; total current stock value plus cash `balance` when `INCLUDED`. |
| currentAllocation | list | yes | Currently held tickers (`quantity > 0`): `ticker`, `quantity`, `currentPrice`, `currentValue`, `weight` (`currentValue / baseValue`). |
| allocationDrift | list | yes | Per ticker (held or target): `currentWeight`, `targetWeight`, `drift` (`currentWeight − targetWeight`). |
| trades | list | yes | Ordered proposed trades: `ticker`, `side` (`BUY` \| `SELL`), `quantity`, `estimatedPrice`, `estimatedValue`. All `SELL` lines precede all `BUY` lines. May be empty (already on target): an empty list means no trade remained after rounding, and no proposal is left awaiting approval. |
| expectedAllocation | list | yes | Estimated allocation after the trades at proposal-time prices: `ticker`, `weight`. |
| cashBalanceBefore | decimal | yes | Account cash balance at calculation time. |
| cashBalanceAfter | decimal | yes | Estimated cash balance after the trades. Equals `cashBalanceBefore` when `EXCLUDED`; approximately zero when `INCLUDED`. |
| currency | enum | yes | The account's base currency: `USD` \| `GBP` \| `EUR`. |
| status | enum | yes | `AWAITING_APPROVAL` \| `APPROVED` \| `DECLINED` \| `SUPERSEDED`. Set to `AWAITING_APPROVAL` on creation. |
| createdAt | datetime | yes | Timestamp the proposal was created. |
| updatedAt | datetime | yes | Timestamp of the last status change. |

## Behaviors

- **Calculate**: The Portfolio Rebalancer reads the account's priced holdings and cash, computes `baseValue`, target values, drift, and the buy/sell trades, and returns a `RebalanceProposal` with `status: AWAITING_APPROVAL`. See `domain/flows/agent-rebalance-portfolio.md` — Flow C for the calculation rules. It never places orders.
- **Approve**: On an affirmative chat reply, transitions to `APPROVED` and hands its `trades` to the Trade Executor, which builds a `TradeProposal` (`source: REBALANCE`).
- **Decline**: On a negative reply or explicit cancel, transitions to `DECLINED`. No `TradeProposal` is created and nothing is placed.
- **Supersede**: Newer intent wins, within one conversation. A pending (`AWAITING_APPROVAL`) proposal transitions to `SUPERSEDED` when (a) a new `RebalanceProposal` is created for the conversation, (b) a recalculation ends in "already on target" or "nothing to rebalance" (no new proposal is created), or (c) a user-request `TradeProposal` (`source: USER_REQUEST`) is created. Conversely, creating a `RebalanceProposal` supersedes any pending `TradeProposal` (`AWAITING_CONFIRMATION`). Data-unavailable errors (prices, holdings, or cash unavailable) supersede nothing.

## Events

_No domain events are emitted. `RebalanceProposal` is session state internal to the `agent` domain._

## Relationships

- **TradeProposal** (`one-to-zero-or-one`): An `APPROVED` proposal yields at most one `TradeProposal` with `source: REBALANCE` carrying the same trades. See `domain/model/trade-proposal.md`.
- **AgentConversation** (`reference`): Belongs to one conversation via `conversationId` and targets that conversation's `accountId`. See `domain/model/agent-conversation.md`.
- **Position** (`reference`): Current holdings are read via the Portfolio `api/` interface; the `agent` domain never holds `Position` entities. See `domain/model/position.md`.
- **Account** (`reference`): Cash `balance` and `currency` are read via the Portfolio/Ledger `api/` path; reference by ID only. See `domain/model/account.md`.
- **MarketDataSnapshot** (`reference`): Latest available prices used for valuation and trade sizing, including tickers not yet held. See `domain/model/market-data-snapshot.md`.

## Business Rules

- Created only for an authenticated user; `userId` is always resolved from the JWT, never from the body.
- The proposal is read-only with respect to the platform: creating, approving, or declining it never creates an `Order` or `LedgerEntry`.
- `targetAllocation` weights must total exactly 100%; tickers must be supported and unique. An invalid allocation never reaches the rebalancer.
- Cash is never a target asset. With `EXCLUDED`, cash is untouched and total buy value never exceeds total sell proceeds. With `INCLUDED`, all cash is deployed at the latest available price.
- A held ticker absent from the target has a target weight of 0 and is sold in full. A target ticker not currently held is bought as a new position.
- Trade quantities may be fractional and are rounded to 4 decimal places, matching the scale-4 storage of `Order.quantity` and `Position.quantity`: a `BUY` quantity is truncated down; a partial `SELL` quantity is rounded up but capped at the held quantity; a full sell (held ticker absent from the target) uses the exact held quantity; a trade whose quantity is 0 after rounding is dropped. Quantities are therefore always > 0 and never exceed the held quantity, and total buy cost never exceeds total sell proceeds (`EXCLUDED`) or sell proceeds plus cash (`INCLUDED`). Intermediate divisions use high-precision `BigDecimal` (`MathContext.DECIMAL128`) before the final scale-4 rounding.
- `estimatedPrice` is the latest available price at calculation time; actual fills occur at execution-time prices, so `expectedAllocation` and `cashBalanceAfter` are estimates.
- At most one `RebalanceProposal` per conversation is `AWAITING_APPROVAL` at a time.
- Rules for superseding follow `decisions/2026-12-13-portfolio-rebalancer-sub-agent.md` (Amendment).
- Approval is all-or-nothing: the user cannot approve a subset of `trades`.
- It is transient session state; it is not a durable record and is not exposed to other domains.
