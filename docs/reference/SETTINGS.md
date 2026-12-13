# AI plugin settings

Every setting of the AI plugin, where it lives and its default (CLD-3146, [ADR-069](../adr/069-ai-settings-in-one-place.md)).
Defaults are in `com.cloudempiere.ai.settings.AIDefaults`; no other class declares its own.

## Per provider: AI Provider window

| Field | Column | Default when empty |
|---|---|---|
| Model Name | `AIG_Provider.ModelName` | Anthropic `claude-sonnet-4-20250514`, AWS Bedrock `anthropic.claude-3-5-sonnet-20241022-v2:0`, AI Hub `claude-sonnet-4-20250514`, Ollama and mock `llama3.2` (CLD-3145 moves these to current models) |
| URL | `AIG_Provider.URL` | Ollama `http://localhost:11434`, mock AI Hub `http://localhost:8081/v1`; required for the AI Hub |
| API Key | `AIG_Provider.APIKey` | Bedrock: `accessKeyId:secretAccessKey[:region]`; empty = the server's AWS credentials |

Model settings are not columns: they are the document `ai.provider` below.

## Where settings are stored

Settings are AD_Dataset documents (Dataset window), each described by a JSON schema in AD_JsonSchema. No document is
needed: a key no document sets takes the schema default, which equals `AIDefaults`. A value the schema rejects is
skipped with a warning in the server log, and the next level applies. The plugin reads only documents of the anchor
record's own tenant. A change takes effect without a restart: at once after a save in the
Dataset window, within 5 minutes otherwise; a provider's cached chat and embedding models are built again when its
row or its `ai.provider` document changes. Two settings are read when something is opened: `chatStreaming` when a
chat window opens, `chatMemoryMessages` when a conversation or a domain agent starts; a change applies to the next one.
The migration copies `AIG_MCP_SERVERS` as it is; a value that starts with `[` but is not JSON stops it with an error:
correct the entry and run it again (the script can run more than once).

| Document (Value) | Anchor (Table, Record) | Schema | Levels, most specific first |
|---|---|---|---|
| `ai.provider` | `AIG_Provider`, the provider | `ai/provider-settings` 1.0.0 | the provider, then the default |
| `ai.settings` | `AD_Role` / `AD_Org` / `AD_Client`, the record | `ai/settings` 1.0.0 | role, organization, tenant, then the default |

A document row: Value and Name = the document name, Table and Record = the anchor, Dataset Type = Document,
JSON Schema = the schema, JSON = only the keys to change, e.g. `{"queryMaxRows": 50}`. A tab in the AI Provider
window that shows the document as a form is planned (needs iDempiereCLDE PR #7657).

## Per provider: `ai.provider`

Schema: `com.cloudempiere.ai.core/schema/provider-settings.v1.schema.json`. The editor shows the keys in three
groups: Model (what the model does), AWS Bedrock (the AWS connection) and Local behaviour (how this server calls the
model). Each key has a note (`description`) in the schema.

| Group | Key | Values | Default | Effect |
|---|---|---|---|---|
| Model | `thinking` | `off`, `on` | `off` | The model thinks before it answers; the streaming chat shows it (Anthropic, AWS Bedrock). Billed as output |
| Model | `effort` | `low`, `medium`, `high`, `xhigh`, `max` | model's default | How much the model thinks and works. Until CLD-3145 it sets the thinking budget: 2048, 4096, 8192, 16384, 32768 tokens (none: 4096) |
| Model | `maxTokens` | 1024–128000 | 4096 | Longest answer; with thinking, the thinking comes on top |
| Model | `temperature` | 0–1 | 0.7 | Randomness, for models that accept it (1 while thinking) |
| Model | `embeddingModel` | model ID | Bedrock and Anthropic `amazon.titan-embed-text-v2:0`, AI Hub `text-embedding-3-small`, Ollama and mock `nomic-embed-text` | Model of the knowledge search; must give 1024 dimensions |
| AWS Bedrock | `region` | AWS region, e.g. `eu-central-1` | region in the API key, else `us-east-1` | AWS Bedrock region |
| Local behaviour | `timeoutSeconds` | 10–900 | 300 | How long to wait for the model |
| Local behaviour | `logRequests` | `true`, `false` | `false` | Writes requests and answers, prompts and ERP data included, to the server log |

Example: `{"thinking": "on", "effort": "high", "region": "eu-central-1"}`

## Per role, organization or tenant: `ai.settings`

Schema: `com.cloudempiere.ai.core/schema/settings.v1.schema.json`, read through `AISettings`. Migration
`202612121600_CLD-3146` moved the former System Configurator entries (column "Was") into one document per tenant:
the tenant's entry, else the System entry when it differs from the default; then it deleted the entries it moved.
Only tenants that exist at that time get the System value: a tenant created later starts from the defaults (free SQL
on). Entries the migration could not move stay, no longer read: organization-level ones, values that are not a number
(or, for the MCP servers, not a JSON array), and those of a tenant that already had a document. Move them into the
documents by hand. A number outside the schema's limits is moved and then ignored, so the default applies.
Run the migration before the new plugin version: until the schema is installed, free SQL is off and every other
setting takes its default.

| Group | Key | Default | Was | Effect |
|---|---|---|---|---|
| Data queries | `queryDatabaseEnabled` | true | `AIG_QUERY_DATABASE_ENABLED` | Free SQL of the AI (`queryDatabase`, `searchRecords`); false leaves only `readTable` (ADR-067) |
| Data queries | `queryMaxRows` | 100 | | Rows of one free SQL query or chart context |
| Data queries | `queryTimeoutSeconds` | 5 | | Seconds one AI query may run |
| Data queries | `queryMaxFailures` | 6 | | Failed data tool calls in a row before the agent stops |
| Data queries | `readTableDefaultRows` | 50 | | Rows `readTable` returns when the model asks for none |
| Data queries | `readTableMaxRows` | 500 | | Most rows of one `readTable` call |
| Knowledge search | `ragMinScore` | 0.7 | | Lowest similarity (0–1) of a knowledge search hit |
| Knowledge search | `ragMaxResults` | 5 | | Hits of one knowledge search |
| Chat | `chatMemoryMessages` | 20 | | Messages of a conversation the model sees (chat and domain agents) |
| Chat | `chatStreaming` | true | | The chat shows the answer while it is written (was the JVM property `ai.chat.streaming`) |
| MCP | `mcpServers` | `[]` | `AIG_MCP_SERVERS` | External MCP servers, a JSON array (ADR-049). Tenant only; a server's `roles` list says which roles may use it |
| MCP | `mcpServerEnabled` | true | | The AI's own MCP endpoint `/ai-mcp` answers |
| MCP | `mcpMaxRequestBytes` | 1048576 | `AI_MCP_MAX_REQUEST_BYTES` | Largest request body of `/ai-mcp` |
| MCP | `mcpMaxEmbeddedKb` | 2048 | `AI_MCP_MAX_EMBEDDED_KB` | Largest file `/ai-mcp` returns inline |

## System Configurator

| Key | Default | Why it stays |
|---|---|---|
| `AI_MCP_ALLOWED_ORIGINS` | empty | Browser origins allowed to call `/ai-mcp`, comma separated. System only: the origin is checked before the caller's tenant is known |

## In AI tables

| Table | What |
|---|---|
| `AIG_Budget` | Daily and monthly cost limits, tokens per request, requests per minute (defaults in `MAIBudget`) |
| `AIG_ModelPricing` | Price per million input and output tokens by model (ADR-065) |
| `AIG_Prompt_Config` | System prompts (ADR-059) |

## JVM property

| Property | Default | Why it stays |
|---|---|---|
| `ai.embedding.mode` | `graceful` | Read when the bundle starts, before the database is up; `strict` stops RAG when pgvector is missing |

## Constants that stay in code

They protect the server or follow from the database or a protocol; changing them needs a code review.

| Constant | Value | Reason |
|---|---|---|
| `AIGEmbeddingStore.DEFAULT_DIMENSION` | 1024 | Size of the column `AIG_Embedding.Embedding` |
| `StructuredRead.MAX_IN_VALUES` | 200 | Bind values of one `in` filter |
| `SecuritySanitizer.MAX_INPUT_LENGTH` | 10 MB | Largest text the sanitizer accepts |
| `McpCallerToolProvider.MAX_AUDIT_ARGUMENTS` | 10000 chars | Longest tool arguments text kept in the audit |
| `RagService.ROLE_FILTER_HEADROOM` | 3 | Hits fetched per hit wanted, before the role filter drops some |
| `ADSchemaCache.CACHE_TTL_MINUTES` | 30 | Cache Reset clears it anyway |
| `MCPClientCache.RETRY_INTERVAL_MS`, `McpServiceToken.*` | 5 min, 1 min | Reconnect and token refresh timing |
| `EmbeddingStoreProvider.RECHECK_MILLIS` | 60 s | How often a missing pgvector is checked again |
| `AIService.MAX_CACHE_SIZE`, `AIChatWidget.MAX_MESSAGES_DISPLAY`, `THREAD_DROPDOWN_LIMIT` | 100, 100, 20 | Memory and screen limits |
| `AIDefaults.BUDGET_*` (used by `CostGuard`, `MAIBudget`) | 20 requests/min, 4000 tokens | Defaults of a new `AIG_Budget` row |
| `AIDefaults.CONNECT_TIMEOUT_SECONDS` | 30 | Connecting to a model endpoint |
| `AIDefaults.THINKING_TEMPERATURE` | 1.0 | Anthropic and Bedrock accept only 1 while the model thinks |
| `AIDefaults.THINKING_BUDGET`, `THINKING_BUDGET_BY_EFFORT` | 4096; low 2048 … max 32768 | Thinking tokens for models that think within a budget, from `effort` (until CLD-3145) |
| `AIDatasets` cache | 5 min | Saving a document in a window resets it at once; other writes apply within 5 minutes. A read error is not cached, and free SQL stays off while the settings cannot be read |
| `CostGuard.ALERT_THRESHOLD` | 0.8 | Share of the budget at which the warning is shown |
| `BedrockClients.MAX_READ`, `maxConcurrency` | 900 s, 50 | Bedrock HTTP client: longest read, parallel connections |
