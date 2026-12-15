# ADR-064: AI Consumes Platform Commands

## Status

Accepted (2026-12-14, CLD-3167), with workspace ADR-136. Open points 1–5 are decided (see *Open points*). Decision 1
(the SPI extension and the bridge bundle) and the channel rules of decision 3 are implemented (2026-12-15, see
*Amendment 2026-12-15 (CLD-3167): the bridge*), and so are Apply from the chat and its `ExecutionGuard` gate (*Amendment
2026-12-15: Apply from the chat*); decisions 4–6 are not yet. The first command is `request.create`, not `ad.addColumn`
(*Amendment 2026-12-15: the first command*).

## Date

2026-12-11 (proposed), 2026-12-14 (accepted)

## Deciders

Cloudempiere AI Team, platform architect (ADR-136)

## Context and Problem Statement

The AI plugin can read but not write. `ERPTools` and `RagTools` only select and look up; the domain bundles
(`ai.sales`, `ai.purchasing`, `ai.inventory`, …) register agents and tools that the chat never reaches, and
`OrchestratorAgent` is registered but never called (ADR-009, 010, 011). `ExecutionGuard` (ADR-014) is designed but no
tool path calls it, because no tool writes.

The requests that drive the next step are writes: "import this CSV of orders", "fix these addresses", "map these
supplier characteristics", "create the AP invoice from this PDF" (ADR-023, ADR-024; the use case registry of ADR-136).
The same writes are needed by REST, GraphQL, the integration engine and partner APIs. If the AI plugin builds its own
write tools per table, it duplicates business rules that already live in `MOrder`, model validators and `DocAction`, and
the AI becomes a privileged path that bypasses what other channels enforce.

Workspace ADR-136 decides that **every write goes through a command**: a curated business operation
(`order.createSales`, `bpartner.upsert`, `price.set`, `invoice.createVendor`) registered as an OSGi service, with a typed
draft, a `VALIDATE` mode (transaction rolled back, side effects off) and an `APPLY` mode, references by business key
(`FOUND` / `NOT_FOUND` / `AMBIGUOUS` with candidates), and one error vocabulary (`userErrors`). All channels, the AI
among them, are thin adapters over that registry.

This ADR records what that means for the AI plugin.

## Decision Drivers

- The AI gets no privileged write path: the same rules, roles and audit as every other channel.
- No business logic in the AI plugin; prompts and tools only.
- A person decides every write the AI proposes, until a policy explicitly allows otherwise.
- Other bundles (integration, e-invoicing, support intake) need an LLM without depending on the AI capability bundle.
- Reuse what exists: the tool-provider SPI, MCP server, `ExecutionGuard`, dual identity (ADR-007), access per role
  (ADR-058).

## Considered Options

1. **Write tools per table in the AI plugin** (`createOrder`, `updateBPartner` as `@Tool` methods calling `MOrder`).
2. **Generic CRUD tool** over the REST API or `PO`.
3. **Commands from the platform registry, exposed as tools through the SPI** — chosen.

## Decision Outcome

Chosen option 3. The AI plugin consumes platform commands; it owns prompts, conversation, and the review experience, not
domain writes.

### 1. Commands reach the chat and MCP through the tool-provider SPI

A command tool provider, in the bridge bundle `com.cloudempiere.command.ai` (open point 1), implements
`IAIToolProvider` (`getName`, `isAvailable(ctx)`, `createTools(ctx)`; CLD-2549) and
builds one tool per command from the command registry: name, description and JSON schema of the draft.

- **The SPI is extended once, in CLD-3167.** Today `createTools` returns `@Tool`-annotated objects and `McpToolCatalog`
  finds tools by reflection, so a tool built at run time from a JSON Schema has no place. A provider may also return
  `ToolSpecification` + `ToolExecutor` pairs, as `McpCallerToolProvider` already builds for the chat, with their hints
  next to them; the chat and `McpToolCatalog` take both forms. After that change, a new command bundle appears in the
  chat and over MCP without further changes to the AI plugin.
- The hints come from the command's properties: `command.writes=false` → `readOnly=true`; writes →
  `readOnly=false, destructive=true` unless the command declares itself additive. MCP clients see the same hints.
- A command the caller's role may not run is not listed (the SPI's rule "tools a caller may not use are never listed").

### 2. The AI runs `VALIDATE`; a person runs `APPLY`

- Tools call commands in `VALIDATE` only. The result (plan, `userErrors`, `AMBIGUOUS` candidates) goes back to the model
  so it can fix its draft or ask the person.
- `APPLY` is never a tool. The chat shows the validated plan with an Apply button; the person's click calls the command
  in `APPLY` mode with the person as initiator and the AI user as actor (ADR-007). *As built:* no actor, the AI user
  recorded as `preparedById` (*Amendment 2026-12-15: Apply from the chat*).
- `ExecutionGuard.assessRisk(action, tableName, affectedRecords, amount)` becomes that gate, fed from the plan: Apply is
  offered to the person (`REQUIRE_CONFIRMATION`), needs a supervisor (`REQUIRE_HUMAN_APPROVAL`), is refused (`BLOCK`),
  or — only where a policy allows it later — runs without a click (`AUTO_APPROVE`). Until such a policy exists, every
  AI-originated write needs a click, whatever `assessRisk` returns.
- Over MCP, external agents get the same `VALIDATE` tools. `APPLY` is not offered to external agents (open point 2);
  if a use case needs it, a grant per role and command is decided then.

### 3. One access check in every channel

AI access (ADR-058) is enforced in `AIService` since CLD-2541. The command dispatcher adds its channel check (`chat`,
`mcp`) on top: the role must be allowed the AI channel **and** the command. Neither check replaces the other.

### 4. `com.cloudempiere.ai.api` for other bundles

A lib-level API (in `iDempiereCLDE/extracted-libs`, per ADR-136) with `complete()`, `extract(schema)` returning typed
JSON, and `embed()`; tenant and provider resolution, budget (`CostGuard`) and audit are inside. `ai.core` registers the
implementation as an OSGi service. Integration, e-invoicing and the support intake call the interface and never
`Require-Bundle` the AI plugin.

### 5. AI steps in pipelines only propose

When the inbound engine (ADR-136) runs a contract step marked for AI — mapping an unknown attribute value, translating,
drafting a description, reading a value from a photo — the rule without AI runs first and the model gets only what is
left. What it produces has a proposed state until a person approves it; approved answers are written back into the
contract so the next run needs no model. The same holds for a recipe: a contract the AI drafted for a customer's file
format replays without the LLM once a person has approved it (ADR-041).

### 6. Domain bundles keep prompts and read tools

`ai.sales`, `ai.purchasing` and the other domain bundles keep their prompts and read tools and register them through
the SPI. Their writes come from domain commands, not from new `@Tool` methods.

### Confirmation

- A command registered in a test bundle appears as a chat tool and an MCP tool with the right hints, and disappears
  when the role is denied the command.
- A tool call returns a `VALIDATE` result; no record is committed.
- Apply from the chat commits through the command and writes an audit row with both identities.
- Apply of `request.create` creates the request; a role without write access to `R_Request` does not see the tool and
  gets the access-denied message (*Amendment 2026-12-15: the first command*; the dictionary item below waits until a
  dictionary command is built).
- Apply of a dictionary command (`ad.addColumn`) writes a migration file and commits no AD record; a tenant role gets
  the access-denied message.
- `ExecutionGuard` returns `BLOCK` for a prohibited plan and the Apply button is not offered.
- No class in `com.cloudempiere.ai.*` calls `save()`, `saveEx()` or `processIt()` on a business document.

## Pros and Cons of the Options

### Option 1: Write tools per table in the AI plugin

- Good: fast for the first use case.
- Bad: duplicates business rules; every write tool needs its own access, audit and validation; REST, GraphQL and the
  integration engine cannot reuse it.

### Option 2: Generic CRUD tool

- Good: covers every table at once.
- Bad: the model must know iDempiere's table structure, lookups and document actions; no dry run; errors come back as
  database messages, not as fields a person can fix. This is the problem ADR-136 sets out to remove.

### Option 3: Commands from the platform registry — chosen

- Good: one definition of each write for every channel; real validation in `VALIDATE`; structured errors and candidates
  the model can act on; the AI plugin stays small.
- Bad: depends on the command layer (ADR-136), which does not exist yet; until the first command bundle exists the AI
  still cannot write.

## More Information

### Order of work in the AI plugin

1. Walking skeleton (ADR-136, CLD-3167): since *Amendment 2026-12-15: the first command*, the first command is
   `request.create`. The plan as accepted, kept as a design example: first `ad.addColumn` (or `ad.addListValue`) under the System role. Its
   `VALIDATE` is a dry run of the script generator; its Apply writes a PostgreSQL migration script for review in a PR
   (PostgreSQL only, as ADR-073 does for this plugin; how the file leaves the server is ADR-136 open point 16) and commits
   no AD record (the command is still journalled, ADR-136 decision 1). The AI finds what exists through the knowledge search first (ADR-072). Then
   `order.createSales`. The command tool provider in the bridge bundle (open point 1); `ExecutionGuard` as the gate.
   The chat CSV dataset with a read-only grid follows in CLD-3138.
2. `com.cloudempiere.ai.api` extraction; `extract(schema)` used by e-invoicing and the support intake.
3. Domain bundles move their planned writes to commands; `OrchestratorAgent` routing is decided again on top of the
   registry (ADR-010, 011).

### Effect on other ADRs

| ADR | Change |
|---|---|
| 009 / 010 / 011 | Domain tools reach the chat through the SPI; writes come from commands. Orchestration is revisited after the walking skeleton. |
| 014 | `ExecutionGuard` becomes the gate for Apply (decision 2); its plan-level inputs come from the `VALIDATE` result. |
| 023 / 024 | OCR and import normalisation run as inbound-engine contracts with AI steps that propose (decision 5), targeting commands. |
| 027 | The walking skeleton (a dictionary command, then orders) comes before the use-case order of phase 3. |
| 041 | A chain or recipe is an inbound-engine contract; approved contracts replay without the LLM. |
| 058 | Unchanged; enforcement is in `AIService` since CLD-2541. The dispatcher adds the per-command check. |

### Open points

Decided 2026-12-14 (CLD-3167), with ADR-136:

1. Whether the command tool provider lives in `ai.core` or in the command lib (it needs no AI types beyond the SPI).
   **Decided:** in neither: a small bridge bundle `com.cloudempiere.command.ai`, a `type:capability` in this repo,
   that depends on the command lib (a lib) and on `ai.core` through the `IAIToolProvider` service interface. It is not
   a lib in `extracted-libs`: a lib may not depend on a capability (workspace `0-BOUNDARIES.md`).
   The SPI (`IAIToolProvider`, `ToolHints`) lives in `ai.core` and returns LangChain4j tool objects, so a provider in
   the command lib would make the commands depend on the AI plugin and LangChain4j (Decision Driver 4). With a bridge,
   `ai.core` does not know commands and the command lib does not know AI. Moving the SPI into `com.cloudempiere.ai.api`
   (decision 4) would also work, but only once that API is free of LangChain4j types.
2. `APPLY` for external MCP agents: per-role, per-command grant, or never. **Decided:** never, for now; decided again
   when a use case needs it.
3. How the chat renders a plan with many rows (grid in a side pane vs. summary plus link), shared with ADR-136's UI lib.
   **Decided:** a summary plus a link first; the grid in a side pane comes with the dataset grid of CLD-3138.
4. Where the dictionary commands live: **Decided:** in the command layer (`com.cloudempiere.command.ad`, ADR-136
   library map), with only the generators they need ported from the clde-hub MCP server (`generateColumnMigration`, `addListValue`). Calling clde-hub from iDempiere would make
   every Apply depend on a remote server.
5. What Apply of a dictionary command does: **Decided:** it writes the migration file only; `VALIDATE` is a dry run
   of the script generator that touches no AD record; a person reviews the file in a PR and the normal deploy applies
   it. Applying it on a dev database is not part of the command. How the file leaves the server (download, journal
   attachment, folder or a PR through clde-hub) is ADR-136 open point 16, decided when `ad.addColumn` is built.

### Amendment 2026-12-15 (CLD-3167): the bridge

What the implementation of decision 1 settled, and what the ADR-136 amendment of 2026-12-14 changes here:

- **SPI:** `IAIToolProvider.createRuntimeTools(ctx, call)` returns `RuntimeTool` (`ToolSpecification`, `ToolExecutor`,
  hints). `RuntimeToolContext call` gives the provider the channel (`chat` or `mcp`), the AI provider in use and its
  AI user, which the dispatcher needs as actor. The chat and `McpToolCatalog` add these tools after the `@Tool`
  objects; a name already taken is skipped with a warning.
- **Hints:** from `ICommand.tables()`, not from a `command.writes` property (workspace ADR-136 *Amendment
  2026-12-15: AI tool hints*, point 1): no tables → `readOnly=true`; tables → `readOnly=false, destructive=true`. "Unless the command
  declares itself additive" waits until a command needs it.
- **`command.aiExposed`:** deferred (ADR-136 *Amendment 2026-12-15: AI tool hints*, point 2). Every command the role may run is
  offered, as a tool that only validates.
- **Listing:** a command is listed when the role may write every table in `tables()`, the dispatcher's first role
  check. The command's own `authorize` still runs when the tool is called.
- **Decision 3:** the channel check is an `IChannelAccess` rule per channel, registered by the bridge. `chat` and `mcp`
  need AI access (ADR-058: the caller has an AI provider it may use); `mcp` also refuses `APPLY` (open point 2). The
  dispatcher refuses `APPLY` when the actor is an AI user, before any rule.
- **Journal:** until `AD_CommandJournal` exists (ADR-136 amendment point 3) every run is one WARNING line in the server
  log with both identities and no draft text. *Confirmation*'s "audit row with both identities" is that line for now; for an Apply, which has no actor, the AI user
  is in it as `preparedBy=` (*Amendment 2026-12-15: Apply from the chat*).
- **Apply of a dictionary command:** the migration file is attached to the `AD_Table` record (ADR-136 open point 16).
  "Commits no AD record" in decision 5 of the open points means no dictionary record; the attachment is the one write.

### Amendment 2026-12-15: the first command (CLD-3167)

Decided by the project lead with workspace ADR-136 *Amendment 2026-12-15: the first command*:

- **The first command is `request.create`** (bundle `com.cloudempiere.command.request` in `iDempiereCLDE/capabilities`):
  a support request for a business partner, optionally about a sales order, under a tenant role. Requests are used
  every day; a dictionary command from the chat helps few people, as developers already generate migration scripts
  with clde-hub. `ad.addColumn`, open points 4 and 5 and *Order of work* step 1's text on it stay as a design example,
  decided for when a dictionary command is built. `order.createSales` stays second.
- **Its tool:** `request_create`, with write hints (it writes `R_Request`). It is listed for a role that may write
  `R_Request`; the tool's `VALIDATE` resolves the names as the caller sees them and returns the plan, or errors with
  candidates. It does not save, because request notices would not roll back (ADR-136 amendment point 4): Apply can
  still be refused by `MRequest` or a request handler, and the chat shows that like any other error.
- **The access check is the windows' check** (workspace ADR-136 *Amendment 2026-12-15: the access check*,
  iDempiereCLDE #7706): the tool is listed and the command runs only when the role has table access to `R_Request`
  and may save a new record in the login client and org (`MRole.isTableAccess` and `MRole.canUpdate`).
- **Tested in the database:** `RequestCommandDbTest` (the role check of the listing and the dispatcher: table access,
  a System role excluded from the table, an org-level role at org `*`, a System-only table; the `chat` rule's AI
  access; lookups as the caller sees them; `VALIDATE` saving nothing; `APPLY` saving one request). It needs the
  command lib of iDempiereCLDE #7706.
- **The bridge accepts `Env.getCtx()` as the caller's context.** It reads the thread's context, so making it that
  context made every read call itself; the bridge now runs the call as it is. The chat passes a copy (CLD-2432) and
  was not affected.

### Amendment 2026-12-15: Apply from the chat (CLD-3167)

Decision 2 as built; where it differs from the text above, this amendment holds:

- **Core knows proposals, not commands.** `ai.core` has `ToolProposal` (title, plan lines, action, tables, `apply`) and
  the OSGi service `IToolProposalProvider`, which turns a finished tool call into a proposal. The bridge registers
  `CommandProposalProvider`: a command tool whose `VALIDATE` returned `OK` becomes a proposal; errors, a refusal or a
  command that writes no table offer nothing. Other bundles can offer Apply for their own tools the same way.
- **The streaming chat sees runtime tools.** `AIService.runtimeTools(…, callback)` reports each runtime tool call to the
  stream callback, as the `@Tool` methods of `ERPTools` report theirs; a callback that fails never changes the result.
- **The card.** When the answer is complete, the chat shows each proposal under it (`AIProposalCard`): the plan, "Nothing
  is saved until you press Apply" and the Apply button. A tool validated again replaces its earlier proposal, and one whose
  draft then fails validation loses it, so an answer has one Apply per tool, for the draft the model ended with. After a save the card shows "Saved: <document number>" and an Open button; after a
  refusal it shows the reason and Apply stays available. The card is not kept with the chat history: reopening the chat
  shows the answer without the button.
- **No AI actor; the AI user is recorded as having prepared it.** The click dispatches the validated draft in `APPLY`
  on the `chat` channel for the person, with actor 0: workspace ADR-136 *Amendment 2026-12-14* has the dispatcher
  refuse `APPLY` by an AI actor. The chat's AI user (the provider's `AD_User_ID`) goes with it as `preparedById`
  (workspace ADR-136 *Amendment 2026-12-15: prepared by*): the dispatcher records it, `preparedBy=` in the server-log
  line, and acts on nothing in it. So the run keeps both identities as decision 2 and ADR-007 ask, the person as
  initiator and the AI user as the one that prepared it, though not as actor. The dispatcher checks the person's role
  again on the click, so a button shown earlier grants nothing. The record's `CreatedBy` is the person.
- **Apply validates the draft again.** The click sends the draft the model validated, not the ids of the plan shown, so
  the command resolves the names again: if the data changed since (a second partner of that name), the click is
  refused, e.g. as `AMBIGUOUS`, and the card shows why. Sending the plan's ids is left for when a command takes them.
- **Not yet in the person's language:** the card's title (the command's description) and the plan labels (from the
  plan's keys) are English; the card's own texts are `AD_Message` `AI_Proposal*`.
- **`ExecutionGuard` is the gate.** It assesses every table the command writes and the strictest result counts. `BLOCK`
  offers no button and says why; `REQUIRE_HUMAN_APPROVAL` offers none either, because the chat has no supervisor
  approval yet; every other result offers the button, so every AI-originated write still needs a click. A command does
  not declare what kind of write it is, so the bridge assesses it as `SAVE` of one record.
- **Tested:** `ToolProposalsTest`, `CommandProposalsTest` and the callback tests in `RuntimeToolsTest` (unit);
  `RequestCommandDbTest.theChatsApplyButtonSavesTheRequestForThePerson` validates through the tool, applies through the
  dispatcher, checks the saved request and its `CreatedBy`, and deletes it.
- **Next:** options to choose from in the chat card: the candidates of an `AMBIGUOUS` error as buttons that fill the
  draft, and an `ask_user` tool for options the model proposes. Options steer the conversation only; every write still
  ends at Apply.

### Links

- Workspace ADR-136 (Accepted 2026-12-14): one command layer for every write, an inbound engine, a bus and AI as surfaces.
- CLD-2549: tool-provider SPI. CLD-2541: ADR-058 enforcement in `AIService`. CLD-3131: this ADR.
