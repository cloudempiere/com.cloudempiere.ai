# Stage 0: Print Template Hardening Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Close the FreeMarker print template plugin's security gaps before any AI writes templates: tenant isolation, sandbox, child-query access, and render limits.

**Architecture:** All changes sit inside the git subtree `capabilities/idempiere-print-template` of iDempiereCLDE and are upstream-worthy. The one shared `Configuration` becomes one per client, with a loader bound to that client. Rendering goes through a single guarded call with an output cap and a time limit. Child queries get tenant and role filters.

**Tech Stack:** Java 17, iDempiere v14 OSGi, FreeMarker 2.3.34, Tycho 4.0.8, JUnit 5 (`org.idempiere.test.AbstractTestCase`).

**Spec:** `docs/superpowers/specs/2026-11-04-ai-print-authoring-design.md` §4 "Gaps in the plugin" and §7 stage 0.

**Repo / branch:** iDempiereCLDE, new worktree from `master` (@ `7f869e1146` or later), branch `fix/cld-2548-print-template-hardening`. The Linear issue is created with the project. Plugin root below: `P=capabilities/idempiere-print-template/org.idempiere.print.freemarker`.

## Global Constraints

- Every change inside the subtree must be acceptable upstream. CloudEmpiere-only build files are named `pom-cloudempiere.xml` and never pushed upstream.
- FreeMarker `2.3.34`, `Configuration.VERSION_2_3_34`.
- New AD_SysConfig keys use the plugin's prefix `PRT_FREEMARKER_`. The defaults are strict: `PRT_FREEMARKER_STRICT=Y`, `PRT_FREEMARKER_MAX_OUTPUT_KB=20480`, `PRT_FREEMARKER_TIMEOUT_SECONDS=60`. All are read per client: `MSysConfig.getIntValue(key, default, AD_Client_ID)`.
- `PRT_FREEMARKER_STRICT=N` restores today's behaviour: `SAFER_RESOLVER`, no output cap, no time limit. Tenant isolation and child-query access are not switchable.
- Never call `Env.getCtx()` in the loader or the configuration factory.
- Commits are Conventional Commits with the CLD issue and the trailer `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Don't push or open a PR without the user's approval.
- Build with `scripts/smart-build.sh` (check `df -h ~` first; ask the user if under 20 GB free). Tests run with `-DskipTests=false` against a runtime, as in `capabilities/com.cloudempiere.label.test`.

## Review Focus

1. **A template that `#include`s a name only System (client 0) defines**: the tenant's configuration must still find it through the `IN (0,?)` cascade. Test in Task 2.
2. **Template edited in the window**: the change shows within the 5 s update delay for that client only. Test in Task 2.
3. **PDF output over the cap**: the cap applies to the HTML before the PDF conversion, and the error names the limit. Test in Task 3.
4. **List mode with 1000 rows** stays under the default cap and finishes inside the default time limit, so normal reports don't break. Test in Task 3.
5. **An include `WhereClause` that refers to columns of the child table** (`IsActive='Y' AND QtyOrdered>0`) still works after the access filter is added. Test in Task 4.

---

### Task 1: Test bundle and FreeMarker 2.3.34

**Files:**
- Create: `$P.test/META-INF/MANIFEST.MF`. Fragment of `org.idempiere.print.freemarker`; Require-Bundle `org.adempiere.base`, `org.idempiere.test;resolution:=optional`; Import-Package `org.junit.jupiter.api;version="5.6.0"`, `org.junit.jupiter.api.function;version="5.6.0"`. Same shape as `capabilities/com.cloudempiere.label.test/META-INF/MANIFEST.MF`.
- Create: `$P.test/build.properties`, `$P.test/pom-cloudempiere.xml`. Copy `capabilities/com.cloudempiere.label.test/pom.xml` with these changes: artifactId `org.idempiere.print.freemarker.test`, relativePath `../../../core/org.idempiere.parent/pom.xml`, `idempiere.home` `${project.basedir}/../../../core`.
- Create: `$P.test/src/org/idempiere/print/freemarker/test/FreemarkerSmokeTest.java`
- Modify: root `pom.xml`: add `<module>capabilities/idempiere-print-template/org.idempiere.print.freemarker.test/pom-cloudempiere.xml</module>` after the plugin's module line.
- Modify: `$P/pom.xml` and `$P/pom-cloudempiere.xml`: freemarker `2.3.33` → `2.3.34`.

- [ ] **Step 1: Write `FreemarkerSmokeTest extends AbstractTestCase`, `@Tag("integration")`**

```java
@Test void rendersVariable() throws Exception {
    Template t = new Template("smoke", "Hello ${name}", FreemarkerConfigurationFactory.get(getAD_Client_ID()));
    StringWriter w = new StringWriter();
    t.process(Map.of("name", "World"), w);
    assertEquals("Hello World", w.toString());
}
@Test void runsOnFreemarker2334() { assertEquals("2.3.34", Configuration.getVersion().toString()); }
```

- [ ] **Step 2: Build and run.** Run `./scripts/smart-build.sh`, then `./mvnw -f capabilities/idempiere-print-template/org.idempiere.print.freemarker.test/pom-cloudempiere.xml verify -DskipTests=false -Dtest.groups=integration -Dtest.excludedGroups=e2e,slow`. Expected: compile FAIL, because `get(int)` doesn't exist yet. That's the failure Task 2 resolves. `runsOnFreemarker2334` passes once the jar is bumped.
- [ ] **Step 3: Commit** `test(print-template): test bundle and FreeMarker 2.3.34 (CLD-2548)`

### Task 2: One configuration per client, loader bound to that client

**Files:**
- Modify: `$P/src/org/idempiere/print/freemarker/FreemarkerConfigurationFactory.java`
- Modify: `$P/src/org/idempiere/print/freemarker/DatabaseTemplateLoader.java`
- Modify: callers of `FreemarkerConfigurationFactory.get()`: `FreemarkerReportRenderer.java:90` (use `Env.getAD_Client_ID(printTemplate.getCtx())`) and `TemplateValidateProcess.java:97-98` (use `getAD_Client_ID()`).
- Test: `$P.test/src/org/idempiere/print/freemarker/test/TenantIsolationTest.java`, `SandboxTest.java`

**Interfaces:**
- Produces:
  - `public static Configuration FreemarkerConfigurationFactory.get(int adClientId)`: one instance per client, in a `ConcurrentHashMap<Integer, Configuration>` (bounded by the number of clients). Remove the `get()` without arguments.
  - `public static boolean FreemarkerConfigurationFactory.isStrict(int adClientId)`
  - `public DatabaseTemplateLoader(int adClientId)`
  - `public static void FreemarkerConfigurationFactory.reset()`, used only by tests (package-private if the test is a fragment).

- [ ] **Step 1: Write the failing tests.** Create the templates with `trxName=null` and delete them in `@AfterEach`; the loader reads outside the test transaction.

```java
// TenantIsolationTest
@Test void includeResolvesPerClient() {
    // AD_PrintTemplate Name="cld_part", AD_Client_ID=0 body "SYSTEM"; and AD_Client_ID=11 body "TENANT"
    assertEquals("TENANT", render(11, "<#include 'cld_part'>"));
    assertEquals("SYSTEM", render(0,  "<#include 'cld_part'>"));
    assertEquals("TENANT", render(11, "<#include 'cld_part'>"));   // the order of earlier loads doesn't matter
}
@Test void systemOnlyPartIsFoundByTenant() { /* only client 0 "cld_sys" → render(11, include) == "SYSTEM" */ }
@Test void editIsSeenAfterUpdateDelay() { /* change body of client 11, wait 5.5 s, render(11) shows the new body; render(0) unchanged */ }
@Test void distinctConfigurationsPerClient() { assertNotSame(FreemarkerConfigurationFactory.get(0), FreemarkerConfigurationFactory.get(11)); }

// SandboxTest (client 11, strict default)
@Test void newBuiltinIsBlocked()  { assertThrows(TemplateException.class, () -> render(11, "${'freemarker.template.utility.Execute'?new()('id')}")); }
@Test void apiBuiltinIsBlocked()  { assertThrows(Exception.class, () -> render(11, "${map?api.size()}", Map.of("map", new HashMap<>()))); }
@Test void evalJsonStillWorks()   { assertEquals("3", render(11, "${'{\"a\":3}'?eval_json.a}")); }
```

`render(int client, String body[, Map model])` is a test helper: `new Template("t", body, get(client)).process(model, writer)`.

- [ ] **Step 2: Run.** Expected: compile failure, then FAIL on `includeResolvesPerClient` and `newBuiltinIsBlocked`.
- [ ] **Step 3: Implement.**
  - `build(int adClientId)` keeps today's settings and adds `VERSION_2_3_34` and `setAPIBuiltinEnabled(false)`.
  - `setNewBuiltinClassResolver(isStrict(c) ? TemplateClassResolver.ALLOWS_NOTHING_RESOLVER : SAFER_RESOLVER)`.
  - The date and number formats are read with `MSysConfig.getValue(key, default, adClientId)`.
  - `DatabaseTemplateLoader.findTemplateSource` queries `Name=? AND AD_Client_ID IN (0,?)` with parameters `(name, adClientId)` and the existing order. It passes `Env.getCtx()` only as Query's context argument, never for the client.
- [ ] **Step 4: Run.** Expected: all TenantIsolationTest and SandboxTest PASS.
- [ ] **Step 5: Commit** `fix(print-template): one FreeMarker configuration per client and a strict sandbox (CLD-2548)`

### Task 3: Output cap and time limit

**Files:**
- Create: `$P/src/org/idempiere/print/freemarker/GuardedRender.java`
- Modify: `FreemarkerReportRenderer.java:123` and `:129`: both `template.process(...)` calls go through `GuardedRender.process`.
- Test: `$P.test/src/org/idempiere/print/freemarker/test/GuardedRenderTest.java`

**Interfaces:**
- Produces: `public static void GuardedRender.process(Template template, Object dataModel, Writer out, int adClientId) throws AdempiereException`.
  - Strict mode: wraps `out` in a writer that throws `AdempiereException("Template output exceeds PRT_FREEMARKER_MAX_OUTPUT_KB=<n>")` once more than n KB have been written.
  - Runs `process` on a worker thread, waits `PRT_FREEMARKER_TIMEOUT_SECONDS`, then cancels it with interrupt and throws `AdempiereException("Template render exceeded PRT_FREEMARKER_TIMEOUT_SECONDS=<n>")`.
  - Copies the caller's `ServerContext`/`Env` context to the worker thread, so that `Env.getCtx()` inside the data model resolves the same way.
  - Non-strict mode: calls `template.process` directly.

- [ ] **Step 1: Write the failing tests** (set the per-client SysConfig in the test, restore it in `@AfterEach`).

```java
@Test void outputCapStopsRunawayLoop() {   // MAX_OUTPUT_KB=1
    AdempiereException e = assertThrows(AdempiereException.class, () -> guarded(11, "<#list 1..100000 as i>xxxxxxxxxx</#list>"));
    assertTrue(e.getMessage().contains("PRT_FREEMARKER_MAX_OUTPUT_KB=1"));
}
@Test void timeLimitStopsSilentLoop() {    // TIMEOUT_SECONDS=1
    long t0 = System.currentTimeMillis();
    assertThrows(AdempiereException.class, () -> guarded(11, "<#list 1..2000000000 as i></#list>"));
    assertTrue(System.currentTimeMillis() - t0 < 5000);
}
@Test void pdfIsCappedBeforeConversion() { /* render via TemplateRenderDispatcher to a .pdf file with MAX_OUTPUT_KB=1; expect the same message */ }
@Test void thousandRowListFitsDefaults() { /* list-mode template over 1000 rows of C_BPartner maps, default limits: no exception */ }
@Test void nonStrictHasNoCap() { /* STRICT=N, MAX_OUTPUT_KB=1: 100 KB output renders */ }
```

- [ ] **Step 2: Run.** Expected: FAIL (class missing).
- [ ] **Step 3: Implement `GuardedRender`.** Use a shared bounded `ExecutorService` (daemon threads, named `prt-freemarker-render`). A worker that ignores the interrupt is left to finish; log WARNING with the template name.
- [ ] **Step 4: Run.** Expected: all PASS.
- [ ] **Step 5: Commit** `fix(print-template): cap template output and render time (CLD-2548)`

### Task 4: Tenant and role filters on child queries

**Files:**
- Modify: `$P/src/org/idempiere/print/template/PO2MapBuilder.java:149-161` (`loadChildren`) and `:195-198` (`loadChildrenByFK`)
- Test: `$P.test/src/org/idempiere/print/template/test/ChildQueryAccessTest.java`

- [ ] **Step 1: Write the failing tests.**

```java
@Test void commentInWhereClauseIsRejected() {
    // include WhereClause "1=1 /* x */" on C_OrderLine
    assertThrows(AdempiereException.class, () -> PO2MapBuilder.build(order, List.of(include)));
}
@Test void childColumnsStillWork() { /* WhereClause "IsActive='Y' AND QtyOrdered>0" returns the order's lines */ }
@Test void childQueryAddsAccessFilter() {
    // a role without org access to the line's org: lines are not returned (use a GardenWorld order line moved to an org the test role can't see)
}
```

- [ ] **Step 2: Run.** Expected: FAIL on `commentInWhereClauseIsRejected` and `childQueryAddsAccessFilter`.
- [ ] **Step 3: Implement.**
  - Reject `/*` along with `;` and `--`.
  - Both queries call `.setClient_ID()` and `.setApplyAccessFilter(true)`. Use `MRole.SQL_FULLYQUALIFIED`/`SQL_RO` defaults; see `Query.setApplyAccessFilter(boolean)` in `core/org.adempiere.base/src/org/compiere/model/Query.java`.
- [ ] **Step 4: Run.** Expected: all PASS, including the earlier tasks' tests.
- [ ] **Step 5: Commit** `fix(print-template): tenant and role filters on template child data (CLD-2548)`

### Task 5: Templates without a print template still render, and the upstream contribution

These close the open CLD-2538 criteria that belong here.

**Files:**
- Test: `$P.test/src/org/idempiere/print/template/test/FallbackRenderTest.java`
- Create: `capabilities/idempiere-print-template/SUBTREE.md`. CloudEmpiere-only, never pushed. It records the pull and split/push commands from CLD-2538's agent notes and the rule that `pom-cloudempiere.xml` files stay out.

- [ ] **Step 1: Write the test.** For a GardenWorld print format with `AD_PrintTemplate_ID=0` (for example "Order Header" without a template):
  - `Core.getReportContentRenderer(request)` returns a renderer that is *not* the FreeMarker one;
  - `Core.getReportContent(request, "application/pdf", "pdf")` returns a non-empty PDF.
- [ ] **Step 2: Run.** Expected: PASS. If it fails, stop and report: the ranking-100 factory is taking over.
- [ ] **Step 3: Prepare the upstream branch.** Run `git subtree split --prefix=capabilities/idempiere-print-template -b pt-split`. On a branch from `print-template-fork/main`, cherry-pick the commits of Tasks 2–4 and Task 1's test bundle, leaving out every `pom-cloudempiere.xml`. **Ask the user** before pushing to `print-template-fork` and opening the PR to `muriloht/idempiere-print-template`.
- [ ] **Step 4: Commit** `docs(print-template): subtree workflow and fallback render test (CLD-2548)`
