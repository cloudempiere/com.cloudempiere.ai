# ADR-060: Application Dictionary Schema Cache

## Status

Implemented

## Date

2026-03-11

## Deciders

- Development Team

## Amendment 2026-12-11 (CLD-3139)

The map is now a `CCache<String, ADTableMeta>` on `AD_Column` (`ADSchemaCache.java`), no longer a plain
`ConcurrentHashMap`. The reason given below for avoiding `CCache` does not hold: the singleton is created when
`ERPTools` first uses it, which is after server start and inside the OSGi runtime, so `CacheMgt` registration works.
Effect: iDempiere's Cache Reset and any `AD_Column` change clear the cache (string keys, so a record reset clears all),
and the next lookup reloads it. The 30-minute TTL stays. The "No `ICacheReset` integration" gap below is closed.

## Context and Problem Statement

The AI plugin's `ERPTools` class queries the iDempiere database on every tool call without any cached knowledge of the Application Dictionary schema. When the LLM needs to write SQL, it either guesses table/column names (causing hallucinations) or must first call `getTableMetadata()` as a separate round-trip, adding latency and token cost.

The **idempiere-hub** microservices project solved this with `SchemaCache` (ADR-024). This ADR adapts the same pattern for the OSGi/iDempiere Java 11 runtime.

### Problems Solved

1. **Hallucinated table names** — LLM references non-existent tables; errors only discovered at query execution
2. **Hallucinated column names** — LLM guesses column names that don't exist in the target table
3. **Invalid JOIN syntax** — LLM generates comma-joins with ON clauses, or ON without parentheses, which `AccessSqlParser` cannot parse
4. **Tableless queries** — LLM generates `SELECT CURRENT_DATE` which crashes `SecureDatabaseQueryExecutor`
5. **Extra round-trips** — LLM calls `getTableMetadata()` before every SQL query (slow, token-expensive)
6. **Cryptic errors** — Bad SQL produces confusing DB errors instead of actionable guidance

### Java Version Constraint

The AI plugin runs on **Java 11** (iDempiere v10 requirement). All code avoids Java 17+ features (records, sealed classes, text blocks). See [ADR-035](035-java-version-strategy.md).

## Decision Outcome

**In-memory `ConcurrentHashMap` singleton with 30-minute TTL**, loaded lazily from `AD_Table` + `AD_Column` on first use. Chosen over `CCache` + `ICacheReset` because `CCache` requires OSGi registration and iDempiere context at startup, which is unavailable before the first user session.

## Architecture

### Components

```
ADSchemaCache                     singleton, ConcurrentHashMap, 30-min TTL
  └── ADTableMeta                 one per AD_Table (name, accessLevel, isView)
        └── ADColumnMeta          one per AD_Column (name, type, FK, isKey)
```

### Cache Loading

- **Trigger**: Lazy — loaded on first call to `ensureLoaded()` (inside `tableExists()`, `getTableMetadata()`, `getAllTables()`, `suggestTable()`)
- **Source**: `AD_Table` + `AD_Column` where `IsActive = 'Y'` and `ColumnSQL` is empty, ordered by `SeqNo`. Virtual columns (non-empty `ColumnSQL`, same rule as `MColumn.isVirtualColumn()`) are left out: the database has no such column, so advertising them made the model write SQL PostgreSQL rejects, e.g. `M_ProductPrice.ValidFrom` (CLD-2427)
- **TTL**: 30 minutes. Checked on each `ensureLoaded()` call; reloads if expired
- **Thread safety**: `synchronized` on `ensureLoaded()` + `loadSchema()`; reads use `ConcurrentHashMap`
- **Size**: ~1934 tables, ~52141 columns, loads in ~200–300ms

```java
// Lazy-load trigger
public synchronized void ensureLoaded() {
    long now = System.currentTimeMillis();
    boolean needsLoad = cache.isEmpty()
        || (lastLoadedTime == 0)
        || ((now - lastLoadedTime) > CACHE_TTL_MINUTES * 60 * 1000L);
    if (needsLoad) loadSchema();
}
```

### Lookup API

| Method | Complexity | Purpose |
|---|---|---|
| `tableExists(name)` | O(1) | Pre-execution table check |
| `getTableMetadata(name)` | O(1) | Full table + column info |
| `getAllTables()` | O(1) | Table listing (no DB round-trip) |
| `suggestTable(misspelled)` | O(n) | Levenshtein fuzzy match |
| `ADTableMeta.hasColumn(name)` | O(1) | Column existence check |
| `ADTableMeta.findSimilarColumns(name)` | O(n) | Levenshtein fuzzy match |
| `getCacheSize()` | O(1) | Diagnostics |
| `getLastLoadedTime()` | O(1) | Diagnostics |

### Fuzzy Matching Threshold

Levenshtein threshold is **proportional** to avoid nonsensical suggestions:

```java
// Tables:  max(2, min(4, name.length() / 3))
// Columns: max(2, min(3, name.length() / 3))
```

Example: `C_UOM_ID` (8 chars) → threshold = 2. `AD_Org_ID` has distance 5 — not suggested. A genuine typo like `C_UOM_OD` has distance 1 — suggested.

## Validation Pipeline

Every `ERPTools.queryDatabase()` call runs through `validateTablesInSql()` before reaching `SecureDatabaseQueryExecutor`:

```
SQL from LLM
    │
    ├─ 1. No FROM clause?
    │     → "Query has no FROM clause. Use getTableMetadata() first."
    │
    ├─ 2. Comma-join + ON clause?  e.g. "FROM t1, t2 ON t1.id = t2.id"
    │     → "Invalid JOIN syntax. Use explicit JOIN...ON (condition)."
    │
    ├─ 3. ON without parentheses?  e.g. "JOIN t ON a.col = b.col"
    │     → "ON conditions must be wrapped in parentheses."
    │       (AccessSqlParser requirement — strips ON clauses by finding ')')
    │
    ├─ 4. Table not in cache?
    │     → "Table 'X' does not exist. Did you mean: [suggestions]"
    │
    └─ 5. alias.column not in table?
          → "Column 'X' does not exist in 'Table'.
             Available columns: [key+FK cols], other: [rest]"
```

Column validation resolves aliases to tables by parsing FROM/JOIN clauses first, then checks every `alias.column` reference. The FROM/JOIN patterns start at a word boundary, so a column such as `ValidFrom` in `SELECT ValidFrom FROM t` is not read as a FROM clause (CLD-2427).

## Error Enrichment

All errors from `queryDatabase` include `schemaHints` so the LLM can self-correct without a separate `getTableMetadata` call:

```json
{
  "error": true,
  "message": "ON conditions must be wrapped in parentheses...",
  "schemaHints": {
    "tables": [
      {
        "tableName": "M_InOut",
        "keyAndFkColumns": ["M_InOut_ID", "C_BPartner_ID", "M_Warehouse_ID"],
        "otherColumns": ["DocumentNo", "MovementDate", "PickDate", "DocStatus"]
      }
    ],
    "hint": "Use exact column names above for follow-up queries."
  }
}
```

Successful responses also include `schemaHints` alongside `rows` for follow-up query context.

### Errors from the database

Validation cannot catch everything, so the database is the last check. When PostgreSQL rejects the SQL itself (SQLState class 42 except 42501, 22 or 21), `SecureDatabaseQueryExecutor` returns a failed result with the database's first message line and logs one WARNING line; connection errors, timeouts and privilege errors still throw (CLD-2427). `ERPTools` treats the failed result like a validation failure: it counts toward the retry limit and returns `schemaHints`. For `column … does not exist` it also names the table behind the alias, close column names and the table's columns (`ERPTools.enrichDatabaseError`, ported from clde-hub `QueryToolLogic.enhanceErrorMessage`):

```
ERROR: column pp.validfrom does not exist. Column 'validfrom' does not exist in table 'M_ProductPrice'.
Available columns in M_ProductPrice: [M_ProductPrice_ID, M_PriceList_Version_ID, ...], other: [PriceList, PriceStd, ...]
```

Before, the executor logged SEVERE with a stack trace and threw, the retry loop was skipped, and the model only saw "Query execution failed".

## Retry Suppression

`ERPTools` tracks consecutive `queryDatabase` failures per conversation instance:

- **Failures 1 to (MAX-1)**: error + schema hints returned to LLM only — no UI event fired (`fireToolError` suppressed). LLM self-corrects silently.
- **Failure at MAX** (default 6): `fireToolError` fires once with a user-facing message; `QueryAttemptsExhaustedException` is thrown to terminate the agent. LangChain4j returns a tool's exception to the model as text unless a `ToolExecutionErrorHandler` is configured, so every agent with `ERPTools` uses `ERPTools.TOOL_ERROR_HANDLER`, which rethrows this exception and returns any other error as text (CLD-2427).

```java
private int queryFailureCount = 0;
private static final int MAX_QUERY_FAILURES = 6;
```

The user sees one clean terminal message instead of a stream of failed attempts.

## Tool Description Guidance

`@Tool` on `queryDatabase` explicitly instructs the LLM:

> "IMPORTANT: Call getTableMetadata() for each table BEFORE writing SQL to discover exact column names. ON conditions MUST be wrapped in parentheses: JOIN t ON (a.col = b.col)."

## Logging

All validation events logged at `WARNING` level (visible in Eclipse console per project convention):

```
[SCHEMA-VALIDATE] SQL: SELECT ...
[SCHEMA-VALIDATE] Tables found in SQL: [M_InOut, C_BPartner]
[SCHEMA-VALIDATE] All tables OK: [M_InOut, C_BPartner]
[SCHEMA-VALIDATE] REJECTED ON-without-parens: ...
[QUERY-FAIL 2/6] Column 'X' does not exist...
ADSchemaCache loaded: 1934 tables, 52141 columns in 217ms
```

## Deviations from Original Design

The original ADR proposed:
- `CCache` + `ICacheReset` + `@Component` — **not implemented** (requires OSGi context at startup)
- `ADRelation` class for FK relationships — **not implemented** (FK stored as `foreignTable` string on `ADColumnMeta`)
- Translation support (`AD_Table_Trl` join) — **not implemented**
- `entityType` field — **not implemented**
- Phase 3 RAG wiring — **not implemented**

## Proactive Schema Consultation (Option C)

### Problem

The validation pipeline (above) is **reactive**: it catches bad SQL after the LLM has already generated it. Even with schema hints in error responses, the LLM may take 3–5 attempts to produce valid SQL, because it starts each conversation with no knowledge of the actual schema.

### Design: Two-Step Tool Contract

Introduce a `prepareQuery(String[] tableNames)` `@Tool` in `ERPTools` that forces the LLM to declare which tables it intends to query **before** writing SQL:

```
Step 1: LLM calls prepareQuery(["M_InOut", "C_BPartner"])
        → Returns full schema for those tables (columns, types, FKs)
        → Stores table names in Set<String> preparedTables (instance field)

Step 2: LLM calls queryDatabase(sql)
        → Checks if tables in SQL are in preparedTables
        → If any table was NOT prepared: returns error with schema + instruction to call prepareQuery first
        → If all tables prepared: executes query
```

This shifts the pattern from:
```
LLM guesses SQL → validate → fail → retry (repeat)
```
to:
```
LLM calls prepareQuery → receives real columns → writes correct SQL → executes
```

### Implementation Notes

- `preparedTables` is a `Set<String>` on the `ERPTools` instance (per-conversation, not static)
- `prepareQuery` accepts an array of table names, fetches each from `ADSchemaCache`, and returns a compact schema summary (key columns, FK columns, other columns)
- `queryDatabase` compares tables extracted from SQL against `preparedTables`; if any are missing, returns `{"error": true, "message": "Tables not prepared: [X, Y]. Call prepareQuery first.", "schemaHints": {...}}`
- `@Tool` description on `queryDatabase` is updated to reference `prepareQuery` as the required prerequisite

### Enforcement: Soft vs Hard

**Current (Soft):** LLM-guided only. The error message nudges the LLM to call `prepareQuery` first, but there is no framework-level enforcement. A non-compliant or weaker LLM can still bypass it and call `queryDatabase` directly, falling back to the existing validation pipeline.

**Known limitation with weaker models:** Smaller or less instruction-following LLMs may ignore the `prepareQuery` requirement entirely — especially when the user's question is simple ("How many orders do we have?"). In those cases the soft contract degrades gracefully: the LLM calls `queryDatabase` directly, existing validation runs, and schema hints are returned in error responses as before.

### Future: Hard Enforcement (LangChain4j 1.x)

LangChain4j **0.35.0** (current, Java 11) does not support `toolChoice` or forced tool ordering in `AiServices`. Framework-level enforcement is not possible.

When the project upgrades to **Java 17 + LangChain4j 1.x** (see [ADR-035](035-java-version-strategy.md)):

```java
// Future: force prepareQuery before any queryDatabase call
AiServices.builder(ERPAgent.class)
    .toolChoice(ToolChoice.required("prepareQuery"))  // not available in 0.35.0
    ...
```

At that point, soft Option C can be hardened: `prepareQuery` can be made mandatory for any agentic SQL generation flow, eliminating the LLM compliance dependency entirely.

### Revised 2026-10-28 (CLD-2435): `prepareQuery` is optional

Measured on v14 with Bedrock Sonnet 4.5, every model round trip costs 2–6 s, so the enforced two-step contract made
the simplest question slow: "Retrieve the last order created in the system" took ~5 round trips and 16–19 s
(`prepareQuery`, a rejected or narrow query, then one lookup per referenced record). Hard enforcement (above) would
make every question pay the extra round trip, so it is dropped.

- `queryDatabase` no longer checks `preparedTables` (removed); `validateTablesInSql` and the error enrichment still
  check tables and columns against the dictionary, and a failed query returns the exact columns.
- `prepareQuery` stays as an optional tool for tables the model is unsure about.
- The schema shows every reference with its target table and that table's name columns
  (`C_BPartner_ID -> C_BPartner (name: Value, Name)`). References follow `AD_Ref_Table` for Table/Search columns,
  else the `<Table>_ID` name rule for TableDirect/Table/Search (as clde-hub `ADContextService`); name columns are
  `AD_Column.IsIdentifier`. Before, only TableDirect columns counted as references.
- The `queryDatabase` description asks for one query that JOINs referenced tables for names, and gives an example
  (document type via `C_DocTypeTarget_ID`, DocStatus codes).

Result: the same question in one query and 2 round trips, ~11 s.

## Known Gaps

- ~~No `ICacheReset` integration — cache does not invalidate on AD changes, only on TTL~~ closed by the 2026-12-11 amendment (CCache)
- No translation support — column/table names always in base language
- Column validation does not check subquery aliases
- LLM may skip `prepareQuery`/`getTableMetadata` on first attempt despite `@Tool` guidance (relies on model compliance)
- Weaker LLMs may ignore soft Option C enforcement entirely — soft contract degrades to reactive validation
- Intermediate LLM reasoning text ("Let me fix...") still leaks to UI between retries

## Related ADRs

- [ADR-007](007-database-security-model.md) — SecureDatabaseQueryExecutor (query execution layer)
- [ADR-035](035-java-version-strategy.md) — Java 11 constraint
- [ADR-061](061-sql-context-enrichment.md) — SQL context enrichment
- [ADR-062](062-schema-aware-system-prompt.md) — Schema-aware system prompt

### idempiere-hub Reference
- **ADR-024**: AD Metadata Caching — L1 memory / L2 file / L3 database
- **SchemaCache.java**, **QueryToolLogic.java** — reference implementations
