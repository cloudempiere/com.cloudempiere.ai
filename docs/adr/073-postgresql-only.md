# ADR-073: The AI Plugin Runs on PostgreSQL Only

## Status

Accepted (2026-12-14, Norbert Bede): CLD-3132. Amends ADR-006 ("migration scripts for PostgreSQL + Oracle" becomes
PostgreSQL only).

## Date

2026-12-14

## Deciders

Norbert Bede

## Context and Problem Statement

ADR-006 asks for every migration in two versions, `migration/postgresql` and `migration/oracle`. The plugin has 41
PostgreSQL and 40 Oracle scripts. None of the Oracle scripts has been run: no Oracle database runs the plugin or is
available to test on. A check of the plugin for CLD-3132 (2026-12-14) found that it does not work on Oracle today:

- The knowledge search stores vectors in `AIG_Embedding` (`vector(1024)`, pgvector's `<=>` operator; ADR-026,
  ADR-066). There is no Oracle version of the store.
- The plugin's Java uses PostgreSQL-only SQL outside the vector store too: a rough pattern search (`LIMIT`, `::text`,
  `ILIKE`, `clock_timestamp()`, `jsonb`, `ON CONFLICT`) finds 20 to 30 places in about 10 files, mostly small.
- The platform under it lags on Oracle: `com.cloudempiere.core.base` has Oracle DDL for `AD_JsonSchema` and
  `AD_Dataset`, but its Oracle folder is 11 scripts behind its PostgreSQL folder (for example the CLD-3130 JSON form
  and document messages).

The Oracle scripts of CLD-3146 and CLD-3145 match their PostgreSQL versions statement for statement and use Oracle
syntax; they were read, not run. Each new migration still costs a second script that nobody runs or tests.

## Decision Drivers

- Write only what can run and be tested.
- The knowledge search (pgvector) and the plugin's own SQL are PostgreSQL only.
- Keep the door open: Oracle support stays possible later, as its own piece of work.

## Considered Options

1. **Keep writing Oracle scripts** for every migration, in case Oracle support comes.
2. **PostgreSQL only; no new Oracle scripts** (chosen).
3. **PostgreSQL only and delete the existing Oracle scripts.**

## Decision Outcome

Chosen option 2.

- New migrations of the plugin are written for PostgreSQL only (`migration/postgresql`).
- The existing files in `migration/oracle` stay as they are, as history; they are not maintained.
- Oracle support, if it is ever needed, is a project of its own: the plugin's PostgreSQL-only SQL rewritten, a vector
  store for Oracle (23ai `VECTOR`), core.base's Oracle scripts brought up to date, the plugin's scripts brought up to
  date, and an Oracle database to test on. It starts with a new ADR.

### Consequences

- Good: one script per migration; no untested second version.
- Bad: the stale Oracle files can mislead a reader; this ADR and the folder's state say they are not maintained.
- Neutral: nothing changes for running servers; all of them use PostgreSQL.

## Rules for agents

- DO write a migration for PostgreSQL only, in `migration/postgresql`.
- DON'T add or update files in `migration/oracle`.
- DON'T take an existing Oracle script as proof that a feature works on Oracle.

## Links

- ADR-006 data model (amended); ADR-026 and ADR-066 vector store.
- CLD-3132, comment of 2026-12-14 on the Oracle scripts of CLD-3146 and CLD-3145.
