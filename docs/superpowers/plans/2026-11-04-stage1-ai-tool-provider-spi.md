# Stage 1: AI Tool Provider SPI Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let any bundle add LangChain4j `@Tool` objects to both the AI chat and the embedded MCP server, with readOnly/destructive hints and file results. This covers requirements R1–R6 of the design.

**Architecture:** `com.cloudempiere.ai.core` gets an OSGi service interface `IAIToolProvider` and a collector. Both `AIService` (chat) and `McpServlet` (MCP) build their tool list from `ERPTools`, `RagTools` and every available provider. `McpToolCatalog` reads a new `@ToolHints` annotation into MCP tool `annotations`. A thread-bound `ToolResultFiles` collector lets a String-returning tool attach files, which `McpProtocol` emits as embedded resources.

**Tech Stack:** Java 17, iDempiere v14 OSGi (DS), LangChain4j 1.x (`@Tool`, `ToolSpecifications`, `DefaultToolExecutor`), org.json, JUnit 5.

**Spec:** `docs/superpowers/specs/2026-11-04-ai-print-authoring-design.md` §5 and §5a (R1–R6).

**Repo / branch:** `com.cloudempiere.ai`, worktree from `origin/master` (@ `3833b3d` or later), branch `feat/cld-2549-ai-tool-provider-spi`. Can run in parallel with stage 0.

## Global Constraints

- Tool objects are built per request and bound to the request `ctx`. Never use `Env.getCtx()` inside a tool or a provider.
- Domain bundles use only `Import-Package com.cloudempiere.ai.provider.langchain4j.tools` (exported, version `0.32.0`) and LangChain4j from `com.cloudempiere.ai.deps`. No `Require-Bundle` on `com.cloudempiere.ai.core` (boundary rule #5).
- Tool name clashes: the first one wins, warn in the log. Order: `ERPTools`, `RagTools`, then providers sorted by `getName()`.
- Tools a caller may not use are never listed (R4). The provider decides by what it returns from `createTools(ctx)`.
- New AD_SysConfig key: `AI_MCP_MAX_EMBEDDED_KB` (default `2048`, per client).
- Commits are Conventional Commits with the CLD issue and the trailer `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Don't push or open a PR without the user's approval.

## Review Focus

1. **A provider that throws in `isAvailable` or `createTools`**: the chat and MCP still work with the other tools. The failure is logged, not shown to the user. Test in Task 1.
2. **A provider bundle that is stopped or updated at runtime**: the next request no longer lists its tools, with no restart. Test in Task 1 (service unregistered → not collected).
3. **The same tool name from a provider and from `ERPTools`**: `ERPTools` keeps it in both chat and MCP. Test in Task 3.
4. **A file larger than `AI_MCP_MAX_EMBEDDED_KB`**: the call still succeeds and the text says the file was too large to embed. Test in Task 4.
5. **Files left over from a failed call**: they don't leak into the next call on the same thread. Test in Task 4.

---

### Task 1: `IAIToolProvider` and the collector

**Files:**
- Create: `com.cloudempiere.ai.core/src/com/cloudempiere/ai/provider/langchain4j/tools/IAIToolProvider.java`
- Create: `com.cloudempiere.ai.core/src/com/cloudempiere/ai/provider/langchain4j/tools/AIToolProviders.java`
- Test: `com.cloudempiere.ai.test/src/com/cloudempiere/ai/test/unit/AIToolProvidersTest.java`

**Interfaces:**
- Produces:

```java
public interface IAIToolProvider {
    /** Stable name; also the sort key. */
    String getName();
    /** False hides all this provider's tools for this caller (feature switch, role, missing dependency). */
    boolean isAvailable(Properties ctx);
    /** @Tool objects bound to ctx. Return only the objects this caller may use (R4). Never null. */
    List<Object> createTools(Properties ctx);
}
public final class AIToolProviders {
    /** Tool objects of all available providers, sorted by provider name; failures are logged and skipped. */
    public static List<Object> collect(Properties ctx);
    /** For tests: the same over an explicit provider list. */
    static List<Object> collect(Properties ctx, List<IAIToolProvider> providers);
}
```

`collect(ctx)` gets the providers from `Service.locator().list(IAIToolProvider.class).getServices()` on each call, with no caching, so stopped bundles drop out.

- [ ] **Step 1: Write the failing tests.**
  - `collectsAvailableProvidersSortedByName`: providers "b" and "a" give `[toolA, toolB]`.
  - `skipsUnavailable`.
  - `skipsProviderThatThrows`, covering both `isAvailable` and `createTools`.
  - `returnsEmptyListWhenNone`.
- [ ] **Step 2: Run** `./mvnw -pl com.cloudempiere.ai.test -am verify -DskipTests=false -Dtest=AIToolProvidersTest`. Expected: compile FAIL.
- [ ] **Step 3: Implement both types.**
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** `feat(ai): tool provider SPI for domain bundles (CLD-2549)`

### Task 2: The chat uses the providers

**Files:**
- Modify: `com.cloudempiere.ai.core/src/com/cloudempiere/ai/provider/langchain4j/AIService.java`. Replace the four copies of the `toolsList` block (about lines 563–576, 1103–1111, 1728–1736, 1802–1810 on `3833b3d`) with one call each.
- Test: `com.cloudempiere.ai.test/src/com/cloudempiere/ai/test/unit/AIServiceToolsTest.java`

**Interfaces:**
- Consumes: `AIToolProviders.collect(ctx)` (Task 1).
- Produces: `static Object[] AIService.buildToolObjects(Object erpTools, Object ragToolsOrNull, List<Object> providerTools)`. It returns `erpTools`, then `ragTools` if not null, then the provider tools. Each call site passes `AIToolProviders.collect(ctx)`, and the streaming call site keeps its `ERPTools(provider, ctx, callback)` constructor.

- [ ] **Step 1: Write the failing test.** `orderIsErpRagProviders` and `ragOptional`.
- [ ] **Step 2: Run.** Expected: compile FAIL.
- [ ] **Step 3: Implement `buildToolObjects` and use it at the four call sites.** Keep the existing FINE log lines.
- [ ] **Step 4: Run the test, then the full unit suite** `./mvnw verify -DskipTests=false -Dtest.groups=unit`. Expected: PASS.
- [ ] **Step 5: Commit** `feat(ai): chat agents get tools from registered providers (CLD-2549)`

### Task 3: MCP uses the providers, and tool hints

**Files:**
- Create: `com.cloudempiere.ai.core/src/com/cloudempiere/ai/provider/langchain4j/tools/ToolHints.java`
- Modify: `com.cloudempiere.ai.mcp/src/com/cloudempiere/ai/mcp/McpServlet.java:153-161`: `McpToolCatalog.of(...)` gets `erpTools`, `ragTools`, then `AIToolProviders.collect(ctx)` spread.
- Modify: `com.cloudempiere.ai.mcp/src/com/cloudempiere/ai/mcp/McpToolCatalog.java`. Keep the spec's `Method` in `Entry`, and write `annotations` in `toMcpTools()`.
- Test: `com.cloudempiere.ai.test/src/com/cloudempiere/ai/test/unit/McpToolCatalogHintsTest.java`

**Interfaces:**
- Produces:

```java
@Retention(RUNTIME) @Target(METHOD)
public @interface ToolHints {
    boolean readOnly() default true;
    boolean destructive() default false;
    boolean idempotent() default false;
}
```

- `McpToolCatalog.of(Object...)` signature unchanged.
- Each `tools/list` entry gets `"annotations": {"readOnlyHint", "destructiveHint", "idempotentHint", "openWorldHint": false}`. A method without `@ToolHints` gets `readOnlyHint: true` and the other hints `false`. All of today's tools are read-only, so their behaviour doesn't change.

- [ ] **Step 1: Write the failing tests.**
  - `writeToolHasHints`: `@ToolHints(readOnly=false, idempotent=true)` gives `readOnlyHint=false` and `idempotentHint=true`.
  - `defaultIsReadOnly`.
  - `erpToolsWinsNameClash`: an `ERPTools`-like object first, then a provider object with the same tool name; the catalog calls the first.
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** this test plus `McpProtocolTest` and `McpRequestHandlerTest`. Expected: PASS.
- [ ] **Step 5: Commit** `feat(ai): MCP lists provider tools with readOnly and destructive hints (CLD-2549)`

### Task 4: File results

**Files:**
- Create: `com.cloudempiere.ai.core/src/com/cloudempiere/ai/provider/langchain4j/tools/ToolFile.java`
- Create: `com.cloudempiere.ai.core/src/com/cloudempiere/ai/provider/langchain4j/tools/ToolResultFiles.java`
- Modify: `com.cloudempiere.ai.mcp/src/com/cloudempiere/ai/mcp/McpProtocol.java` `toolsCall` (about lines 139–157 on `3833b3d`).
- Test: `com.cloudempiere.ai.test/src/com/cloudempiere/ai/test/unit/McpFileResultTest.java`

**Interfaces:**
- Produces:

```java
public record ToolFile(String name, String mimeType, byte[] content) {}
public final class ToolResultFiles {
    public static void add(ToolFile file);         // called by a tool during its call
    public static List<ToolFile> drain();          // returns and clears this thread's files
    public static void clear();
}
```

- `McpProtocol.toolsCall` works in four steps:
  1. It calls `ToolResultFiles.clear()` before `catalog.call`.
  2. It calls `drain()` after the call, whether the call succeeded or failed.
  3. For each file of at most `maxEmbeddedKb` KB it appends `{"type":"resource","resource":{"uri":"cloudempiere-file:///<uuid>/<name>","mimeType":…,"blob":<base64>}}`.
  4. For each larger file it appends a text item: `File <name> (<n> KB) is larger than AI_MCP_MAX_EMBEDDED_KB=<max> and was not embedded.`
- `maxEmbeddedKb` comes from `Environment` through a new method `int maxEmbeddedKb(Properties ctx)`. `McpServlet` reads `MSysConfig.getIntValue("AI_MCP_MAX_EMBEDDED_KB", 2048, clientId)`.
- In the chat, `AIService` calls `ToolResultFiles.clear()` before each agent run. Showing the files in the chat panel is stage A's job.

- [ ] **Step 1: Write the failing tests.**
  - `smallFileIsEmbedded`: the blob decodes to the same bytes, and the MIME type is `application/pdf`.
  - `largeFileIsReportedNotEmbedded`.
  - `filesFromFailedCallDoNotLeak`: a call adds a file, then throws; the next call on the same thread has no resource item.
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run all `Mcp*Test`.** Expected: PASS.
- [ ] **Step 5: Commit** `feat(ai): tools can return files, embedded as MCP resources (CLD-2549)`

### Task 5: Docs, and a check against the running server

**Files:**
- Modify: `docs/guides/mcp-server-setup.md`. Add a section "Adding tools from another bundle" covering `IAIToolProvider`, `@ToolHints`, `ToolResultFiles`, and the R4 rule (return only allowed objects).

- [ ] **Step 1:** Ask the user before starting a server. Then build, run with `smart-run.sh`, and call `tools/list` with the token from `scripts/idempiere-mcp-token.sh`. Expected: the same tools as before, now with `annotations`.
- [ ] **Step 2: Commit** `docs(ai): adding MCP and chat tools from another bundle (CLD-2549)`

R5 (errors the model can fix) needs no new code: `propagateToolExecutionExceptions(true)` already turns an exception into `isError=true` with the root message. Stage A's validate tool relies on this and tests it.
