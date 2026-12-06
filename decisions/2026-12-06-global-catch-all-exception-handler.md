# Decision: Catch-all exception handler and service-level pagination validation

**Date:** 2026-12-06
**Status:** accepted
**Relates to:** GitHub issue #241

## Context

`GlobalExceptionHandler` had no handler for unexpected exceptions. Invariant
violations thrown as `IllegalStateException` (e.g. `LedgerService.recordTransaction`
on a would-be negative balance, `MarketDataFeedService.getCurrentPrice` on a cache
miss) reached the client as the container's default 500 response, which can
include internal messages. `PortfolioQueryService.getFillHistory` built a
`PageRequest` without validating `page`/`size`, silently capping `size` and
surfacing Spring's own `IllegalArgumentException` message for a negative `page`.

## Decision

1. `GlobalExceptionHandler` gains `@ExceptionHandler(Exception::class)`. Anything
   not matched by a more specific handler is logged (with stack trace) server-side
   and returned as `500 {"status":500,"error":"Internal server error","details":["An unexpected error occurred."]}`.
   The original exception message is never sent to the client.

2. The catch-all would otherwise turn standard Spring MVC client errors (missing
   request parameter, unsupported method, malformed body, ...) into 500s, because
   `@ControllerAdvice` handlers run before Spring's default resolvers. The handler
   therefore keeps their intended status:
   - exceptions implementing `org.springframework.web.ErrorResponse` keep their own
     status and safe `detail`;
   - `HttpMessageNotReadableException` maps to 400;
   - Spring Security `AccessDeniedException` / `AuthenticationException` are rethrown
     so the security filter chain keeps handling them.
   The response uses the standard `ErrorResponse` shape in all cases.

3. `IllegalStateException` from the ledger and market-data invariants stays a
   sanitized 500: these are programming/data-integrity errors, not client errors,
   and no new domain exception types are introduced.

4. `PortfolioQueryService.getFillHistory` validates its own inputs (`page >= 0`,
   `size` in `1..100`) with `require`, producing a 400 via the existing
   `IllegalArgumentException` handler. The previous silent cap of `size` to 100 is
   removed, matching the OpenAPI contract (`minimum: 1`, `maximum: 100`).
