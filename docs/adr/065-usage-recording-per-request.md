# ADR-065: Usage Recording per Request

## Status

Accepted (2026-12-12) — implemented in CLD-3135. Supersedes the recording mechanism of ADR-013 (a LangChain4j
`ChatModelListener`, `AIMetricsListener`) and its budget counters; the rest of ADR-013 (tables, units, `CostGuard`)
stands.

## Date

2026-12-11

## Deciders

Cloudempiere AI Team

## Context and Problem Statement

ADR-013 chose a `ChatModelListener` that writes `AIG_UsageMetrics`. It was never registered: only the streaming chat
recorded usage, with an inline call and hard-coded prices; the synchronous chat, `execute` and the tool rounds of a
request recorded nothing, and `AIG_ModelPricing` was never read. `AIG_Budget` counters were raised per request by the
cost truncated to whole cents, so requests under one cent (most of them) never counted, and each server node raised
its own copy.

Two facts rule out the listener:

- Chat models are cached per provider (`LangChain4jProviderFactory.getOrCreate`) and shared by every user and tenant.
  A listener on that instance has no request context (user, role, session), and one added per request would leak
  into every other request.
- One user request is several model calls when the model uses tools. A listener sees each call, not the request.

## Decision Drivers

- One row per user request, with user, role, tenant, provider, model, tokens, cost and latency.
- Every chat path records, and a new path cannot forget it silently.
- Prices are data (`AIG_ModelPricing`), not code.
- Budgets see the same numbers on every node.

## Considered Options

1. `ChatModelListener` on the cached model (ADR-013).
2. A per-request wrapper around the cached model that adds up the tokens of all its calls, recorded once per request.
3. Record inside each agent method by hand.

## Decision Outcome

**Chosen option: 2.**

- `UsageCountingChatModel` wraps the cached `ChatModel` for one request and adds up input and output tokens of every
  call, tool rounds included, and keeps the model name the provider reports.
- `UsageRecorder.record()` writes one `AIG_UsageMetrics` row per request. It never throws: a failure is logged and
  the answer still goes out. The synchronous paths record in `finally`, so a request that fails after some model calls
  (a tool error, a timeout) still records the tokens paid for; a request no model call answered records nothing.
- Streaming takes the tokens from the final `ChatResponse`: LangChain4j 1.20 adds up the token usage of all tool
  rounds into it (`AiServiceStreamingResponseHandler` calls `TokenUsage.sum`). A stream that ends in an error records
  nothing, because the provider reports no usage for it.
- `ModelPrices` prices the request from `AIG_ModelPricing`: active, tenant or System (tenant wins), `ValidFrom` not in
  the future, provider empty or equal, `ModelName` equal to the model or a prefix of it (longest wins). No matching
  row → the built-in list prices that were hard-coded before. Prices are USD per million tokens; cost is stored in
  microdollars, rounded up.
- `MAIBudget.refreshFromUsage()` sets `CurrentDailyAmt` / `CurrentMonthlyAmt` from the sum of the stored rows in the
  budget's scope, rounded up to cents, on a copy loaded from the database (budgets are cached and shared by parallel
  requests). `CostGuard.checkBudget()` and `getBudgetStatus()` call it, so every node checks the same numbers. The
  per-request `addUsage()` counter is removed.
- The MCP server (ADR-003) runs tools and calls no chat model, so it records nothing. Embedding tokens (RAG search,
  on chat and MCP) are not recorded yet; they belong to the RAG work (CLD-3136). *Update 2026-12-12: recorded since
  CLD-3136, see ADR-066.*

### Rules for agents

- DO wrap the model of every new chat path in `UsageCountingChatModel` and call `UsageRecorder.record()` once after
  the request, as `AIService.recordUsage()` does.
- DO add prices as `AIG_ModelPricing` rows, not in Java.
- DON'T register a `ChatModelListener` on a cached model for usage; it has no request context.
- DON'T write `AIG_Budget` counters directly; they are derived from `AIG_UsageMetrics`.

### Consequences

- Good: one row per request on every chat path; sub-cent requests add up; prices change without a release; budgets
  agree across nodes.
- Bad: each budget check runs two `SUM` queries over today's and this month's rows of the scope. Fine at current volume;
  an index on `AIG_UsageMetrics (AD_Client_ID, RequestTimestamp)` is the first step if it is not.
- Bad: `C_Currency_ID` of a pricing row is not converted; prices are taken as USD.

### Confirmation

- `UsageCountingTest` (unit): a request with one tool round makes two model calls and is counted as one total.
- `UsageRecorderTest` (integration, Garden World): one request writes one row, priced from a pricing row matched by
  prefix, and the user's budget follows.

## More Information

- ADR-013 Observability and Cost Tracking (tables, units, `CostGuard`)
- CLD-3135
