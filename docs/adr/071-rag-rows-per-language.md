# ADR-071: RAG Rows per Language, Search in the User's Language First

## Status

Accepted (2026-12-13, Norbert Bede): implemented in CLD-3132. Amends ADR-066 ("one row per source record" becomes one
row per source record and language).

Amended 2026-12-13 (Norbert Bede): the search fallback leaves the user's language out (rows in the other languages
and rows without one), so the user's own rows cannot take the places meant for other languages (CLD-3132, after the
review of PR #111).

## Date

2026-12-13

## Deciders

Cloudempiere AI Team

## Context and Problem Statement

After the first production ingestion (2026-12-13) every `AIG_Embedding` row had an empty `AD_Language`. The AD metadata
ingestor reads names and help through the `_Trl` tables in the login language of the run, but never recorded that
language; knowledge entries have no language of their own. The row id of ADR-066 (tenant, source table, record) left
room for one text per record, so a run in a second login language would have overwritten the first. The search did
not look at the language at all.

## Decision Drivers

- A tenant's users work in several languages (sk_SK, en_US, ...); the dictionary has translations for them.
- A run in one language must not destroy another language's rows.
- Existing rows keep working until they are rebuilt; no data migration.
- A question in a language without rows still finds something (the embedding model is multilingual).

## Considered Options

1. Record the language only, keep one row per record (last run wins).
2. One row per record and language, the search filters on the user's language only.
3. One row per record and language, the search prefers the user's language and fills up from other languages.

## Decision Outcome

Option 3.

- **Language on every row** (`ad_language` in the metadata, column `AD_Language`): AD metadata in the login language of
  the ingestion run (window, process and table names through `_Trl`; `AD_Table_Trl` has the name only); knowledge
  entries and records saved through `IEmbeddingTriggerService` without a language in their tenant's language
  (`AIGEmbeddingStore.tenantLanguage`).
- **Row id = tenant, source table, record and language** (`AIGEmbeddingStore.idFor`). A row without a language keeps
  the id ADR-066 gave it.
- **Old rows** (no language) are deleted by the next clean ingestion run of their source and tenant; a save of a
  record deletes its rows of the same language and those without one, never another language's.
- **Removed objects**: a clean AD metadata run deletes rows of objects that are gone only in its own language (and
  those without one); other languages' rows go with the next run in that language.
- **Search**: first the rows in the user's login language, then, if places are left, rows in the other languages and
  rows without one (the fallback leaves the user's language out, so those rows cannot take its places; refined in
  CLD-3132 after the review of PR #111); a record is returned once (tenant, table, record). The user's language
  ranks first whatever the score. The second query reuses the same query embedding: no extra tokens, one more
  database query.

### Consequences

- Good: each language has its own texts; a Slovak question finds the Slovak window names first.
- Good: no data migration; production is fixed by running the ingestion again.
- Bad: up to two vector queries per search.
- Bad: a weak hit in the user's language ranks above a strong hit in another language.

## Rules for agents

- DO put `ad_language` into the metadata of every new ingestor's segments.
- DO go through `AIGEmbeddingStore.idFor` / `addBySource` for row ids; never build the id elsewhere.
- DON'T delete a record's rows across languages except when the record itself is deleted.
- DON'T filter the search on the language alone: keep the fallback to other languages.

## Links

- ADR-066 (store, row id, tenant and role filter), ADR-037 (language detection), ADR-012 (RAG tools)
- CLD-3132 (epic, "Folded in: production findings"), CLD-3136
