# Match step for the vendor invoice inbox: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** One Match action in the inbox review form and the AI chat fills exact matches, suggests the rest with a reason, hands off record creation to the iDempiere windows, and remembers a person's choices at Apply.

**Architecture:** A match service in the e-invoice capability layers four searches per line (exact → remembered rule → similar text → default charge) over the existing `InboundMatcher.Lookup`; the review form and the chat commands show its result. An optional generic `ICandidateRanker` (lib `com.cloudempiere.dms.api`, package `reading`) lets the AI bridge rank the candidates after Match. Remembering runs inside the Apply transaction, within the role's rights.

**Tech Stack:** iDempiere v14 (Java 17, OSGi DS, ZK 10 CE), Tycho 4.0.8, JUnit 5 (`@Tag("unit")` / `AbstractTestCase` integration on Garden World), LangChain4j 1.20 in the AI repo, PostgreSQL 16.

**Spec:** `docs/superpowers/specs/2026-12-16-invoice-match-design.md` (this repo, branch `cld-3193-invoice-match`).

**Repos:** Tasks 1–7 and 9–10 in iDempiereCLDE (a `cld-3193-invoice-match` worktree from master after #7757 is merged); Tasks 8 and 11 in com.cloudempiere.ai (this worktree). Paths below without a repo prefix are under `iDempiereCLDE/capabilities/com.cloudempiere.einvoice/src/com/cloudempiere/einvoice/` (code) or its `.test` bundle (tests).

## Global Constraints

- No supplier, product or bank account is created or changed from an invoice except by remembering at Apply (spec 4.3, 4.5, 8).
- A field is filled without a person only by an exact rule, the inbound contract's supplier, or a remembered rule; everything else is "suggest".
- The IBAN is never pre-filled and never written from an invoice.
- Every search names the tenant of the message (`AD_Client_ID`); off-thread code never reads tenant/role/language from `Env.getCtx()` (ADR-069).
- Logs: counts and ids only, never invoice text or product names from the invoice.
- The AI ranker can only return candidate ids it was given; the prompt holds no product knowledge (ADR-070). Switch: AI settings dataset, default off.
- Charge rules are per supplier: unique key (AD_Client_ID, C_BPartner_ID, TextKey).
- Migrations: PostgreSQL only, idempotent, `register_migration_script`, translations en_US, sk_SK, cs_CZ, hu_HU, es_CO; IDs from the central ID broker (reserve only with the user's approval).
- ZK: `clde-primary-action` for Match, `clde-tag` for line states (state as a word, never colour alone), texts from AD_Message, `Blocks:` line on new UI classes, `slop_check.py` clean.
- Package versions: einvoice.api 14.2.0, dms.api `reading` 14.1.0 (base: master after iDempiereCLDE #7757 is merged).
- Match over 300 lines without the AI: under 3 seconds on Garden World.

## Review Focus

1. **Two products of the tenant with the same supplier's number** (or the number already on another product of the supplier): the exact rule says "ambiguous"; Match must show both as suggestions, and remembering must not write the number a second time. Test in Task 6.
2. **A line text that is empty or only digits/punctuation** ("1", "-", "") gives no charge-rule key and no similar-name search: state "none", never a rule matching every empty line. Test in Task 1 and Task 3.
3. **A remembered charge rule whose charge was deactivated** later: not "found"; the line falls through to the next search. Test in Task 3.
4. **A product suggested in the form that a person deactivates before Apply**: Apply refuses with the usual problem, nothing is remembered. Test in Task 6.
5. **The AI ranker answering an id that was not a candidate, or for a line that does not exist**: ignored, the database suggestion stays. Test in Task 8.

---

### Task 1: Text keys and similarity (pure Java)

**Files:**
- Create: `iDempiereCLDE/capabilities/com.cloudempiere.einvoice/src/com/cloudempiere/einvoice/peppol/TextMatch.java`
- Test: `iDempiereCLDE/capabilities/com.cloudempiere.einvoice.test/src/com/cloudempiere/einvoice/peppol/TextMatchTest.java` (`@Tag("unit")`)

**Interfaces:**
- Produces: `static String TextMatch.key(String text)` (lower case, accents removed, digits kept, word order kept, single spaces; null when it has fewer than 3 letters), `static double TextMatch.score(String a, String b)` in [0,1] (shared words weighted by length, size tokens like `m4x2` count as one word), `static final double TextMatch.SUGGEST = 0.5`.

- [ ] **Step 1: Write the failing tests**
  `aSizeIsOneWord`: `score("Csavar M4x2", "Screw M4x2") >= SUGGEST`. `accentsAndCaseDoNotCount`: `key("Szállítás  díj")` equals `key("szallitas dij")` equals `"szallitas dij"`. `noLettersNoKey`: `key("1")`, `key("-")`, `key("")`, `key(null)` are null. `differentThingsScoreLow`: `score("Alátét 8 mm", "Screw M8x10") < SUGGEST`.
- [ ] **Step 2: Run** the e-invoice unit tests (`com.cloudempiere.einvoice.test`, tag unit); expected: the 4 tests fail (class missing).
- [ ] **Step 3: Implement** with `java.text.Normalizer` (NFD, strip `\p{M}`) and a split on non-letters/digits except `x` between digits.
- [ ] **Step 4: Run** the unit tests; expected: pass (plus the 4 old failures known on master).
- [ ] **Step 5: Commit** `feat(einvoice): CLD-3193: text keys and similarity for the Match step`

### Task 2: Charge-rule table, messages and window tab (migration)

**Files:**
- Create: `capabilities/com.cloudempiere.einvoice/migration/postgresql/<stamp>_CLD-3193_invoice-line-rule.sql` and `<stamp+10>_CLD-3193_invoice-line-rule_trl.sql`
- Create: `capabilities/com.cloudempiere.einvoice/src/com/cloudempiere/einvoice/model/X_CLD_InvoiceLineRule.java`, `I_CLD_InvoiceLineRule.java`, `MInvoiceLineRule.java` (generated, then `MInvoiceLineRule`)
- Modify: the e-invoice model factory (register the table)

**Interfaces:**
- Produces: table `CLD_InvoiceLineRule` (CLD_InvoiceLineRule_ID, _UU, AD_Client_ID, AD_Org_ID=0, IsActive, Created/By, Updated/By, C_BPartner_ID mandatory, TextKey String(255) mandatory, C_Charge_ID mandatory, LastUsed Date), unique index on (AD_Client_ID, C_BPartner_ID, TextKey); a tab "Invoice line rules" on the Business Partner window (read and delete, no new); `MInvoiceLineRule.get(Properties ctx, int AD_Client_ID, int C_BPartner_ID, String textKey, String trxName)` → active rule or null; AD_Message values `EInvoiceMatchFound`, `EInvoiceMatchSuggest`, `EInvoiceMatchChosen`, `EInvoiceMatchNone`, `EInvoiceMatchBySupplierNo`, `EInvoiceMatchByEan`, `EInvoiceMatchByKey`, `EInvoiceMatchByRule`, `EInvoiceMatchBySimilarName`, `EInvoiceMatchByIban`, `EInvoiceMatchByDefaultCharge`, `EInvoiceMatchByAi`, `EInvoiceMatchNotRemembered`, `EInvoiceMatchCounts` ("{0} lines: {1} found · {2} suggested · {3} open"), `EInvoiceMatchAction` ("Match"), `EInvoiceMatchAccept` ("Accept suggestions"), `EInvoiceMatchCreateSupplier`, `EInvoiceMatchCreateProduct`.

- [ ] **Step 1:** Ask the user to approve reserving the IDs (table, columns, elements, tab, fields, messages) in the central ID broker; reserve them with `centralidPlan` / `centralidCommit` after the yes.
- [ ] **Step 2:** Write both scripts (idempotent `WHERE NOT EXISTS`, `register_migration_script`), load them into `cloudempiere_dev` only after the user's approval; verify with `SELECT count(*) FROM AD_Table WHERE TableName='CLD_InvoiceLineRule'` = 1 and the 5 languages in `AD_Message_Trl`.
- [ ] **Step 3:** Generate the model classes; write `MInvoiceLineRule.get`.
- [ ] **Step 4: Integration test** `InvoiceLineRuleIntegrationTest.aRuleIsPerSupplierAndTenant`: a rule of supplier A is not found for supplier B nor in another tenant; a deactivated rule is not found.
- [ ] **Step 5: Commit** `feat(einvoice): CLD-3193: invoice line rules per supplier`

### Task 3: Candidate lookups

**Files:**
- Modify: `peppol/InboundMatcher.java` (interface `Lookup`), `peppol/DbLookup.java`; every test fake of `Lookup` (default methods returning `List.of()` keep them compiling)
- Test: `peppol/DbLookupIntegrationTest.java` (new)

**Interfaces:**
- Produces on `InboundMatcher.Lookup` (default methods, empty):
  `List<Integer> partnersByIban(String iban)`; `List<Candidate> partnersLike(String name, String postal, int limit)`; `List<Candidate> productsLike(String text, int limit)`; `int chargeRule(int C_BPartner_ID, String textKey)` (0 when none or its charge is inactive);
  `record Candidate(int id, String text)` nested in `InboundMatcher`.
- `productsLike`: active, purchased products of the tenant, prefilter `UPPER(Name) LIKE` on each word of the key (OR), then `TextMatch.score` in Java, best first.

- [ ] **Step 1: Failing tests** `onlyTheTenantsRecordsAreCandidates` (Garden World product found, a product of another client never), `aDeactivatedRuleChargeIsNoRule`, `ibanFindsTheSupplier` (IBAN normalised: spaces removed, upper case).
- [ ] **Step 2: Run** `it79.sh 'DbLookupIntegrationTest'`; expected: fail.
- [ ] **Step 3: Implement** in `DbLookup` with `Query`/`DB.getSQLValue`, client from the constructor's `AD_Client_ID` (as today).
- [ ] **Step 4: Run**; expected: pass; also `ImportVendorInvoiceIntegrationTest`, `DocumentInboxIntegrationTest` unchanged green.
- [ ] **Step 5: Commit** `feat(einvoice): CLD-3193: candidate lookups for suppliers, products and charge rules`

### Task 4: The match service

**Files:**
- Create: `peppol/InvoiceMatch.java`
- Test: `peppol/InvoiceMatchTest.java` (`@Tag("unit")`, fake `Lookup`)

**Interfaces:**
- Consumes: `TextMatch` (Task 1), `Lookup` additions (Task 3), `InboundMatcher.matchSupplier/matchProduct`, the contract's missing-product charge and `DocumentInboxSender.SYSCONFIG_CHARGE` default (passed in, not read here).
- Produces:
  `enum InvoiceMatch.State { FOUND, SUGGEST, CHOSEN, NONE }`; `enum InvoiceMatch.Why { SUPPLIER_NO, EAN, KEY, CONTRACT, RULE, IBAN, SIMILAR_NAME, DEFAULT_CHARGE, AI }`;
  `record Pick(int id, String table, Why why, double score)` (table `C_BPartner`, `M_Product` or `C_Charge`);
  `record SupplierMatch(State state, Pick pick, List<Pick> others)`; `record LineMatch(int line, State state, Pick pick, List<Pick> others)`;
  `record Result(SupplierMatch supplier, List<LineMatch> lines)` with `int count(State)`;
  `static Result InvoiceMatch.of(UblDocument document, InboundMatcher matcher, Lookup lookup, int contractSupplier, int chosenSupplier, int defaultCharge, List<ApInvoicePlan.LineEdit> edits)`.
- Order per line (spec 4.5): exact → rule → similar (score ≥ `TextMatch.SUGGEST`, best 3) → default charge. Exact hits against a supplier that is only SUGGEST are SUGGEST. A line covered by an edit is CHOSEN.

- [ ] **Step 1: Failing tests** `exactIsFoundSimilarIsSuggested`, `aRememberedRuleIsFound`, `theDefaultChargeIsOnlyASuggestion`, `linesOfASuggestedSupplierAreSuggestions`, `anEditIsChosen`, `twoProductsWithTheSameNumberAreBothSuggested` (Review Focus 1), `anEmptyTextIsNone` (Review Focus 2), `threeHundredLinesInTime` (< 3 s with a fake lookup).
- [ ] **Step 2: Run**; expected: fail.
- [ ] **Step 3: Implement** `of(...)`; no database access in this class.
- [ ] **Step 4: Run**; expected: pass.
- [ ] **Step 5: Commit** `feat(einvoice): CLD-3193: the match service`

### Task 5: Review API carries the match

**Files:**
- Modify: `api/IVendorInvoiceReview.java`, `peppol/VendorInvoiceReview.java`, `META-INF/MANIFEST.MF` (einvoice.api 14.2.0), `com.cloudempiere.einvoice.ui/META-INF/MANIFEST.MF` (import `[14.2.0,15.0.0)`), `integrations/com.cloudempiere.peppol.sapisk/META-INF/MANIFEST.MF` only if it breaks
- Test: `peppol/VendorInvoiceReviewTest.java`, `peppol/DocumentInboxIntegrationTest.java`

**Interfaces:**
- Produces in `IVendorInvoiceReview`: `record Suggestion(int id, String table, String why, String text)` (why = translated reason); `Line` gains `String state` (translated word) and `List<Suggestion> suggestions` (first = proposed); `Header` gains `List<Suggestion> suppliers`; `Review` gains `String counts` (`EInvoiceMatchCounts`); new method `Review match(Properties ctx, int AD_Queue_Message_ID)` that runs `InvoiceMatch.of` and returns the review without saving; `List<ApInvoicePlan.LineEdit>`-equivalent `Edits accept(Review review, int fromLine, int toLine)` that turns SUGGEST picks into edits.

- [ ] **Step 1: Failing tests** `matchSavesNothing` (message `Updated` unchanged after `match`), `acceptTurnsSuggestionsIntoChoices`, `theCountsAreTranslated`.
- [ ] **Step 2–4:** implement, run (unit + `DocumentInboxIntegrationTest`, `ImportVendorInvoiceIntegrationTest`), pass.
- [ ] **Step 5: Commit** `feat(einvoice): CLD-3193: the review carries the match and its suggestions`

### Task 6: Remembering at Apply

**Files:**
- Create: `peppol/ApplyMemory.java`
- Modify: `peppol/ApInvoiceFromEInvoice.java` (call it in `createInTrx` after the draft is saved, same transaction; its notes go into the draft's description)
- Test: `peppol/ApplyMemoryIntegrationTest.java`

**Interfaces:**
- Produces: `static List<String> ApplyMemory.remember(Properties ctx, Prepared prepared, Edits edits, String trxName)` → translated notes of what was not remembered (`EInvoiceMatchNotRemembered`).
- Rules (spec 4.3, 4.5, 8): product chosen for a line with a supplier's number → `M_Product_PO` of (product, supplier): no row → new row with `VendorProductNo`, `IsCurrentVendor='N'`, no price; a row with another number → not overwritten (note); the number on another product of the supplier → not written (note). Charge chosen (not the default unless picked) → `MInvoiceLineRule` upsert with `LastUsed`. Supplier chosen whose printed DIČ / IČ DPH / IČO did not match and its field is empty → written. Rights: `MRole.getDefault(ctx,false).canUpdate(AD_Client_ID, AD_Org_ID, table, id, false)`; no right → skipped with a note.

- [ ] **Step 1: Failing tests** `theSecondInvoiceMatchesByItself` (Apply invoice 1 with chosen product and charge, invoice 2 of the same supplier: all lines FOUND), `anotherNumberIsNotOverwritten`, `aNumberOfAnotherProductIsNotWritten` (Review Focus 1), `withoutTheRightTheDraftIsCreatedAndNothingRemembered` (role without update on `M_Product_PO`), `aDeactivatedProductIsRefusedAndNotRemembered` (Review Focus 4), `theDefaultChargeIsNotRemembered`.
- [ ] **Step 2–4:** implement, run `it79.sh 'ApplyMemoryIntegrationTest,ImportVendorInvoiceIntegrationTest,InboundContractDraftIntegrationTest'`, pass.
- [ ] **Step 5: Commit** `feat(einvoice): CLD-3193: Apply remembers what a person chose`

### Task 7: The ranker interface (lib)

**Files:**
- Create: `extracted-libs/com.cloudempiere.dms.api/src/com/cloudempiere/dms/api/reading/ICandidateRanker.java`
- Modify: `extracted-libs/com.cloudempiere.dms.api/META-INF/MANIFEST.MF` (`reading` 14.1.0); `capabilities/com.cloudempiere.einvoice/META-INF/MANIFEST.MF` (import `[14.1.0,15.0.0)` optional); OSGI-INF of `VendorInvoiceReview` (optional dynamic reference `ranker`)
- Modify: `peppol/VendorInvoiceReview.java` (`Review rank(Properties ctx, Review matched)` → applies the ranker's picks as SUGGEST with `Why.AI`; no ranker or not ready → the input unchanged)
- Test: `peppol/VendorInvoiceReviewTest.java` with a fake ranker

**Interfaces:**
- Produces: `interface ICandidateRanker { boolean isReady(int AD_Client_ID); List<Ranked> rank(Request request) throws DocumentReadException; record Request(int AD_Client_ID, int AD_Org_ID, String instructions, List<Item> items) {} record Item(String key, String text, List<Candidate> candidates) {} record Candidate(int id, String text) {} record Ranked(String key, int id, String reason) {} }`. The instructions and texts come from the caller; the lib knows no invoices.

- [ ] **Step 1: Failing tests** `aRankedPickBecomesTheFirstSuggestion`, `anIdThatWasNoCandidateIsIgnored` and `anUnknownKeyIsIgnored` (Review Focus 5), `withoutARankerNothingChanges`.
- [ ] **Step 2–4:** implement, run, pass.
- [ ] **Step 5: Commit** `feat(dms.api): CLD-3193: a generic candidate ranker for readers`

### Task 8: The AI ranker (AI repo)

**Files (this repo):**
- Create: `com.cloudempiere.command.ai/src/com/cloudempiere/command/ai/CandidateRanker.java`, `OSGI-INF/com.cloudempiere.command.ai.CandidateRanker.xml`
- Modify: `com.cloudempiere.command.ai/META-INF/MANIFEST.MF` (import `com.cloudempiere.dms.api.reading;version="[14.1.0,15.0.0)";resolution:=optional`); the AI settings dataset (ADR-069) with the switch `invoice.match.ranking` (default off) and its migration in `migration/postgresql`
- Test: `com.cloudempiere.ai.test/src/com/cloudempiere/ai/test/unit/CandidateRankerTest.java`

**Interfaces:**
- Consumes: `ICandidateRanker` (Task 7); the provider/budget/usage pattern of `DocumentTextReader` (agentname `candidate-ranker` in `AIG_UsageMetrics`).
- One call per request, no tools, items as data in a `<items>` block (closing tag neutralised), JSON schema `{"ranked":[{"key","id","reason"}]}`; answers outside the candidate ids are dropped; not JSON → `DocumentReadException` not retryable.

- [ ] **Step 1: Failing tests** `onlyGivenCandidatesComeBack`, `theTenantComesFromTheRequest` (providerCtx has only `#AD_Client_ID` of the request), `offUntilSwitchedOn` (`isReady` false by default), `theLogHoldsNoItemText`.
- [ ] **Step 2–4:** implement, `./run-unit-tests.sh CandidateRankerTest`, pass; then all unit tests.
- [ ] **Step 5: Commit** `feat(command-ai): CLD-3193: the AI ranks match candidates`

### Task 9: The review form

**Files:**
- Modify: `capabilities/com.cloudempiere.einvoice.ui/src/com/cloudempiere/einvoice/ui/VendorInvoicePanel.java`, `css/invoice-review.css`
- Test: manual on the test server + `slop_check.py`

**Interfaces:**
- Consumes: `match`, `accept`, `rank` (Tasks 5, 7).
- Match button = the screen's `clde-primary-action`; the former primary "Create AP Invoice" becomes secondary until no line is "none". Counts line (`EInvoiceMatchCounts`). Columns: read text with the supplier's number · product or charge · state (`clde-tag` word) · why. A SUGGEST cell offers its first pick and up to 2 others in the editor's list. Accept suggestions acts on the lines shown (filter respected). After Match, `rank` runs with `Clients.showBusy` off and `Events.echoEvent`, then refreshes the suggestions. Create supplier… / Create product… open the window in a new tab with a new record filled from the invoice (no IBAN). Javadoc `Blocks: none (suggestion cell proposed as a block, built in this form)`.

- [ ] **Step 1:** Implement; run `python3 scripts/slop_check.py` from the repo root: no errors.
- [ ] **Step 2:** On the test server with the user: the 45-line Hungarian PDF shows counts, suggestions, Accept; Create product… opens a filled Product window; Apply then a second upload of the same invoice matches by itself.
- [ ] **Step 3: Commit** `feat(einvoice.ui): CLD-3193: Match, suggestions and Accept in the review form`

### Task 10: The chat

**Files:**
- Modify: `peppol/ReviewVendorInvoiceCommand.java`, `peppol/ImportVendorInvoiceCommand.java` (draft schema: `"acceptSuggestions": boolean`, `"fromLine"`, `"toLine"`), their tests
- Test: `ImportVendorInvoiceIntegrationTest` new cases

**Interfaces:**
- Consumes: `match`, `accept` (Task 5).
- The review result gains `"match": {"supplier": {"name","why","state"}, "counts": "...", "open": [line numbers, at most 10]}` and a zoom link to the inbox message; the dry run of `importVendor` with `acceptSuggestions` shows the draft with the suggestions taken.

- [ ] **Step 1: Failing tests** `theReviewNamesTheSuggestedSupplierAndCounts`, `acceptSuggestionsInTheDryRunSavesNothing`, `applyWithAcceptedSuggestionsRemembers`.
- [ ] **Step 2–4:** implement, run, pass.
- [ ] **Step 5: Commit** `feat(einvoice): CLD-3193: the chat offers the Match suggestions`

### Task 11: Docs and the block proposal

**Files:**
- Modify (this repo): `docs/adr/023-ocr-invoice-processing.md` (section "Match step", link to the spec), `docs/reference/CHANGELOG.md`, `docs/reference/FEATURES.md`
- Draft (for the user, not committed elsewhere): a `proposed` block entry "Suggestion cell" from the design-system `blocks/TEMPLATE.md`, naming this form and import normalisation (ADR-024) as the two uses

- [ ] **Step 1:** Write the docs; **Step 2: Commit** `docs: CLD-3193: Match step in ADR-023, changelog, features`.
