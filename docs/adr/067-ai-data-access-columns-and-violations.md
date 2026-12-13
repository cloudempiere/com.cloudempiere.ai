# ADR-067: AI Data Access by Column and Security Violation Log

## Status

Accepted (2026-12-12) — implemented in CLD-2546. Supersedes the follow-up of ADR-007 ("free-SQL `queryDatabase` off
by default", name-based column masking) and the `AIG_SecurityViolation` schema sketched in ADR-048. The identity model
of ADR-007 and the rest of ADR-048 stand.

## Date

2026-12-12

## Deciders

Cloudempiere AI Team

## Context and Problem Statement

After the containment of CLD-2546 (ADR-007, update 2026-11-04) the AI's SQL reads one table that the role may open,
with core's tenant and organization filter. Three gaps remained:

- Columns were hidden only by name patterns (`SENSITIVE_PATTERNS`), not by the role's column access, and an alias or
  a whole-row value (`row_to_json(t)`) got around the mask.
- `listTables` and `getTableMetadata` showed the whole dictionary, including tables and columns the role may not read.
- Refusals (guardrail blocks, denied queries) were not recorded where a security admin can see them.

ADR-007's follow-up planned to switch free SQL off by default once data tools work through the PO layer. That tool
is CLD-3143; until it exists, free SQL is the only way the AI reads data.

## Decision Drivers

- If the login user's role cannot read a table or column, the AI cannot either (ADR-007).
- No second permission system: the rules come from `MRole` (`isTableAccess`, `isColumnAccess`).
- A security admin finds every refusal in one place, without the refused personal data.
- Nothing is stored twice.

## Considered Options

1. Free SQL off by default until the PO-layer tool exists.
2. Free SQL on by default, switchable per tenant; columns checked on the SQL text against the role's column access.
3. Rewrite the AI's SQL so it selects only permitted columns.

For the violation log:

A. Keep refusals in `AIG_QueryAudit` (guardrail refusals as rows with context type `GUARDRAIL`).
B. `AIG_SecurityViolation` as sketched in ADR-048 (severity, refused text, IP address, user agent).
C. `AIG_SecurityViolation` with only what the system knows, linking a refused query to its `AIG_QueryAudit` row.

## Decision Outcome

**Chosen options: 2 and C.**

Identity (ADR-007, unchanged): the provider's AI user (`AIG_Provider.AD_User_ID`) executes and is audited; it has no
role of its own and inherits the login user's rights, decided in one place,
`SecureDatabaseQueryExecutor.callerRights`.

Free SQL (`queryDatabase`, and `searchRecords`, whose WHERE is free text) stays on; System Configurator
`AIG_QUERY_DATABASE_ENABLED`=N switches it off for a tenant (superseded in part by
[ADR-069](069-ai-settings-in-one-place.md), CLD-3146: now the AI setting `queryDatabaseEnabled`, per role, organization
or tenant). Columns are checked on the SQL text
(`ColumnAccessGuard`), because core checks tables in SQL but not columns:

- A column the role may not read (`MRole.isColumnAccess`) may not be named. A Button column is left out only when core
  refuses it for its process or info window.
- `*` and `t.*` are allowed only as plain select items, and not on a table with such a column; a whole row anywhere else
  (`row_to_json(t)`, `SELECT t`, `to_jsonb(t.*)`, `(t).*`) is refused on every table.
- A sensitive column (password, token, key…) only as a plain select item, whose value is redacted; not renamed, in an
  expression, WHERE, or ORDER/GROUP BY, by name or by position.
- Literals and quoted names are read left to right; Unicode-escaped identifiers, dollar quoting and backslashes are
  refused.
- `lookupRecord` and `searchRecords` list the columns the role may read; `listTables`, `getTableMetadata` and the
  schema hints show only tables and columns the role may read.

`AIG_SecurityViolation` (read-only tab in the AI Provider window), one row per refusal (`SecurityViolationLog`):

- `AIGViolationSource`: Input guardrail, Output guardrail, Query access; `AIGViolationType`; the reason.
- A refused query links its `AIG_QueryAudit` row (`AIG_QueryAudit_ID`), which keeps the SQL. Guardrail refusals store
  type and reason, not the refused text, which may be the personal data the guard caught.
- `AD_User_ID` is the AI user; `CreatedBy` and `AD_Role_ID` are the login user's.
- No severity, IP address or user agent: nothing supplies them yet.

### Rules for agents

- DO get the AI's rights from `SecureDatabaseQueryExecutor.callerRights(ctx)`; DON'T call `MRole.get` with another
  user or role for AI data access.
- DO send every new data tool's SQL through `SecureDatabaseQueryExecutor`, which runs `ColumnAccessGuard`.
- DO record a new kind of refusal with `SecurityViolationLog.record`; DON'T write refusals to `AIG_QueryAudit` alone.
- DON'T build `SELECT *` in a tool; list the columns the role may read.
- DON'T store the refused message or answer text.

### Consequences

- Good: the role's column access holds on chat and `/ai-mcp`; schema tools no longer show what the role cannot read; a
  security admin sees every refusal in one tab.
- Bad: the column check reads SQL text, so a new PostgreSQL construct can need a new rule. The PO-layer tool
  (CLD-3143) removes free SQL from the path and this risk with it.
- Bad: `*` fails on a table with a hidden column; the model must list columns.

### Confirmation

- `ColumnAccessGuardTest` (unit): hidden, star, whole-row, alias, quoting and ordering forms.
- `DataAccessRoleFilterTest` (integration, Garden World User with a denied table and a hidden column): schema tools,
  refused queries with one audit and one linked violation row each, lookup and search, the tenant switch, a guardrail
  refusal.

## More Information

- Migration `202612121400_CLD-2546` (PostgreSQL and Oracle): table, tab, translations, native sequence, the
  System Configurator record.
- ADR-007 (identity), ADR-048 (security strategy), CLD-3143 (PO-layer data tool).
