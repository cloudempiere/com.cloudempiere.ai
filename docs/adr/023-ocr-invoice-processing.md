# ADR-023: Vendor Invoice Inbox and OCR Invoice Processing

## Status

Proposed, rewritten 2026-12-15 (CLD-3176) to the plan of the Linear project
[Vendor invoice inbox](https://linear.app/cloudempiere/project/vendor-invoice-inbox-every-received-invoice-to-a-draft-ap-invoice-e1e319886413)
(P-CLD-76). The decisions below were agreed with the project lead on 2026-12-15; one point is still open
(see *Open points*). Milestone 1, the command and the chat card, is built (CLD-3176: cloudempiere/iDempiereCLDE#7734
and cloudempiere/com.cloudempiere.ai#128). Milestone 2, the review in the queue inbox and `invoice.reviewVendor`, is
built (CLD-3177: cloudempiere/iDempiereCLDE#7738 and #7740). Of milestone 3 (CLD-3178) the inbox is built
(cloudempiere/iDempiereCLDE#7742); the DMS folder and the chat upload are in review. The rest is not built.

The version of 2025-12-03 (a vision model reads the invoice, `InvoiceExtractionAgent`, `InvoiceMatchingAgent`,
`AIInvoiceCreator`, creation above a confidence level) is replaced: see *What changed from the 2025 version*.

## Date

2025-12-03 (proposed), 2026-12-15 (rewritten)

## Deciders

Cloudempiere AI Team, project lead of P-CLD-76

## Related

- [ADR-064](064-ai-consumes-platform-commands.md): the AI consumes platform commands; workspace ADR-136 (command layer)
- [ADR-014](014-guardrails-and-safety.md): `ExecutionGuard`
- [ADR-065](065-usage-recording-per-request.md): usage recorded per request
- [ADR-069](069-ai-settings-in-one-place.md): tenant isolation on other threads
- Workspace ADR-128 (queue framework), ADR-131 (SK e-invoicing: received Peppol invoices, CLD-2638)
- CLD-2797: the generic document vault over the DMS

## Context and Problem Statement

Vendor invoices arrive as Peppol XML, as PDF files, as scans and as photos. Typing one takes 5 to 15 minutes, and a
large one (many pages, hundreds of lines) much longer. Every one of them must end as a draft AP invoice that a person
checks and completes.

Since the 2025 version of this ADR, the received-invoice flow of SK e-invoicing (CLD-2638) was built in
`iDempiereCLDE/capabilities/com.cloudempiere.einvoice`:

| Part | Class | What it does |
|------|-------|--------------|
| Inbox | `PeppolInboundSender`, the inbound queue | Polling, duplicates, states `RC` received, `MA` waits for a person, `IM` AP invoice created |
| Document | `ubl.UblDocument`, `UblParser` | The parsed invoice: parties, totals, tax subtotals, lines |
| Matching | `InboundMatcher`, `ApInvoicePlan` | A pure plan: supplier, product, tax, unit; exact matches only, the rest flagged per line |
| Creation | `ApInvoiceFromEInvoice` | A draft AP invoice in one transaction, idempotent, closes the message |
| Preview | `PeppolInboundPresenter` | `files()`, `content()`, `warnings()` for the queue monitor |

The 2025 design would have built a second matcher and a second creator inside the AI plugin, with fuzzy name matching
and its own write path. ADR-064 forbids the write path: every write goes through a command, and the AI may only
validate.

So the question is no longer "how does the AI create an invoice from a picture". It is: **how does every received
invoice, whatever way it came in, reach the one flow that exists, and what is the AI's part in it.**

## Decision Drivers

- One flow for every way in: one inbox, one document type, one matcher, one creator.
- The AI does not write (ADR-064). A person presses Apply.
- Large invoices must work: 20 pages, 300 lines.
- Reuse: the queue, `UblDocument`, the matcher, the creator, the document vault and Tika exist.
- A specialised reader is cheaper and more exact on amounts than a general model; the model is for what is left.

## Decision

### 1. One inbox for every way in

The queue framework (ADR-128) is the inbox: Peppol invoices arrive in the Peppol queues, every other document in a
"Document inbox" queue (see *Setup at System, data per tenant*). A document enters it from:

- **gateways:** Peppol, an e-mail inbox, SFTP or an API;
- **the AI chat:** a person drops a PDF, an XML file or a photo;
- **the DMS:** an upload, or a watched "Inbox" folder.

One queue message per document. Duplicates are found by file hash, and by supplier plus invoice number once known.

**Setup at System, data per tenant**, as Peppol does it:

| At System, once | Per tenant |
|-----------------|------------|
| The DMS content type and its attribute set | The files in the DMS |
| The integration "Document inbox" | The queue and its messages |
| The program: read, match, create the draft | On or off, the default charge, the roles with access; OCR has its own switch |

The queue is never a System queue: the worker runs in the context of the queue's tenant, so a System queue would look
for suppliers and products in the wrong tenant. OCR is switched on separately because it costs money per page and sends
the invoice to AWS. The inbox starts with vendor invoices only; the integration has a general name so that other
document types can follow.

### 2. Storage

- Peppol XML stays in the e-invoice vault (`EInvoiceVaultKind.RECEIVED_XML`), the legal archive of e-invoice XML.
- Every other file goes to the generic document vault `IDocumentVault` (`com.cloudempiere.dms.api.vault`, implemented
  by `DmsDocumentVault`, CLD-2797), under its own DMS content type (for example `VENDOR_INVOICE_INBOX`),
  defined at System, with its own attribute set. The file is linked to the queue message, later to the AP invoice.
- The first attributes have the names and types of the e-invoice attribute set where they exist: `C_BPartner_ID`
  (search field), `SupplierName`, `SupplierDic`, `InvoiceNumber`, `IssueDate`, `DueDate`, `Currency`, `GrandTotal`. More
  are added to the attribute set later, without a new column. The vault stores every fact whose name is in the set and
  ignores the others, so a new attribute fills itself only when the reader already delivers a fact of that name.
- The lines are not stored in the DMS; they are in the `UblDocument`.
- No new vault. The e-invoice vault is never used for files that are not Peppol XML.

### 3. Reading: every way in produces the same `UblDocument`

| Input | Reader |
|-------|--------|
| XML (UBL; ISDOC when a parser exists) | Parsed, no model |
| PDF with a text layer | Tika, already in the DMS (`com.logilite.dms.tika`, `AutoDetectParser`, no OCR) |
| Scan or photo | AWS Textract `AnalyzeExpense`; for many pages the asynchronous `StartExpenseAnalysis` |
| What the reader left empty | Claude fills the gaps, page by page |

The readers fill `UblDocument`, the type Peppol XML is read into. Matching, review and creation do not know where
the invoice came from. A confidence per field is kept with the message, so the review can mark fields "to check".

Reading runs on the queue worker, never in the chat request.

### 4. Matching and creation reuse the e-invoice code

`InboundMatcher` and `ApInvoicePlan` make the plan; `ApInvoiceFromEInvoice` creates the draft. Matches are exact
(tax ID, vendor product number, GTIN, search key, tax category and rate, UN/ECE unit); what does not match exactly is
flagged for the person, never guessed. The plan checks that lines plus tax equal the supplier's total.

`I_Invoice` and the Import Invoice process are not used.

### 5. The AI's part: the command `invoice.importVendor`

The command follows ADR-064 and workspace ADR-136, as `request.create` does (CLD-3167):

- **`VALIDATE`**: the plan for one `MA` message with the person's edits applied, the total check, the duplicate
  check. The AI may call it.
- **`APPLY`**: runs `ApInvoiceFromEInvoice`. A button for the person, gated by `ExecutionGuard`, which gets the
  invoice amount. The AI can't call it. It runs as the person; the AI user is recorded as the one that prepared it.
- The chat card and REST use this command; the review in the inbox creates the draft through the same writer.
- **`invoice.reviewVendor`** (CLD-3177) saves corrections without creating the draft. `VALIDATE` saves in a transaction
  that is rolled back, `APPLY` is the person's click. It has no amount, so `ExecutionGuard` sets no limit: nothing is
  booked.

The command lives in the e-invoice capability, not in the AI plugin: the plan and the creator are not exported from
that bundle, and the AI plugin reaches commands only through the bridge (`CommandProposalProvider`).

It is in the package `peppol` for now and lists only messages received from the Peppol network. When the document inbox
adds a second source, listing, matching, the edits and the creation of the draft move to a neutral package of the same
bundle, and `peppol` keeps only the network. The name of the command does not change.

`ApInvoiceFromEInvoice.create` took the message and a supplier override only. The command extends it to take the
person's edits per line: product, charge, tax and unit.

### 6. No callouts

A command has no UI field, so callouts do not run. Defaults come from the plan and the model classes. Model
validators and document events run when the person completes the invoice.

### 7. The invoice stays a draft

Nothing is completed automatically, at any confidence. A person completes the draft in the Invoice (Vendor) window.

### 8. Review: our own components

The review form (PDF next to the header and a grid of lines, a mark per field, the total check) is a ZK form of our
own. The DocuFlow screen shown on 2026-12-15 was an example of the layout only; none of its code is used.

The header fields come from the attribute set of the content type, used as a schema: label, type, reference, mandatory
and order. A new attribute appears in the form without code. The DMS already builds fields this way
(`WDLoadASIPanel` in `com.logilite.dms`), with translated labels.

- The grid of lines is not part of the schema: lines are not attributes.
- Attributes that are also invoice data (supplier, number, dates, currency, total) have one source, the `UblDocument`
  with the person's edits; the attribute is a copy for search. Any other attribute is kept with the file in the DMS and
  does not reach the invoice unless it is mapped to an invoice column.
- The values read from a Peppol XML are shown read-only: the XML is the legal record. The person still picks the
  business partner.
- The same schema can tell the reader which fields to look for (milestone 4), so that a new attribute is also filled.

### 9. Large invoices

- Reading and matching run on the queue worker. The chat card is available when the message reaches `MA`.
- The model gets a summary (supplier, totals, "312 lines, 7 to check"), never all the lines. The plan stays on the
  server.
- Edits name lines or ranges: "line 14 is product X", "charge Freight for lines 200–240".
- The review grid pages, filters "to check" and edits in bulk by vendor product code.
- Apply writes the invoice and all lines in one transaction. When it fails nothing is left and the message stays
  in `MA`.
- `ExecutionGuard` gets the amount. Its limit of 10 000 stays: from there the chat has no Apply button, and the person
  creates the invoice from the queue monitor. There are few such invoices.

## Flow

```
 A. GATEWAYS                 B. CHAT DROP                  C. DMS UPLOAD
 Peppol ───────────┐         AI chat panel                 DMS window / folder
 e-mail inbox ─────┤         drop PDF / XML / photo        "Inbox" (watched folder)
 SFTP / API ───────┤                │                               │
                   ▼                ▼                               ▼
 1. STORE   Peppol XML → e-invoice vault (RECEIVED_XML, as today)
            every other file → document vault (IDocumentVault),
            DMS content type VENDOR_INVOICE_INBOX
                                          ▼
 2. INBOX   inbound queue message: RC received → MA waits for a person → IM created
                                          ▼  queue worker, in the background
 3. READ    XML ──────────────► parser
            PDF with text ────► Tika              ──► Claude fills gaps ──► UblDocument
            scan / photo ─────► Textract AnalyzeExpense
                                          ▼
 4. MATCH   InboundMatcher + ApInvoicePlan: exact matches, the rest flagged per line;
            check: lines + tax = the supplier's total
                          ▼                               ▼
 5a. REVIEW FORM (ZK, ours)                 5b. CHAT
     PDF │ header + lines grid                  card: supplier, totals, "312 lines, 7 to check"
                          └──── both change the same draft ────┘
                                          ▼
 6. COMMAND invoice.importVendor
    VALIDATE  plan + the person's edits, totals, duplicates            (the AI may call)
    APPLY     ApInvoiceFromEInvoice: draft AP invoice, one transaction (the person only)
    gate      ExecutionGuard on the amount
                                          ▼
 7. INVOICE (VENDOR) WINDOW: the draft; a person checks and completes it
```

## Reuse (code read 2026-12-15)

AI plugin rows are from master with PR #127 (the Apply card); the rest is `iDempiereCLDE` master and its sibling
repositories. The table shows the state before milestone 1.

| Part | Reuse | Change or limit |
|------|-------|-----------------|
| Queue core: states, worker, `enqueue` with an idempotency key | As is | |
| `InboundMatcher`, `ApInvoicePlan` | As is | Work on `UblDocument` only |
| `ApInvoiceFromEInvoice` | With change | No line edits; accepts only messages of `PeppolInboundSender`; parses the message payload as UBL; takes organisation and charge from the Peppol account |
| `PeppolInboundSender` | In part | `facts()` and the supplier and duplicate check are generic; polling, receiving and acknowledging are Peppol's. Another way in needs its own sender |
| Queue monitor | As is | Already creates the AP invoice with a supplier pick; a decision's inputs are only a business partner or a text |
| PDF preview (`QueueFilePane`) | With change | Package-private in `com.cloudempiere.queue.ui.zk` |
| Fields from attributes (`WDLoadASIPanel`) | To be checked | Builds and saves the fields of a content type; saves to the DMS only, no mark per field; whether another bundle can use it is not checked |
| `IDocumentVault` | As is | Links one file to several records; no hash check of its own; the content type must exist |
| DMS upload hook (`IDMSContentListener.afterStore`) | As is | The folder filter is ours |
| Tika (`FileContentExtract`) | As is, text only | Takes a `File`; no pages, no OCR; parse errors are only logged |
| UBL parser | As is | No ISDOC |
| Command library | As is | |
| Command bridge and proposal card | With change | The whole plan goes to the model with no size limit; the card shows text lines only; `amount()` is always null; no proposal survives a reload |
| `ExecutionGuard` | With change | Fixed limits, currency ignored: from 10 000 there is no Apply button, and no supervisor path exists; over 100 affected records is blocked |
| Usage recording (ADR-065) | As is | For calls through the wrapped `ChatModel` |
| Mailbox reading (core `EmailSrv`) | With change | Needs a handler that stores and enqueues |
| Chat file drop, a card that appears later | Built with milestone 3 (CLD-3178) | `IChatFileReceiver`, `AIChatUpload` |
| Image input to a model, Textract | Not present | New work |

Two consequences:

- **The payload can stay UBL XML for every way in.** A reader builds a `UblDocument`, `UblWriter` writes it as the
  message payload, and creation parses it as it does for Peppol. The original file stays in the document vault.
  `UblWriter` fails with a `NullPointerException` when the seller, the buyer or the totals are missing, so the reader
  always fills these three, or the writer is changed. To be proven by a round-trip test with incomplete documents before
  milestone 4.
- **The guard's input is the invoice, not its lines:** `affectedRecords` is 1, otherwise a large invoice is blocked.

## What the AI plugin builds

Little, and no business logic:

- The chat card for an `MA` message: the proposal card of CLD-3167 (`ToolProposal`, `IToolProposalProvider`,
  `AIProposalCard`) with the command's summary. In milestone 1 the person asks for the waiting invoices; since
  milestone 3 the open chat also shows the card of a file given to it once the file is read.
- The chat drop: the file goes to the DMS and the queue (milestone 3); the chat answers at once.
- The gap-filling call for the reader (milestone 4), behind an interface the reader calls, with the cost recorded
  per request (ADR-065).

Rules that apply: on a worker or tool-callback thread the tenant comes from the message's `AD_Client_ID` or the
caller's `ctx`, never from `Env.getCtx()` (ADR-069). Logs hold no invoice text.

## Order of work

| Milestone | Issue | Content |
|-----------|-------|---------|
| 1. Command over the e-invoice inbox | CLD-3176 | `invoice.importVendor`, edits per line and range, the chat card |
| 2. Review form | CLD-3177 | The review inside the queue inbox, paging, bulk edit by supplier product code, `invoice.reviewVendor` |
| 3. Ways in | CLD-3178 | Chat drop and DMS upload into the DMS and the inbox |
| 4. OCR into `UblDocument` | CLD-3179 | Tika, Textract, Claude for gaps; large scans |
| 5. E-mail gateway | CLD-3180 | Attachments into the inbox |

Milestone 1 needs no OCR: it works on the Peppol invoices that already wait in `MA`.

## Open points

1. Textract: the cost per page, and the region (eu-west-1), with whether invoice data may leave the tenant's region.
   Claude vision as the fallback where Textract can't be used.

Settled with milestone 2 (CLD-3177): the person's edits are kept as JSON in the queue message (`AD_Queue_Message.JsonData`,
key `review`), apart from what was read; no new table. The review in the queue inbox and the chat read and change the same
edits. The AI still writes nothing: the command `invoice.reviewVendor` saves corrections when the person presses Apply,
without creating the draft, and `invoice.importVendor` creates the draft with what is saved plus what its call adds.
In the inbox a second person is told when somebody else changed the invoice. An Apply in the chat has no such check: it adds
to what is saved at that moment, and the same field of the same line takes the new value. The card names the lines whose
saved value it replaces, as of when the card was made.

Settled with milestone 3 (CLD-3178):

- **Organization of a document:** the chat gives the organization of the login, the DMS folder the one of the file. With `*`, the
  default organization of the inbox queue counts; without one the review says so and no draft is created.
- **Switching it on:** per tenant, with an active inbound queue of the integration "Document inbox". Who has none sees no upload
  button in the chat, and the DMS folder is a normal folder.
- **Default charge:** the System Configurator entry `DOCUMENT_INBOX_CHARGE`, as there is no e-invoice account to hold it.
- **One file once:** the key is the tenant and the SHA-256 of the content. Messages of the inbox are not purged, so a file is
  recognised years later. The stored name ends with a part of that hash, so two files with the same name are both kept.
- **The chat without the model:** a file never goes to the model. Its name, the invoice number and what is missing are saved as entries of the
  chat, so the model reads those texts with the next question. The chat plugin only knows `IChatFileReceiver`; the bridge
  `com.cloudempiere.command.ai` implements it over `IDocumentInbox` and validates `invoice.importVendor` for the message when the
  queue has read it. The open chat asks every 2 seconds for up to 2 minutes, on a background thread with a copy of the person's
  context. A closed chat loses only the news: the file waits in the inbox, and giving it again brings its card back.
- The shared classes still live in the package `peppol` of the e-invoice bundle; moving them to a neutral package is a follow-up
  without other changes.

Settled on 2026-12-15: the name is `invoice.importVendor`. ADR-064 names `invoice.createVendor` as an example, but this
command works on a received document, not on a draft the model wrote.

## What changed from the 2025 version

| 2025 version | Now | Why |
|--------------|-----|-----|
| A vision model reads every invoice | Parser, Tika, Textract; the model fills gaps | Cost and exact amounts; large scans |
| `ExtractedInvoice` records in the AI plugin | `UblDocument` of the e-invoice capability | One document type for every way in |
| `InvoiceMatchingService`, fuzzy name match | `InboundMatcher`, exact matches, the rest flagged | A wrong supplier is worse than an empty one |
| `AIInvoiceCreator` writes `C_Invoice` | The command; Apply by a person runs `ApInvoiceFromEInvoice` | ADR-064: the AI does not write |
| Above 0.95 confidence the draft is created automatically | A person applies every invoice | The supplier's claim is checked by a person |
| The PDF as an attachment, `AI_*` columns on `C_Invoice` | The document vault, linked to the message and the invoice | No new columns; the DMS is the archive |
| An upload window and batch UI in the AI plugin | The queue monitor, the review form, the chat card | One inbox |
| 3-way match with order and receipt | Not part of this ADR | The plan matches master data only; order and receipt matching was not discussed |

## Consequences

### Positive

- One flow to test and to secure, whatever way the invoice came in.
- The AI plugin holds no invoice logic and no write path.
- Large invoices do not load the model or the chat request.
- Milestone 1 gives a use on real data (Peppol) before any OCR exists.

### Negative

- The work is spread over the e-invoice capability, the DMS and the AI plugin, so each milestone touches more than
  one repository.
- Textract is a second AWS service with its own cost, region and access.
- Exact matching leaves more lines for the person than fuzzy matching would; bulk edit by vendor product code is
  what makes that acceptable.

### Risks

| Risk | Mitigation |
|------|------------|
| A wrong amount from a scan | The total check; confidence per field; a person applies |
| A duplicate invoice | File hash, and supplier plus number, before the plan and in `VALIDATE` |
| Invoice data leaves the region | Open point 1 is decided before milestone 4 starts |
| The model sees too much of a large invoice | A test on the size of the model's input (CLD-3176) |

## Success Measures

Measured on a set of real, anonymised invoices in milestone 4, not assumed here: the share of header fields and of
lines read correctly, the share of lines matched without a person, the time from arrival to draft, and the cost per
invoice (Textract pages and model tokens).

---

*ADR-023 | rewritten 2026-12-15 (CLD-3176) | first version 2025-12-03*
