# ADR & Feature Status

> **Checked against the code:** 2026-12-11, `origin/master` at `0422a74` (CLD-3133); rows 069 and 070 and the
> settings and model rows updated 2026-12-13 at `cc7de72` (CLD-3146, CLD-3145), row 069 updated 2026-12-14 (dataset
> API, CLD-3148/CLD-3149), row 037 updated 2026-12-14 at `040c5c7` (logging, CLD-3132), row 072 updated 2026-12-14 at `eaedeb3` (dictionary
> ingestion, CLD-3132); ADR-058 backend covered by an integration test (CLD-2541).
> Every row was traced from the live entry points — chat (`AIService`, `AIChatWidget`, streaming classes), MCP
> (`McpServlet`), DS components in `OSGI-INF/` and AD/migration registrations. A class that exists but is not
> reached from those counts as *present, not called*.
>
> The plugin runs on iDempiere v14, Java 17 and LangChain4j 1.20; no row is blocked by Java any more.
>
> **Legend:** ✅ implemented and reached from a live path · 🚧 partial, or present but not called · 📋 not started ·
> 📝 decision or strategy only · ⚠️ superseded
>
> ADR-043 to ADR-046 do not exist.

---

## Core Architecture (001–008)

| ADR | Title | Status (checked in code) |
|-----|-------|--------|
| [001](adr/001-initial-architecture.md) | Initial Architecture & Standards | 📝 Decision only — process standards; the listed docs now live in `docs/reference/`; the text still says Java 11 (lines 168, 342) |
| [002](adr/002-langchain4j-strategic-adoption.md) | LangChain4j Strategic Adoption | ✅ Implemented — LangChain4j 1.20.0 embedded (`com.cloudempiere.ai.deps/META-INF/MANIFEST.MF:9-18`), agents via `AiServices` (`AIService.agentBuilder` for the synchronous agents, the streaming builders in `AIService`); the legacy `provider/dto` classes were removed (CLD-3139), only `AIStreamCallback` remains |
| [003](adr/003-mcp-server-integration.md) | REST API / MCP Server Integration | ✅ Implemented as the embedded MCP server — `com.cloudempiere.ai.mcp` (`WEB-INF/web.xml` → `McpServlet`), exposes `ERPTools`, `RagTools` and SPI tools (`McpServlet.java:168-173`); the REST design is superseded |
| [004](adr/004-java-agent-framework.md) | Java Agent Framework (LangChain4j) | ✅ Implemented — `ERPAgent`, `ERPStreamingAgent`, `SimpleAgent`, `SimpleStreamingAgent`; providers registered in `LangChain4jProviderFactory.java:135-167` |
| [005](adr/005-intelligent-data-source-routing.md) | Intelligent Data Source Routing | ⚠️ Superseded (→ ADR-012) — the `routing/*` code was deleted (commit 2b2fd29) |
| [006](adr/006-data-model-architecture.md) | Data Model | ✅ Implemented — `AIG_*` tables in `migration/postgresql`, chat on core `CM_Chat` (`MAIChat extends MChat`), models via `Activator.java:28`; `MAIModelPricing`, `MAIEmbedding`, `MAIIngestionMetadata`, `MAIProviderAccess` have no callers |
| [007](adr/007-database-security-model.md) | DB Security — Dual Identity | ✅ Implemented — `SecureDatabaseQueryExecutor.java:139` (AI user), `:223` (`role.addAccessSQL`), `:821` (`AIG_QueryAudit`); live through `ERPTools.java:117` in chat and MCP; caller's own user (CLD-2546); column access and sensitive columns checked on the SQL (`ColumnAccessGuard`), schema tools show only what the role may read, free SQL switchable per tenant (AI setting `queryDatabaseEnabled` (ADR-069)) |
| [008](adr/008-llm-instruction-following.md) | LLM Instruction Following | ✅ Implemented — every agent gets the system prompt and operator addendum: streaming through `systemMessageProvider`, batch, `execute` and cached agents through `AIService.agentBuilder` (CLD-3139, `AgentSystemPromptTest`); temperature only when the provider sets it (ADR-070) |

---

## Agents, RAG, Observability, Guardrails (009–016)

| ADR | Title | Status (checked in code) |
|-----|-------|--------|
| [009](adr/009-domain-boundaries-agent-scope.md) | Domain Boundaries | 🚧 Partial — `DomainBoundary.validateReadTable` (`DomainBoundary.java:60`) only used by unreachable domain tools; `OrchestratorAgent` / `IOrchestrator` have no callers |
| [010](adr/010-agent-orchestration-architecture.md) | Agent Orchestration | 🚧 Partial — `ERPAgent` + `ERPTools` live; tool-provider SPI wired (`AIService.java:725,1291,1915,1996`; `McpServlet.java:184`); `OrchestratorAgent.chat` (`OrchestratorAgent.java:92`) has no caller; direction changed by ADR-064 |
| [011](adr/011-specialized-agent-scopes.md) | Specialized Agent Scopes | 🚧 Present, not reachable — 5 agents and 5 tool classes are DS services (`com.cloudempiere.ai.{sales,inventory,purchasing,support,kb}/OSGI-INF`), none implements `IAIToolProvider`, so chat and MCP never see them |
| [012](adr/012-rag-based-context-retrieval.md) | RAG Context Retrieval | ✅ Implemented (CLD-3136, store per ADR-066) — `RagTools` on chat and MCP when RAG is available (`AIService`, `McpServlet`); search filtered by tenant and role (`RagService.search`, `RagAccess`); filled by events (`KEntryEventHandler`) and the process RAG Ingestion (maintenance) (`process/RagIngest`, AD_Process 800177) |
| [013](adr/013-observability-cost-tracking.md) | Observability & Cost Tracking | ✅ Implemented (CLD-3135, mechanism per ADR-065) — one `AIG_UsageMetrics` row per request on streaming, synchronous chat and `execute` (`UsageRecorder`); prices from `AIG_ModelPricing` (`ModelPrices`); `CostGuard` checks budgets derived from the stored rows; MCP calls no model, so it records nothing; dashboards not built |
| [014](adr/014-guardrails-and-safety.md) | Guardrails & Safety | 🚧 Partial — `InputGuard` (`AIService.java:454,568,941`) and `OutputGuard` (`:698`, streaming `:876`) live with 7 detectors; `ExecutionGuard` gates the chat's Apply button (`ToolProposals`, CLD-3167, ADR-064 *Amendment 2026-12-15: Apply from the chat*) |
| [015](adr/015-conversational-ux-patterns.md) | Conversational UX Patterns | 🚧 Partial — `ZoomLinkProcessor` wired (`AIMessageRenderer.java:121`); pattern-based record links removed unwired (CLD-3139); parameter chains, proactive insights, action links absent |
| [016](adr/016-knowledge-base-agent.md) | Knowledge Base Agent | 🚧 Present, not reachable — `KbAgent`, `KbTools` (6 tools) are DS services but not `IAIToolProvider`s |

---

## Use Cases (017–025, 030)

| ADR | Title | Status (checked in code) |
|-----|-------|--------|
| [017](adr/017-chart-executive-overview.md) | Chart Executive Overview | 📋 Not started — `ChartExplainerAgent`/`ChartExplainerTools` do not exist; `ChartContextProvider` is registered (`context/AIContextProviderRegistry.java:96`) but the chat only requests `"WINDOW"` (`component/AIChatWidget.java:2165`) |
| [018](adr/018-sales-opportunity-summary.md) | Sales Opportunity Summary | 🚧 Present, not called — `SalesAgent.analyzeOpportunity()` (`com.cloudempiere.ai.sales/.../agent/SalesAgent.java:151`) and `SalesTools.searchOpportunities` are DS components; only `OrchestratorAgent.chat()` uses them and nothing calls that; summary agent, context provider and UI do not exist |
| [019](adr/019-support-ticket-classification.md) | Support Ticket Classification | 🚧 Present, not called — `SupportAgent.classifyTicket()` (`com.cloudempiere.ai.support/.../agent/SupportAgent.java:137`) has no caller or trigger; `EmailParser`, `TicketCreator`, batch processor do not exist |
| [020](adr/020-email-gateway-enhancement.md) | Email Gateway Enhancement | 📋 Not started — none of `SignatureDetector`, `EmailImageFilter`, `TextCleaner`, `EmailEnhancement*` exist |
| [021](adr/021-product-catalog-enhancement.md) | Product Catalog Enhancement | 📋 Not started — `ProductCatalogAgent`, `ProductContextProvider`, `BrandVoiceConfig` do not exist |
| [022](adr/022-translation-wizard.md) | Translation Wizard | 📋 Not started — `TranslationAgent`, `TranslationService`, `AIG_TranslationGlossary` do not exist |
| [023](adr/023-ocr-invoice-processing.md) | Vendor Invoice Inbox and OCR Invoice Processing | 🚧 Partial — milestone 1 built (CLD-3176, iDempiereCLDE#7734); review form (CLD-3177) in review, iDempiereCLDE#7738 and its follow-up; document inbox (CLD-3178): inbox in iDempiereCLDE#7742, DMS folder and chat upload built, not merged; OCR not started. Rewritten 2026-12-15: the command `invoice.importVendor` over the e-invoice inbox replaces the extraction and matching agents and `AIInvoiceCreator`; issues CLD-3176 to CLD-3180 |
| [024](adr/024-import-data-normalization.md) | Import Data Normalization | 📋 Not started — normalisers, `DuplicateDetector`, `AIImportService` do not exist; now points to ADR-064 (inbound-engine contracts) |
| [025](adr/025-idempiere-development-assistant.md) | iDempiere Development Assistant | 📋 Not started — dev-assistant agent and tools do not exist; only the AD metadata RAG (`rag/ingest/ADMetadataIngestor.java`, ADR-040) is related |
| [030](adr/030-ecommerce-operations-automation.md) | E-Commerce Operations Automation | 📋 Not started — import, image and classification agents and their `AIG_*` tables do not exist |

---

## Strategy, Data and Access (026–029)

| ADR | Title | Status (checked in code) |
|-----|-------|--------|
| [026](adr/026-vector-database-strategy.md) | Vector DB Strategy (pgvector) | ✅ Implemented as amended by ADR-066 (CLD-3136) — `AIGEmbeddingStore` on `AIG_Embedding`, `vector(1024)` with HNSW index (migration `202612120100_CLD-3136.sql`); without pgvector RAG is off and the health check *pgvector Extension* says why |
| [027](adr/027-implementation-roadmap-priority.md) | Implementation Roadmap & Priority | 📝 Decision only — its technology table still says LangChain4j 0.35 / Java 11 (stale) |
| [028](adr/028-idempiere-mcp-applicability-study.md) | iDempiere-MCP Applicability Study | 📝 Decision only (study) — acted on by the embedded MCP server (`com.cloudempiere.ai.mcp/.../McpServlet.java`) |
| [029](adr/029-multi-tenant-ai-access.md) | Multi-Tenant AI Access | 🚧 Partial — provider access enforced in `AIService.java:538,781,1943` (`MAIProvider.isAccessible`, `model/MAIProvider.java:166`), MCP (`McpServlet.java:163`) and UI (`AIChatGadgetFactory.java:257`); the ADR's tier model (`AIG_AccessTier`, service-provider role flag, dual-query AD context, justification audit) is not built |

---

## Chat UX, Rendering & Integration (031–041)

| ADR | Title | Status (checked in code) |
|-----|-------|--------|
| [031](adr/031-chat-panel-langchain4j-chatmodel-integration.md) | Chat Panel LangChain4j Integration | ✅ Implemented — `AIChatWidget.java:1519` → `AIService.chatStreamingWithContext` (`AIService.java:747`), `ThreadAwareChatMemory` (`AIService.java:588`), stop button (`AIChatWidget.java:186-201`), tests (`ThreadAwareChatMemoryTrimTest`, `AIServiceToolsTest`) |
| [032](adr/032-testing-strategy.md) | Testing Strategy | 🚧 Partial — unit tier (825 tests on 2026-12-12) runs in CI on every PR and fails on a red test (`.github/workflows/ci.yml`, `run-unit-tests.sh --coverage`, CLD-3134); line coverage 14.5 % (2026-12-11, [TESTING.md](TESTING.md#coverage-baseline)); integration tests local only (Garden World DB + OSGi runtime); MCP: `McpServletTest` in the unit tier, `mcp-tests/run-all.sh` checks `/ai-mcp` on a running server (local only) |
| [033](adr/033-streaming-thinking-timeline-ux.md) | Streaming + Thinking Timeline UX | ✅ Implemented — streaming and tool timeline (`AIService` `ERPStreamingAgent`; `AIChatWidget` → `AIChatStreamingMessage` with `StreamingMarkdownRenderer`); thinking per provider: `thinking` in the provider's `ai.provider` document (ADR-069; off by default) turns on extended thinking of the Anthropic and Bedrock streaming models (`LangChain4jProviderFactory.createAnthropicStreamingModel`, `createBedrockStreamingModel`), `AIService` passes `onPartialThinking` to the timeline, masked line by line by the output guard (`GuardedStreamCallback.onThinking`) (CLD-3137) |
| [034](adr/034-google-gemini-provider-integration.md) | Google Gemini Provider | 📋 Not started — no Gemini provider type, class or jar; the Java 11 / LangChain4j 0.35 blocker is gone |
| [035](adr/035-java-version-strategy.md) | Java Version Strategy (11 → 17) | ✅ Implemented — every bundle is JavaSE-17 (e.g. `com.cloudempiere.ai.core/META-INF/MANIFEST.MF:7`), LangChain4j 1.20.0 embedded (`com.cloudempiere.ai.deps/META-INF/MANIFEST.MF:9`) |
| [036](adr/036-chat-ownership-and-sharing-model.md) | Chat Ownership & Sharing | 🚧 Partial — private and global chats wired (`MAIChat.java:384`); sharing is a stub: `ChatAccessService` does not exist, `MAIChat` access methods are commented out (`MAIChat.java:25-27,266`), `AIChatWidget.java:96` always returns OWNER; `AIG_ChatOwnership` / `MAIChatOwnership` exist but are not called |
| [037](adr/037-language-detection-session-management.md) | Language Detection & Session Language | ✅ Implemented — `LanguageDetectionService` used in `AIService.java:181,1048-1140,1731`; session overrides in memory as decided; detection logs no chat text and no ERROR for an undetected language (section 4 amended 2026-12-14, CLD-3132, `LanguageDetectionServiceTest`) |
| [038](adr/038-user-friendly-error-handling.md) | User-Friendly Error Handling | ✅ Implemented — `AIErrorHandler.handleError` called from `AIChatWidget.java:1453,1676` and `AIUIService.java:178`; creates AD_Issue (`AIErrorHandler.java:342,402`); wired in the widget, not in `AIService` |
| [039](adr/039-chat-panel-record-zoom-drill.md) | Record Zoom & Drill | 🚧 Partial — zoom links via `ZoomLinkProcessor` (`AIChatStreamingMessage.java:1320`, `AIMessageRenderer.java:121`) and `onZoom` (`AIChatWidget.java:336,835`); the unwired pattern-based record links were removed (CLD-3139); chart drill and zoom-across do not exist |
| [040](adr/040-embedding-ingestion-evolution.md) | Embedding Ingestion Evolution | ✅ Implemented as amended by ADR-066 (CLD-3136) — `K_Entry` on save (`KEntryEventHandler`), bulk by the process RAG Ingestion (maintenance) (menu or `AD_Scheduler`) over every `IKnowledgeIngestor`; one row per source record; last ingestion from `AIG_Embedding` |
| [041](adr/041-chain-maintainability-ui-configuration.md) | Chain Maintainability & UI Config | 📋 Not started — no chain tables or classes; only prompt text is DB-configured (ADR-059); ADR-064 now points here |

---

## Providers (042)

| ADR | Title | Status (checked in code) |
|-----|-------|--------|
| [042](adr/042-ai-hub-provider-integration.md) | AI Hub Provider | ✅ Implemented — registered in `LangChain4jProviderFactory.java:136-139`, OpenAI-compatible chat, streaming, embeddings (`:473-499`), mock hub (`:162`) |

---

## UI Components & Security (047–059)

| ADR | Title | Status (checked in code) |
|-----|-------|--------|
| [047](adr/047-streaming-chat-rendering-best-practices.md) | Streaming Chat Rendering | ✅ Implemented — `ChunkCleaner`, 50 ms batched rendering, one `StreamingMarkdownRenderer` with table states; incomplete code blocks are held back, a table still arriving is closed in the partial HTML with a loading row, and a tool step after a table is placed after it (`StreamingMarkdownRenderer.renderCurrentState`, `appendRawHtml`; `StreamingTableRenderingTest`, CLD-3137); incomplete lists not handled. Errors: one friendly message per category, the same in chat and streaming (`AIErrorHandler`, `AIErrorCategoryTest`) |
| [048](adr/048-comprehensive-security-strategy.md) | Comprehensive Security (OWASP LLM) | 🚧 Partial — InputGuard, OutputGuard, CostGuard wired (`AIService.java:438-483,557-699`; `ERPAgent.java:38-39`), seven detectors in `guardrails/detect/`, `ReadOnlySqlValidator` (`SecureDatabaseQueryExecutor.java:374`); every refusal (input and output guardrail, refused query) recorded in `AIG_SecurityViolation` (`SecurityViolationLog`, AI Provider window tab, CLD-2546); missing: base64 / zero-width checks, per-tenant rate limiter, response cache; `ExecutionGuard` used only by tests |
| [049](adr/049-mcp-client-external-tools-integration.md) | MCP Client for External Tools | ✅ Implemented without the AD tables — `MCPToolProviderFactory.forCaller()` on all chat paths (`AIService.java:671,1208,1827`); servers from the AI setting `mcpServers` (ADR-069) |
| [050](adr/050-plugin-health-prerequisite-verification.md) | Plugin Health & Prerequisite Checks | ✅ Implemented — checks registered in core `IHealthService` by `AIHealthCheckRegistrar`; the chat's availability comes from the AI's own checks only (AIG_Provider table, an active provider; `AIPluginHealthService.getChatUnavailableReason`), so another plugin's failing check does not hide it; Retry re-runs the checks (CLD-3139) |
| [051](adr/051-zk-ui-defensive-programming.md) | ZK UI Defensive Programming | 🚧 Partial — `AIErrorHandler` wired (`AIChatWidget.java`); the chat uses the real `health/AIUIService` and `Result` (CLD-3139); `AIErrorDesktopListener` does not exist |
| [052](adr/052-ai-chat-widget-core-decoupling.md) | AI Chat Widget Core Decoupling | 🚧 Partial — `AIChatGadgetFactory` is a DS `IDashboardGadgetFactory`; core still calls the gadget from `HelpController.java:176` (iDempiereCLDE) until ADR-053 |
| [053](adr/053-floating-chat-bubble-zero-core-changes.md) | Floating Chat Bubble | 📋 Not started — no bubble classes, no `zk.xml` / `lang-addon.xml`; the "after v11" precondition is met (v14) |
| [054](adr/054-html-only-chat-message-storage.md) | HTML Message Storage | ✅ Implemented (variant: both formats kept) — HTML saved to `ContentHTML` (`AIChatWidget.java:1423-1425`, migration `202602051111_CLD-1704.sql`), reload falls back to `AIMessageRenderer` (`AIChatWidget.java:683-705`) |
| [055](adr/055-constrained-markdown-syntax-support.md) | Constrained Markdown Sanitization | 🚧 Partial — `MarkdownSyntaxSanitizer` in streaming (`AIChatStreamingMessage.java:201,503`), `MarkdownValidator` on final render (`:1279`); per-provider limits on `AIG_Provider` do not exist |
| [056](adr/056-html-field-length-handling.md) | HTML Field Length Handling | ✅ Phase 1 — the HTML is checked against `ContentHTML` when the answer is saved (`MAIChatEntry.createAIResponse`, `ChatEntryHtml`); HTML that does not fit is left out and the answer is rendered from markdown on reload, instead of failing (CLD-3139); phase 2 not started |
| [057](adr/057-context-aware-pii-detection.md) | Context-Aware PII Detection | 🚧 Partial — `InputGuard` → `PiiDetector` wired (`AIService.java:311,454,568,941`) with a Luhn check and bank-account detection off (`guardrails/detect/PiiDetector.java:44-46`); context-aware detector and config tables do not exist |
| [058](adr/058-ai-provider-user-role-access-control.md) | Provider-Level Role Access Control | ✅ Implemented — UI (`AIChatGadgetFactory.java:257-260`) and backend (`AIService.java:441` chat, `:564` chatWithContext, `:815` chatStreamingWithContext, `:1819` execute → `hasAccess`/`requireAccess` `:2008-2029` → `MAIProvider.isAccessible`); tested in the database by `ProviderAccessDbTest` (CLD-2541) |
| [059](adr/059-configurable-system-prompt-architecture.md) | Configurable System Prompt (`MAIPromptConfig`) | ✅ Implemented — `AIService.java:1199,1692,1732` → `MAIPromptConfig.getPromptText`; context table deferred as decided |

---

## Schema, Prompts, Commands, Usage, RAG Store, Data Access and Settings (060–069)

| ADR | Title | Status (checked in code) |
|-----|-------|--------|
| [060](adr/060-ad-metadata-schema-cache.md) | AD Metadata Schema Cache | ✅ Implemented — `ADSchemaCache` used by `ERPTools` on chat and MCP paths; stored in a `CCache` on `AD_Column`, so Cache Reset and column changes clear it (CLD-3139) |
| [061](adr/061-sql-context-enrichment.md) | SQL Context Enrichment | 🚧 Partial (lighter form) — `queryDatabase` returns `schemaHints` (`ERPTools.java:176-178,1033`); `ADContextService` / full table context do not exist |
| [062](adr/062-schema-aware-system-prompt.md) | Schema-Aware System Prompt | 🚧 Partial — tier 3 (RAG over AD metadata via `RagTools`, `AIService.java:1188-1191`) works; tier 1 (table list in the prompt) and `SchemaAwarePromptBuilder` do not exist; the unwired `RAGContextManager` / `RAGConversationService` were removed (CLD-3139) |
| [063](adr/063-role-based-prompt-profile-routing.md) | Role-Based Prompt Profile Routing | 🚧 Phase 1 done — `PromptProfileResolver.resolve()` called from `AIService.java:1787`; the existing `SYSTEM_ADDENDUM` row becomes the default by migration `202612141900_CLD-3132` (the step was missing from CLD-1767); phases 2 and 3 do not exist |
| [064](adr/064-ai-consumes-platform-commands.md) | AI Consumes Platform Commands (workspace ADR-136) | 🚧 Partial (2026-12-15, CLD-3167) — decision 1 and the channel rules of decision 3: runtime tools from `AIToolProviders.collectRuntime` in chat (`AIService.java:738,1305,1928,2006`) and MCP (`McpServlet.java:185`); bridge `com.cloudempiere.command.ai` (`CommandToolProvider`, `ChatChannelAccess`, `McpChannelAccess`). First command `request.create` (iDempiereCLDE `com.cloudempiere.command.request`), tested in the database by `RequestCommandDbTest`; Apply from the chat with the `ExecutionGuard` gate (`ToolProposal`, `IToolProposalProvider`, `AIProposalCard`, bridge `CommandProposalProvider`); decisions 4–6 not started |
| [065](adr/065-usage-recording-per-request.md) | Usage Recording per Request | ✅ Implemented — `UsageCountingChatModel` + `UsageRecorder` in `AIService` (`recordUsage`, streaming completion); `MAIBudget.refreshFromUsage`; embedding tokens since CLD-3136 (`UsageCountingEmbeddingModel`) |
| [066](adr/066-rag-store-on-aig-embedding.md) | RAG Store on AIG_Embedding | ✅ Implemented (CLD-3136) — `AIGEmbeddingStore`, `RagAccess`, `UsageCountingEmbeddingModel`, process `RagIngest` |
| [067](adr/067-ai-data-access-columns-and-violations.md) | AI Data Access by Column, Security Violation Log | ✅ Implemented — `ColumnAccessGuard` in `SecureDatabaseQueryExecutor`; role-filtered schema tools in `ERPTools`; AI setting `queryDatabaseEnabled` (ADR-069); `SecurityViolationLog` → `AIG_SecurityViolation` (CLD-2546) |
| [068](adr/068-structured-data-tool.md) | Structured Data Tool; Free SQL Only as a Fallback | ✅ Implemented — `readTable` in `ERPTools` → `SecureDatabaseQueryExecutor.readTable` (core `Query` with the role's access filter, `StructuredRead` builds the WHERE clause with bind values, names of referenced records); `queryDatabase` only for sums, counts and grouping |
| [069](adr/069-ai-settings-in-one-place.md) | AI Settings in One Place | ✅ Implemented — AD_Dataset documents `ai.provider` (AIG_Provider, schema `ai/provider-settings`) and `ai.settings` (AD_Role → AD_Org → AD_Client, schema `ai/settings`) read through core.base's dataset API (`Datasets.resolve`, a System provider `Datasets.systemDefaults()`, iDempiereCLDE ADR-043) by `AIDatasets` (cached per tenant); read by `ProviderSettings` and `AISettings`, defaults in `AIDefaults`, list in `docs/reference/SETTINGS.md`; AI Provider tab and save check wait for iDempiereCLDE PR #7657 |
| [070](adr/070-no-model-knowledge-in-the-plugin.md) | No Model Knowledge in the Plugin | ✅ Implemented — models, request settings and prices are data; `MessagesRequest`, `bedrockParameters`, `ModelPrices.matches` (CLD-3145, `ModelRequestTest`, `LiveModelTest`) |
| [071](adr/071-rag-rows-per-language.md) | RAG Rows per Language | ✅ Implemented — `ad_language` on every row, row id with the language (`AIGEmbeddingStore.idFor`), search in the user's language first (`RagService.search`) (CLD-3132, `RagIngestTest`, `EmbeddingUsageTest`) |
| [072](adr/072-generic-dictionary-ingestion.md) | Generic Dictionary Ingestion for RAG | 🚧 Partial — first step: list of sources in schema `ai/rag-sources` (`DictionarySources`), generic text in every system language (`ADMetadataIngestor`), access rules `RagAccess.Rule` with deny by default, `findADEntity` filters by kind; second step: list values, references, validation rules, fields and columns with their parent's access (`access_id`), fields and columns off until the cost is measured (CLD-3132, CLD-3166, `DictionarySourcesTest`, `DictionaryIngestTest`, `AIGEmbeddingStoreTest`) |
| [073](adr/073-postgresql-only.md) | PostgreSQL Only | ✅ Implemented — a rule, no code: new migrations only in `migration/postgresql`; `migration/oracle` is history (CLD-3132) |

---

## Summary

| Status | Count | ADRs |
|--------|-------|------|
| ✅ Implemented | 32 | 002, 003, 004, 006, 007, 008, 012, 013, 026, 031, 033, 035, 037, 038, 040, 042, 047, 049, 050, 054, 056, 058, 059, 060, 065, 066, 067, 068, 069, 070, 071, 073 |
| 🚧 Partial / present, not called | 22 | 009, 010, 011, 014, 015, 016, 018, 019, 023, 029, 032, 036, 039, 048, 051, 052, 055, 057, 061, 062, 063, 072 |
| 📋 Not started | 11 | 017, 020, 021, 022, 024, 025, 030, 034, 041, 053, 064 |
| 📝 Decision only | 3 | 001, 027, 028 |
| ⚠️ Superseded | 1 | 005 (→ ADR-012) |

---

## Real gaps (2026-12-11)

**Bugs**

- Fixed in CLD-3139: long answers refused (ADR-056), batch and `execute` agents without system prompt (ADR-008),
  `execute` failing for lack of chat memory, chat health stubs (ADR-050/051).
- Fixed in CLD-3135: usage and cost recorded only on the streaming path, with hard-coded prices, and sub-cent
  requests never reaching the budget (ADR-013, ADR-065).
- Fixed in CLD-3136: RAG never ran — the store could not write `AIG_Embedding`, the column had the wrong dimension,
  search ignored the role, nothing filled the store in bulk, and the ingestors and the save path used columns and a
  table that do not exist (ADR-012/026/040, ADR-066).

**Not reachable**

- Domain agents and tools (sales, inventory, purchasing, support, kb; ADR-009/010/011/016/018/019): no
  `IAIToolProvider`, and `OrchestratorAgent` has no caller.
- Chart context is never requested (ADR-017).

**Not recorded / not configured**

- Chat sharing is a stub that always returns OWNER (ADR-036).
- Every refusal is recorded in `AIG_SecurityViolation` since CLD-2546; `ExecutionGuard` gates the chat's Apply button since CLD-3167 (ADR-048, 014, 064).

**Dead code to wire or delete**

- Unused models `MAIEmbedding`, `MAIIngestionMetadata` (its table does not exist; ingestion time comes from
  `AIG_Embedding`, ADR-066), `MAIProviderAccess` (ADR-006). `MAIModelPricing` is used since CLD-3135; `AIMetricsListener` and its `UsageMetrics` DTO were deleted. `RAGConversationService`, `RAGContextManager`,
  `ChatRecordLinkRenderer`, `RecordReferenceExtractor` and the legacy `provider/dto` classes were deleted in CLD-3139.

**Stale ADR texts** — status headers or Java 11 / LangChain4j 0.35 notes contradict the code in ADR-001, 002, 004,
016, 026, 027, 029, 031, 033, 036, 037, 038, 039, 047, 054, 055, 060, 061, 062.

---

## Test coverage (2026-12-11)

Static check — which production classes are referenced by any test. Measured line coverage (JaCoCo, unit tier,
CLD-3134): **14.5 %** of lines; guardrails 87.6 %, mcp 73.5 %, core 71.6 % — per package in
[TESTING.md](TESTING.md#coverage-baseline).

| Bundle | Classes | Referenced by a test |
|--------|---------|----------------------|
| `com.cloudempiere.ai.core` | 153 | 55 (35 %) |
| `com.cloudempiere.ai.mcp` | 5 | 3 — `McpServlet` and `McpBundleStarter` untested |
| `com.cloudempiere.ai.kb` | 12 | 0 |
| `com.cloudempiere.ai.sales`, `inventory`, `purchasing`, `support` | 3 each | 0 |

- 50 test files; the tier annotations appear 418 × `@UnitTest`, 20 × `@IntegrationTest`, 3 × `@E2ETest`.
- The 7 guardrail detectors (`guardrails/detect/`) are tested directly since CLD-3134 (`GuardrailDetectorsTest`).
- Also untested: `ERPStreamingAgent`, `PromptProfileResolver`, `BedrockClients`, `ChunkCleaner`, most `I_`/`X_`/`M`
  models (3 of 32 referenced).
- Fully referenced: the tool-provider SPI (`provider/langchain4j/tools`) and the MCP client (`provider/langchain4j/mcp`).
- **CI** runs the unit tier (830 tests) on every push and PR and fails on a red test; coverage is in the job summary
  (CLD-3134). Integration tests run locally only ([TESTING.md](TESTING.md)).
