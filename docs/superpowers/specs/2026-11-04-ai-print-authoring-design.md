# AI print authoring: design

Date: 2026-11-04 · Status: ready for approval · Related: CLD-2538 (FreeMarker print template plugin), CLD-2542 (embedded MCP server), the "FreeMarker × LLM MCP for iDempiere" project plan (referred to below as *the research plan*).

## 1. Intent

People ask, in the iDempiere AI chat or from an MCP client such as Claude Code, for a printout or report: "an invoice with our logo and lines grouped by product category", "a list of open items by customer, as XLSX". The AI understands the tables, columns, descriptions and the variables a template can use. It builds a **new** print output, shows a preview rendered by the server, and refines it when asked. A person then switches documents over to it.

The main goal is that outputs are **easy to make and easy to maintain**. Maintaining means the AI can explain an existing output, copy it and change the copy. Anyone can read what it produced: templates are short, commented, and built on shared layout parts.

## 2. Goals, non-goals, anti-goals

**Goals**
- One set of tools, used by both the chat and MCP clients.
- Three output engines, delivered in stages: FreeMarker (stage A, then B.ii), native print formats (B.i), Jasper (B.iii).
- Every output can be previewed on the server before anyone uses it, for any engine.
- The plugin's security gaps are closed before the AI can write templates.

**Non-goals (this project)**
- The research plan's non-print uses: agent views, prompt library, notifications, AD→MCP code generation, `${ai()}`. Most of them fit later on the same foundation; they are not in scope here.
- The Quarkus MCP server and "Template Service" from the research plan. The embedded MCP server (CLD-2542) is merged and replaces them.
- A visual layout designer.

**Anti-goals (a failure even if it works)**
- The AI changes an output that is already in use.
- The AI writes SQL, `WhereClause` text, print-format-item scripts, or Java/Groovy expressions that run on the server. The one exception is Jasper for admin users (D7).
- One tenant sees another tenant's template or data.
- Outputs that only a developer can maintain.

## 3. Decisions

| # | Decision | Source |
|---|---|---|
| D1 | The AI only **creates new records or copies**. It may change its own **drafts**: records it created that nothing uses yet. Using an output (on a document type, a process, a window or a print form) is a person's step, and the AI has no tool for it. | user ("yes") |
| D2 | Tools are LangChain4j `@Tool` classes. The chat (`AIService`) and the embedded MCP server (`com.cloudempiere.ai.mcp`, `McpToolCatalog`) expose the same classes. | CLD-2542, user |
| D3 | Rendering and preview run inside iDempiere through `Core.getReportContent(ReportContentRequest, …)` (IDEMPIERE-7070). This one path covers FreeMarker, Jasper and native output. | research, research plan D2 |
| D4 | Security fixes to the print template plugin go upstream through the fork `cloudempiere/idempiere-print-template` (git subtree in `capabilities/idempiere-print-template`). The AI parts live in a CloudEmpiere bundle. | research plan D3 |
| D5 | Stages: **0** hardening → **A** POC (FreeMarker document printout) → **B.i** native → **B.ii** FreeMarker in full → **B.iii** Jasper. | user (A/B), research plan (P0) |
| D6 | Template linting blocks `?api`, `?new`, `?eval` and `?interpret`. It allows `?eval_json`, which templates need for JSON columns. | research |
| D7 | **Admin users only, for now.** All write tools, for every engine, are offered only to admin roles: roles listed in AD_SysConfig `AI_PRINT_AUTHORING_ROLES` (default: the tenant's admin role). Read-only tools follow normal role access. For Jasper, admins may write new reports, query and expressions included. The query must pass `ReadOnlySqlValidator`; expressions aren't checked yet, and that risk is accepted for admins. Before any non-admin role gets write tools, an expression check (only field and parameter references) is needed. | user ("start with admin user") |

## 4. Facts the builder can rely on

- **Engine choice per print format.** Each renderer factory returns null when it doesn't apply, and the first non-null one wins.
  - FreeMarker factory, ranking 100: applies when `AD_PrintFormat.AD_PrintTemplate_ID` is set.
  - Jasper factory, ranking 0: applies when the process has `JasperProcess_ID`/`JasperReport`.
  - Otherwise the native `ReportEngine` renders.
  - The `IReportContentProcessor` chain (ZUGFeRD, PDF/A, watermark, signing) runs after any engine.
- **Template data model** (`PO2MapBuilder`):
  - record columns; foreign keys become `{id, display}`; encrypted columns are left out;
  - children by convention: `<Table>Line` → `lines`, `<Table>Tax` → `taxes`, or declared through `AD_PrintTemplate_Include` (`TargetName`, `AD_Table_ID`, `WhereClause`, `OrderByClause`, `MaxRows`);
  - also `ctx` and `assets`; in list mode `rows` and `count`;
  - JSON columns arrive as strings.
- **`AD_PrintTemplate` columns:** `Name`, `Description`, `Help`, `AD_Table_ID`, `TemplateBody`, `TemplateEngineType`, `TemplateEncoding`, `OutputContentType`, `OutputFileExtension`, `IsBinaryOutput`. The plugin already has `TemplateValidateProcess` and `JsonGridTabExporter`.
- **Native API:** `MPrintFormat.createFromTable`, `createFromReportView` and `copy`; `MPrintFormatItem.createFromColumn`; the "Synchronize Print Format Items" process.
- **Embedded MCP today** (`com.cloudempiere.ai` master):
  - Streamable HTTP on `/ai-mcp`; Bearer token → `RequestContextService`; AI access check through `MAIProvider.getForUser`.
  - The catalog is **hard-coded** to `new ERPTools(provider, ctx)` and `RagTools`. There is no way for another bundle to add tools, and no per-tool permission or readOnly/destructive hints.
- **Gaps in the plugin, confirmed in code** (fixed in stage 0):
  1. One static FreeMarker `Configuration`, cached by template name, while `DatabaseTemplateLoader` resolves the name with `Env.getCtx()` and `AD_Client_ID IN (0,?)`. Tenants can get each other's template body.
  2. Include `WhereClause` is raw SQL; only `;` and `--` are rejected.
  3. `SAFER_RESOLVER`, `VERSION_2_3_31`, and the `?api` built-in is not switched off.
  4. There is no render time limit and no output size limit.
  5. FreeMarker is 2.3.33.

## 5. Architecture

```
chat (AIService) ─┐                       ┌─ ERPTools, RagTools  (com.cloudempiere.ai)
                  ├─ IAIToolProvider[] ───┤
MCP (/ai-mcp) ────┘   (new OSGi SPI)      └─ PrintAuthoringTools (new bundle)
                                                │  reads: AD dictionary, POInfo, PO2MapBuilder
                                                │  writes: AD_PrintTemplate(+Include), AD_PrintFormat(+Item), AD_Process (Jasper)
                                                └─ preview: Core.getReportContent(...)
```

- **New SPI in `com.cloudempiere.ai.core`:**
  - `IAIToolProvider { Object createTools(Properties ctx); boolean isAvailable(Properties ctx); }`, registered as an OSGi service.
  - `McpServlet.catalog()` and `AIService` both add every available provider's tool object.
  - This follows boundary rule #5: capabilities talk through services, not `Require-Bundle`.
- **Write marking for MCP:** the catalog marks each tool readOnly or destructive (MCP `annotations`), from a small annotation or naming rule the builder picks. Write tools need the per-tenant switch `AI_PRINT_AUTHORING_ENABLED` (AD_SysConfig, default `N`).
- **New bundle `com.cloudempiere.ai.printing`:**
  - Lives in the `com.cloudempiere.ai` repo as a domain module, like `.sales` (my call).
  - Gets LangChain4j from `com.cloudempiere.ai.deps`, and the template model through `Import-Package` of `org.idempiere.print.template.model`.
  - Rendering uses only core API.
- **Context and permissions in every tool:**
  - Every tool uses the request `ctx` it was built with, never `Env.getCtx()`.
  - Reads check `MRole.isTableAccess(table, true)` and `isCanReport`. Writes check write access to `AD_PrintFormat`/`AD_PrintTemplate`.
  - Records are saved under the caller's client and org.
- **Draft rule (D1) in code.** A record counts as an AI draft when both hold:
  - it was created through these tools (marked in `Description` as `AI draft:` plus a one-line purpose; later this moves to the version table, §9);
  - no `C_DocType`, `AD_PrintForm`, `AD_Process`, `AD_Tab` or `AD_PrintFormat` (as a child format) references it.

  An update tool refuses anything else.
- **Draft ownership (my call).** Any user in the tenant who has write access may update a draft, not only the person who created it. A person editing it by hand in the window keeps it a draft. Draft status depends only on whether something uses the record, not on who edited it.
- **Shared layout parts (my call).** The AI creates new parts only. A part counts as in use as soon as a template that is in use `#include`s it, and from then on only a person changes it. `copyPrintOutput` copies the template and its includes, but keeps pointing at the same shared parts. To restyle, the AI creates a new part and a draft copy that uses it.
- **When the template plugin is missing (my call).** `Import-Package org.idempiere.print.template.model` is `resolution:=optional`. When that package isn't there, the provider leaves out the FreeMarker tools, and the native tools keep working. Stage A also waits on CLD-2538 (PR #6683, still open) being merged and shipped in the composite.

## 5a. New requirement on `com.cloudempiere.ai` (MCP and LangChain4j)

Stage 1 delivers these. Today the plugin has none of them.

| # | Requirement | Why |
|---|---|---|
| R1 | **Tool provider SPI.** Add the OSGi service `IAIToolProvider` (`createTools(ctx)`, `isAvailable(ctx)`) in `com.cloudempiere.ai.core`. `McpServlet.catalog()` adds every available provider's object to `McpToolCatalog.of(...)`, and `AIService` passes the same objects to `AiServices.tools(...)`. Duplicate tool names are logged and skipped, as `McpToolCatalog` does now. | Domain bundles can add tools without editing the MCP servlet or `ERPTools`. |
| R2 | **Tool hints.** Add an annotation such as `@ToolHints(readOnly, destructive, idempotent)` next to `@Tool`. `McpToolCatalog` writes it into the MCP `annotations` (`readOnlyHint`, `destructiveHint`, `idempotentHint`, `openWorldHint=false`). | MCP clients such as Claude Code decide from these whether to ask the user before a call. LangChain4j's `@Tool` has no such field. |
| R3 | **File results.** A tool can return a file (`ToolFile`: name, MIME type, bytes). MCP gets an embedded `resource` up to a size limit, or a `resource_link` above it. The chat gets a download link. Every other tool keeps returning a `String`. | `previewOutput` returns PDF and XLSX. Base64 text inside a string result wastes the model's context. |
| R4 | **Per-tool gate.** Write tools are listed and callable only when the provider says so for this `ctx`: the AD_SysConfig switch, an admin role (D7), and write access. A tool that isn't allowed doesn't appear in `tools/list` at all. | The model never sees tools it can't use, and checks happen in one place instead of in every tool. |
| R5 | **Errors the model can fix.** A validation failure (template error with line and column, unknown variable) is a normal result with `isError=true` and a precise message. Exceptions keep going through `propagateToolExecutionExceptions`. | Validate and fix in a loop is the core of the authoring flow. |
| R6 | **No conversation state in tools.** A catalog is still built per request. Draft identity lives in the database (IDs returned to the model), not in the tool object. | MCP calls have no memory (`MEMORY_ID = "mcp"`), and the chat and MCP must behave the same. |

Out of scope for now: MCP `prompts` and `resources` (for example `ce-template://`), sampling, and `structuredContent`/`outputSchema`. They come later, with the version registry.

No confirmation step is needed for write tools: by D1 they only create unused drafts. Clients may still ask the user, based on R2.

## 6. Tools

Names are camelCase like `ERPTools`. Every result is short text plus the IDs it touched, and errors come back as messages the model can act on.

### Understand: read-only, all stages
| Tool | What it returns |
|---|---|
| `describeDataModel(tableName, recordId?)` | Columns with name, description, display type and FK target; child tables found by convention; template variable paths such as `lines[].M_Product_ID.display`. With `recordId`: a sample of the real data tree, trimmed. |
| `listPrintOutputs(tableName)` | Print formats, templates and Jasper processes for the table: engine, draft or in use, and where each is used. |
| `explainPrintOutput(printFormatId)` | Engine, template body and includes, or the format items, or the Jasper source. This is the "maintain" entry point. |

### Check: read-only
| Tool | What it does |
|---|---|
| `validateTemplate(tableName, body)` | Parses the template with the hardened configuration, runs the lint (D6), and lists variables that aren't in the data model. |
| `previewOutput(printFormatId, recordId?, contentType)` | Renders through `Core.getReportContent`: HTML as trimmed text, PDF/XLSX as a downloadable file plus its size and page count. A preview isn't archived and isn't sent anywhere. |

### Create and change drafts: write
| Stage | Tool | What it does |
|---|---|---|
| A | `createTemplateOutput(name, tableName, body, contentType, purpose)` | Creates an `AD_PrintTemplate` and a new `AD_PrintFormat` (from `createFromTable`) linked to it. Validates before it saves. |
| A | `copyPrintOutput(printFormatId, newName)` | Copies any format the role can read, plus its template, as a new draft. This is the way to "change" an output in use. |
| A | `updateDraftTemplate(printTemplateId, body)` | Drafts only (§5). Validates before it saves. |
| B.i | `createNativePrintFormat(name, tableName, columns[], sortBy[], groupBy[], totals[])` | Uses `createFromTable`, then sets item `IsPrinted`, `SeqNo`, `SortNo`, `IsGroupBy` and summary flags. Never sets the item Script. |
| B.i | `updateDraftPrintFormatItems(printFormatId, changes[])` | Drafts only. Changes the same item fields. |
| B.ii | `setDraftIncludes(printTemplateId, includes[])` | Declares child data as table, filters `{column, operator, value}`, order columns and max rows. The tool turns filters into a parameterized `WhereClause`. The AI never writes SQL. |
| B.ii | `createListOutput(...)` / layout parts | List mode (`rows`/`count`) with CSV and XLSX output. Shared per-tenant layout parts (header, footer, styles) that templates `#include`, so a restyle changes one part. |
| B.iii | `createJasperDraft(name, tableName, jrxml)` / `copyJasperOutput(processId, newName)` | A new `AD_Process` with the jrxml stored as an attachment (`attachment:` deployment). Validation compiles the report. The report's query must pass `ReadOnlySqlValidator`. Admin roles only (D7), and only with a second switch, `AI_JASPER_AUTHORING_ENABLED`. |

The AI gets no tool to use an output in production. Each create or copy result names the field a person sets, for example *Document Type → Print Format*.

## 7. Stages and work

| Stage | Work | Where | Estimate (my call) |
|---|---|---|---|
| **0 Hardening** | Cache key includes the client (or one configuration per client); the loader uses the request ctx; `ALLOWS_NOTHING_RESOLVER` and `?api` off; render time limit and output size limit; FreeMarker 2.3.34; child-data queries (declared includes and the `lines`/`taxes` convention) add tenant and role access filters (`Query.setClient_ID()`, `setApplyAccessFilter(true)`), and an include `WhereClause` containing a comment (`/*`) is rejected as well as `;` and `--`. Core has no SQL validator for this; the include is written by admins only, and the AI tools never write it (structured filters come in B.ii); two-tenant test and a payload test suite. No compatibility path is needed: the plugin isn't used in production yet. For upstream, the strict settings are the default, and an AD_SysConfig setting can relax them. | plugin, upstream through the fork | 3–4 d |
| **1 Tool SPI** | R1–R6 (§5a); `AI_PRINT_AUTHORING_ENABLED`. | `com.cloudempiere.ai` | 2–3 d |
| **A POC** | New bundle with `describeDataModel`, `listPrintOutputs`, `explainPrintOutput`, `validateTemplate`, `previewOutput`, `createTemplateOutput`, `copyPrintOutput`, `updateDraftTemplate`; tests on GardenWorld; a demo from the chat and from Claude Code. | `com.cloudempiere.ai.printing` | 5 d |
| **B.i Native** | Native format tools; preview of native output. | same | 3 d |
| **B.ii FreeMarker in full** | Structured includes, list outputs, layout parts. | same, plus plugin if the include model needs it | 3 d |
| **B.iii Jasper** | Jasper draft and copy tools, compile validation, query check, role gate. | same | 4 d |

Total: about 20–22 days. Stages 0 and 1 can run in parallel, A needs both, and the B stages are independent of each other.

**Stage A is done when:**
- In GardenWorld, from the chat *and* from Claude Code over MCP, a user asks for an invoice printout.
- They get a draft template and print format, see a PDF preview, and ask for a change, which updates the draft.
- A person then sets the print format on the invoice document type, and the invoice prints with it.
- A non-admin user does not see the write tools, and in a tenant with the switch off nobody does.
- Tenant B never sees tenant A's draft.

## 8. Left to the builder

- How tool objects find the data-model and lint helpers (shared utility class or service).
- How the file returned by a PDF/XLSX preview is delivered in the chat compared with MCP (MCP resource, link, or base64 under a size limit).
- The marking for readOnly and destructive tools in `McpToolCatalog`.
- Test layout, as long as it follows `idempiere-testing` (ADR-020).

## 9. Later (not in this project)

- The research plan's version registry: `AD_PrintTemplate_Version` (Draft, Approved, Retired; author type; rationale; checksum), "approve means copy into `TemplateBody`", and `AD_PrintTemplate_Test` snapshots. It replaces the `AI draft:` marking.
- The research plan's agent views, prompts, mail and notification templates on the same tools.
- Opening the write tools to non-admin roles, after the Jasper expression check and per-tool role permissions in the MCP server (CLD-2543 direction).
- v14 `IReportFormatSelectorFactory` (IDEMPIERE-7151), once it reaches our fork.
