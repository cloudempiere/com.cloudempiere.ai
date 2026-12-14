# ADR-072: Generic Dictionary Ingestion for RAG

## Status

Accepted (2026-12-14), option 2. Amended 2026-12-14 (CLD-3166): rules that check the parent (`access_id`) and the
role's column access, references and validation rules as kinds of their own, the parent as fixed SQL per rule (see
*Implementation (second step)*); the decision itself is unchanged. The open question (where the list lives) is
decided: its own schema `ai/rag-sources`.
First step implemented in CLD-3132, second step in CLD-3166 (see *Implementation*): list values, references and
validation rules are embedded; fields and columns are built but off until the cost of a run is known.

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

Chosen: option 2.

- **Sources**: a list `sources` in its own schema `ai/rag-sources` (document `ai.rag-sources`, no anchors), read as
  System through `AIDatasets`; its default is the list. It is not a key of `ai/settings`, where it would resolve
  Role → Org → Client like the other keys and show in tenant documents without effect. ADR-069 has no System document
  (`DatasetStore` skips record 0), so no document overrides the default: the list changes with a migration that
  replaces the schema's default, which is data, not a release. The dictionary is System data: tenant, organization and
  role settings do **not** change this list. (Proposal before the decision:) each entry has a `key` (the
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

### Implementation (first step, 2026-12-14)

What CLD-3132 built, and where it is simpler than the proposal above:

- Schema `com.cloudempiere.ai.core/schema/rag-sources.v1.schema.json`, migration `202612142100_CLD-3132.sql`
  (ID from the sequence, found by its URI); reader `DictionarySources` with `BUILT_IN` equal to the schema default.
- An entry is `{kind, table, where, enabled}`. The **table decides the access rule** (`RagAccess.Rule`, one per
  table: window, process, form, infowindow, workflow, table): an entry cannot name a weaker rule than its table's, and
  the schema allows only those six tables. `where` is column = value, checked against `AD_Column` and bound as
  parameters. No `parent` and no extra columns yet; the one detail some kinds add (the table of a window's first tab,
  of an info window or a workflow) is fixed SQL per rule.
- Default list: window, process (`IsReport = N`), report (`IsReport = Y`), form, infowindow, workflow, table
  (`IsView = N`).
- Text: identifier columns, translated columns, `Description` and `Help` (string and text references, no virtual
  columns), `COALESCE` of `_Trl` and the base text.
- Languages: the base language and every active system language. A language whose text equals the base text gets no
  row: the search falls back to the other languages (ADR-071), so untranslated objects cost no extra rows.
- A row whose text and metadata are unchanged is not embedded again (its `Updated` is set, so the clean-up keeps it);
  *Force refresh* embeds every row. The rows carry the embedding model's name, so after a change of model every row
  counts as changed and is embedded again.
- Clean-up: after a clean run, every `ad_metadata` row of the tenant the run did not write (any language) is deleted:
  objects that are gone, kinds no longer listed, rows of a login language from before.
- `RagAccess.canRead`: a row with `rag_access`, of `source_type = ad_metadata` or of a dictionary table is checked
  only by its rule, which must belong to its `source_table`; missing or unknown means denied.
- `findADEntity`: `entityType` filters on `entity_type` ("Info Window" → `infowindow`); empty or `any` searches every
  kind. `field` finds nothing until the field source exists.
- A wrong entry is skipped with a warning in the server log (not as a run error, which would stop the clean-up).

### Implementation (second step, CLD-3166)

- Five more tables with an access rule; the rules that check a parent read its id from the row's `access_id`,
  written by the ingestion (fixed SQL per rule, as ADR-072 proposed for `parent`):

  | Kind | Table | Rule | `access_id` |
  |---|---|---|---|
  | `field` | `AD_Field` (`IsDisplayed` = Y) | the window of the field's tab | `AD_Tab.AD_Window_ID` |
  | `column` | `AD_Column` | read access to the column's table | `AD_Table_ID` |
  | `listvalue` | `AD_Ref_List` | read access to a table with an active column whose list is this reference (the decision above) | `AD_Reference_ID` |
  | `reference` | `AD_Reference` | the window that maintains references (System: Reference) | — |
  | `validationrule` | `AD_Val_Rule` | the window that maintains validation rules (System: Validation Rules) | — |

  A row of a parent rule without `access_id` is denied; the ingestion does not write it.
- Fields and columns also follow the role's column access (`MRole.isColumnAccess`, ADR-067): a column row checks
  its own column, a field row its column (`column_id`, `column_table_id` in the metadata).
- The parent is fixed SQL per rule (`ADMetadataIngestor.accessIdSql`), not a `parent` attribute of a list entry as
  proposed above: each parent rule has exactly one parent, so an attribute would only let a list entry name a wrong
  one.
- `AD_Reference` is not an access object for list values (as decided above); a reference as a kind of its own is
  shown only with the window that maintains references.
- A field's text is its own name, description and help, as the core reads it (`AD_Field_v` / `AD_Field_vt`, no
  fallback to the column: a centrally maintained field gets its element's texts when the element is saved). A list
  value names the first five columns that use its list (`Used by: C_Order.PriorityRule (Priority)`), so the AI can
  say what the value is for; these columns may belong to tables the role cannot read (dictionary names, no data).
- A list value follows table access, not column access: a role that reads a table with a column using the list
  sees the list's values even when that column is excluded for it. The values describe the list, not data of the
  column.
- A row in another language is written only when the object's own text is translated; translated names in the
  details alone (window, tab, list) do not make a row.
- A list used by no active column (only by process parameters or info window columns) is shown to no one; process
  parameters can be added as a second way to read a list later.
- Details per rule after the text columns; window, tab and reference names in the row's language (`_Trl`), a
  default that starts with `@SQL=` left out: a field's window, tab and `Table.Column`; a column's
  table, type, list or table reference, validation rule, mandatory flag and default; a list value's code and list; a
  reference's type and table; a validation rule's SQL (first 1000 characters). With these, the AI can tell what
  already exists before a dictionary command proposes a new column or value (CLD-3167).
- Fields and columns are in the default list but **off** (`enabled: false`): about 27,000 displayed fields and
  30,000 columns, times the translated languages, are most of the rows. A migration switches them on once the token
  count of a run is known. List values, references and validation rules are on.
- The ingestion embeds in batches of 32 rows per call of the embedding model; a failed batch is one error of the
  run. A column is read from `_Trl` only when the `_Trl` table has it.

### Consequences

- Good: a new kind of object on a table with an access rule is a line in the list (a migration that replaces the
  schema default), not a release; `DictionarySources.BUILT_IN` is only the fallback when the schema is missing; reports, forms, info windows and workflows are
  found; every system language is searchable.
- Good: the access rules are the only security code, and they are few and testable one by one.
- Bad: more rows and one more embedding run per language; the first run after the change costs tokens (fields and columns stay
  off until a production run has been measured, CLD-3166).
- Bad: a source with a wrong `filter` or `parent` fails only at run time; the run reports it, and the schema checks
  the form of the entry.
- Bad: from the deploy until the next clean run, dictionary rows have no `rag_access` and are denied, so the search
  finds no AD objects. The deploy notes add a step: run AI > RAG Ingestion as System and in every tenant that has its
  own rows, right after the deploy.
- Neutral: `ADMetadataIngestor` is rewritten; the rows it writes today are replaced by the next clean run (same ids
  for windows, processes and tables).

## Rules for agents

- DO add a dictionary kind as an entry of the `ai/rag-sources` default (a migration and `DictionarySources.BUILT_IN`),
  on a table that has an access rule.
- DO build the text from the dictionary (`IsIdentifier`, `IsTranslated`, `_Trl`), not from hand-picked columns.
- DON'T add a `case` for a table to `RagAccess.canRead`; add an access rule only when iDempiere has a new way to check
  access, or a part of the dictionary is checked by what it belongs to (`byParent`, `access_id`).
- DON'T write a row of a parent rule without its `access_id`.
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
