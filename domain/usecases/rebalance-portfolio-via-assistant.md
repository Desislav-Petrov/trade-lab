# Use Case: Rebalance Portfolio via the AI Assistant

## Goal
An authenticated user asks the AI Assistant to rebalance their portfolio towards a target allocation, reviews and approves the calculated plan, then confirms the resulting trades and receives a per-order report.

## Actor
Authenticated User — a logged-in user in the Trade Lab AI Assistant popup. The rebalance applies to the single account carried on the conversation.

## Screen
- **Widget/Popup:** The existing "Trade Lab AI Assistant" popup (see `domain/usecases/chat-with-ai-assistant`). No new screen — the whole journey happens in chat.
- **Entry point:** The user types a rebalance request in the popup.

## Trigger
The user sends a message asking to rebalance their portfolio (e.g. "rebalance my portfolio").

## Domain Models
- `domain/model/rebalance-proposal`
- `domain/model/trade-proposal`
- `domain/model/position`
- `domain/model/account`
- `domain/model/order`
- `domain/model/agent-conversation`

## Flows
- `domain/flows/agent-rebalance-portfolio` (Flow A — Choose and Resolve the Target Allocation)
- `domain/flows/agent-rebalance-portfolio` (Flow B — Choose Cash Treatment)
- `domain/flows/agent-rebalance-portfolio` (Flow C — Calculate the Rebalance Proposal)
- `domain/flows/agent-rebalance-portfolio` (Flow D — Approve or Decline the Rebalance Proposal)
- `domain/flows/agent-rebalance-portfolio` (Flow E — Build the TradeProposal)
- `domain/flows/agent-execute-trades` (Flows B–E — confirm, execute, report, decline)

## Happy Path
1. The user asks the assistant to rebalance. The Main Agent asks how to determine the target allocation: **Platform Recommended** (equal weight across current holdings) or **User Specified**.
2. The user picks one; for User Specified they supply weights. The agent validates them (total 100%, supported tickers, no duplicates).
3. After the allocation is resolved, the Portfolio Rebalancer asks whether to exclude cash from the reallocation (Yes/No).
4. The Portfolio Rebalancer calculates the plan from current holdings, prices, and the target. The agent streams it: current vs. target allocation, drift, proposed sells then buys, and the expected allocation (an estimate at current prices).
5. The user approves the plan.
6. The Trade Executor builds one trade proposal from the plan's trades and asks the user to confirm.
7. The user confirms the whole proposal.
8. Orders execute one at a time; a rejection or error on one does not stop the rest.
9. The agent streams a per-order report and summary, and the frontend refreshes balance and holdings views.

## Failure Scenarios
| Scenario | Outcome |
|---|---|
| Weights do not total 100%, unsupported ticker, duplicate ticker, or incomplete input | No proposal; the agent asks the user to correct or clarify. |
| Platform Recommended with fewer than two held tickers | No proposal; the agent explains and offers User Specified. |
| Unclear Yes/No on cash | The Portfolio Rebalancer re-asks; nothing is calculated. |
| Account already on target, or nothing to rebalance | The agent says so; no trades are proposed. |
| Price, holdings, or cash data unavailable | The agent tells the user; no proposal. |
| User declines the rebalance plan | Plan is declined; no trade proposal is created and nothing is placed. |
| User declines the trade proposal | Trade proposal is declined; nothing is placed. |
| Ambiguous approval or confirmation reply | The agent asks the user to confirm or cancel; nothing proceeds. |
| An order is rejected or errors at execution | Reported per order; remaining orders still execute; the account may end partly rebalanced. |
| Unauthenticated request (HTTP 401) | Frontend redirects to `/login`. |

## Out of Scope
- Executing trades from the rebalancer — it is read-only; execution belongs to the Trade Executor.
- Atomic / all-or-nothing execution — only user acceptance is all-or-nothing; orders still settle independently.
- Partial approval of a plan or trade proposal.
- Allocation strategies other than Platform Recommended and User Specified (the design is extensible; others need their own docs).
- Platform Recommended buying assets the user does not already hold.
- Cash as a target asset, cross-account rebalancing, and non-`MARKET` orders.
- Scheduled, recurring, threshold-triggered, or conditional rebalancing.
- Durable history of rebalance proposals — they are transient agent session state.
