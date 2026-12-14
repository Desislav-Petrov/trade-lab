# Decision: Inline choice marker for clickable assistant replies, and SSE whitespace fidelity

**Date:** 2026-12-14  
**Status:** accepted

## Context

GitHub issue #253 ("Improve agent output") reported three problems with the assistant popup:

1. Replies contained "spelling mistakes" (`isthe`, `eachstock`, `shares2.`, `BUY738.9504`) and the markdown table rendered as raw text. The cause is the frontend SSE parser (`queryAgent.ts`), which trimmed every `data:` payload. That removed leading spaces and newlines from streamed chunks, and dropped chunks that were bare numbers.
2. The user had to type "yes" / "no" for every approval question.
3. Choosing **Platform Recommended** made the agent answer that no allocation was provided. The Main Agent was expected to hand a structured `targetAllocation` to the Portfolio Rebalancer through the conversation, and that hand-off was unreliable. The plan also did not say that it was the platform-recommended allocation.

For (2), the product owner ruled out tools, new SSE event types and other extra machinery. The agent itself must state, in its reply text, the options the user can choose from.

## Decision

1. **SSE parsing preserves whitespace.** The client strips exactly one leading space after `data:` (per the SSE specification), never trims a chunk, and treats non-string JSON payloads (for example a bare number) as literal text.
2. **Inline choice marker.** Whenever an agent asks the user to make a choice, the **last line** of its reply is a marker in exactly this form:

   ```
   [[choices: Option A | Option B]]
   ```

   Options are separated by `|`. Each option's label is also the exact message sent when the user clicks it. There is no tool, no extra SSE event and no API contract change: the marker is ordinary reply text.
3. **Frontend rendering.** The assistant popup removes the marker from the displayed text (including a partially streamed marker) and, when the marker is on the final assistant turn of the transcript and streaming has finished, shows one button per option below the message. Clicking a button sends its label through the normal send path. The buttons disappear once the user replies (by click or by typing). Typing remains available at all times.
4. **Standard options per prompt**, instructed to the agents:
   - Allocation mode (Main Agent): `[[choices: Platform Recommended | User Specified]]`
   - Cash treatment (Portfolio Rebalancer): `[[choices: Yes | No]]` (Yes = exclude cash, as before)
   - Rebalance plan approval (Portfolio Rebalancer): `[[choices: Approve | Decline]]`
   - Trade proposal confirmation (Trade Executor): `[[choices: Confirm | Decline]]`
   - The same marker is repeated when the agent re-asks after an ambiguous reply.
5. **Platform Recommended is resolved by the platform, not handed over by the model.** `calculateRebalance` accepts an omitted or empty `targetAllocation`. For `PLATFORM_RECOMMENDED` the backend always derives the equal-weight allocation across the tickers currently held (`TargetAllocationService.resolvePlatformRecommended`) and ignores any model-supplied weights; fewer than two held tickers returns an `insufficient_holdings` error. For `USER_SPECIFIED` a non-empty canonical `targetAllocation` is still required. The Main Agent therefore delegates immediately on Platform Recommended and only calls `resolveTargetAllocation` to validate User Specified weights. This amends Decision 2 of `2026-12-13-portfolio-rebalancer-sub-agent.md` ("allocation is resolved before the rebalancer is invoked") for the platform-recommended mode only.
6. **Plan states its allocation source.** The rebalance plan opens by stating the allocation mode: Platform Recommended (equal weight across the tickers currently held) or User Specified.

## Consequences

- Reliability depends on the model following the instruction. If it omits the marker, the user can still type a reply; nothing breaks.
- A marker the model mangles is shown as text. The parser only accepts the exact format on the last line.
- The conversation summary and ADK history will contain the marker text; this is harmless.
- Updated docs: `domain/flows/agent-assistant-chat.md`, `domain/flows/agent-rebalance-portfolio.md`, `domain/flows/agent-execute-trades.md`, `standards/frontend.md`.
- No change to `services/contract/agent-openapi.yaml`.
