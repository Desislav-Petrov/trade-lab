# Decision: No default values for secrets and API keys in production config

**Date:** 2026-12-14
**Status:** accepted

## Context

`application.yml` shipped placeholder defaults for credentials (`FINNHUB_API_KEY:demo`,
`JWT_SECRET:dev-only-secret-...`, `*_CLIENT_ID/SECRET:not-configured`, and an empty
agent API key). A misconfigured deployment would start "successfully" with a publicly
known JWT signing secret or non-working credentials.

## Decision

1. `application.yml` declares no defaults for `JWT_SECRET`, `GOOGLE_CLIENT_ID`,
   `GOOGLE_CLIENT_SECRET`, `GITHUB_CLIENT_ID`, `GITHUB_CLIENT_SECRET`, `FINNHUB_API_KEY`
   and `GOOGLE_API_KEY`/`GEMINI_API_KEY`. An unset variable fails startup with a
   placeholder-resolution error. Blank agent / Finnhub keys are also rejected.
2. Test values live in `src/test/resources/application.yml` only.
3. `docker-compose.yml` uses `${VAR:?...}` so compose refuses to run when they are missing;
   `.env.example` and the README list them as required.

## Consequences

Local `bootRun` now requires these environment variables to be exported.
