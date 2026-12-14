# ADR-072: Generic Dictionary Ingestion for RAG

## Status

Proposed (2026-12-14): input for the plan of the next phase (CLD-3132, Friday 18 Dec). No code yet.

## Date

2026-12-14

## Deciders

Norbert Bede

## Context and Problem Statement

`ADMetadataIngestor` embeds three kinds of Application Dictionary objects for the knowledge search (ADR-066): windows,
processes and tables. Each kind has its own SQL, its own text builder and its own clean-up rule, all in Java:

- Which objects: `AD_Window`, `AD_Process` (only `IsReport = 'N'`), `AD_Table` (only `IsView = 'N'`).
- Which columns: chosen by hand per kind (`Name`, `Description`, `Help`, the first tab, the table name, a column
  count).
- Translations: a hand-written `LEFT JOIN` on each `_Trl` table.
- Access: `RagAccess.canRead` has one `case` per kind (window, process and table access of the role).

Gaps found on production (CLD-3132, 2026-12-13):

- Reports, forms, info windows and workflows are not found: the chat cannot answer "which report shows open items?".
- Fields and their help (`AD_Field`, `AD_Column`), list values (`AD_Ref_List`) and messages are not embedded, although
  most "what does this field mean" questions are answered there.
- Every new kind needs Java code in three places (SQL, text, access) and a new release.
- One run embeds only the login language of the person who runs it (ADR-071). A System run in `en_US` leaves the other
  system languages without rows.

How should the dictionary ingestion choose its objects, build its texts and check access, so that a new kind of
object does not need new code?

## Decision Drivers

- Security first: the search never returns an object the role cannot open. An access rule must never default to
  "everyone".
- The dictionary describes itself: `AD_Column.IsTranslated`, `IsIdentifier`, `IsParent` and the `_Trl` tables say
  which texts exist and in which languages. Use them, don't repeat them in Java.
- Configuration like the rest of the AI settings (ADR-069): JSON documents with a schema, edited in the AD, no model
  or object knowledge in Java (ADR-070).
- Cost: only rows whose text changed are embedded again (`TextSegmentHash`, ADR-066); a new kind costs one full run.
- Row ids stay stable per object and language (ADR-071).

## Considered Options

1. **Keep the Java code and add kinds by hand** (forms, reports, info windows, fields): small steps, but each kind is
   SQL, text and access code again, and the list grows in Java.
2. **A list of dictionary sources in the settings, texts built from the dictionary, access from a fixed set of rules
   in Java** (recommended).
3. **Everything in the dictionary**: every AD table with translated columns. Simple to describe, but it embeds tens of
   thousands of rows of little value (print formats, tree nodes, …) and has no clear access rule for most of them.

## Decision Outcome

Proposed: option 2.

- **Sources**: a list `ragDictionarySources` with the default value in the schema `ai/settings`. ADR-069 has no System
  document (`DatasetStore` skips record 0), so the System list is the schema default and a change to it is a new
  schema version. The dictionary is System data: the tenant, organization and role anchors of ADR-069 do **not**
  override this list (the ingestion reads only the schema default). Whether a System document should hold it instead
  is an open question for the plan of 18 Dec; it would need an amendment of ADR-069. Either way the list needs its
  own schema (or a reader outside `AISettings`): in `ai/settings` it would resolve Role → Org → Client like the other
  keys and show in tenant documents without effect. Each entry has a `key` (the
  value the tools use), a `table`, an access rule, a label and optionally a parent, a filter and extra columns, for
  example:

  ```json
  { "key": "report", "table": "AD_Process", "access": "process", "label": "Report",
    "filter": [ { "column": "IsReport", "op": "=", "value": "Y" } ] }
  { "key": "field", "table": "AD_Field", "parent": "AD_Tab.AD_Window_ID", "access": "window", "label": "Field" }
  ```

  The filter is structured (column, operator, value) and bound as parameters; no SQL text in the settings. The schema
  checks the form of an entry; the run checks its table, columns and parent against the dictionary and reports a
  wrong entry. The plugin ships today's three kinds plus reports, forms, info windows and
  workflows as the default list. Fields come later, after a cost check (they are most of the rows). List values
  (`AD_Ref_List`) wait until their access path is decided: the role may read a list value when it can read a table
  with a column that uses the reference; `AD_Reference` itself is not an access object.
- **Text**: built from the dictionary of the source table: the identifier columns (`IsIdentifier = 'Y'`), then each
  column with `IsTranslated = 'Y'` (`Name`, `Description`, `Help`, …) as `Label: value`, read through the `_Trl`
  table of the language, the label and identifier of the parent, and the source's extra columns (for example the
  table of a window's first tab, or `TableName` of a table, which today's texts have). No text builder per kind.
- **Tenants**: as today, a run in a tenant embeds the AD objects that tenant owns (`AD_Client_ID` of the object); a
  System run embeds the System objects. The source list is the same for both.
- **Access**: a fixed set of rules in Java, one per way iDempiere checks access: `window`, `process`, `form`,
  `infowindow`, `workflow`, `table` (table and record access of the role). A source names one rule; the rule reads
  the id of the object to check from the row or its parent. A source with a missing or unknown rule is skipped with a
  warning in the run's result: it never becomes readable by everyone. `RagAccess.canRead` checks the row by its rule,
  stored in the row's metadata (`rag_access`), not by a `switch` on the table name. At search time a dictionary row
  with a missing or unknown `rag_access` is denied (rows written before the change are replaced by the next clean
  run).
- **Languages**: one run embeds every active system language (`AD_Language.IsSystemLanguage = 'Y'`) plus the base
  language, not only the login language; rows keep their id per object and language (ADR-071).
- **Clean-up**: as today, per source and language: rows of objects that are gone or inactive are deleted after a clean
  run.
- **Tools**: today `findADEntity` searches all `ad_metadata` rows and only puts `entityType` in front of the query
  text; nothing filters on the kind. With this change each row gets `entity_type` (the source's `key`) in its metadata
  and `findADEntity` filters on it. Today's values `window`, `process`, `table` and `field` stay valid keys, so the
  tool's parameters do not change for the model or MCP clients; `field` finds rows only once the field source exists
  (today it finds other kinds, as now).

### Consequences

- Good: a new kind of object is a line in the settings, not a release; reports, forms, info windows and workflows are
  found; every system language is searchable.
- Good: the access rules are the only security code, and they are few and testable one by one.
- Bad: more rows and one more embedding run per language; the first run after the change costs tokens (measure on
  staging before fields and list values are added).
- Bad: a source with a wrong `filter` or `parent` fails only at run time; the run reports it, and the schema checks
  the form of the entry.
- Bad: from the deploy until the next clean run, dictionary rows have no `rag_access` and are denied, so the search
  finds no AD objects. The deploy notes add a step: run AI > RAG Ingestion as System and in every tenant that has its
  own rows, right after the deploy.
- Neutral: `ADMetadataIngestor` is rewritten; the rows it writes today are replaced by the next clean run (same ids
  for windows, processes and tables).

## Rules for agents

- DO add a dictionary kind as an entry of `ragDictionarySources`, with an access rule from the fixed set.
- DO build the text from the dictionary (`IsIdentifier`, `IsTranslated`, `_Trl`), not from hand-picked columns.
- DON'T add a `case` for a table to `RagAccess.canRead`; add an access rule only when iDempiere has a new way to check
  access.
- DON'T make a source readable when its access rule is missing or unknown: skip it and report it; at search time,
  deny a dictionary row with a missing or unknown `rag_access`.
- DON'T put SQL text in a source: filters are structured and bound as parameters.
- DON'T let tenant, organization or role settings change the dictionary sources.
- DON'T embed only the login language in a dictionary run.

## Links

- ADR-066 RAG store on `AIG_Embedding`; ADR-069 AI settings in one place (no System document, anchors);
  ADR-070 no model knowledge in the plugin;
  ADR-071 RAG rows per language.
- CLD-3132 (epic), production findings of 2026-12-13.
