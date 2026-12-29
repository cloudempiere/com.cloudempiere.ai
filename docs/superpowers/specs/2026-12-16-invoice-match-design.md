# Match step for the vendor invoice inbox: design

- Issue: CLD-3193, project P-CLD-76 "Vendor invoice inbox: every received invoice to a draft AP invoice"
- Date: 2026-12-16; status: for approval by the project lead (approach, open points and calls of 4.5 agreed in the session)
- Builds on: CLD-3176 (`invoice.importVendor`), CLD-3177 (review form), CLD-3178 (document inbox), CLD-3179 (PDF reading), ADR-023

## 1. Intent

A received invoice (e-invoice or a PDF read by the AI) often comes from a supplier or with products the tenant's data does
not know by the exact number. Today a person then picks the supplier and every line by hand, and nothing is kept: the next
invoice from the same supplier asks again. In the CLD-3179 test a Hungarian invoice of 45 screws needed 45 choices.

Goal: one action, **Match**, fills what is certain, suggests the rest with a reason, offers a hand-off to create what is
really missing, and remembers what the person chose, so the second invoice of a supplier matches by itself. The same in
the review form of the inbox and in the AI chat. It should look good: the inbox is the place a bookkeeper spends the day.

## 2. Goals, non-goals, anti-goals

Goals
- Fewer clicks per invoice, falling with every invoice of the same supplier.
- Each suggestion says why ("same EAN", "similar name", "used last time for this supplier").
- Works without the AI plugin; better with it.
- Inbox and chat give the same suggestions (one service, two views).

Non-goals (this issue)
- Matching invoice lines to purchase orders and receipts (three-way match). Strongest practice, but a project of its own.
- Price lists and currencies: an invoice in a currency without a purchase price list stays blocked, as today.
- Embeddings / vector search (approach C below).

Anti-goals (a failure even if it works)
- A supplier created from an invoice in one click. A new supplier with a bank account is the classic way into invoice
  fraud. *Changed 2026-12-16 by the project lead:* products of all open lines may be created in one step (see 3.1); a
  product needs a person's click, a category and a tax category, and has no price until someone adds one.
- A field filled by a guess without a person accepting it.
- A remembered rule nobody can see or delete.
- Another tenant's suppliers or products in a suggestion.

## 3. What the person sees

### 3.1 Review form (inbox)

```
┌ Próba Csavar Kft. · PRB-2026/00812 · 448,912.00 HUF ─────────────────────────────┐
│ Supplier   [ Próba Kft.              ▼]  similar name, same city                   │
│            other: Próba Csavar Zrt. (same tax ID prefix) · [Create supplier…]      │
│                                                                                    │
│ [ Match ]   45 lines: 3 found · 38 suggested · 4 open     [ Accept suggestions ]  │
│                                                                                    │
│ #  Read from the invoice           Product or charge             Why              │
│ 1  CS-1001 Csavar M4x2      2 db   Screw M4x2            ✓ found  supplier's no.  │
│ 2  CS-1002 Csavar M5x4      3 db   ◌ Screw M5x4          suggest  similar name     │
│ 3  CS-1003 Csavar M6x6      4 db   ◌ Screw M6x6          suggest  similar name     │
│ …                                                                                  │
│ 44 Szállítás                1      Charge: Transport     ✓ found  remembered rule  │
│ 45 CS-1045 Alátét 8 mm      5 db   — none —  [Choose…] [Create product…]          │
└────────────────────────────────────────────────────────────────────────────────────┘
```

- **Match** runs the search for the supplier and all lines; it never saves. It replaces today's need to open each line.
- A line has one of four states, shown as a word (and an icon), never as colour alone: found, suggest, chosen, none.
- **Accept suggestions** turns every "suggest" into "chosen" for the lines shown (all, or the filtered ones); a single line
  is accepted by clicking its suggestion, or changed with the usual product/charge editor.
- The supplier's product number (CS-1001…) is shown with the description: it is what matching and remembering use.
- **Create supplier… / Create product…** open core's Quick Entry of the Business Partner / Product window, filled from
  the invoice (name, tax IDs, address; product name, unit), with that window's own validation and role rights. The IBAN
  is never pre-filled: a person types the bank account from a trusted source (anti-goal: invoice fraud). Back in the
  inbox, Match finds the new record by its exact number.
- *Decided 2026-12-16 by the project lead:* **Create product…** in the Match bar creates a purchased item for every open
  line at once (one per supplier's number, else per text), asking only for the product category and tax category, and
  remembers the supplier's number. The products have no purchase price: when the invoice has a price list, Apply
  refuses them until a price is added (EInvoiceCheckOffPriceList).
- The problems box keeps its role (what still stops the draft), one line per kind of problem (done in CLD-3179).

### 3.2 AI chat

```
You:  import the invoice from Próba Csavar
AI:   Próba Csavar Kft. · PRB-2026/00812 · 448,912.00 HUF
      Supplier: Próba Kft. (similar name, same city) — is that the one?
      Lines: 3 found, 38 suggested (similar names), 4 without a product.
      [Use the supplier and the 38]  [Show the 4]  [Open in the inbox]
```

- Same service, same suggestions and reasons as the form. The chat lists counts and asks; the detail is one click away.
- The chat never creates and never remembers on its own: "Use …" applies the choices to the draft plan, and remembering
  happens only at Apply, as in the form.
- For more than a handful of open lines the chat offers "Open in the inbox" rather than asking line by line.

## 4. How it works

### 4.1 Order of search, per line

```
line ─► exact (today's rules): supplier's product no. → EAN → our product key
     ─► remembered: the supplier's product name (M_Product_PO.Name)
     ─► history: this supplier's last completed AP invoice line with the same text → its product or charge
     ─► similar: product names, and charge Name / Description             (suggestion only)
     ─► AI ranking of the candidates, when the AI plugin is on           (suggestion only)
```

Supplier: exact tax IDs (today), then IBAN of the bank accounts, then similar name (+ city / postal code), as suggestions.

### 4.2 Approaches considered (for "similar")

| | A. Database only | B. Database + AI ranks | C. Embeddings |
|---|---|---|---|
| How | text similarity over names and remembered rules | the database gives ~10 candidates per line, the tenant's model picks and says why | products as vectors, nearest suggested |
| Other language ("Csavar" vs "Screw") | misses | finds | finds |
| Cost | none | about 0.01–0.03 USD per invoice | indexing, then small |
| Without the AI plugin | works | falls back to A | does not work |
| Effort | small | medium | large |

**Chosen (by the project lead, 2026-12-16): A as the base, B behind a service interface**, the same pattern as the PDF
reader (`IDocumentTextReader`): the e-invoice capability always does A; when the AI plugin is installed and the tenant
switches it on, B ranks A's candidates. C only if B proves too expensive or too weak on large catalogues.

### 4.3 Remembering (at Apply only, only what a person chose)

| Chosen | Remembered | Where |
|---|---|---|
| a product for a line with a supplier's number | the supplier's number on that product | `M_Product_PO.VendorProductNo` for the supplier (exists; today's exact rule finds it) |
| a charge for a line | nothing: the completed AP invoice is the record; its line keeps the invoice's text | `C_InvoiceLine.Description` + `C_Charge_ID` of completed AP invoices of the supplier |
| a product for a line | also the supplier's own name for it | `M_Product_PO.Name` |
| a supplier whose tax ID did not match | the printed tax ID on the supplier, only when that field is empty | `C_BPartner` DIČ / IČ DPH / IČO |
| a suggested supplier | nothing else (the bank account is never written from an invoice) | — |

Decided 2026-12-16 after a search for redundant tables: no new table. Products are remembered in the Purchasing record,
products and charges also come from the history of completed AP invoices (so a role
without master-data rights still teaches the next match), and are suggested by product and charge names. History counts only completed invoices, so a default charge on a draft
(re-booked by the bookkeeper before completing) never teaches a wrong charge. A product chosen for a line without a supplier's
number is not remembered (nothing exact to remember it by).

### 4.4 Where the code lives

- `com.cloudempiere.einvoice` (iDempiereCLDE): the match service (exact, remembered, similar), remembering at Apply, the
  new table and migration; an interface for ranking (proposal: `IInvoiceMatchRanker` in `einvoice.api`), used when a
  service is present.
- `com.cloudempiere.einvoice.ui`: Match, Accept suggestions, the line states, the hand-off to the windows.
- `com.cloudempiere.command.ai` (this repo): the ranker with the tenant's model (one call per invoice, no tools, the
  invoice as data, candidates as a closed list: the model can only pick from them), and the chat summary of
  `invoice.importVendor` / `invoice.reviewVendor`.
- ZK: the line state is a word with the theme's `clde-tag`; Match is the screen's one `clde-primary-action`. A suggestion
  cell (value + reason + accept) is used here and is likely in import normalisation (ADR-024): draft a `proposed` block
  entry in the design-system catalogue, build it inside this form until a second use exists.

### 4.5 Settled after the builder check (calls made by Claude, to be checked by the project lead)

- **States and their order.** found = exact rules, a supplier from the inbound contract, or a remembered rule (the point of
  remembering is that the second invoice needs no person). suggest = similar name, AI ranking, and the default charges
  (the contract's missing-product charge, the inbox's `DOCUMENT_INBOX_CHARGE`): shown as "suggest · default charge".
  Order per line: exact > remembered rule > similar / AI > default charge. A found line still needs Apply: no invoice is
  created without a person.
- **A default charge is never remembered** unless the person picked it explicitly for that line.
- **Lines and a suggested supplier.** Lines are searched against the suggested supplier too, but such hits are "suggest"
  until the supplier is accepted; accepting the supplier promotes them to "found". Accept suggestions covers both.
- **Purchasing record (`M_Product_PO`).** No row for this supplier → a new row with the supplier's number only
  (IsCurrentVendor = N, no price: replenishment and order pricing do not change). A row with another number → not
  overwritten; the draft note says so. The number already on another product of this supplier → not written (it would make
  the exact rule ambiguous). Rights: see the open points.
- **Chat.** No new action mechanism in the chat panel in this issue: the existing proposal card of the command shows the
  counts and the choices; "open in the inbox" is a zoom link. The chat-specific text is built in the e-invoice commands,
  not in the AI bridge (ADR-064: the bridge stays generic).
- **AI ranking runs after Match**, filling suggestions into the form when it answers (the form stays usable meanwhile); one
  call per invoice. The switch is a tenant setting of the AI plugin (ADR-069 dataset), default off.
- **The ranker interface is generic and lives in a lib**, not in the e-invoice capability: "rank these candidates for
  these items, with a reason", without invoice knowledge, like `IDocumentTextReader` (0-BOUNDARIES rule 3; ADR-070). The
  e-invoice capability calls it; the AI bridge implements it.

## 5. Constraints

- Tenant: every search names the tenant of the message; the ranker gets the tenant from the request (ADR-069).
- Logs hold no invoice text or product names from the invoice; counts and ids only.
- The model never sees another tenant's data and can only return candidates it was given (ADR-070: no model knowledge in
  the plugin; the prompt is data, not rules about products).
- Migrations PostgreSQL only, idempotent, translated (en, sk, cs, hu, es), IDs from the central broker.
- Large invoices: Match over 300 lines stays under a few seconds without the AI; the AI ranking runs once per invoice, not
  per line.

## 6. Acceptance criteria

- [ ] Match fills exact matches, suggests the rest with a reason, and saves nothing.
- [ ] An unknown supplier gets suggestions (tax ID, IBAN, name) or a "Create supplier…" hand-off; nothing is created from the inbox.
- [ ] Each line without a product gets a product or charge suggestion with a reason, or "none" with Choose / Create product…;
      a line that only gets a default charge shows "suggest · default charge".
- [ ] Accept suggestions takes all shown suggestions in one click.
- [ ] After Apply, a second invoice of the same supplier with the same product numbers and line texts matches without a person.
- [ ] A charge booked on a completed AP invoice of the supplier is found for the same line text on its next invoice.
- [ ] Without the AI plugin all of the above works except the AI ranking; with it, an invoice in another language than the
      product names gets suggestions.
- [ ] The chat gives the same suggestions and applies them only on a click.
- [ ] No suggestion shows another tenant's records (test).

## 7. Left to the builder

- The similarity measure of A (proposal: word overlap after lower-casing and removing accents, in Java over a prefiltered
  candidate set; `pg_trgm` is available in PostgreSQL 16 here but not installed: adding an extension needs a decision).
- The exact normalisation of the line text key for charge rules.
- How many candidates per line go to the ranker (proposal: up to 10) and the cut-off for large invoices.
- Field mapping for the filled Business Partner / Product windows.

## 8. Decided by the project lead (2026-12-16)

- **Rights at Apply:** the draft is always created. Remembering is done only where the person's role may edit the supplier
  (tax ID) or the product (Purchasing record); otherwise it is skipped and the draft note says what was not remembered. The
  next invoice then asks again until someone with the right does it once.
- **Charge rules:** superseded the same day: no rule table; charges come from the supplier's completed AP invoices and from charge names.
