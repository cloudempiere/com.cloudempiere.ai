# ADR-066: RAG Store on AIG_Embedding, One Dimension, Role-Filtered Search

## Status

Accepted (2026-12-12) — implemented in CLD-3136; row id and search language amended by ADR-071 (CLD-3132). Amends ADR-026 (which store, which dimension) and ADR-040 (how the
store is filled); ADR-012 (RAG as tools on chat and MCP) stands.

## Date

2026-12-12

## Deciders

Cloudempiere AI Team (Norbert Bede)

## Context and Problem Statement

RAG never ran on v14. ADR-026 chose pgvector through LangChain4j's `PgVectorEmbeddingStore`, but:

- `PgVectorEmbeddingStore` has fixed column names (`embedding_id`, `embedding`, `text`, `metadata`). Our table
  `AIG_Embedding` is an Application Dictionary table (`AIG_Embedding_UU`, `Embedding`, `TextSegment`, `SourceType`,
  `SourceID`, `SourceTable`, `AD_Client_ID`, `AD_Org_ID`, …), so the store could never write it.
- The column was `vector(768)` (Ollama nomic), while the providers we run (Bedrock Titan v2, AI Hub
  `text-embedding-3-small`) return 1024 and 1536 dimensions.
- Search filtered by tenant only: any user could get chunks of records their role cannot open.
- Nothing filled the store in bulk: `RagService.ingestAll` had no caller; the ingestors used a hard-coded provider ID,
  a missing bookkeeping table (`aig_ingestion_metadata`) and a join on a column that does not exist
  (`K_Topic.K_Category_ID`); the save path of knowledge entries used column names `AIG_Embedding` does not have.

## Decision Drivers

- One table, in the dictionary, with the tenant columns every iDempiere query expects.
- Comparable vectors: every text and question embedded by the same model; a provider switch must not need a schema
  change.
- The AI must not show what the user's role cannot open (ADR-007).
- RAG is optional: without pgvector the chat works.

## Considered Options

1. LangChain4j `PgVectorEmbeddingStore` on a second, non-dictionary table.
2. Our own `EmbeddingStore` implementation on `AIG_Embedding`.

For the dimension: one per provider (several columns or tables) or one for all.

## Decision Outcome

**Chosen: option 2, one dimension (1024) for all providers.**

- `AIGEmbeddingStore` implements LangChain4j's `EmbeddingStore<TextSegment>` on `AIG_Embedding`: cosine distance with
  pgvector (`<=>`), an HNSW index, metadata keys mapped to columns (`ad_client_id`, `ad_org_id`, `source_type`,
  `source_id`, `source_table`, `ad_language`), other keys as JSON in `Metadata` (VARCHAR in the dictionary, read as `jsonb`). LangChain4j filters are translated
  to SQL; unsupported filters throw.
- **One embedding model for all tenants**: the System default provider's (`MAIProvider.getSystemDefault`) embeds
  every text and every question, because vectors of different models cannot be compared even at the same dimension.
  Tenants' own providers serve the chat. Changing the System provider's embedding model needs a Force Refresh run of
  every tenant. The tokens are recorded on the tenant that asked or ran the ingestion.
- **Dimension 1024** for that model: Bedrock Titan v2 by default, AI Hub `text-embedding-3-small` with
  `dimensions(1024)`. Ollama `nomic` (768) is not supported for RAG. Migration `202612120100_CLD-3136.sql` changes the
  column to `vector(1024)`; rows of another dimension are deleted (they cannot be compared) and are rebuilt by the
  ingestion. Without pgvector the migration only logs a notice.
- **One row per source record**: the row id is derived from tenant, source table and record
  (`AIGEmbeddingStore.idFor`), so a rerun or a save replaces the row instead of adding one. Since ADR-071 the language is
  part of the id: one row per source record and language.
- **Tenants**: search takes the tenant's rows and System (0) rows. AD metadata is stored under the tenant that owns
  the window, process or table: the shared dictionary once under System, a tenant's own objects under that tenant.
- **Role filter**: search asks for three times the wanted results and drops every chunk the role cannot read
  (`RagAccess`: window or process access for AD metadata, table access for AD tables, table, organization and record
  access for data records). A chunk of an unknown table is dropped.
- **Filling**: saved knowledge entries are embedded by events (`KEntryEventHandler`); everything else by the process
  **RAG Ingestion (maintenance)** (`AI_RagIngest`, AD_Process 800177, menu AI): first fill after a deploy, AD changes
  from migrations and 2Pack (they fire no events), a rebuild after a model change. It runs per tenant, from the menu
  or an `AD_Scheduler` entry. Source types come from `IKnowledgeIngestor` OSGi services, so other plugins add sources
  without changing the process. The last ingestion time is the newest `AIG_Embedding` row of the source type.
- **Usage**: every embedding call is counted (`UsageCountingEmbeddingModel`) and recorded as one `AIG_UsageMetrics`
  row per search, ingestion run or save (agent `rag-search`, `rag-ingest:<type>`, `rag-embed:<type>`), as ADR-065
  does for chat.
- **Health**: the optional check *pgvector Extension* also checks the column type and says why RAG is off.

### Rules for agents

- DO write embeddings through `AIGEmbeddingStore.addBySource` with `source_table`, `source_id` and `ad_client_id`
  (and `ad_org_id` when the records have one) in the metadata; the role filter works from them.
- DO add a new RAG source as an `IKnowledgeIngestor` OSGi component (bulk) plus, if records change in the UI, an event
  handler that calls `IEmbeddingTriggerService.addOrUpdateEmbedding` (on save).
- DO get the embedding model from `UsageCountingEmbeddingModel.forRag` and call `record()` once per search or run.
- DON'T use LangChain4j's `PgVectorEmbeddingStore` or another table for embeddings.
- DON'T store tenant 0 for tenant data; 0 is for what every tenant may see.
- DON'T configure an embedding model with another dimension than `AIGEmbeddingStore.DEFAULT_DIMENSION`.
- DON'T embed RAG text or questions with a tenant's provider; mixed models give meaningless scores without an error.

### Consequences

- Good: one dictionary table; role and tenant rules hold for RAG on chat and MCP; reruns are idempotent; embedding
  cost is visible in AI usage.
- Bad: for data records the check is as strict as iDempiere's read access: `MRole.isTableAccess` refuses reading
  only for tables excluded in the role's table access, not by access level (`MRole.isTableAccessLevel`: "role can
  always read"). Window and process access are strict.
- Bad: the role filter runs after the vector search, so a role that can read few of the nearest chunks gets fewer
  results than asked (up to three times the limit is fetched).
- Bad: a change of dimension or model needs a full rebuild (Force Refresh).
- Bad: knowledge entry categories (`K_EntryCategory`) are not part of the embedded text.

### Confirmation

- `AIGEmbeddingStoreSqlTest`, `EmbeddingUsageTest` (unit): filter to SQL, vector format, token counting, row ids.
- `AIGEmbeddingStoreTest` (integration): store and search with the tenant filter, role check (a window only the
  admin role has is refused to the User role), replace by record.
- `RagIngestTest` also saves a record with its own organization and shows a search hiding a chunk the role cannot
  open.
- `RagIngestTest` (integration): the process embeds the tenant's knowledge entries once per entry and records the
  tokens; an unknown source type fails and names the registered ones.

## More Information

- ADR-012 RAG-Based Context Retrieval, ADR-026 Vector Database Strategy, ADR-040 Embedding Ingestion Evolution,
  ADR-065 Usage Recording per Request, ADR-007 Database Security Model
- CLD-3136
