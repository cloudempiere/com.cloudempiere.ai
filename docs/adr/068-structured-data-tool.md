# ADR-068: Structured Data Tool; Free SQL Only as a Fallback

## Status

Accepted (2026-12-12, Norbert Bede): implemented in CLD-3143. Builds on ADR-007 (identity: the login user's role) and ADR-067 (column access,
violation log). The follow-up of ADR-007 that ADR-067 superseded, "free SQL off once the PO-layer tool exists", is
answered here.

## Date

2026-12-12

## Deciders

Cloudempiere AI Team

## Context and Problem Statement

The AI read ERP data through `queryDatabase`: SQL text written by the model, checked before it runs (one table, no
JOINs, subqueries or UNION, role column access, then core's `MRole.addAccessSQL`). CLD-2546 closed the known ways
around those checks, but checking free SQL stays fragile: every SQL feature the checks do not know is a new way around
them, and the checks have to understand SQL as well as the database does.

Most questions need no SQL at all: they read rows of one table, with a few conditions, in some order. The model can
say that as data, and the plugin can build the query from the dictionary.

## Decision Drivers

- Nothing the model writes becomes SQL text, so there is nothing to get around.
- The same rights as everywhere else: core's `Query` with the role's access filter, `isTableAccess`,
  `isColumnAccess`; no second permission system (ADR-007, ADR-067).
- One answer instead of two round trips for names of referenced records (CLD-2435).
- Models already know a filter vocabulary: OData (`eq`, `ne`, `gt`, `contains`), used by clde-hub's record search
  through the iDempiere REST API.

## Considered Options

1. **Structured tool `readTable`**: table, columns, filters as column + operator + value, order, row count; the plugin
   builds the WHERE clause from dictionary column names with every value as a bind parameter, and reads through core's
   `Query`.
2. **OData `$filter` text**, parsed by the plugin or by the iDempiere REST API (as clde-hub does).
3. **Keep free SQL only**, with more checks.

## Decision Outcome

Option 1. The filter is JSON, not text: there is no parser to get around. The OData operator names are accepted as
aliases, so the model can use the vocabulary it knows.

`readTable` (in `ERPTools`, so the chat and the MCP server offer it):

- One table; columns, filters and order items must be dictionary columns. Operators `=`, `!=`, `<`, `<=`, `>`, `>=`,
  `like`, `contains`, `startswith`, `endswith`, `in`, `isNull`, `isNotNull`; OData `eq`, `ne`, `lt`, `le`, `gt`, `ge`.
- A value is converted by the column's display type (ID or integer, number, date, Yes/No, text) and passed only as a
  bind parameter (`StructuredRead`).
- It reads with `new Query(...).setApplyAccessFilter(true, false).selectColumns(...)` and the caller's role and user
  from the context (ADR-007): tenant, organization, record access and the role's table access.
- A column the role may not read is refused in select, filter and order; the table must pass `isTableAccess`.
  Refusals are audited in `AIG_QueryAudit` and `AIG_SecurityViolation`, as for free SQL (ADR-067).
- Sensitive columns (ADR-067) may be selected, with their value redacted, but not used in a filter or the order, so
  their values cannot be probed; such a use is a refusal and logged like one.
- Each selected foreign key also returns the referenced record's name as `<column>.name`, read with the same access
  filter; a referenced table the role may not read gives no name.
- At most 500 rows; the answer says when there may be more.

`queryDatabase` stays as the fallback for what `readTable` cannot do: sums, counts, grouping. The system prompt and
the tool descriptions tell the model to use `readTable` first. A tenant switches free SQL off with
the AI setting `queryDatabaseEnabled` false (ADR-067, ADR-069); `readTable` keeps working then.

### Consequences

- Good: rows, columns and filters go through core's own access rules; the model's text is data, never SQL.
- Good: one call answers most questions, names included.
- Bad: no aggregation yet; those questions still need free SQL, so it cannot be switched off for everybody.
- Follow-up when needed: aggregates (`count`, `sum` per group) as structured parameters, after which free SQL can be
  off by default.

## Rules for agents

- DO add new read paths for the AI as structured parameters checked against the dictionary, with values as bind
  parameters, read through core's `Query` with `setApplyAccessFilter(true, false)`.
- DO audit every read and refusal through `SecureDatabaseQueryExecutor`.
- DON'T accept SQL text, a WHERE fragment or an ORDER BY expression from the model in a new tool.
- DON'T let a sensitive column be used in a filter or order of any tool.
- DON'T describe `queryDatabase` to the model as the first choice.

## Links

- CLD-3143, CLD-2546, CLD-2435
- ADR-007, ADR-067
