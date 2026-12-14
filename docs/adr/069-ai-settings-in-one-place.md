# ADR-069: AI Settings in One Place: AD_Dataset Documents with JSON Schemas

## Status

Accepted (2026-12-12, Norbert Bede): implemented in CLD-3146. Supersedes the "how thinking is switched on" part of
ADR-033 (Update 2026-12-12, `AIG_Provider.ThinkingBudgetTokens`, never released). The built-in model names and temperature
0.7 are superseded by [ADR-070](070-no-model-knowledge-in-the-plugin.md) (CLD-3145).

Update 2026-12-14 (implementation only, the decision holds): `AIDatasets` reads through core.base's dataset API
(`com.cloudempiere.core.base.dataset` 14.2.0, iDempiereCLDE ADR-043, CLD-3148/CLD-3149) instead of its own SQL. Tenant
isolation is ADR-043's rule (the tenant's own document on each anchor, else the System one); a System provider is read
with `Datasets.systemDefaults()`, so it still takes the System document only. A read for another tenant than the
caller's is refused; on a thread whose own context is another one (LangChain4j callbacks), the caller's context is
bound for the read. The bullets *Precedence*, *Tenant isolation* and *System level*, two consequences, one agent rule
(and one added) and the Links were rewritten in place for this, approved by the epic's owner (2026-12-14, CLD-3132);
before it, `AIDatasets` read AD_Dataset itself and kept only the anchor owner's tenant's documents.

## Date

2026-12-12

## Deciders

Cloudempiere AI Team

## Context and Problem Statement

The AI plugin's settings were spread over code, tables and the JVM:

- Model settings were hard-coded in the model builders of `LangChain4jProviderFactory`: temperature 0.7 in 11
  builders, 4096 answer tokens, request logging on in 3 builders (prompts in the server log), the AWS region inside
  the API key.
- Limits were constants in their classes: rows and timeout of free SQL, readTable rows, failures before the agent
  stops, RAG score and hits, chat memory (20, declared in 6 classes).
- Two JVM properties (`ai.chat.streaming`, `ai.embedding.mode`) and two SysConfig prefixes (`AIG_`, `AI_MCP_`).
- Every new provider setting needed a new AIG_Provider column; CLD-3137 had just added `ThinkingBudgetTokens`, and
  current Claude models replace the thinking budget with effort (CLD-3145), which would need another column.

The inventory is in the comment of CLD-3146.

## Decision Drivers

- An administrator changes a setting in the AD, without a deploy or a restart.
- One place in the code for every fallback value.
- New settings without new columns or migrations of a table.
- The rules of a setting (allowed values, ranges, defaults) stated once, where the editor, the save check and the
  reader all use them.
- Settings at more than one level: a provider, and the tenant with exceptions for a role or an organization.

## Considered Options

1. One column per setting on AIG_Provider (the CLD-3137 way), limits in AD_SysConfig.
2. All settings in AD_SysConfig (one key per setting, or one JSON key).
3. A JSON column on AIG_Provider with a schema link, limits in AD_SysConfig. Built first in CLD-3146, then dropped.
4. AD_Dataset documents described by JSON Schemas, the way the mobile settings work.

## Decision Outcome

Option 4. Option 3 worked, but it was a second way to store schema-described JSON next to AD_Dataset, needed a
column on every table that gets settings, and AD_SysConfig cannot link a schema at all (no `AD_JsonSchema_ID`,
`Value` is varchar 4000).

- **Two documents, two schemas** in AD_JsonSchema, entity type MM02:

  | Document | On | Schema | Holds |
  |---|---|---|---|
  | `ai.provider` | AIG_Provider record | `ai/provider-settings` 1.0.0 (`x-anchors` `["AIG_Provider"]`) | thinking, effort, maxTokens, temperature, embeddingModel, region, timeoutSeconds, logRequests |
  | `ai.settings` | AD_Role, AD_Org, AD_Client record | `ai/settings` 1.0.0 (`x-anchors` `["AD_Role","AD_Org","AD_Client"]`) | free SQL on/off, query rows/timeout/failures, readTable rows, RAG score/hits, chat memory, streaming, MCP servers and limits |

- **The rules are the schemas**: `additionalProperties:false`, types, enums, ranges, defaults, labels (`x-label`,
  AD_Message `AIG_Setting_*`) and groups (`x-field-group`, `AIG_SettingGroup_*`). The files are
  `com.cloudempiere.ai.core/schema/*.v1.schema.json`; the migration holds them minified and `ProviderSettingsTest`
  checks that they match and that the `ai/settings` defaults equal `AIDefaults`.
- **Precedence** is core.base's dataset API (`Datasets.resolve`, iDempiereCLDE ADR-043): per key, the most
  specific anchor with a valid value wins (role, then organization, then tenant); a value the schema rejects is
  skipped with a warning, so the next anchor applies. No document is needed.
- **Tenant isolation:** the dataset API's rule (ADR-043 §2): on each anchor the tenant's own document, else the
  System one; never another tenant's. A read names its tenant in one of two ways. By the caller's context
  (`AISettings(ctx)`): that tenant is read, and a different tenant asked for with it is refused; on a thread whose own
  context is another one (LangChain4j callbacks, pool threads) the caller's context is bound for the read. By a
  record's tenant (`ProviderSettings.of`, `AISettings(int)`): read in a context of that tenant alone, with no role or
  organization, so only its tenant-level documents count. A System provider is read with
  `Datasets.systemDefaults()`: its built model is shared by every tenant, so a tenant's document on it never counts.
- **System level:** the schema defaults, and a System document on a System record (a System provider). The API
  writes no System document on a tenant's record, so a System-wide change to `ai.settings` is still a new schema
  version.
- **Old System Configurator entries are moved, not read:** migration 202612121600_CLD-3146 turns
  `AIG_QUERY_DATABASE_ENABLED`, `AIG_MCP_SERVERS`, `AI_MCP_MAX_REQUEST_BYTES` and `AI_MCP_MAX_EMBEDDED_KB` into one
  `ai.settings` document per tenant (the tenant's entry, else the System entry; a System value equal to the default
  is not copied; a value that is not valid is dropped) and deletes them. The code has no fallback to them.
  `AI_MCP_ALLOWED_ORIGINS` stays a System Configurator entry: the origin is checked before the caller's tenant is
  known.
- **Reading:** only through `MAIProvider.getProviderSettings()` / `ProviderSettings` and `AISettings`, both on
  `AIDatasets`, which caches resolved documents for 5 minutes (cache name AD_Dataset, so a window save resets it).
- **Fallbacks:** `AIDefaults` holds every default value; no other class declares its own.
- **Thinking:** `thinking` "on" switches it on in the streaming chat (Anthropic, AWS Bedrock). Until CLD-3145 the
  budget comes from `effort` (low 2048 … max 32768, none 4096); CLD-3145 sends adaptive thinking and the effort
  itself to models that take them.
- **Request logging** is off unless a provider sets `logRequests`.
- **Bedrock region:** the setting `region`, else the third part of the API key (older providers), else us-east-1.
- **Editing:** today in the Dataset window. A tab on AD_Dataset in the AI Provider window (and in Role / Tenant) that
  renders the document with the CLD-3130 form editor is a follow-up; it needs iDempiereCLDE PR #7657.

Settings that stay code constants (security limits, protocol values, sizes bound to the database) are listed with
their reason in `docs/reference/SETTINGS.md`.

### Consequences

- Good: a new setting is a schema key and a reader line, no column, no new table.
- Good: one storage and one resolver for every AI setting, the same as the mobile settings.
- Good: a role or an organization can get its own limits without a code change.
- Bad: until the AI Provider tab exists, settings are edited as documents in the Dataset window.
- Bad: no editable System level for `ai.settings`; a System-wide change is a new schema version and a migration.
- Bad: the plugin depends on core.base's dataset API (`com.cloudempiere.core.base.dataset` `[14.2.0,15.0.0)`).

## Rules for agents

- DO read provider settings through `MAIProvider.getProviderSettings()` and AI settings through `AISettings`.
- DO add a setting as a schema key (with `default`, `x-label`, a note in `description`), a reader line, an
  `AIDefaults` value and a row in `docs/reference/SETTINGS.md`; change the schema file and the migration together.
- DO read the AI documents only through `AIDatasets`, and AD_Dataset only through `com.cloudempiere.core.base.dataset`;
  no SQL on AD_Dataset in Java code or tests (iDempiereCLDE ADR-043). Migration scripts are the exception.
- DO pass the caller's context, or name the tenant, when reading settings off the request thread.
- DON'T add a column to AIG_Provider or a System Configurator key for a new AI setting.
- DON'T repeat the schema's rules (enums, ranges) in Java; the resolver skips values the schema rejects.
- DON'T read `MSysConfig` or `System.getProperty` for an AI setting; `AI_MCP_ALLOWED_ORIGINS` (in `AISettings`) is the only System Configurator entry left.
- DON'T turn request logging on by default: it writes prompts and answers, with ERP data, to the server log.

## Links

- CLD-3146 (this decision), CLD-3145 (current Claude models, adaptive thinking and effort), CLD-3137 (thinking budget)
- ADR-033 (streaming and thinking timeline), ADR-049 (MCP servers), ADR-067 (`AIG_QUERY_DATABASE_ENABLED`)
- iDempiereCLDE: ADR-043 and `com.cloudempiere.core.base.dataset` (CLD-3148, CLD-3149, PRs #7666, #7668, #7669);
  CLD-3130 / PR #7657 (JSON form editor, `DatasetEventHandler` save check)
