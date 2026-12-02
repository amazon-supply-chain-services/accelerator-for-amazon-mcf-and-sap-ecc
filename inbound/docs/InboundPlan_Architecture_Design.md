# Inbound API — Architecture and Overall Design

STO UB → Amazon Unified Inbounding (UIB) Plan, SAP BTP Integration Suite (CPI)
Version: v1
Status: Design. The built flows are in `inbound/iFlows/plan/`.

---

## 0. What this document is

This is the consolidated architecture for the **Inbound API feature** — the end-to-end flow that
takes an open SAP STO (Stock Transport Order, document type UB) and turns it into a confirmed
Amazon Inbound Plan, then writes the result back to SAP.

The feature is organized as **nine iFlows** with clear responsibilities. This document defines the
flows, how they hand off to each other, the data contracts between them, the shared configuration,
and the order lifecycle. It targets the Amazon Unified Inbounding (UIB) API, version 2026-07-30.

Errors follow one framework. Every failure is classified as functional (F), technical (T) or retried (R). A retried error goes
back to a JMS queue and is delivered again with exponential backoff. A final failure is written to SAP once, notified by email to
a functional or a technical group, and parked in a DLQ (R-ERROR, R-ALERT and R-DLQ, §8).

The Inbound Shipment feature (`InboundShipment_Architecture_Design.md`) follows the same error framework, monitor reference, status line and writeback pattern
(R-ERROR to R-WRITEBACK, §8); a change to one is made in the other.

---

## 1. The nine flows

| # | Flow name | Trigger | Role | Processes |
|---|-----------|---------|------|-----------|
| 1 | **InboundPlanScheduler** | Timer (scheduled) | Poll SAP for candidate STOs, emit one order number per order to CreateInboundPlanFromSTO | N orders per tick (a loop) |
| 2 | **BuildInboundPlanIDoc** | ProcessDirect (from CreateInboundPlanFromSTO) | For ONE STO number: RFC-collect SAP data, confirm the order is open, assemble the Inbound Order IDoc XML. Read-only — no SAP writes, no Amazon calls | 1 order per call |
| 3 | **CreateInboundPlanFromSTO** | ProcessDirect (from InboundPlanScheduler or TestInboundPlan) | Orchestrator for ONE STO: call BuildInboundPlanIDoc, set the IN_PROGRESS lock if the order qualifies, then send the IDoc to the plan queue (JMS) | 1 order per call |
| 4 | **SubmitInboundPlan** | ProcessDirect (from ReadInboundPlansFromQueue) | Accept the IDoc XML, decide POST vs PUT, call Amazon createAndConfirmInboundPlan / updateInboundPlan, persist the plan to the Data Store; on a POST write the plan id to SAP, on a final error write FAILURE and the reason to SAP | 1 order per call |
| 5 | **PollInboundPlan** | Timer (scheduled) | Read the Data Store and call GetAndConfirmInboundPlan once for each in-flight plan | N plans per tick (a loop) |
| 6 | **ReceiveInboundPlanIDoc** | IDoc / SOAP (from SAP) | Receiver endpoint: accept a SAP-emitted Inbound Order IDoc and forward it to the plan queue (JMS). Thin transport shim — no plan-building, no RFC reads | 1 IDoc per call |
| 7 | **TestInboundPlan** | HTTPS (Postman) | Test-only entry: accept a candidate STO number over HTTP and forward to CreateInboundPlanFromSTO | 1 order per call |
| 8 | **ReadInboundPlansFromQueue** | JMS queue (`{{planJmsQueue}}`) | Read one queued IDoc, call SubmitInboundPlan, and let the queue deliver it again with backoff when SubmitInboundPlan reports a retried error | 1 IDoc per call |
| 9 | **GetAndConfirmInboundPlan** | ProcessDirect (from PollInboundPlan) | For ONE in-flight plan: poll Amazon, confirm / handle constraints, write the result back to SAP, notify and delete the Data Store entry | 1 plan per call |

Two flows are **scheduled jobs that loop** over a set (InboundPlanScheduler over candidate STOs,
PollInboundPlan over in-flight plans). Seven flows are **single-order processors** invoked one
order at a time (BuildInboundPlanIDoc, CreateInboundPlanFromSTO, GetAndConfirmInboundPlan, ReadInboundPlansFromQueue, SubmitInboundPlan, and the two out-of-band
entry flows TestInboundPlan and ReceiveInboundPlanIDoc). This split follows established CPI
accelerator patterns: a scheduled Timer → read-table → loop → **ProcessDirect call** to a per-order flow for the batch jobs,
so every order has its own run in Monitor, and a sender endpoint → ProcessDirect handoff for the
out-of-band entries.

The production call chain is linear:
**InboundPlanScheduler → CreateInboundPlanFromSTO → (BuildInboundPlanIDoc) → [plan queue] → ReadInboundPlansFromQueue →
SubmitInboundPlan → [Data Store] → PollInboundPlan → GetAndConfirmInboundPlan**. CreateInboundPlanFromSTO is the per-order orchestrator; it calls
BuildInboundPlanIDoc to get the IDoc, then queues it. ReadInboundPlansFromQueue hands the queued IDoc to SubmitInboundPlan to create the plan. TestInboundPlan is the out-of-band
test entry that joins the chain at CreateInboundPlanFromSTO.

PollInboundPlan and GetAndConfirmInboundPlan are the poll back half. The timer and the Data Store select belong to PollInboundPlan (flow 5). Wherever this
document says PollInboundPlan or Flow 5 for something done per plan (poll, evaluate, confirm, SAP writeback, notification, attachments,
Monitor reference), GetAndConfirmInboundPlan (flow 9) does it.

### Why this shape

- **InboundPlanScheduler does almost nothing per order.** It is the scheduler + candidate
  finder. It does not build payloads or call Amazon. It finds *which* STOs to work and fires each one
  at the orchestrator (CreateInboundPlanFromSTO). Keeping it thin means the heavy per-order logic lives downstream and
  can be driven from either the scheduler (production) or the test harness (TestInboundPlan) without
  duplication.
- **BuildInboundPlanIDoc is a read-only, reusable builder.** Order number in → `{qualifies,
  idocXml}` out, with no side effects (no SAP writes, no Amazon calls). This is the one piece of
  logic that is purely "SAP order → canonical IDoc," so isolating it makes it independently testable
  (Postman an order number, inspect the XML) and callable by any future producer of the same IDoc —
  a replay/reprocess utility, or a different trigger — without dragging the lock or the Amazon call
  along.
- **CreateInboundPlanFromSTO is the per-order orchestrator and the lock owner.** It calls BuildInboundPlanIDoc,
  and only if the builder reports the order *qualifies* (genuinely open, needs a plan) does it set
  the IN_PROGRESS lock, then queue the IDoc for SubmitInboundPlan. Keeping the lock here — driven by the builder's
  read-only result — sets it at the exact point we know the order will be processed, while leaving
  the builder free of side effects (R-LOCK, §8).
- **SubmitInboundPlan is the Amazon-write boundary, with two callers.** It is deliberately isolated
  so both the STO-sourced path and the SAP-push path can drive it without duplicating the
  Amazon-calling logic. CreateInboundPlanFromSTO (the BTP path) hands it a freshly built IDoc;
  ReceiveInboundPlanIDoc (the SAP-push path) hands it a SAP-emitted IDoc. Both send the same thing,
  the Inbound Order IDoc XML, to the plan queue, and ReadInboundPlansFromQueue hands it to SubmitInboundPlan over ProcessDirect, so
  SubmitInboundPlan keeps a single start and does not care who sent it. "Take an IDoc, call Amazon, persist the plan" lives in exactly one place.
- **ReadInboundPlansFromQueue is the retry boundary of the create side.** A JMS queue sits in front of SubmitInboundPlan, so a
  queued IDoc survives a restart and a transient error is delivered again with exponential backoff, the pattern the
  Inbound Shipment Notification and Inventory Change Event readers use. SubmitInboundPlan decides, per error, whether the message
  is retried or finished (R-ERROR, §8).
- **PollInboundPlan is the asynchronous back half.** The Amazon plan lifecycle is async
  (create → poll → confirm → poll → terminal). PollInboundPlan owns everything after the plan exists in the
  Data Store, on its own timer, independent of how the plan got created.
- **ReceiveInboundPlanIDoc and TestInboundPlan are the two out-of-band entry flows, numbered
  last** because neither is the scheduled batch path. ReceiveInboundPlanIDoc is the SAP-push
  production entry (IDoc/SOAP → plan queue) — a thin transport shim with no plan-building.
  TestInboundPlan is a manual single-STO test trigger (Postman → CreateInboundPlanFromSTO). Both are
  built. On the SAP-push path SAP owns the F01 lock (it sets IN_PROGRESS when it fires the IDoc), so
  ReceiveInboundPlanIDoc makes no SAP writes — it stays a pure transport shim. Detail in
  ReceiveInboundPlanIDoc's section and R-SPLIT (§8).

---

## 2. Architecture diagram

```
                    ┌───────────────────────────────────────────────────────────────────────┐
                    │                               SAP ECC                                   │
                    │   EKKO / EKPO / EKET / T001W / ADRC   (RFC_READ_TABLE)                   │
                    │   header+item texts F01/F02           (RFC_READ_TEXT)                    │
                    │   BAPI_PO_CHANGE + Transaction Commit (lock, F02, failure, writeback)   │
                    └──▲────────────────▲──────────────▲──────────────────────────▲───────────┘
                       │ RFC read       │ RFC read     │ RFC write (lock)          │ RFC write
                       │ (EKKO)         │ (detail+text)│ (F01=IN_PROGRESS)         │ (final state)
                       │                │              │                           │
   ┌───────────────────┴──┐   ┌─────────┴──────────┐   │                  ┌────────┴───────────────┐
Timer▶│ FLOW 1            │   │ FLOW 2             │   │                  │ FLOW 5                 │◀Timer
   │ InboundPlanScheduler │   │ BuildInboundPlanIDoc   │   │                  │ PollInboundPlan    │
   │ • read EKKO: open UB │   │ (read-only)        │   │                  │ • Data Store Select    │
   │   STOs in window     │   │ • RFC EKPO/EKET/   │   │                  │ • loop each plan:      │
   │ • filter F01∈(blank, │   │   texts/T001W/ADRC │   │                  │   - GET getInboundPlan │
   │   REPROCESS)         │   │ • confirm open?    │   │                  │   - evaluate state     │
   │ • loop candidates:   │   │ • build IDoc XML   │   │                  │   - confirm/constraint/│
   │   PD {orderNo} ──────┼─┐ │ return {qualifies, │   │                  │     success/terminal   │
   └──────────────────────┘ │ │          idocXml}  │   │                  │   - BAPI_PO_CHANGE write│
                            │ └─────────▲──────────┘   │                  │   - delete DS entry    │
   ┌──────────────────────┐ │           │ PD call      │ lock write       └─────────▲──────────────┘
Post│ FLOW 7               │ │           │ (build)      │ (if qualifies)             │ reads/deletes
man▶│ TestInboundPlan  │ │ ┌─────────┴──────────────┴─────┐                      │
   │ • HTTP input {orderNo}│ │ │ FLOW 3  CreateInboundPlanFromSTO      │                      │
   │ • PD ────────────────┼─┼▶│ (orchestrator + lock owner)  │                      │
   └──────────────────────┘ └▶│ • call BuildInboundPlanIDoc      │                      │
                              │ • if qualifies: set F01=     │                      │
                              │   IN_PROGRESS (lock)         │                      │
                              │ • JMS to PLAN_JMS01 (08)  ───┼──┐                   │
                              └──────────────────────────────┘  │                   │
                                                                 ▼                   │
                              ┌───────────────────────────────────────────┐         │
  (SAP IDoc push ─────────▶│ FLOW 4  SubmitInboundPlan                  │         │
   via FLOW 6           │ • parse IDoc, F01/F02 → POST/PUT           │         │
   ReceiveInbound       │ • POST createAndConfirmInboundPlan         │         │
   PlanIDoc, JMS)       │   OR PUT updateInboundPlan                 │         │
                       │ • POST: F02 (plan id) to SAP (RFC)         │         │
                       │ • final error: F01=FAILURE, F16 to SAP     │         │
                              │ • write Data Store entry (plan id) ────────┼─────────┘ writes
                              └──────────────────▲─────────────────────────┘
                                                 │ HTTPS (OAuth2 LWA)
                              ┌──────────────────┴─────────────────────────┐
                              │              Amazon UIB (SP-API)            │
                              │  createAndConfirmInboundPlan        POST    │
                              │  updateInboundPlan                  PUT     │
                              │  getInboundPlan / confirmInboundPlan (poll)  │
                              └─────────────────────────────────────────────┘

        ┌──────────────────────────────────────────────────────────────────────┐
        │  BTP Data Store   {{dataStoreName}}   (entry id = EBELN, 7-day TTL)    │
        │  <InboundPlanEntry> ebeln, inboundPlanId, timestamp                   │
        │  Written by SubmitInboundPlan · Read + deleted by PollInboundPlan │
        └──────────────────────────────────────────────────────────────────────┘
```

Legend: `PD` = **ProcessDirect** internal handoff; `JMS` = persistent queue; arrows to SAP are **RFC**; arrows to Amazon are
**HTTPS/OAuth2**. Flow 4 also writes to SAP over RFC (the plan id on a POST, and a final submit error); that arrow is not drawn. The Data Store is the hand-off point between the create
side (SubmitInboundPlan) and the poll side (PollInboundPlan). In this diagram the arrows from Flows 3 and 6 into Flow 4 pass through the
plan queue and Flow 8 (2.1). The FLOW 5 box shows the poll back half: the timer and the Data Store select are PollInboundPlan, and everything
under "loop each plan" runs in GetAndConfirmInboundPlan (flow 9), one ProcessDirect call per plan.

### 2.1 Plan queue, retry and notifications

```
 SAP IDoc push                              Scheduler / Test
      |                                           |
 06 ReceiveInboundPlanIDoc               03 CreateInboundPlanFromSTO
      | new idempotencyToken                      | build, qualifies, lock, new idempotencyToken
      +------------------------+------------------+
                               v  JMS send
                      +-----------------+
                      |   PLAN_JMS01    |  persistent queue
                      +--------+--------+
                               v  JMS read: retry with backoff (2, 4, 8 min, max 60)
                 08 ReadInboundPlansFromQueue
                    finalAttempt = (SAPJMSRetries >= retry count)
                               |  ProcessDirect
                               v
                 04 SubmitInboundPlan  -- classifies an error as F, T or R
                    |
                    +- success --------> F02 write, Data Store entry --> 05 PollInboundPlan
                    |
                    +- R, not final ---> Error End: the message returns to the queue, nothing is written to SAP
                    |
                    +- F, T, or R on the last attempt:
                         1. Report Failure: F01 = FAILURE, F16 = reason (once)
                         2. Notify Alert: functional group (F) or technical group (T) by email
                         3. Park In DLQ: the IDoc goes to PLAN_DLQ01 when the class is in planDlqClasses
                         4. the flow ends normally and the message leaves the queue

 05 PollInboundPlan --> 09 GetAndConfirmInboundPlan (one call per entry) -- terminal outcome: SAP writeback, then Notify Alert
                       (F: CONSTRAINT, CLOSED. T: TIMEOUT.) No DLQ.
```

Class F: a person fixes the data in SAP. Class T: support fixes it. Class R: a transient condition that a retry may clear.
The classes, the notifications and the DLQ rule are in R-ERROR, R-ALERT and R-DLQ (§8) and Appendix H.

---

## 3. Flow responsibilities (detail)

### Flow 1 — InboundPlanScheduler

**Purpose:** scheduled discovery of STOs that need to be sent to Amazon, and dispatch of each one to
the orchestrator (CreateInboundPlanFromSTO).

**Handoffs:**
- *Invoked by:* nothing — self-triggered by its own Timer.
- *Calls:* **CreateInboundPlanFromSTO**, once per candidate STO, over **ProcessDirect**, passing
  `{ ebeln, source:"SCHEDULER" }` (§4.1). It does NOT call BuildInboundPlanIDoc directly — the
  orchestrator (CreateInboundPlanFromSTO) does that.

Per tick:
1. **Timer** fires on the configured schedule (`{{Scheduler}}`).
2. **Set Initial Parameters** — load all externalized config into properties (RFC destination,
   doc-type filter, the `aedatFrom` date, text-ID names). No hardcoding; see §6.
3. **Read EKKO (RFC_READ_TABLE)** — select open UB STOs whose last change date (`AEDAT`)
   is yesterday or today (`aedatFrom` = `${date:now-1d:yyyyMMdd}`). This is the candidate list only — it is not yet confirmed "still
   open" (that is the builder's open-check in BuildInboundPlanIDoc).
4. **No F01 filter here.** The scan passes every candidate on. Flow 2 decides whether an order is picked
   (F01 blank or `REPROCESS` qualify; `IN_PROGRESS`, `COMPLETE`, `FAILURE` and `CLOSED` do not), and the
   Flow 3 lock (§5) stops double processing. An order left `IN_PROGRESS` with no Data Store entry is
   recovered by hand (§8 R-LOCK); there is no automatic sweep.
5. **`has data?` gateway** — if zero candidates, end quietly (no-op tick). If one or more, continue.
6. **Looping Process Call** over the candidate list — for each STO, call CreateInboundPlanFromSTO
   over ProcessDirect passing the minimal JSON input (see §4.1). The loop is bounded
   (`loopIndex < orderCount`, `loopMaximum` cap).

InboundPlanScheduler never builds a payload, never calls Amazon, never writes the Data Store. It carries forward
**only the STO number**; downstream flows re-read every detail they need from SAP keyed on that
number.

### Flow 2 — BuildInboundPlanIDoc

**Purpose:** turn ONE STO number into the canonical Inbound Order IDoc XML, read-only. Order number
in → `{qualifies, idocXml}` out. No SAP writes, no Amazon calls — so it is independently testable and
reusable by any future producer of the same IDoc.

**Handoffs:**
- *Invoked by:* **CreateInboundPlanFromSTO**, over **ProcessDirect**, input `{ ebeln, source }` (§4.1).
  (A future replay utility or SAP-side trigger may also call it the same way.)
- *Calls:* nothing outbound except RFC reads to SAP. It **returns** `{ qualifies,
  idocXml }` to its caller over ProcessDirect (§4.2) — it does not forward anywhere.

Per call (input = one STO number over ProcessDirect, from CreateInboundPlanFromSTO):
0. **Parse input** (Groovy) — extract `ebeln` from the JSON body `{ ebeln, source }` into a property.
   Required because ProcessDirect carries only the body, not properties; the RFC builders read `ebeln`
   as a property. Without it the EKKO/EKPO queries render `EBELN EQ 'null'` → 0 rows → `qualifies=false`.
1. **RFC data collection**, keyed on the STO number:
   - `EKKO` — header: `EKORG` (→ ORGID 008, `RCVLAD=B2B<EKORG>100`), `RESWK` (→ LF `PARTN`), `AEDAT` (header date).
   - `EKPO` — items: material, quantity, item category.
   - `EKET` — schedule lines: delivery date `EINDT`, confirmed qty.
   - `RFC_READ_TEXT` — header texts F01 (action marker) + F02 (plan id). They qualify the order and go into the
     IDoc as they are; SubmitInboundPlan decodes POST vs PUT (4.5).
   - `T001W` (supplying plant `EKKO-RESWK`) — plant name + address number (`ADRNR`) for the origin address.
   - `ADRC` — full origin address for the supplying plant.
   - `T001W` (receiving plant `EKPO-WERKS`) — the plant's customer number `KUNNR`, the ship-to that
     SubmitInboundPlan maps to the Amazon facility (4.5).
2. **Open-check** — confirm the order is genuinely open and needs a plan (open quantity / item
   category). Set a `qualifies` flag. An order whose open items sit on more than one receiving plant does
   not qualify, because a plan has one destination. If it does not qualify (e.g. nothing open), return
   `qualifies=false` and no IDoc — the orchestrator then skips the lock and the Amazon call.
3. **Build the Inbound Order IDoc XML** (Groovy) — the canonical structure: control record
   (EDI_DC40, basic type = `{{idocBasicType}}`, default `ORDERS05`), E1EDK01 header with `ACTION`
   (fixed `000`; POST vs PUT is decoded in Flow 4), org data, dates, partners (LF supplying plant → origin,
   WE ship-to customer `KUNNR` → destination), reference (STO number), header texts F01/F02, item segments
   (E1EDP01/E1EDP19 material + Amazon SKU, E1EDP03 dates, E1EDP20 schedule), item texts, summary.
4. **Log the IDoc** (Set Title `PlanIDoc`, then `logMessage`) and **return `{qualifies, idocXml}`** to the orchestrator over ProcessDirect.

BuildInboundPlanIDoc has no side effects by design. It is called by CreateInboundPlanFromSTO today; a future replay utility or
SAP-side trigger can call it the same way.

### Flow 3 — CreateInboundPlanFromSTO

**Purpose:** the per-order orchestrator and the IN_PROGRESS lock owner. It sequences build → lock →
queue for ONE STO.

**Handoffs:**
- *Invoked by:* **InboundPlanScheduler** (production) or **TestInboundPlan** (test), over
  **ProcessDirect**, input `{ ebeln, source }` (§4.1).
- *Calls:* **BuildInboundPlanIDoc** over ProcessDirect (gets `{qualifies, idocXml}`, §4.2),
  then sends the IDoc XML to the plan queue `{{planJmsQueue}}` (§4.3), but only when
  `qualifies=true`. It also writes to SAP directly (BAPI_PO_CHANGE) to set the IN_PROGRESS lock.

Per call (input = one STO number over ProcessDirect, from InboundPlanScheduler or TestInboundPlan):
0. **Set Monitor Reference.** A script step right after Set Initial Parameters sets the header
   `SAP_ApplicationID` to the STO number (10 digits). Monitor shows it as the Application Message ID, so a
   message is found by STO number (R-MONITOR, §8).
1. **Call BuildInboundPlanIDoc** over ProcessDirect — get back `{qualifies, idocXml}`.
2. **Gateway on `qualifies`:**
   - `qualifies=false` → end quietly (order is not actually open; nothing to do, no lock set). The route sets the
     title `NotQualified` and logs the message first.
   - `qualifies=true` → continue.
3. **Set the IN_PROGRESS lock** (BAPI_PO_CHANGE + COMMIT) — write F01 = IN_PROGRESS to the STO
   header. This is the pickup lock (§5): set here, in the orchestrator, driven by the builder's
   qualifies result, at the first point the order is confirmed to need a plan. Setting it before the
   Amazon call (the round-trip in SubmitInboundPlan) closes the race window — a concurrent InboundPlanScheduler tick cannot
   re-pick the order while it is being worked. F02 (plan id) is not written here; SubmitInboundPlan
   writes it right after the create succeeds, and PollInboundPlan writes it again at the terminal writeback.
4. **Send to the plan queue.** Put the `PLANMETA` comment (§4.3) with a new UUID as `idempotencyToken` and the order number as `ebeln`
   in front of the IDoc XML and send it to `{{planJmsQueue}}` through a JMS receiver. The flow returns once the message is queued; ReadInboundPlansFromQueue calls SubmitInboundPlan
   (Flow 8).

CreateInboundPlanFromSTO is the single orchestrator invoked by both the scheduler (InboundPlanScheduler, production) and the test
harness (TestInboundPlan) identically, so both entry paths get the same qualifies-gate and lock for free. If
CreateInboundPlanFromSTO fails after the lock is set but before the IDoc is queued, the order is
left locked with F01=IN_PROGRESS and nothing in flight, a recoverable orphan (R-LOCK, §8). Flow 3 has no failure write of its own: an error after the lock leaves F16 empty and the error
in Monitor, found by the STO number. A Flow 4 error is reported on the order by Flow 4 itself (R-ERROR, §8).

### Flow 4 — SubmitInboundPlan

**Purpose:** the Amazon-write boundary — take an IDoc, call the right Amazon operation, and persist
the plan so PollInboundPlan can pick it up.

**Handoffs:**
- *Invoked by:* **ReadInboundPlansFromQueue** (Flow 8) over **ProcessDirect**, input = the Inbound Order IDoc XML behind the `PLANMETA`
  comment with `idempotencyToken`, `ebeln`, `finalAttempt` and `retries` (§4.3). The STO-sourced path (CreateInboundPlanFromSTO) and the SAP-push path
  (ReceiveInboundPlanIDoc) both reach it through the plan queue, so SubmitInboundPlan keeps one start and does not distinguish its callers.
- *Calls:* **Amazon UIB** over HTTPS (create/update), then **SAP** (BAPI_PO_CHANGE, Transaction Commit) to
  write the plan id on a POST and a final submit error, and writes the **Data Store** entry. It does NOT
  forward to another iFlow; the hand-off to PollInboundPlan is indirect, via the Data Store entry (§4.4).

Per call (input = Inbound Order IDoc XML over ProcessDirect, from ReadInboundPlansFromQueue):
1. **Parse the IDoc** — read F01/F02 and the item/header data, and map the ship-to customer number
   (`E1EDKA1` WE `PARTN`, `KUNNR`) to the Amazon facility with `{{facilityMap}}` (4.5). The `PLANMETA` comment is read first and removed (§4.3). The IDoc XML is kept in the property
   `Plan_OriginalBody`; it is the body of a DLQ message (R-DLQ).
2. **Decide POST vs PUT** from the action marker:
   - F01 blank, F02 blank → **POST** `createAndConfirmInboundPlan` (new plan).
   - F01 = REPROCESS, F02 populated → **PUT** `updateInboundPlan {id}` (re-submit against the
     existing plan id in F02).
   - F01 = REPROCESS, F02 blank → refused before any Amazon call: `Invalid F01/F02 state: F01='REPROCESS'
     F02='': REPROCESS needs the plan id in F02; set F01 to blank to create a new plan`. Report Failure writes
     F01 = FAILURE and the reason in F16.
3. **Transform IDoc → Amazon request body** and **call Amazon over HTTPS** (OAuth2 LWA client
   credentials), with the `x-amzn-inbound-configuration-id` header and `x-amzn-idempotency-token` set to the token from the `PLANMETA` comment, so every attempt of the same submission carries the same token.
4. **Capture the plan id** from the Amazon response.
5. **POST only: write the plan id to SAP** (F02 = plan id, BAPI_PO_CHANGE with Transaction Commit, then
   CheckBapiReturn; Appendix E.7). A PUT already has the id in F02 and skips this step.
6. **Write the Data Store entry** keyed on EBELN (the hand-off to PollInboundPlan, see §4.4). This
   is the last step; the plan id now lives in the Data Store for PollInboundPlan to use.

Step 1 also sets the header `SAP_ApplicationID` to the STO number, before any check that can fail
(R-MONITOR, §8).

**Errors.** The three HTTP receivers make a quick retry through the adapter (R-ERROR, §8). A request that still fails, or any
other error in the flow, runs the Exception Subprocess: Log Exception, **Classify Error** (`classifyAlert.groovy`), which sets the class F, T or R, and a call of
the local process **Handle Failure**, which acts on the class:

- **F** or **T** (and R on the last attempt, which counts as T): the local process **Report Failure** writes F01 = FAILURE and
  F16 = `||Submit failed: <message>` with one BAPI_PO_CHANGE (Appendix E.7) and leaves F02 as it is. Then **Notify Alert** sends the
  email (R-ALERT) and **Park In DLQ** parks the IDoc when the class is in `{{planDlqClasses}}` (R-DLQ). The flow ends normally, so
  the message leaves the queue. The reason names the plan id when the create had already succeeded.
- **R** (not the last attempt): nothing is written to SAP. The flow ends with Error End, the message returns to the plan queue
  and Flow 8 delivers it again after the backoff. A call without `finalAttempt` in the comment counts as the last attempt.

SubmitInboundPlan makes exactly two kinds of SAP write: the plan id (POST) and a final submit error. The
terminal states of the plan are written by PollInboundPlan.
It is where the create side ends — it does NOT poll or confirm beyond the create (that is
PollInboundPlan). Because SubmitInboundPlan takes the IDoc as its contract, the SAP-push endpoint
(ReceiveInboundPlanIDoc) sends the same IDoc XML to the same plan queue,
bypassing InboundPlanScheduler and CreateInboundPlanFromSTO.

### Flow 5 — PollInboundPlan and Flow 9 — GetAndConfirmInboundPlan

**Purpose:** the asynchronous state-resolution loop — poll Amazon for each in-flight plan, confirm
when clean, and write every terminal outcome back to SAP. PollInboundPlan is the timer that finds the in-flight plans;
GetAndConfirmInboundPlan handles one plan per call, so every plan has its own run in Monitor and its own Application Message ID (R-MONITOR).

**Handoffs:**
- *PollInboundPlan is invoked by:* nothing — self-triggered by its own Timer. Its work queue is the **Data Store**
  (entries written by SubmitInboundPlan, §4.4). *It calls:* GetAndConfirmInboundPlan over ProcessDirect (`{{pd_GetAndConfirmInboundPlan}}`), once per entry.
- *GetAndConfirmInboundPlan is invoked by:* PollInboundPlan. *It calls:* **Amazon UIB** over HTTPS (getInboundPlan / confirmInboundPlan), then writes the final
  state to **SAP** (BAPI_PO_CHANGE), sends the notification (R-ALERT) and deletes the Data Store entry. It does NOT call another iFlow.
- The Data Store entry is the message body of the ProcessDirect call. A header or property does not cross the call, so GetAndConfirmInboundPlan sets
  its own parameters in its Set Initial Parameters step. GetAndConfirmInboundPlan is deployed before PollInboundPlan: a call to an address with no
  deployed flow fails for every entry, and the entries stay for the next tick.

Per tick:
1. **Timer** (PollInboundPlan) fires every `{{pollIntervalMinutes}}` (default 1).
2. **Data Store Select** (PollInboundPlan) — list all entries in the Data Store (Select, not Get, so an empty store is
   a clean no-op).
3. **Splitter** (PollInboundPlan) — General Splitter on `/messages/message`, serial, Stop On Exception off — and a **Request Reply** to
   GetAndConfirmInboundPlan over ProcessDirect, one call per entry.
4. **GetAndConfirmInboundPlan, per entry** — Set Initial Parameters, then the per-plan Local Integration Process, exception-scoped per entry; its
   Exception Subprocess logs the error, notifies once (see Notifications below) and ends with an End Message
   event, leaving the entry for the next tick:
   - **GET getInboundPlan**.
   - **Evaluate** `operation.status` first (gate on COMPLETE), then `status` + CRITICAL violations
     and the entry's age.
   - Route to one of the outcomes below.
   - On a terminal outcome: **BAPI_PO_CHANGE on an RFC receiver with Transaction Commit enabled**
     (`transactioncommit=1`; no separate commit call), success judged on
     the RETURN table (no TYPE E/A = success; empty RETURN is success), then **Notify Alert**, then **delete the Data Store
     entry**. On a non-terminal outcome: leave the entry and do nothing to SAP.

**The outcomes — which keep polling vs which end the plan.** This is the part that must not be
confused: most states mean "not done yet, poll again," and only three states write to SAP and delete
the entry. A timeout is NOT one of the write-FAILURE states on an ordinary tick — polling keeps
retrying until the entry's age exceeds the max-age bound `{{maxPlanAgeHours}}` (default 6h).

Non-terminal (no SAP write, entry kept, re-polled next tick):
| Outcome | Condition | Action |
|---------|-----------|--------|
| **NOT_READY** | `operation.status=IN_PROGRESS` — Amazon still processing | leave entry; next tick re-polls |
| **NEEDS_CONFIRM** | `operation.status=COMPLETE`, `status=DRAFT`, no CRITICAL | call confirmInboundPlan; leave entry; next tick re-polls toward CONFIRMED |
| **OP_FAILED** | `operation.status=FAILED` (the async op itself failed) | leave entry; the next tick reads the plan again; FAILURE at the age bound `{{maxPlanAgeHours}}` (F16 starts with `FAILED\|DRAFT\|`); no confirm is re-sent |

Terminal (write to SAP, then delete the entry):
| Outcome | Condition | SAP writeback |
|---------|-----------|---------------|
| **SUCCESS** | `operation.status=COMPLETE`, `status=CONFIRMED` | F01=COMPLETE + AmazonRefId + F02 plan id + item line ids; F16 = `COMPLETE\|CONFIRMED\|`; release delivery block |
| **CONSTRAINT** | `operation.status=COMPLETE`, any CRITICAL violation | F01=FAILURE + reason; F02 keeps the plan id (for a REPROCESS→PUT re-run); block stays set |
| **CLOSED** | `status=CLOSED` (Amazon terminated the plan — plan-level status, read under the COMPLETE gate) | F01=CLOSED + reason; **F02 cleared** (the plan id is dead — a PUT against it is rejected); block stays set |
| **TIMEOUT (max-age reached)** | entry older than `{{maxPlanAgeHours}}` AND still not terminal | F01=FAILURE + "aborted: not confirmed within Nh"; F02 keeps the plan id; block stays set |

**Why timeout is different from the non-terminal states.** A plan sitting in DRAFT / IN_PROGRESS is
*expected* to take several ticks — each such tick is NOT_READY or NEEDS_CONFIRM and simply polls
again, writing nothing to SAP. The TIMEOUT outcome fires ONLY when the entry's age (now − its
`timestamp`) exceeds `{{maxPlanAgeHours}}` (default 6h) and the plan is still not terminal. So a slow
plan is retried normally for hours; FAILURE is written only once the plan has had its full bounded
window and still hasn't confirmed. A transient blip on one tick never writes FAILURE — it is just
another NOT_READY, retried next tick.

**CLOSED vs TIMEOUT — both terminal, but different F01 state and different recovery:**
- **CLOSED** is Amazon's own terminal plan state: the plan can never be acted on again (the guide:
  "no further operations can be performed on the inbound plan"). There is no point polling further —
  write the terminal state immediately, this tick. It writes **F01=CLOSED** (a distinct terminal
  state, not FAILURE) and **clears F02**, because the plan id is dead: a PUT/updateInboundPlan against
  a closed plan is rejected, so a REPROCESS→PUT recovery would fail. Recovery is a fresh start —
  a human sets F01=blank, and the order is re-picked as a new POST (new plan).
- **TIMEOUT** is OUR bound, not Amazon's: the plan is still technically pollable (DRAFT/IN_PROGRESS),
  but it has exceeded the age we are willing to wait, so we stop waiting, write **F01=FAILURE** (the
  plan id is still valid, so F02 is kept for a REPROCESS→PUT re-run), and free the entry. Until that
  bound is hit, a not-yet-confirmed plan is NEVER written back as terminal — it keeps polling.

**Notifications.** A terminal outcome notifies once through Notify Alert after the SAP writeback. CONSTRAINT and CLOSED are class F: the
email lists every critical violation (the evaluator property `criticalViolations`; F16 in SAP carries only the first). TIMEOUT is class T.
SUCCESS with WARNING violations (the evaluator property `warningViolations`) is an information notice, off unless
`{{alertInfoEnabled}}` is true. A plan that cannot be read from Amazon is classified like any HTTP error (R-ERROR): class F or T
notifies at once, class R stays silent until the entry is older than `{{maxPlanAgeHours}}` and is then reported as T. A note in the
Data Store `{{alertDedupStore}}` keeps every notification of Flow 5 to one email (R-ALERT). Flow 5 writes nothing to the DLQ (R-DLQ).

PollInboundPlan never creates or updates a plan — it only confirms, polls, and writes final state. Full
decision logic, the success rule, the failure matrix, and the Groovy are in Appendix D (PollInboundPlan
logic).

#### Key design facts

These are the load-bearing facts the design depends on, verified against the UIB dev guide and real
API/BAPI responses. They are stated here so they are not re-derived (and the known gotchas not
re-introduced); the appendices carry the reconciled implementation.

- **Two independent state fields, read in a fixed order.** `operation.status`
  (IN_PROGRESS / COMPLETE / FAILED — the async state of the last mutating call) is distinct from the
  plan's own `status` (DRAFT / CONFIRMED / CLOSED). PollInboundPlan MUST gate on
  `operation.status==COMPLETE` FIRST — a plan's `status` and `constraintViolations[]` are only
  trustworthy once the operation is COMPLETE. Evaluating `status`/violations while IN_PROGRESS acts
  on a half-processed plan.
- **CLOSED is a plan status, not an operation.status.** `DRAFT → CONFIRMED → CLOSED`, or
  `DRAFT → CLOSED` by direct closure. CONFIRMED = terminal success; CLOSED = terminal dead-end
  (see the F01=CLOSED handling above).
- **confirm is async and only valid on a DRAFT plan.** confirmInboundPlan returns `202` with the
  plan id, not the confirmed state — so the poll, not the confirm response, is the source of truth.
  Confirm is fired only when a poll shows status==DRAFT with no CRITICAL; a CONFIRMED plan routes to
  SUCCESS instead. This DRAFT-gate is load-bearing, not a nicety: **confirming an already-CONFIRMED
  plan returns 422 (invalid state)** — tested against the API — so there is no idempotent
  "re-confirm = success" fallback. A confirm error (incl. 422) is caught and the entry kept; the next
  tick re-polls and converges.
- **CRITICAL is the only blocker.** `constraintViolations[].severity` is CRITICAL (blocks confirm)
  or WARNING (logged, never blocks). WARNING never enters the confirm decision.
- **BAPI writeback success is judged from the RETURN table + a committed LUW, never assumed.**
  BAPI_PO_CHANGE does not raise an RFC fault on a business error. SUCCESS = the RETURN table has no
  TYPE `E`/`A` row (an empty RETURN is success; a RETURN with only `S`/`I`/`W` is success — do NOT
  require a TYPE=S row; both were seen in real responses). The RFC receiver has **Transaction Commit**
  enabled (`transactioncommit=1`), so the adapter commits the LUW on a clean call and rolls back on an
  RFC fault — there is no separate BAPI_TRANSACTION_COMMIT/ROLLBACK call. The entry is deleted only
  when the RETURN is clean. A text-id not defined on the client's PO
  text schema comes back as a benign `W` and the text is silently dropped — that is a one-time SPRO
  setup concern, not a runtime failure (the success rule stays "no E/A").
- **Amazon Reference ID placement.** `lineItems[].amazonReferenceId` is assigned on confirmation,
  one value PER DESTINATION. One SAP order targets one destination, so the per-line values are
  identical and are written once to the standard PO HEADER field (`{{fieldAmazonRef}}`, default
  REF_1 / IHREZ "Customer Reference") — NOT a header text id. The per-line `lineItems[].id`
  (Line Item ID) is distinct per item and is written at item text level. Multi-destination plans are
  out of scope for the single-header mapping (R-DEST).
- **F16 is one SAPscript line: `OpStatus|DocStatus|Reason`.** The F16 text (`{{textIdStatusMsg}}`, default F16)
  is written on every terminal outcome, success included, and is capped at 132 chars (TLINE-TDLINE width).
  OpStatus is Amazon's `operation.status` as returned, DocStatus is the plan `status` as returned (both blank
  when Amazon returned none, as on a submit error). The reason is built as "<lead CRITICAL code>: <message>"
  (or "N CONSTRAINTS; 1st <code>: ..." when several), empty on success, with the full list going to the CPI
  log. The reason is cut to the room left after the two status fields, and a `|` inside it is replaced with `/`.
  Example: `COMPLETE|DRAFT|CONSTRAINT DESTINATION_RESTRICTION: Destination BNA6 unavailable`. The same layout is
  used by Inbound Shipment (text id 0011).
- **Every terminal outcome writes to SAP; the Data Store entry is the retry anchor.** There is no
  path where polling ends and the entry is deleted without a BAPI_PO_CHANGE writeback. The entry is
  deleted ONLY after a terminal outcome AND a clean writeback — so any earlier failure (HTTP 429/5xx,
  401, parse error, RFC/BAPI error) simply leaves the entry for the next tick to retry. Retry =
  the next tick re-driving the entry from live state; there is no in-flow retry loop.
- **Polling cadence.** The dev guide recommends polling plans every ~30s with backoff/jitter (max
  60s) and not faster. The CPI Timer is a flat scheduler, so `{{pollIntervalMinutes}}` defaults to a
  conservative 1 minute (always rate-limit safe); a builder may tighten it with backoff if needed.

### Flow 6 — ReceiveInboundPlanIDoc

**Purpose:** the SAP-push entry point. When SAP emits the Inbound Order IDoc itself, this receiver
flow accepts that IDoc and forwards it, unchanged, to the plan queue. It carries no plan-building
logic and does no RFC reads — it is a transport shim so the Amazon-calling flow (SubmitInboundPlan)
can be driven by a real SAP IDoc exactly as it is driven by CreateInboundPlanFromSTO. It is the
SAP-sourced counterpart to the STO-sourced path.

**Handoffs:**
- *Invoked by:* **SAP**, pushing an IDoc over the **IDoc or SOAP** sender adapter (HTTPS).
- *Calls:* nothing directly. It sends the Inbound Order IDoc XML to the plan queue `{{planJmsQueue}}`, the same queue and payload
  CreateInboundPlanFromSTO uses (§4.3). ReadInboundPlansFromQueue then calls SubmitInboundPlan, which needs no change.

Per call (input = a SAP-emitted Inbound Order IDoc over IDoc/SOAP):
1. **IDoc / SOAP sender endpoint** — receives the IDoc from SAP, secured per environment.
2. **Unwrap to the canonical IDoc XML** — strip any SOAP/transport envelope so the body matches the
   Inbound Order IDoc shape SubmitInboundPlan expects. (No field transformation — the IDoc SAP sends
   IS the canonical IDoc.)
3. **Send to the plan queue.** Put the `PLANMETA` comment (§4.3) with a new UUID as `idempotencyToken` and the order number
   (`E1EDK02` `BELNR`) as `ebeln` in front of the IDoc XML, then send it to `{{planJmsQueue}}`. SAP receives its acknowledgement once the IDoc is queued.

**Lifecycle on the SAP-push path.** This flow makes NO SAP writes — SAP owns the F01 lifecycle on
its own push path:
- **The lock** is set by SAP itself when it fires the IDoc event (F01=IN_PROGRESS on the STO header),
  so the order is already excluded from InboundPlanScheduler's scan before the IDoc reaches BTP.
  ReceiveInboundPlanIDoc does not need to lock.
- **POST vs PUT** comes from the F01 and F02 header texts that the IDoc carries (`E1EDKT1`/`E1EDKT2`);
  SubmitInboundPlan decodes the operation from them (4.5). The IDoc's `ACTION` segment is not used.
- **Duplicate pushes** are guarded primarily by the F01 IN_PROGRESS lock SAP sets when it fires the
  IDoc (a repeated IDoc for an order already IN_PROGRESS is not re-submitted). The create carries the `idempotencyToken` set when the IDoc is queued,
  so a retry of the same message does not create a second plan. A second push of the same order is a new message with a new token and
  is guarded by the lock.

So ReceiveInboundPlanIDoc stays a pure transport shim: receive, unwrap, forward. The F01 lock that
CreateInboundPlanFromSTO performs on the STO-sourced path is performed by SAP on this path.

What the pushed IDoc must carry for SubmitInboundPlan (the full list is in Appendix F.1): the ship-to customer number
`KUNNR` in `E1EDKA1` WE `PARTN` (SubmitInboundPlan maps it to the Amazon facility, 4.5), and the F01 and F02 header texts as
they are in SAP (it decodes POST or PUT from them). An IDoc with no ship-to customer in the WE `PARTN` (for example one that carries the facility code in `LIFNR`) is refused with
`no ship-to customer (E1EDKA1 WE PARTN)`. ReceiveInboundPlanIDoc itself needs no change.

### Flow 7 — TestInboundPlan

**Purpose:** a test-only front door so the pipeline can be driven by a Postman call without waiting
for the scheduler. Numbered last because it is test-only, not a production entry point.

**Handoffs:**
- *Invoked by:* an external caller (Postman) over **HTTPS** to its exposed endpoint.
- *Calls:* **CreateInboundPlanFromSTO**, over **ProcessDirect**, passing `{ ebeln, source:"TEST" }` (§4.1) —
  the same entry point the scheduler uses, so the downstream path is identical.

Per call (input = HTTP POST with a candidate STO number):
1. **HTTPS sender endpoint** — exposes a URL path (standard HTTPS sender adapter), secured per
   environment.
2. **Extract the order number** from the request body.
3. **ProcessDirect to CreateInboundPlanFromSTO** — forward the order number, exactly as InboundPlanScheduler's
   loop body does.

TestInboundPlan is a thin shim: it replaces InboundPlanScheduler's "timer + candidate scan" with "one order handed in over
HTTP", then joins the identical CreateInboundPlanFromSTO orchestration path.

A second test entry, **TestBuildInboundPlan**, exercises the build step alone: it takes `{ ebeln }` over HTTPS and calls
BuildInboundPlanIDoc over ProcessDirect (`{{pd_BuildInboundPlanIDoc}}`, default `/inbound/build`). It returns the builder
response (`qualifies`, `operation`, IDoc) with no lock and no Amazon call.

### Flow 8 — ReadInboundPlansFromQueue

**Purpose:** the queue reader and the retry boundary of the create side. It takes one queued IDoc at a time, calls SubmitInboundPlan, and
lets the queue deliver the message again, with backoff, when SubmitInboundPlan reports a retried error. It follows the pattern of the
Inbound Shipment Notification and Inventory Change Event readers.

**Handoffs:**
- *Invoked by:* the JMS queue `{{planJmsQueue}}`, filled by CreateInboundPlanFromSTO (Flow 3) and ReceiveInboundPlanIDoc (Flow 6).
- *Calls:* **SubmitInboundPlan** over **ProcessDirect**, passing the IDoc XML behind the `PLANMETA` comment with
  `idempotencyToken`, `ebeln`, `finalAttempt` and `retries` (§4.3).

Per message:
1. **JMS sender** reads `{{planJmsQueue}}` with Retry Interval `{{planJmsRetryInterval}}` minutes, Exponential Backoff
   `{{planJmsExponentialBackoff}}` and Max Retry Interval `{{planJmsMaxRetryInterval}}` minutes. A message is acknowledged only when the
   flow ends without an error, so a restart does not lose it.
2. **Set the Monitor reference.** The script step reads the `PLANMETA` comment of the queue message (token and STO number), removes it,
   and sets the header `SAP_ApplicationID` to the STO number, so the run is found by STO number (R-MONITOR).
3. **Set `finalAttempt`.** `true` when `SAPJMSRetries` (0 on the first delivery, set by the JMS sender in this flow) is at least
   `{{planJmsRetryCount}}`, otherwise `false`. The total number of attempts is `{{planJmsRetryCount}}` + 1. The script then writes a new
   `PLANMETA` comment with `idempotencyToken`, `finalAttempt`, `retries` and `ebeln` in front of the IDoc, because only the body
   reaches SubmitInboundPlan. A queue message without a comment gets a new token.
4. **Call SubmitInboundPlan.** If it ends with an error, the message is delivered again.
5. **Exception Subprocess.** The subprocess is linear (Error Start, Log Exception, Classify Final Failure, a call of the local process **Handle Final Failure**,
   End Message or Error End); the branching sits in the local process. When `finalAttempt` is false, the process ends with Error End so the
   queue delivers the message again. When `finalAttempt` is true, it sends a class T notification (Notify Alert) and the subprocess ends
   normally, so the message cannot loop. This is the case where the failure could not be written to SAP: the order stays IN_PROGRESS and
   the error is in Monitor (R-LOCK).

Flow 8 writes nothing to SAP and parks nothing. Writing FAILURE, the notification and the DLQ park happen in SubmitInboundPlan at the
final outcome (R-ERROR, R-ALERT, R-DLQ).

---

## 4. Data contracts between flows

### 4.1 InboundPlanScheduler / TestInboundPlan → CreateInboundPlanFromSTO (ProcessDirect input)

The scheduler and the test harness both hand the orchestrator the same minimal JSON — just the order
identity. Downstream flows re-read everything else from SAP.

```json
{
  "ebeln": "4500022811",
  "source": "SCHEDULER"
}
```

| Field | Required | Meaning |
|-------|----------|---------|
| `ebeln` | yes | STO number — the only business key carried forward |
| `source` | no | `SCHEDULER` (InboundPlanScheduler) or `TEST` (TestInboundPlan). Diagnostic only; does not change processing. Default `SCHEDULER`. |

Design note: the contract is deliberately just the order number. InboundPlanScheduler's EKKO read also knows the
last change date, but it is used only for *selection*; it is not carried into the payload. The builder
re-derives the authoritative item/date/address data from SAP fresh — including its own EKKO header read
(`EKORG`/`RESWK`/`AEDAT`) for the single PO, so BuildInboundPlanIDoc does not depend on the Scheduler's values.

### 4.2 CreateInboundPlanFromSTO → BuildInboundPlanIDoc (ProcessDirect, build request/response)

Request: the same `{ ebeln, source }` the orchestrator received. Response from the builder:

```json
{
  "ebeln": "4500022811",
  "qualifies": true,
  "idocXml": "<...Inbound Order IDoc XML...>"
}
```

| Field | Meaning |
|-------|---------|
| `qualifies` | `true` if the order is genuinely open and needs a plan; `false` → orchestrator skips the lock and the Amazon call |
| `idocXml` | the assembled Inbound Order IDoc (present only when `qualifies=true`) |

### 4.3 CreateInboundPlanFromSTO or ReceiveInboundPlanIDoc → plan queue → SubmitInboundPlan

The complete Inbound Order IDoc XML. On the STO-sourced path it is assembled by BuildInboundPlanIDoc
and passed through by CreateInboundPlanFromSTO; on the SAP-push path it is the IDoc SAP emits,
unwrapped by ReceiveInboundPlanIDoc. SubmitInboundPlan treats the IDoc as its contract, which is
exactly why both entry paths can use the same queue: same input shape.

Only the body crosses the plan queue and the ProcessDirect call. A header or a property set before either hop is not there on the other
side. The values that must cross travel in the body, as one XML comment in front of the IDoc (after the XML declaration, when there is one):
`<!--PLANMETA {json}-->`.

The message on the plan queue `{{planJmsQueue}}` (written by Flows 3 and 6):

| Part | Content |
|------|---------|
| Body | the `PLANMETA` comment, then the Inbound Order IDoc XML unchanged |
| `idempotencyToken` | a new UUID per submission, created when the IDoc is queued and sent unchanged as `x-amzn-idempotency-token` on every attempt |
| `ebeln` | the STO number (Flow 3: the order handled; Flow 6: `E1EDK02` `BELNR`) |

The ProcessDirect input of SubmitInboundPlan (written by Flow 8, which reads and replaces the comment):

| Part | Content |
|------|---------|
| Body | the `PLANMETA` comment, then the Inbound Order IDoc XML |
| `idempotencyToken` | the token from the queue message, or a new UUID when the queue message has no comment |
| `ebeln` | the STO number |
| `finalAttempt` | `true` on the last attempt, `false` before; set by Flow 8 |
| `retries` | the value of `SAPJMSRetries` in Flow 8: 0 on the first delivery, then the number of redeliveries |

The first step of SubmitInboundPlan (`01_ParseIdoc.groovy`, `readQueueMeta`) reads the comment, sets the headers `idempotencyToken`,
`x-amzn-idempotency-token`, `finalAttempt`, `SAPJMSRetries` and `PlanEbeln` for the rest of the flow, and removes the comment, so
`Plan_OriginalBody` and the DLQ message hold the IDoc exactly as SAP sent it. A call without the comment gets a new token and no
`finalAttempt`, which counts as the last attempt.

### 4.4 SubmitInboundPlan → Data Store → PollInboundPlan (Data Store entry)

The single shared-state contract. Written by SubmitInboundPlan on plan creation, read and deleted by PollInboundPlan.
On a POST the plan id reaches SAP (F02) just before the entry is written (R-SUBMIT-ID, §8).

```xml
<InboundPlanEntry>
  <ebeln>4500022811</ebeln>
  <inboundPlanId>INBOUND_PLAN_ID</inboundPlanId>
  <timestamp>2026-10-26T12:00:00Z</timestamp>
</InboundPlanEntry>
```

The entry is XML because PollInboundPlan reads all entries with one Data Store Select, which wraps them
as `<messages><message id="EBELN">…</message></messages>`. Every Data Store step (Write, Select,
Delete) uses Visibility = Global so both iFlows share the store.

| Field | Written by | Read by | Meaning |
|-------|-----------|---------|---------|
| `ebeln` | SubmitInboundPlan | PollInboundPlan | STO number — the Data Store **entry id** and the SAP writeback key |
| `inboundPlanId` | SubmitInboundPlan | PollInboundPlan | Amazon Plan ID (the `id` returned by the create call) — the poll/confirm target |
| `timestamp` | SubmitInboundPlan | PollInboundPlan | Creation time — drives the max-age guard (`{{maxPlanAgeHours}}`) |

Entry id = EBELN. TTL = 7 days (`{{dataStoreExpiryDays}}`), which satisfies the weekly-purge
requirement as a backstop. PollInboundPlan deletes the entry only after a terminal outcome AND a successful
SAP writeback — that is the retry anchor (an undeleted entry is retried next tick).

### 4.5 Three key mappings: destination, item units, POST or PUT

These three rules decide most of what reaches Amazon. Each is stated once here; the flow sections and
appendices refer back.

**Destination: ship-to customer to Amazon facility**

- The IDoc carries an SAP value, never an Amazon code. That value is the ship-to customer number `KUNNR`
  (for example `0000001187`), the customer number SAP keeps for the receiving plant (`T001W-KUNNR`). The
  Inbound Shipment feature reads the same number as the Ship-To Party on the delivery header, so both
  features speak about one customer number.
- BuildInboundPlanIDoc finds the receiving plant on the first open `EKPO` item, reads its `KUNNR` from
  `T001W` (A.5a) and writes it to `PARTN` of `E1EDKA1` with `PARVW` = `WE`. The SAP-push IDoc carries the
  same field. An order whose open items sit on more than one receiving plant does not qualify.
- SubmitInboundPlan pads `KUNNR` to 10 digits and looks it up in `{{facilityMap}}`
  (`0000001187=BNA6,0000001188=BNA7`). The result is `destinationLocation.amazonFacility.facilityId`. Map
  keys are padded the same way. The map is the equivalent of the custom Z-table an SAP system would keep for
  external codes: SAP owns its customer numbers, the integration owns the Amazon codes.
- A missing `PARTN` or a value that is not in the map stops the submit before any Amazon call, and the
  failure is reported on the order.
- The ship-from is a separate rule: the origin address is read for the supplying plant `EKKO-RESWK`
  (A.5, A.6), because Amazon needs the address the goods leave from.

**Item units: SAP unit to Amazon unit**

- Each item carries its SAP unit `MEINS` in `E1EDP01-MENEE`. SubmitInboundPlan maps it to the Amazon unit
  (`ST`, `EA`, `CA`, `PR`, `PC` become `EACH`). A unit that is not in the map also becomes `EACH` (C.2).
- A plan carries quantities only. Carton dimensions and weights belong to the Inbound Shipment feature
  (`MEABM`, `{{dimUnitMap}}`).

**POST or PUT: decoded in Flow 4 from the raw SAP values**

- The inputs are the F01 action marker (blank or `REPROCESS`) and the F02 plan id. They travel in the
  IDoc as the header texts (`E1EDKT1`/`E1EDKT2`), exactly as SAP holds them.
- BuildInboundPlanIDoc decides only whether the order qualifies: F01 blank or `REPROCESS`, and a blank
  F01 must not already have a plan id (that order is skipped).
- SubmitInboundPlan decodes: F01 blank (with F02 blank) is POST, `REPROCESS` with F02 is PUT.
- Ids as needed: a PUT needs F02, the plan to update. `REPROCESS` with F02 blank, a blank F01 with an F02
  present, or any other F01 value is an error and nothing is sent to Amazon.
- Every error is raised inside Flow 4, so Report Failure writes F01 = FAILURE and the reason in F16
  (E.7). Recovery: `REPROCESS` when F02 holds the plan id, a blank F01 when no plan exists.
- The same rule serves both ways into Flow 4, the STO-sourced path (Flow 2) and the SAP-push path (Flow 6).

### 4.6 Parked message (the DLQ)

A final failure of SubmitInboundPlan is parked on `{{planJmsDlq}}` when its class is in `{{planDlqClasses}}` (R-DLQ).

| Part | Content |
|------|---------|
| Body | the Inbound Order IDoc XML as received (`Plan_OriginalBody`) |
| Header `PlanErrorType` | `FUNCTIONAL` (class F) or `TECHNICAL` (class T, including R on the last attempt) |
| Header `PlanErrorText` | the reason, the same text as F16 |
| Header `PlanErrorCode` | the Amazon error code, or empty |
| Header `PlanHttpStatus` | the HTTP status, or empty |
| Header `PlanEbeln` | the STO number |
| Header `PlanRetries` | `SAPJMSRetries` when the message was parked |
| Header `PlanFailedAt` | timestamp (UTC) |
| Header `PlanMonitorId` | the message id of the failing run in Monitor |

The step Log Rejection attaches the same facts to the run as `PlanRejected`, so the type and the reason are visible without opening the queue.
`PlanRejected` is the reliable record of the facts. Whether the queue keeps the headers on the parked message is not verified: headers do
not survive the hop through a JMS queue in this flow chain (§4.3), so a reader of the DLQ must not depend on them.

---

## 5. Order lifecycle — the F01 action-marker state machine

F01 (SAP header text, configurable `{{textIdAction}}`) is the backbone that coordinates all flows.
It is BOTH the POST-vs-PUT driver AND the pickup lock that prevents two jobs working the same order.
It holds one of six values:

| F01 value | Meaning | Set by | InboundPlanScheduler picks it? |
|-----------|---------|--------|------------------|
| blank | New, never processed → POST | order creation | YES (POST) |
| REPROCESS | Fixed after a FAILURE, re-submit → PUT | human / data correction | YES (PUT) |
| IN_PROGRESS | Order is being worked; plan being created, then PollInboundPlan polling | CreateInboundPlanFromSTO (STO path) — or SAP when it fires the IDoc (SAP-push path) | NO (locked) |
| COMPLETE | Plan confirmed successfully — terminal | PollInboundPlan success | NO |
| FAILURE | Constraint violation or timeout — terminal, needs human. Plan id kept (F02); recover via REPROCESS→PUT | PollInboundPlan constraint / timeout | NO |
| CLOSED | Amazon terminated the plan — terminal, needs human. Plan id is dead (F02 cleared); recover via blank→new POST, NOT a PUT | PollInboundPlan on plan status=CLOSED | NO |

```
                         CreateInboundPlanFromSTO sets the lock          PollInboundPlan (success)
blank ──InboundPlanScheduler picks (POST)──────────────▶ IN_PROGRESS ─────────────────────────────▶ COMPLETE
REPROCESS ──InboundPlanScheduler picks (PUT)───────────▶ IN_PROGRESS                        ├──────▶ FAILURE  (constraint / timeout — F02 kept)
                                                           │                                └──────▶ CLOSED   (Amazon closed plan — F02 cleared)
   (while IN_PROGRESS: SubmitInboundPlan creates the plan at Amazon and records it in the Data Store;
    PollInboundPlan then polls and confirms — F01 stays IN_PROGRESS until a terminal outcome)

FAILURE ──human fixes data, sets REPROCESS──▶ REPROCESS   (re-enters the cycle above as a PUT, against the kept plan id)
CLOSED  ──human sets blank──▶ blank                       (re-enters as a fresh POST — the old plan is dead)
```

Note: F01 moves to IN_PROGRESS exactly once per run — the "lock" write IS that transition. Creating
the plan at Amazon and polling all happen while F01 stays IN_PROGRESS; it changes again only at the
terminal writeback (COMPLETE, FAILURE, or CLOSED), which is also where F02 is written again (set to the
plan id on COMPLETE/FAILURE, cleared on CLOSED). F02 is first written by SubmitInboundPlan right after a POST
create. A final submit error moves F01 to FAILURE from IN_PROGRESS (Appendix E.7). While ReadInboundPlansFromQueue retries a class R error, F01
stays IN_PROGRESS and nothing is written, so FAILURE is written once, at the final outcome.

Ownership across flows:

| Transition | Owner | When |
|------------|-------|------|
| (create) → blank | SAP order creation | STO created |
| blank / REPROCESS → IN_PROGRESS | **CreateInboundPlanFromSTO** | STO path: after BuildInboundPlanIDoc confirms the order qualifies, before the Amazon call |
| blank / REPROCESS → IN_PROGRESS | **SAP** | SAP-push path: SAP sets the lock when it fires the IDoc (ReceiveInboundPlanIDoc makes no SAP write) |
| IN_PROGRESS → COMPLETE | **PollInboundPlan** | success writeback (also writes F02 = plan id + AmazonRefId + line ids) |
| IN_PROGRESS → FAILURE | **PollInboundPlan** | constraint or timeout (keeps F02 = plan id for a REPROCESS→PUT re-run) |
| IN_PROGRESS → CLOSED | **PollInboundPlan** | plan status CLOSED (clears F02 — the plan id is dead) |
| IN_PROGRESS → FAILURE | **SubmitInboundPlan** | a final submit error (class F or T, or the last attempt of class R): F16 = `\|\|Submit failed: <message>`; F02 unchanged (Appendix E.7) |
| FAILURE → blank | human | F02 blank, no plan was created: the order runs as a fresh POST |
| (F02 written) | **SubmitInboundPlan** | POST: right after Amazon accepts the create; F01 stays IN_PROGRESS |
| FAILURE → REPROCESS | human | after correcting the data (re-runs as a PUT against the kept plan id) |
| CLOSED → blank | human | after deciding to resubmit (re-runs as a fresh POST — no valid plan id to PUT) |

InboundPlanScheduler only **reads** F01 (to pick and to derive POST vs PUT). BuildInboundPlanIDoc only **reads** it. CreateInboundPlanFromSTO sets
the IN_PROGRESS lock; SubmitInboundPlan writes F02 (plan id) after a POST create and F01 = FAILURE on a final
submit error; PollInboundPlan drives F01 to the terminal state and writes F02 (plan id) again at that point. Because IN_PROGRESS is excluded from InboundPlanScheduler's scan for the whole window from CreateInboundPlanFromSTO
pickup through PollInboundPlan resolution, no two flows ever work the same order concurrently. Naming caution:
F01=IN_PROGRESS (the SAP-side order lock) is DISTINCT from Amazon's `operation.status=IN_PROGRESS`
(the API async state).

---

## 6. Configuration — externalized, nothing hardcoded

Every environment-specific or business-level value is an externalized iFlow parameter (the
`{{Name}}` convention, loaded into properties by a "Set Initial Parameters" Content Modifier at the
start of each flow). The per-flow parameter tables are in the appendices; the shared set is below.

The **Used by** column uses the flow numbers as a compact key:
1 = InboundPlanScheduler, 2 = BuildInboundPlanIDoc, 3 = CreateInboundPlanFromSTO, 4 = SubmitInboundPlan,
5 = PollInboundPlan, 6 = ReceiveInboundPlanIDoc, 7 = TestInboundPlan, 8 = ReadInboundPlansFromQueue, 9 = GetAndConfirmInboundPlan.
PollInboundPlan (5) uses only `{{dataStoreName}}`, `{{pollIntervalMinutes}}`, `{{PollScheduler}}` and `{{pd_GetAndConfirmInboundPlan}}`; every other
parameter listed for 5 is set in GetAndConfirmInboundPlan (9).

| Parameter | Example / default | Used by | Purpose |
|-----------|-------------------|---------|---------|
| `{{eccRfcDestination}}` | ECC_RFC_ED3 | 1, 2, 3, 4, 5 | SAP RFC destination (reuse the existing accelerator destination) |
| `{{pollIntervalMinutes}}` | 1 | 5 | declared, not read by a step: the poll cadence is the schedule on the Timer start event (every minute) |
| `{{pollWindowMinutes}}` | 15 | 1 | declared, not read by a step: the scan looks back to yesterday (`aedatFrom` = `${date:now-1d:yyyyMMdd}`, set in Set Initial Parameters) |
| `{{idocBasicType}}` | ORDERS05 | 2 | SAP IDoc basic type for the Inbound Order IDoc. Default `ORDERS05` (standard ECC). Override to `FSHORD03` on SAP Fashion Management / AFS systems |
| `{{marketplaceId}}` | ATVPDKIKX0DER | 4 | Amazon marketplace id for the destination (default = US). Business config |
| `{{facilityMap}}` | 0000001187=BNA6,0000001188=BNA7 | 4 | ship-to customer number (`KUNNR`, 10 digits) → Amazon facility; must name the same facility as the shipments of the plan (4.5) |
| `{{defaultRegion}}` | HE | 2 | fallback state/region code when ADRC REGION is blank |
| `{{amazonDocType}}` | UB | 1 | STO document type the scan selects |
| `{{spapiInboundPlansUrl}}` | https://sandbox.sellingpartnerapi-na.amazon.com/inbound/2026-07-30/inbound-plans | 4, 5 | SP-API inbound-plans full URL (base+path+version); production is `https://sellingpartnerapi-na.amazon.com/inbound/2026-07-30/inbound-plans` |
| `{{Selling Partner API Security Material}}` | Amazon_SP_REST_Credentials_UIB | 4, 5 | Secure Store entry holding the LWA client credentials |
| `{{Selling Partner API Security Parameter}}` | Amazon_SP_REST_Refresh_Token_UIB | 4, 5 | Secure Store entry holding the refresh token |
| `{{Grant Type}}` | refresh_token | 4, 5 | LWA grant type |
| `{{API Auth Header Key}}` | x-amz-access-token | 4, 5 | header that carries the access token |
| `{{SP_API_Token_Address}}` | https://api.amazon.com/auth/o2/token | 4, 5 | LWA token endpoint |
| `{{SP_API_Token_Method}}` | POST | 4, 5 | declared, not read by a step |
| `{{inboundConfigurationId}}` | (config id) | 4, 5 | `x-amzn-inbound-configuration-id` header; same value in Flows 4 and 5 |
| `{{dataStoreName}}` | INBOUND_PLANS | 4, 5 | shared Data Store |
| `{{dataStoreExpiryDays}}` | 7 | 4 | entry TTL |
| `{{defaultPhoneNumber}}` | 5101234567 | 4 | origin phone when SAP TELF1 is empty (tech debt, Appendix G) |
| `{{maxPlanAgeHours}}` | 6 | 5 | stuck-plan abort guard |
| `{{textIdAction}}` | F01 | 2, 3, 4, 5 | action-marker text id |
| `{{textIdPlanId}}` | F02 | 2, 4, 5 | plan-id text id (read by BuildInboundPlanIDoc for POST/PUT; written by PollInboundPlan at the terminal writeback) |
| `{{textIdLineItem}}` | F02 | 5 | line-item-id item text id |
| `{{fieldAmazonRef}}` | REF_1 | 5 | Amazon Reference ID header field (IHREZ) |
| `{{textIdStatusMsg}}` | F16 | 4, 5 | human-readable status/reason text id |
| `{{logSuccessEvents}}` | false | 5 | verbose success/poll logging toggle |
| `{{httpRetryOnConnectionFailure}}` | true | 4 | HTTP receiver retry switch (token, create, update) |
| `{{httpRetryIterations}}` | 3 | 4 | number of tries |
| `{{httpRetryIntervalSeconds}}` | 15 | 4 | seconds between tries |
| `{{pd_CreateInboundPlanFromSTO}}` | /inbound/create | 1, 3, 7 | ProcessDirect address of CreateInboundPlanFromSTO (called by Flows 1 and 7; Flow 3 is its sender) |
| `{{pd_BuildInboundPlanIDoc}}` | /inbound/build | 2, 3 | ProcessDirect address of BuildInboundPlanIDoc (called by Flow 3 and by TestBuildInboundPlan) |
| `{{pd_SubmitInboundPlan}}` | /inbound/submit | 4, 8 | ProcessDirect address of SubmitInboundPlan (called by Flow 8) |
| `{{pd_GetAndConfirmInboundPlan}}` | /inbound/getandconfirm | 5, 9 | ProcessDirect address of GetAndConfirmInboundPlan (called by PollInboundPlan, once per Data Store entry) |
| `{{idocSenderPath}}` | /inbound/idoc | 6 | IDoc sender endpoint path of ReceiveInboundPlanIDoc |
| `{{testHttpPath}}` | /inbound/test | 7 | HTTPS endpoint path of the test flows |
| `{{PollScheduler}}` | (blank) | 5 | declared, not read by a step: the schedule is set on the Timer start event |
| `{{httpRetryResponseCodes}}` | 429,503 | 4 | adapter field `HTTP Error Response Codes` (300 to 599, comma separated), required when retry is on; only codes after which Amazon has not created the plan |
| `{{planJmsQueue}}` | PLAN_JMS01 | 3, 6, 8 | JMS queue that carries the IDoc to ReadInboundPlansFromQueue |
| `{{planJmsDlq}}` | PLAN_DLQ01 | 4 | JMS queue for parked final failures (R-DLQ) |
| `{{planJmsRetryCount}}` | 3 | 8 | redeliveries after the first attempt; total attempts = count + 1 |
| `{{planJmsRetryInterval}}` | 2 | 8 | minutes before the first redelivery |
| `{{planJmsExponentialBackoff}}` | 1 | 8 | 1 doubles the wait on each redelivery |
| `{{planJmsMaxRetryInterval}}` | 60 | 8 | cap on the wait, in minutes |
| `{{classByHttpStatus}}` | `400:F,401:T,403:T,404:F,409:F,413:F,422:F,429:R,500:R,503:R` | 4, 5 | HTTP status to class F, T or R (R-ERROR) |
| `{{classByErrorCode}}` | `ResourceLocked:R,ResourceExists:F` | 4, 5 | Amazon error code to class; checked before the status, so it separates the two 409 codes |
| `{{planDlqClasses}}` | F,T,R | 4 | classes parked in the DLQ; R means retry-exhausted; empty parks nothing (R-DLQ) |
| `{{alertsEnabled}}` | true | 4, 5, 8 | master switch for emails |
| `{{alertInfoEnabled}}` | false | 5 | information notices (WARNING violations on a confirmed plan) |
| `{{smtpAddress}}` | smtp.example.com:587 | 4, 5, 8 | host and port of the Mail receiver (SMTP, STARTTLS) |
| `{{alertCredentialName}}` | EmailAlert | 4, 5, 8 | Security Material alias (user and password) of the Mail receiver |
| `{{alertMailFrom}}` | (per tenant) | 4, 5, 8 | sender address |
| `{{alertMailToFunctional}}` | (business group) | 4, 5 | recipients of class F notifications and information notices |
| `{{alertMailToTechnical}}` | (support group) | 4, 5, 8 | recipients of class T notifications |
| `{{alertSubjectPrefix}}` | [UIB Plan] | 4, 5, 8 | prefix of every subject |
| `{{alertDedupStore}}` | ALERT_DEDUP | 5 | Data Store of "already notified" notes; entries expire after 30 days |

CPI parameters belong to one flow, so the classification, DLQ and alert parameters are set in each flow that uses them (Flows 4, 5 and 8);
the defaults are the same in all of them.

Business-level values (IDoc basic type, doc-type filter, poll window, max age) carry a sensible **default** so the
accelerator runs out of the box and a client overrides per environment. Technical bindings (RFC destination, Secure Store
credentials, config id) are set per tenant.

Not parameters in the build: the unit-of-measure map (ST, EA, CA, PR, PC to EACH, fallback EACH) is in `01_ParseIdoc.groovy`
(Flow 4), and the STO scan has no plant filter. The destination facility is not a fixed value: it comes from `{{facilityMap}}`
(table above), keyed by the ship-to customer number in the IDoc partner WE. The facility country (`E1EDKA1` WE `LAND1`) is `US`, a default in
`07_BuildIdocXml.groovy` and not a parameter. The Timer schedules are
set on the Timer start events: PollInboundPlan runs every minute; Flow 1 uses a cron schedule (minutes 38 and 53 of every hour in the
exported flow), to be set per environment. No Custom Error Handling flow is used: errors follow R-ERROR (§8).

---

## 7. End-to-end sequence (happy path, POST)

```
1. InboundPlanScheduler timer fires → reads EKKO → finds STO 4500022811 (F01 blank)
      → ProcessDirect {ebeln} → CreateInboundPlanFromSTO
2. CreateInboundPlanFromSTO → calls BuildInboundPlanIDoc
        BuildInboundPlanIDoc → RFC EKPO/EKET/texts/T001W (supplying plant)/ADRC/T001W (receiving plant KUNNR) → order is open → builds IDoc
                         → returns {qualifies:true, idocXml}
3. CreateInboundPlanFromSTO → qualifies=true → BAPI_PO_CHANGE: F01=IN_PROGRESS  (order now locked from the scheduler)
        → adds the PLANMETA comment (new idempotencyToken, ebeln), sends idocXml to the plan queue PLAN_JMS01
4. ReadInboundPlansFromQueue → ProcessDirect idocXml → SubmitInboundPlan
   SubmitInboundPlan → POST createAndConfirmInboundPlan (x-amzn-idempotency-token) → gets planId
        → BAPI_PO_CHANGE: F02=planId (POST only), then writes Data Store entry <InboundPlanEntry> (ebeln, inboundPlanId, timestamp)
5. PollInboundPlan timer fires → Data Store Select → sees the entry → GET getInboundPlan
        → operation.status=IN_PROGRESS → NOT_READY → leave entry
6. PollInboundPlan next tick → GET → operation.status=COMPLETE, status=DRAFT, no CRITICAL → NEEDS_CONFIRM
        → POST confirmInboundPlan → leave entry
7. PollInboundPlan next tick → GET → operation.status=COMPLETE, status=CONFIRMED → SUCCESS
        → BAPI_PO_CHANGE: F01=COMPLETE, REF_1=amazonReferenceId, F02=planId, item F02=lineItemId,
          F16=COMPLETE|CONFIRMED|, release delivery block → BAPI_PO_CHANGE (Transaction Commit) → RETURN clean
        → delete Data Store entry.  Order done.
```

PUT path is identical except step 1 picks an F01=REPROCESS order, BuildInboundPlanIDoc passes F01 and F02 on in the IDoc,
SubmitInboundPlan decodes a PUT, CreateInboundPlanFromSTO re-stamps F01=IN_PROGRESS over REPROCESS, and SubmitInboundPlan calls
`updateInboundPlan {id}` against the plan id in F02. Constraint and terminal paths diverge at
step 6/7 into the FAILURE writeback (see PollInboundPlan detail). If BuildInboundPlanIDoc returns `qualifies:false`, CreateInboundPlanFromSTO
ends at step 2 with no lock and no Amazon call. A final submit error at step 4 (class F or T, or the last attempt of class R) writes
F01=FAILURE and F16=`||Submit failed: <message>` on the order, sends a notification and parks the IDoc; a class R error returns the
message to the queue and is delivered again with backoff.

---

## 8. Design decisions and open points

- **R-SPLIT — build, orchestrate, and Amazon-call are three separate flows.** BuildInboundPlanIDoc
  (BuildInboundPlanIDoc) is a read-only builder with no side effects, so it is independently testable and reusable
  by any future producer of the IDoc. CreateInboundPlanFromSTO is the orchestrator that owns the
  lock. SubmitInboundPlan is the Amazon-write boundary, isolated so both entry paths —
  CreateInboundPlanFromSTO (STO-sourced) and ReceiveInboundPlanIDoc (SAP-push, Flow 6) — send the
  same IDoc to it through the plan queue (ReadInboundPlansFromQueue) without touching build or orchestration logic.
  - **SAP-push lifecycle (resolved):** ReceiveInboundPlanIDoc is a pure transport shim — receive,
    unwrap, forward — and makes no SAP writes. On this path SAP owns the F01 lifecycle: it sets the
    IN_PROGRESS lock when it fires the IDoc event (so the order is already out of the scheduler's
    scan before BTP sees it), and it populates the F01 and F02 header texts that SubmitInboundPlan decodes for POST vs PUT.
    Duplicate-push safety comes primarily from the F01 IN_PROGRESS lock SAP sets when it fires the
    IDoc; the create carries the `idempotencyToken` set when the IDoc is queued. See Flow 6's detail section.
- **R-LOCK — the IN_PROGRESS lock is set in CreateInboundPlanFromSTO, driven by BuildInboundPlanIDoc's qualifies
  result.** The builder (BuildInboundPlanIDoc) stays side-effect-free and reports whether the order is genuinely
  open; the orchestrator (CreateInboundPlanFromSTO) sets F01=IN_PROGRESS only when `qualifies=true`, at the earliest
  point we know for sure the order will be processed, and before the Amazon round-trip in SubmitInboundPlan.
  This closes the race window (a concurrent InboundPlanScheduler tick cannot re-pick the order while it is being
  worked) while keeping the lock decision and the SAP write in one place.
  - **Orphan case:** if CreateInboundPlanFromSTO fails after F01=IN_PROGRESS is set but before the IDoc is queued, or a final failure
    of SubmitInboundPlan cannot be written to SAP (SAP is not reachable), the order is left locked with no plan in flight. A queued IDoc
    survives a restart, so a restart alone does not cause this. PollInboundPlan never sees it (no entry) and InboundPlanScheduler skips it (IN_PROGRESS). A human recovers
    it from Monitor (found by the STO number): F02 blank means no plan was created, so F01 is set to blank and the order runs
    as a fresh POST; F02 filled means the plan exists, so F01 is set to REPROCESS and the order runs as a PUT. There is no
    automatic sweep.
- **R-ERROR, every failure gets a class, the class decides the response, and the STO number finds it in Monitor.**
  Inbound Shipment uses the same framework.
  1. Every Exception Subprocess starts with `logException.groovy`, so the full error is in Monitor first. An Exception Subprocess is
     linear (one Error Start, one end: End Message or Error End); every branch sits in a local process that it calls. In
     SubmitInboundPlan this is **Handle Failure**, in ReadInboundPlansFromQueue **Handle Final Failure**.
  2. `classifyAlert.groovy` gives the error one of three classes. **F** (functional): the data or the request is wrong and a person
     fixes it in SAP. **T** (technical, not retried): support fixes it. **R** (technical, retried): a transient condition that a retry
     may clear. The order of the rules: errors raised by the flow's own validation (IDoc parse, facility and unit mapping, the F01/F02
     state check) are F; then the Amazon error code (`{{classByErrorCode}}`, which separates the two 409 codes); then the HTTP status
     (`{{classByHttpStatus}}`); then the default R. An error that matches nothing is R, and its notification says it is unclassified.
     Constraint violations skip this step: CRITICAL is F, WARNING is an information notice. The defaults follow the UIB guide's API
     Errors table (Appendix H.1). R on the last attempt counts as T for the email and F01 = FAILURE, and stays R for the DLQ.
  3. SubmitInboundPlan makes a quick retry through the adapter (`{{httpRetry...}}` parameters, §6): 3 tries, 15 seconds apart, on
     connection failures and on the codes in `{{httpRetryResponseCodes}}` (429 and 503, the codes after which Amazon has not created
     the plan). A request that still fails reaches the Exception Subprocess.
  4. Class R ends SubmitInboundPlan with Error End and writes nothing to SAP. The message returns to the plan queue and
     ReadInboundPlansFromQueue delivers it again after the JMS backoff (`{{planJmsRetryInterval}}` minutes, doubling, up to
     `{{planJmsMaxRetryInterval}}`). On the last attempt (`SAPJMSRetries` at least `{{planJmsRetryCount}}`) Flow 8 sets
     `finalAttempt = true` and the classifier turns R into T, so the failure is reported.
  5. Class F and class T run the local process Report Failure: F01 = FAILURE and F16 = `||Submit failed: <message>` with one
     BAPI_PO_CHANGE and Transaction Commit, followed by CheckBapiReturn (Appendix E.7), F02 untouched. Then Notify Alert (R-ALERT) and
     Park In DLQ (R-DLQ). The flow ends normally, so the message leaves the queue. FAILURE is written once per submission.
  6. The create and the update carry `x-amzn-idempotency-token`, set from the token created when the IDoc is
     queued and carried in the `PLANMETA` comment (§4.3). Every attempt of the same submission sends the same token, so Amazon answers a repeated call with the result of the first
     one instead of creating a second plan. A new submission (a REPROCESS) gets a new token.
  7. If Report Failure cannot write to SAP, the Exception Subprocess ends with Error End and the message is retried like class R. If
     that happens on the last attempt, Flow 8 logs the error, sends a class T notification and ends normally so the message cannot
     loop; the order stays IN_PROGRESS and the error is in Monitor (R-LOCK).
  8. GetAndConfirmInboundPlan makes one attempt per call; its retry is the next PollInboundPlan timer tick. An error on one plan ends only that
     plan's run with an End Message and the entry stays. Its notifications follow R-ALERT; the limit of a plan that never reads is G.3.
  9. Recovery follows F02. A final submit error before the create leaves F02 blank: the human sets F01 to blank and the order runs as
     a fresh POST. REPROCESS with a blank F02 means update without a plan id: BuildInboundPlanIDoc passes it on as a PUT,
     SubmitInboundPlan refuses it at the IDoc parse before any Amazon call (class F), and Report Failure writes F01 = FAILURE and F16
     (S6). When F02 holds the plan id the human sets REPROCESS and the order runs as a PUT.
  10. CreateInboundPlanFromSTO has no failure write. An error there is in Monitor under the STO number and the order is recovered as
     in R-LOCK. A call that never reaches the plan queue (the flow is not deployed) is an operations fault, visible in Monitor.
- **R-ALERT, one notification per outcome, to two groups.** The local process Notify Alert builds the mail with `buildAlertMail.groovy`
  and sends it through a Mail receiver (SMTP with STARTTLS at `{{smtpAddress}}`; user and password from the Security Material alias
  `{{alertCredentialName}}`, default `EmailAlert`). The script sets the headers `CamelMailTo`, `CamelMailFrom` and `CamelEmailSubject`.
  - Class F goes to `{{alertMailToFunctional}}`. Subject: `{{alertSubjectPrefix}} ACTION: STO <ebeln> - <reason>`. The body gives the
    STO, the plan id, the reason (for a constraint, every critical violation), what to do (correct the order in SAP and set REPROCESS)
    and the Monitor message id.
  - Class T goes to `{{alertMailToTechnical}}`. Subject: `{{alertSubjectPrefix}} TECHNICAL: STO <ebeln> - <error>`. The body gives the
    STO, the plan id, the error (Amazon code and HTTP status when present), the number of attempts and the Monitor message id.
  - An information notice (WARNING violations on a confirmed plan) goes to the functional group with the subject prefix `INFO:`. It is
    sent only when `{{alertInfoEnabled}}` is true.
  - No payload goes into an email. `{{alertsEnabled}} = false` turns every email off.
  - SubmitInboundPlan notifies once per submission, when the failure is final (F, T, or the last attempt of R). PollInboundPlan notifies
    once per case: after the mail, a note in the Data Store `{{alertDedupStore}}` is written for 30 days with the entry id
    `<ebeln>_<planId>_<code>_<entry timestamp>` (the terminal outcome, the Amazon error code, `HTTP<status>` or `ERROR`; the timestamp of the
    INBOUND_PLANS entry, which is new for every submission, so a REPROCESS on the same plan id that ends the same way is notified again; every
    character other than letters, digits, `_`, `-` and `.` is written as `_`), and the flow skips the email when the note exists. A Poll read error of class R is
    silent until the entry is older than `{{maxPlanAgeHours}}`, then it is reported as T.
  - Notify Alert has its own Exception Subprocess (log, then end normally), so a mail problem never stops the SAP writeback or the DLQ
    park.
- **R-DLQ, every final failure of SubmitInboundPlan can be parked, and one parameter says which.** The local process Park In DLQ
  (Prepare DLQ Message, Log Rejection, Send to DLQ) sends the IDoc kept in `Plan_OriginalBody` to `{{planJmsDlq}}` with the headers
  in 4.6. The decision is one property: the classifier sets `parkInDlq` to true when the class of the error is in `{{planDlqClasses}}`, and a
  router in the failure branch tests only that property. The class tested is the one the error was given by the rules: an R that has used
  its last attempt is still R here, although the email and F01 = FAILURE treat it as T. `F,T,R` (the default) parks every final failure,
  `T,R` parks technical failures and retry-exhausted failures, `R` parks retry-exhausted failures only, `F` parks functional failures
  only, and an empty value parks nothing. A different rule, for example by error code, changes how the classifier sets `parkInDlq`
  and nothing else.
  - Park In DLQ has its own Exception Subprocess (log, then end normally), so a full queue never repeats the SAP write.
  - PollInboundPlan writes nothing to the DLQ. Its outcomes are written to SAP and notified, and the evaluated plan is attached to its run.
  - A parked message is a record for support. The way back is REPROCESS in SAP, which builds a new IDoc from live SAP data. A later handler
    can read the headers to route a message; it does not resend the old IDoc with its old token.
- **R-FACILITY, SubmitInboundPlan maps the ship-to customer number to the Amazon facility.** The IDoc carries the
  customer number of the receiving plant (`KUNNR`, from `T001W`) in `E1EDKA1` WE `PARTN`. SubmitInboundPlan pads it to 10
  digits and looks it up in `{{facilityMap}}` (`0000001187=BNA6`), the way a custom Z-table maps SAP customers to
  external codes. A missing or unmapped value fails the submit before any Amazon call and Report Failure writes
  F01 = FAILURE. The same number and the same facility are used for the shipments of the plan (4.5).
- **R-OPERATION, SubmitInboundPlan decodes POST or PUT.** SAP sends the raw F01 and F02 texts; Flow 4 decides the
  operation (4.5). BuildInboundPlanIDoc only decides whether the order qualifies, so one rule serves the
  STO-sourced path and the SAP-push path. The IDoc `ACTION` segment carries a fixed `000` and is not read.
- **R-MONITOR, the STO number is the Application Message ID** in Flows 3, 4, 8 and 9. A script sets the header
  `SAP_ApplicationID` (`00_SetMonitorReference.groovy` in Flow 3, the first lines of `01_ParseIdoc.groovy` in Flow 4,
  before any check that can fail, `08_QueueReader.groovy` in Flow 8, and `01_ParseEntry.groovy` in GetAndConfirmInboundPlan). Monitor shows it as the
  Application Message ID and filters on it. GetAndConfirmInboundPlan runs once per plan, so every poll of a plan is found by its STO number. The
  PollInboundPlan timer run carries no STO number. An Application Message ID holds one value and the Monitor filter matches the whole value;
  a custom header property is shown on the run but cannot be searched. A run that handled several plans could therefore not be found by any
  one of them, which is why each plan has its own run. Each plan's attachments carry its STO in the title (R-LOG).
- **R-SUBMIT-ID, SubmitInboundPlan writes the plan id to F02 right after a POST create.** The id is then in SAP
  before the Data Store entry exists. A final error after the create names the plan id in F16. When the F02
  write succeeded, REPROCESS re-runs the order as a PUT against the same plan. When the F02 write itself failed,
  the operator enters the id in F02 before setting REPROCESS; without it a re-drive is a second POST.
- **R-F16, F16 is `OpStatus|DocStatus|Reason` on every write.** See Flow 5 and Appendix E. A submit error
  writes `||Submit failed: <message>`.
- **R-REPROCESS-TIMING, set REPROCESS only after a final result.** A plan that Flow 5 still tracks has a Data
  Store entry. REPROCESS at that point makes Flow 4 take the PUT path, and its Data Store write fails on the
  existing entry (`override=false`). REPROCESS is meant for orders in FAILURE with F02 filled, or orphaned IN_PROGRESS with F02 filled (R-LOCK);
  a CLOSED order, or an order with a blank F02, is set to blank (R-CLOSED).
- **R-WRITEBACK, all SAP writes of Flows 3, 4 and 5 go through one builder file.** `04_WritebackBuilder.groovy`
  (`02_WritebackBuilder.groovy` in Flow 3, identical content) has one function per write: `buildLock`,
  `buildPlanId`, `buildFailure`, `buildSuccess`, `buildTerminal` (Appendix E.5). Each step sets its Script Function.
- **R-LOG, one logging pattern.** Every payload kept for support is attached to the message log by a Content Modifier that sets
  the property `title`, followed by the Script step `logMessage.groovy` from the script collection: `PlanIDoc` (Flow 2),
  `NotQualified` (Flow 3), `IncomingIDoc`, `CreatePlanPayload` / `UpdatePlanPayload`, `CreatePlanResponse` /
  `UpdatePlanResponse` (from `planAction`, set by Assemble Payload: Create for POST, Update for PUT), `SAPWritePlanId` and
  `SAPWriteFailure` (Flow 4), `GetInboundPlanResponse_<STO>`, `ConfirmPlanResponse_<STO>` (the confirmInboundPlan response on the
  NEEDS_CONFIRM branch), `SAPWrite_<STO>` and, in the per-plan Exception Subprocess,
  `Exception_<STO>` (GetAndConfirmInboundPlan). GetAndConfirmInboundPlan names its attachments by STO. `enableLogging` (a constant in Set Initial
  Parameters) set to `false` switches the attachments off. All flows reference the script collection
  `Reusable_Groovy_Scripts_for_Amazon_accelerators_Inbound` (`logException.groovy`, `logMessage.groovy`) and declare it in their
  MANIFEST (`Require-Capability`). Step names say what the step does (for example "Read EKPO", "Call SubmitInboundPlan",
  "POST createAndConfirmInboundPlan").
- **R-IDOC — the IDoc basic type is configurable, not fashion-specific.** The canonical message is
  the "Inbound Order IDoc"; its SAP basic type is `{{idocBasicType}}`, default `ORDERS05` (standard
  ECC), overridable to `FSHORD03` on SAP Fashion Management / AFS systems. The segment structure the
  flow uses (E1EDK01, E1EDK14, E1EDK03, E1EDKA1, E1EDP01/19/20, E1EDKT1/KT2, E1EDS01) is common to
  both, so the builder (BuildInboundPlanIDoc) is portable across ECC flavors.
- **R3 — max-age guard (timeout).** A plan not yet confirmed is polled every tick and is NOT a
  failure — NOT_READY / NEEDS_CONFIRM ticks just poll again and write nothing to SAP. Only when an
  entry's age exceeds `{{maxPlanAgeHours}}` (default 6) and it is still not terminal does
  PollInboundPlan treat it as TIMEOUT: write F01=FAILURE ("aborted: not confirmed within Nh"), leave
  the delivery block set, and delete the entry. This bounds a genuinely stuck plan without ever
  failing a merely slow one. The 7-day Data Store TTL is a final backstop behind the age guard.
- **R-CLOSED — CLOSED is a distinct terminal state, not FAILURE.** When Amazon's plan `status`
  reaches CLOSED, the plan is dead ("no further operations can be performed on the inbound plan"), so
  its id cannot be PUT against. PollInboundPlan writes F01=CLOSED (not FAILURE) and clears F02, so a
  human does not mistakenly recover it via REPROCESS→PUT (which would target a dead plan id). CLOSED
  recovers via F01=blank → a fresh POST. FAILURE (constraint/timeout) keeps F02 and recovers via
  REPROCESS→PUT. Both are terminal, both keep the delivery block set, both need a human; they differ
  only in the valid recovery path, which is why they are separate F01 values.
- **R5 — multi-item STOs (resolved).** Multi-line STOs produce multiple line items and multiple
  item-level writebacks keyed by PO_ITEM. The per-line SAP key travels through Amazon: the create
  sends `lineItems[].externalReferenceId = EBELP` (POSEX), Amazon echoes it on every getInboundPlan,
  and PollInboundPlan maps each returned line (externalReferenceId → PO_ITEM, id → Amazon line id) to
  the right SAP item at writeback. This is why the Data Store entry needs no EBELP and the writeback
  needs no EKPO re-read. See Appendices C.1/C.4 (send), D.1 (read), E.1/E.5 (write).
- **R-DEST — multi-destination plans are out of scope** for the single-header REF_1 mapping. One SAP
  order targets one destination; revisit before using the feature for multi-destination plans.
- **Success rule (PollInboundPlan), verified against real payloads:** a BAPI_PO_CHANGE writeback is successful
  when the RETURN table has no TYPE E/A (empty RETURN is success; do not require S). The RFC receiver's
  **Transaction Commit** option (`transactioncommit=1`) commits the LUW in the same call. Text-ID-not-configured warnings are a one-time SPRO
  setup concern, not a runtime failure. Full RETURN-table iteration and rollback logic: see Appendix D.3
  (CheckBapiReturn).

---

## 9. Build detail — how the appendices are used

The build detail lives in this same document, in the appendices below. The main body (sections 1-8)
is the architecture and does not inline Groovy, payloads, or field lists. Each place that needs a concrete artifact
cross-references an appendix. The appendices carry the contracts: the RFC requests and sample responses, the IDoc, the field
mappings, the rules each script applies, and the failure matrix. The Groovy itself is in the script files under `inbound/iFlows/plan/`;
an appendix names the script and states its rules instead of repeating its code, so the two cannot drift apart. At build time:
read the main-body section, follow its `(see Appendix X)` pointer, and build the step from the contract and rules there.

**Contents.** Appendices A-C cover the SAP data collection, the Inbound Order IDoc, and the IDoc-to-Amazon JSON mapping;
Appendix D covers the polling evaluator, the RETURN-status rule, and the failure matrix; Appendix E covers the SAP writeback
payloads; Appendix F is a light reference for the SAP-push ABAP config and the full segment field catalog; Appendix H covers the error classes,
the notifications and the DLQ message.

**Where the build lives.** The appendices are the design reference. The built artifacts are in `inbound/iFlows/plan/`: one folder per
flow (iFlow, scripts, parameters, MANIFEST), which is zipped for upload as the package README describes. The local script tests are in
`inbound/test`. The few listings that remain in the appendices (A.2, D.3, E.5) match their script files; where a listing ever
differs from a script file, the script file is the build.

---

## Appendix A — RFC read catalog (SAP data collection)

*Performed by BuildInboundPlanIDoc (§3, Flow 2); A.1 is performed by InboundPlanScheduler (§3, Flow 1).*

For each read: RFC input XML, a sample response, the parsed field list, and the Groovy parser.

### A.1 EKKO — open UB STOs by change date

Select open UB STOs whose last change date (`AEDAT`, date-only) is yesterday or today. `aedatFrom` is `${date:now-1d:yyyyMMdd}`, set in Set Initial Parameters.

```xml
<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>EKKO</QUERY_TABLE>
  <DELIMITER>|</DELIMITER>
  <FIELDS>
    <item><FIELDNAME>EBELN</FIELDNAME></item>
    <item><FIELDNAME>BSART</FIELDNAME></item>
    <item><FIELDNAME>AEDAT</FIELDNAME></item>
    <item><FIELDNAME>EKORG</FIELDNAME></item>
    <item><FIELDNAME>RESWK</FIELDNAME></item>
    <item><FIELDNAME>LOEKZ</FIELDNAME></item>
  </FIELDS>
  <OPTIONS>
    <item><TEXT>BSART EQ 'UB'</TEXT></item>
    <item><TEXT>AND AEDAT GE '20261021'</TEXT></item>
    <item><TEXT>AND LOEKZ EQ ' '</TEXT></item>
  </OPTIONS>
</rfc:RFC_READ_TABLE>
```

Sample response (pipe-delimited WA rows):
```
4500022810|UB  |20261021|1000|1300|
4500022811|UB  |20261021|1000|1300|
```

Parsed fields: `EBELN, BSART, AEDAT, EKORG, RESWK, LOEKZ`. This is the candidate list only; A.2
(EKPO) confirms genuinely open items.

Parsing (`02_ParseEkkoCandidates.groovy`): split each row on `|` with limit `-1` and keep rows with at least five
fields (`EBELN, BSART, AEDAT, EKORG, RESWK`). The result is `stoList`, `ebelnList`, `orderCount` and `loopIndex` (0) for the
loop in Flow 1; the body becomes a one-line summary. The scan applies no F01 filter: whether an order is open and what its
F01/F02 state means is decided in Flow 2.

### A.2 EKPO — confirm genuinely open items

Filter to items that are truly open (not delivery-complete, not deletion-flagged).

```xml
<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>EKPO</QUERY_TABLE>
  <DELIMITER>|</DELIMITER>
  <FIELDS>
    <item><FIELDNAME>EBELN</FIELDNAME></item>
    <item><FIELDNAME>EBELP</FIELDNAME></item>
    <item><FIELDNAME>MATNR</FIELDNAME></item>
    <item><FIELDNAME>WERKS</FIELDNAME></item>
    <item><FIELDNAME>MENGE</FIELDNAME></item>
    <item><FIELDNAME>MEINS</FIELDNAME></item>
    <item><FIELDNAME>ELIKZ</FIELDNAME></item>
    <item><FIELDNAME>LOEKZ</FIELDNAME></item>
    <item><FIELDNAME>PSTYP</FIELDNAME></item>
  </FIELDS>
  <OPTIONS>
    <item><TEXT>( EBELN EQ '4500022810'</TEXT></item>
    <item><TEXT>OR EBELN EQ '4500022811' )</TEXT></item>
    <item><TEXT>AND ELIKZ EQ ' '</TEXT></item>
    <item><TEXT>AND LOEKZ EQ ' '</TEXT></item>
  </OPTIONS>
</rfc:RFC_READ_TABLE>
```

Sample response:
```
4500022811|00010|TG60              |1200|       1.000 |ST | | |7
```

Parsed fields: `EBELN, EBELP, MATNR, WERKS, MENGE, MEINS, ELIKZ, PSTYP`. The UoM map
(ST/EA/CA/PR/PC→EACH, fallback EACH) is applied here; see Appendix C.2.

```groovy
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper
def Message processData(Message message) {
    def xml = new XmlSlurper().parseText(message.getBody(String))
    def itemList = []
    def uomMap = ['ST':'EACH','EA':'EACH','CA':'EACH','PR':'EACH','PC':'EACH']   // {{uomMap}} default (sandbox-observed); fallback EACH
    xml.DATA.item.each { item ->
        def fields = item.WA.text().trim().split('\\|')
        if (fields.size() >= 6) {
            def meins = fields[5].trim()
            itemList << [
                ebeln : fields[0].trim(), ebelp : fields[1].trim(),
                matnr : fields[2].trim(), werks : fields[3].trim(),
                menge : fields[4].trim().toDouble(), meins : meins,
                amazonUnit: uomMap[meins] ?: 'EACH',
                amazonSku : fields[2].trim(),   // Amazon SKU = SAP material number (MATNR); emitted as E1EDP19 QUALF=002 and 003
                pstyp : fields[8]?.trim() ?: ''
            ]
        }
    }
    message.setProperty('itemList',      itemList)
    message.setProperty('openItemCount', itemList.size())
    if (itemList) {
        def f = itemList[0]
        message.setProperty('ebeln', f.ebeln); message.setProperty('ebelp', f.ebelp)
        message.setProperty('matnr', f.matnr); message.setProperty('werks', f.werks)
        message.setProperty('menge', f.menge.toString()); message.setProperty('meins', f.meins)
        message.setProperty('amazonUnit', f.amazonUnit)
    }
    return message
}
```

### A.3 EKET — schedule lines / delivery date

```xml
<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>EKET</QUERY_TABLE>
  <DELIMITER>|</DELIMITER>
  <FIELDS>
    <item><FIELDNAME>EBELN</FIELDNAME></item>
    <item><FIELDNAME>EBELP</FIELDNAME></item>
    <item><FIELDNAME>ETENR</FIELDNAME></item>
    <item><FIELDNAME>EINDT</FIELDNAME></item>
    <item><FIELDNAME>MENGE</FIELDNAME></item>
    <item><FIELDNAME>WEMNG</FIELDNAME></item>
  </FIELDS>
  <OPTIONS>
    <item><TEXT>EBELN EQ '4500022811'</TEXT></item>
    <item><TEXT>AND EBELP EQ '00010'</TEXT></item>
  </OPTIONS>
</rfc:RFC_READ_TABLE>
```

Sample response: `4500022811|00010|0001|20261029|       1.000 |       0.000`. The delivery date
`EINDT` drives the delivery-window calculation (Appendix C.3); `WEMNG=0.000` confirms nothing
received (fully open). Parser sets `eindt`, `startTime`, `endTime` (window logic in C.3).

### A.4 RFC_READ_TEXT — F01 + F02 header texts

Read the F01 (action marker) and F02 (plan id) PO header texts to derive POST vs PUT. Text object
`EKKO`, `TDNAME` = the STO number, `TDID` = F01 / F02 (configurable).

```xml
<rfc:RFC_READ_TEXT xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <TEXT_LINES>
    <item>
      <TDOBJECT>EKKO</TDOBJECT>
      <TDNAME>4500022811</TDNAME>
      <TDID>F01</TDID>
      <TDSPRAS>E</TDSPRAS>
    </item>
  </TEXT_LINES>
</rfc:RFC_READ_TEXT>
```

(Second call identical with `<TDID>F02</TDID>`.) The POST/PUT/skip derivation from the F01/F02 pair
follows the section-5 state machine; see Appendix B.4.

### A.5 T001W — supplying plant name + address number

The plant is the supplying plant `EKKO-RESWK` (1300 in the sample), because Amazon needs the ship-from address.

```xml
<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>T001W</QUERY_TABLE>
  <DELIMITER>|</DELIMITER>
  <FIELDS>
    <item><FIELDNAME>WERKS</FIELDNAME></item>
    <item><FIELDNAME>NAME1</FIELDNAME></item>
    <item><FIELDNAME>ADRNR</FIELDNAME></item>
  </FIELDS>
  <OPTIONS><item><TEXT>WERKS EQ '1300'</TEXT></item></OPTIONS>
</rfc:RFC_READ_TABLE>
```

Sample response: `1300|Frankfurt                     |0000014254`. Sets `plantName` and `adrnr`
(the address number used by A.6).

### A.5a T001W — receiving plant customer number (ship-to)

A second `T001W` read for the receiving plant, the `WERKS` of the first open `EKPO` item (1200 in the sample).
`KUNNR` is the customer number SAP keeps for that plant; it is the ship-to of the plan.

```xml
<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>T001W</QUERY_TABLE>
  <DELIMITER>|</DELIMITER>
  <FIELDS>
    <item><FIELDNAME>WERKS</FIELDNAME></item>
    <item><FIELDNAME>KUNNR</FIELDNAME></item>
  </FIELDS>
  <OPTIONS><item><TEXT>WERKS EQ '1200'</TEXT></item></OPTIONS>
</rfc:RFC_READ_TABLE>
```

Sample response: `1200|0000001187`. Sets `kunnr`, padded to 10 digits, which the IDoc builder writes to `E1EDKA1` WE `PARTN`.
Fields come back in the order requested.

### A.6 ADRC — full origin address

```xml
<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>ADRC</QUERY_TABLE>
  <DELIMITER>|</DELIMITER>
  <FIELDS>
    <item><FIELDNAME>ADDRNUMBER</FIELDNAME></item>
    <item><FIELDNAME>NAME1</FIELDNAME></item>
    <item><FIELDNAME>STREET</FIELDNAME></item>
    <item><FIELDNAME>HOUSE_NUM1</FIELDNAME></item>
    <item><FIELDNAME>CITY1</FIELDNAME></item>
    <item><FIELDNAME>POST_CODE1</FIELDNAME></item>
    <item><FIELDNAME>REGION</FIELDNAME></item>
    <item><FIELDNAME>COUNTRY</FIELDNAME></item>
  </FIELDS>
  <OPTIONS><item><TEXT>ADDRNUMBER EQ '0000014254'</TEXT></item></OPTIONS>
</rfc:RFC_READ_TABLE>
```

The parser (`06_ParseAdrcAddress.groovy`) splits the row on `|` with limit `-1` and reads by position in the requested field order (0 ADDRNUMBER, 1 NAME1, 2 STREET, 3 HOUSE_NUM1, 4 CITY1, 5 POST_CODE1, 6 REGION, 7 COUNTRY). It applies fallbacks
(T001W-NAME1 when ADRC NAME1/CITY1 are blank; region defaults when blank).

Street is `STREET` plus `HOUSE_NUM1` when a house number exists. The properties set are `addr_name`, `addr_street`,
`addr_city`, `addr_zip`, `addr_region` and `addr_country`; `addr_phone` is always blank (ADR6 is not called), so Submit uses
`TELF1` from the IDoc or `{{defaultPhoneNumber}}` (Appendix G.1).

### A.7 Gotchas

- `PSTYP = 7` for UB STO items in this system — read it, do NOT filter on it.
- The EKET schedule-line counter is `ETENR`, not `ETENS` (`ETENS` → FIELD_NOT_VALID).
- `TELF1` does NOT exist on T001W — do not request it there.
- ADRC `NAME1` / `CITY1` can come back blank — fall back to the T001W plant name.
- `BAPI_ADDRESSORG_GETDETAIL` fails with AM 164 in this system — bypass it, use the ADRC read.
- `REGION` can be blank — default it via `{{defaultRegion}}`.

---

## Appendix B — Inbound Order IDoc canonical


### B.1 Control record (EDI_DC40)

| Field | Value | Source | Notes |
|---|---|---|---|
| TABNAM | EDI_DC40 | fixed | |
| DOCNUM | SANDBOX_<EBELN> | generated | sandbox prefix |
| IDOCTYP | `{{idocBasicType}}` | config | default ORDERS05; FSHORD03 on Fashion/AFS |
| MESTYP | ORDRSP | fixed | order acknowledgement |
| MESCOD | CNC | fixed | |
| MESFCT | INB | fixed | |
| DIRECT | 1 | fixed | outbound |
| STATUS | 03 | fixed | passed to port |
| SNDPRT | KU | fixed | customer partner type |
| RCVPOR | ESB_PORT | config | BTP ESB port |
| CREDAT | <AEDAT> | EKKO-AEDAT | last change date |
| CRETIM | <system time> | system | |
| RCVLAD | B2B<EKORG>100 | EKORG+DC+DIV | |

### B.2 Segment hierarchy

```
EDIDC  (Control Record — EDI_DC40)
  ├── E1EDK01   Header: ACTION (fixed 000, not read), BSART, CURCY
  ├── E1EDK14   Header: Org data (QUALF 008 sales org, QUALF 012 doc type)
  ├── E1EDK03   Header: Dates (PO date IDDAT=022, confirmed IDDAT=034)
  ├── E1EDKA1   Header: Partner LF (supplying plant address)
  ├── E1EDKA1   Header: Partner WE (ship-to: PARTN = customer number KUNNR, LAND1)
  ├── E1EDK02   Header: Reference (STO number QUALF=001)
  ├── E1EDKT1/E1EDKT2  Header text F01 → action marker as in SAP (blank or REPROCESS; Flow 4 decodes)
  ├── E1EDKT1/E1EDKT2  Header text F02 → inbound plan id as in SAP (blank on the first run)
  ├── E1EDP01   Item: POSEX, PSTYP, ACTION, MENGE, MENEE, CURCY
  ├── E1EDP19   Item: Material id QUALF=002 (SAP MATNR)
  ├── E1EDP19   Item: Material id QUALF=003 (Amazon SKU)
  ├── E1EDP03   Item: Date IDDAT=010 (confirmed delivery)
  ├── E1EDP20   Item: Schedule line (WMENG, EDATU)
  ├── E1EDPT1/E1EDPT2  Item text F01 → line item id (permanent)
  └── E1EDS01   Summary (item count + total qty)
```

### B.3 Full IDoc XML (real values, STO 4500022811)

```xml
<?xml version="1.0" encoding="UTF-8"?>
<FSHORD03>
  <IDOC BEGIN="1">
    <EDI_DC40 SEGMENT="1">
      <TABNAM>EDI_DC40</TABNAM>
      <DOCNUM>SANDBOX_4500022811</DOCNUM>
      <IDOCTYP>FSHORD03</IDOCTYP>
      <MESTYP>ORDRSP</MESTYP>
      <MESCOD>CNC</MESCOD>
      <MESFCT>INB</MESFCT>
      <DIRECT>1</DIRECT>
      <STATUS>03</STATUS>
      <SNDPRT>KU</SNDPRT>
      <RCVPOR>ESB_PORT</RCVPOR>
      <CREDAT>20261021</CREDAT>
      <CRETIM>120000</CRETIM>
      <RCVLAD>B2B1000100</RCVLAD>
    </EDI_DC40>
    <E1EDK01 SEGMENT="1"><ACTION>000</ACTION><BSART>UB</BSART><CURCY>EUR</CURCY></E1EDK01>
    <E1EDK14 SEGMENT="1"><QUALF>008</QUALF><ORGID>1000</ORGID></E1EDK14>
    <E1EDK14 SEGMENT="2"><QUALF>012</QUALF><ORGID>UB</ORGID></E1EDK14>
    <E1EDK03 SEGMENT="1"><IDDAT>022</IDDAT><DATUM>20261021</DATUM></E1EDK03>
    <E1EDK03 SEGMENT="2"><IDDAT>034</IDDAT><DATUM>20261029</DATUM></E1EDK03>
    <E1EDKA1 SEGMENT="1">
      <PARVW>LF</PARVW><PARTN>1300</PARTN><NAME1>Frankfurt</NAME1>
      <STRAS>Theodor-Stern-Kai 2</STRAS><ORT01>Frankfurt</ORT01><REGIO>HE</REGIO>
      <PSTLZ>60596</PSTLZ><LAND1>DE</LAND1><TELF1></TELF1>
    </E1EDKA1>
    <E1EDKA1 SEGMENT="2"><PARVW>WE</PARVW><PARTN>0000001187</PARTN><LAND1>US</LAND1></E1EDKA1>
    <E1EDK02 SEGMENT="1"><QUALF>001</QUALF><BELNR>4500022811</BELNR><DATUM>20261021</DATUM></E1EDK02>
    <E1EDKT1 SEGMENT="1"><TDID>F01</TDID><TSSPRAS>E</TSSPRAS></E1EDKT1>
    <E1EDKT2 SEGMENT="1"><TDLINE></TDLINE></E1EDKT2>
    <E1EDKT1 SEGMENT="2"><TDID>F02</TDID><TSSPRAS>E</TSSPRAS></E1EDKT1>
    <E1EDKT2 SEGMENT="2"><TDLINE></TDLINE></E1EDKT2>
    <E1EDP01 SEGMENT="1"><POSEX>00010</POSEX><PSTYP>7</PSTYP><ACTION>000</ACTION>
      <MENGE>1.000</MENGE><MENEE>ST</MENEE><CURCY>EUR</CURCY></E1EDP01>
    <E1EDP19 SEGMENT="1"><QUALF>002</QUALF><IDTNR>TG60</IDTNR></E1EDP19>
    <E1EDP19 SEGMENT="2"><QUALF>003</QUALF><IDTNR>TG60</IDTNR></E1EDP19>
    <E1EDP03 SEGMENT="1"><IDDAT>010</IDDAT><DATUM>20261029</DATUM></E1EDP03>
    <E1EDP20 SEGMENT="1"><WMENG>1.000</WMENG><EDATU>20261029</EDATU></E1EDP20>
    <E1EDPT1 SEGMENT="1"><TDID>F01</TDID><TSSPRAS>E</TSSPRAS></E1EDPT1>
    <E1EDPT2 SEGMENT="1"><TDLINE></TDLINE></E1EDPT2>
    <E1EDS01 SEGMENT="1"><SUMID>001</SUMID><SUMME>1</SUMME></E1EDS01>
    <E1EDS01 SEGMENT="2"><SUMID>002</SUMID><SUMME>1.000</SUMME><SUNIT>ST</SUNIT></E1EDS01>
  </IDOC>
</FSHORD03>
```

### B.4 Action and ids (decoded in Flow 4)

The IDoc `ACTION` (E1EDK01 and E1EDP01) is a fixed `000` and is not read. The operation is decoded by
SubmitInboundPlan from the F01 and F02 header texts that the IDoc carries as they are in SAP (4.5), per the
section-5 state machine:

| F01 | F02 | SubmitInboundPlan decodes | Result |
|---|---|---|---|
| blank | blank | POST | create and confirm |
| `REPROCESS` | plan id | PUT | update that plan |
| `REPROCESS` | blank | error | `REPROCESS needs the plan id in F02` (R-ERROR, S6) |
| blank | plan id | SKIP | a plan already exists; BuildInboundPlanIDoc does not send this case |
| any other | any | error | `Invalid F01/F02 state` |

### B.5 IDoc builder

`07_BuildIdocXml.groovy` writes the IDoc of B.3 from the properties set by the earlier steps and stores it in the property
`idocXml`; `08_BuildResponse.groovy` returns `{ebeln, qualifies, idocXml}`. Rules:

- The basic type is `{{idocBasicType}}`; `RCVLAD` is `B2B<EKORG>100`.
- `ACTION` in `E1EDK01` and every `E1EDP01` is a fixed `000` and is not read.
- `E1EDKA1` LF carries `RESWK` and the origin address; `E1EDKA1` WE carries `KUNNR` in `PARTN` and `US` in `LAND1`.
- `E1EDKT1`/`E1EDKT2` carry the F01 and F02 texts as read from SAP.
- One item-segment block per `itemList` entry, keyed by `POSEX` = `EBELP`: `E1EDP01`, `E1EDP19` (QUALF 002 material, 003 Amazon SKU),
  `E1EDP03` (010), `E1EDP20`, `E1EDPT1`/`E1EDPT2`. The header segments are emitted once (§8 R5).
- `E1EDS01` 001 is the item count and 002 the total quantity with the first item's unit.

---

## Appendix C — IDoc → Amazon Inbound Plan JSON mapping


### C.1 Field-mapping table

| IDoc segment/field | Amazon field | Sample value |
|---|---|---|
| E1EDK02-BELNR (QUALF=001) | externalReferenceId | 4500022811 |
| E1EDP01-POSEX (= EBELP) | lineItems[].externalReferenceId | 00010 |
| E1EDP19-IDTNR (QUALF=003) | lineItems[].productIdentifier.amazonSku | TG60 |
| E1EDP01-MENGE | lineItems[].amount.value | 1.0 |
| E1EDP01-MENEE → UoM map | lineItems[].amount.unit | EACH |
| E1EDKA1-NAME1 (LF) | origin.address.name | Frankfurt |
| E1EDKA1-STRAS (LF) | origin.address.addressLine1 | Theodor-Stern-Kai 2 |
| E1EDKA1-ORT01 (LF) | origin.address.city | Frankfurt |
| E1EDKA1-PSTLZ (LF) | origin.address.postalCode | 60596 |
| E1EDKA1-REGIO (LF) | origin.address.stateOrProvinceCode | HE |
| E1EDKA1-LAND1 (LF) | origin.address.countryCode | DE |
| E1EDKA1-TELF1 (LF), else `{{defaultPhoneNumber}}` | origin.address.phoneNumber | 5101234567 |
| E1EDKA1-PARTN (WE, customer `KUNNR`) → `{{facilityMap}}` | destinationLocation.amazonFacility.facilityId | 0000001187 → BNA6 |
| E1EDKA1-LAND1 (WE) | destinationLocation.amazonFacility.countryCode | US |
| `{{marketplaceId}}` (config, default ATVPDKIKX0DER) | destinationLocation.amazonFacility.marketplaceId | ATVPDKIKX0DER |
| E1EDP20-EDATU → Sunday before | deliveryWindowInterval.startTime | 2026-10-25T00:00:00Z |
| E1EDP20-EDATU → Saturday after that Sunday | deliveryWindowInterval.endTime | 2026-10-31T00:00:00Z |
| E1EDKT2 F02 (PUT only) | inboundPlanId | from F02 text |

### C.2 UoM map

Default (sandbox-observed): `ST`→EACH, `EA`→EACH, `CA`→EACH, `PR`→EACH, `PC`→EACH, with `EACH` as
the fallback for any unmapped unit. The map is a default in `01_ParseIdoc.groovy` (Flow 4), not an iFlow parameter (§6), so a
client extends it (e.g. PAIR, CARTON) by editing that script. The Inbound Shipment feature has it as `{{uomMap}}`.

### C.3 Delivery-window logic

`EDATU` (confirmed delivery date) maps to an ISO interval: `startTime` = the Sunday on or before
EDATU, `endTime` = the Saturday six days later. Amazon requires the window to be exactly 7 days,
Sunday to Saturday, both at T00:00:00Z (`INBOUND_INTERVAL_SIZE_RESTRICTION` otherwise).

Implemented as `sundayBefore` and `saturdayAfter` in `01_ParseIdoc.groovy`: both dates start from the Sunday on or before
`EDATU`, and both are formatted `yyyy-MM-ddT00:00:00Z`.

### C.4a Parse the IDoc (runs first, in SubmitInboundPlan)

SubmitInboundPlan receives the Inbound Order IDoc as its input (§4.3) — exchange properties do NOT
cross the ProcessDirect boundary, so this step rebuilds them from the IDoc before the payload is
assembled (`01_ParseIdoc.groovy`). In this order it:

1. Sets the header `SAP_ApplicationID` to the STO number (`E1EDK02` QUALF 001 `BELNR`), before any check that can fail.
2. Reads the F01 and F02 texts and sets `operation` and `f02Text` (B.4): both blank is POST, `REPROCESS` with F02 is PUT, blank F01
   with F02 is SKIP, and every other combination throws `Invalid F01/F02 state` (`REPROCESS needs the plan id in F02` when F02 is blank).
3. Reads the origin from `E1EDKA1` LF into `lf_name`, `lf_street`, `lf_city`, `lf_zip`, `lf_region`, `lf_country`, `lf_phone`.
4. Reads the destination: `E1EDKA1` WE `PARTN`, padded to 10 digits, is the key into `{{facilityMap}}` and gives `facilityId`. A missing
   `PARTN` or a key with no map entry throws (4.5). `facilityCountry` is the WE `LAND1`; `marketplaceId` is `{{marketplaceId}}`.
5. Sets `startTime` and `endTime` from the first `E1EDP20` `EDATU` (C.3).
6. Builds `itemList`, one entry per `E1EDP01`: `ebelp` = `POSEX`, `amazonSku` = the matching `E1EDP19` QUALF 003 `IDTNR`, `menge`, and
   `amazonUnit` from the UoM map (C.2).

### C.4 Payload assembly

Same payload structure for POST and PUT; PUT adds `inboundPlanId`. `02_AssemblePayload.groovy` builds the JSON of C.1:

- SKIP returns `{"status":"SKIPPED"}`.
- `lineItems` has one entry per `itemList` entry, with `externalReferenceId` = `EBELP`. Amazon echoes it on getInboundPlan, so the
  writeback maps each Amazon line id to its SAP item without storing `EBELP` in the Data Store or re-reading `EKPO`.
- `origin.address.phoneNumber` is `TELF1` when present, else `{{defaultPhoneNumber}}` (Amazon requires it).
- A PUT adds `inboundPlanId` from F02.
- The script also sets `planAction` (`Create` or `Update`, for the log titles), `spApiRequestBody` (restored after the LWA token
  call, which overwrites the body) and `planId` (F02 on a PUT, blank on a POST), which C.5 appends to the Address.

Duplicate-submission safety: the primary guard is the F01 IN_PROGRESS lock (section 5) — an order
being worked is excluded from the scheduler scan, so the same order is not submitted twice
concurrently. The UIB create also accepts an `x-amzn-idempotency-token` header; a value may be sent if
desired, but no specific token scheme is required by this design.

### C.5 Endpoints

| Operation | Method | URL (full — base + path) | When |
|---|---|---|---|
| Create + confirm | POST | `{{spapiInboundPlansUrl}}/confirm` | first time — F01 blank, F02 blank |
| Update | PUT | `{{spapiInboundPlansUrl}}/{planId}` | reprocess — F01=REPROCESS, F02=plan id |
| Confirm after PUT | POST | `{{spapiInboundPlansUrl}}/{planId}/confirm` | always after a PUT; no payload (fired by PollInboundPlan) |

The CPI HTTP receiver adapter takes this full URL in its single **Address** field (there is no
separate Path field); the **Method** (POST/PUT/GET) is a separate adapter field. The full URL lives
in the single config param `{{spapiInboundPlansUrl}}` and is visible directly in the Request-Reply
Address; the flow scripts only expose a `planId` property that the Address appends (and `/confirm`
for the confirm call).

The create returns `202 { "id": ... }` only — the plan id. There is no operationId in the create
response; PollInboundPlan derives operation state live from getInboundPlan.

### C.6 Final assembled payload (real values, STO 4500022811)

```json
{
  "externalReferenceId": "4500022811",
  "intent": { "businesses": ["FULFILLMENT"] },
  "lineItems": [
    { "externalReferenceId": "00010", "productIdentifier": { "amazonSku": "TG60" }, "amount": { "value": 1.0, "unit": "EACH" } }
  ],
  "origin": { "address": {
    "name": "Frankfurt", "phoneNumber": "5101234567", "addressLine1": "Theodor-Stern-Kai 2",
    "city": "Frankfurt", "countryCode": "DE", "postalCode": "60596", "stateOrProvinceCode": "HE"
  } },
  "destinationLocation": { "amazonFacility": {
    "countryCode": "US", "marketplaceId": "ATVPDKIKX0DER", "facilityId": "BNA6"
  } },
  "deliveryWindowInterval": { "startTime": "2026-10-25T00:00:00Z", "endTime": "2026-11-01T00:00:00Z" }
}
```

---

## Appendix D — PollInboundPlan logic (evaluate, confirm, classify)

These steps run in GetAndConfirmInboundPlan, once per plan.


### D.1 getInboundPlan evaluator

Evaluate `operation.status` FIRST (data is only authoritative once COMPLETE), then plan `status` +
CRITICAL. Sets `planOutcome` ∈ {SUCCESS, CONSTRAINT, CLOSED, NEEDS_CONFIRM, NOT_READY, OP_FAILED, TIMEOUT}.
Also lifts the identifiers (`amazonReferenceId` one-per-destination → header REF_1; `lineItems[].id`
→ item text) and builds the F16 summary (≤132 chars).

`02_EvaluatePlan.groovy` applies these rules:

- `operation.status` `IN_PROGRESS` gives NOT_READY and `FAILED` gives OP_FAILED. `COMPLETE` gives CONSTRAINT when any violation is CRITICAL,
  else SUCCESS (plan status `CONFIRMED`), CLOSED (`CLOSED`), NEEDS_CONFIRM (`DRAFT`) or NOT_READY (anything else).
- NOT_READY, OP_FAILED and NEEDS_CONFIRM become TIMEOUT when `planAgeHours` exceeds `{{maxPlanAgeHours}}`.
- `lineItemMapJson` is `[{poItem, amazonLineItemId}]`, from each line's `externalReferenceId` and `id`. `amazonReferenceId` is the first
  line's value (one per destination, written to REF_1). `criticalViolations` lists `code: message` joined with ` | `.
- The F16 summary is at most 132 characters: `CONSTRAINT <code>: <message>` (or `N CONSTRAINTS; 1st <code>: <message>`), `ABORTED CLOSED:
  Amazon closed the inbound plan before confirmation`, or `ABORTED TIMEOUT: plan not confirmed within <maxAge>h`.
- `wbOpStatus`, `wbDocStatus` and `wbReason` feed the F16 status line `OpStatus|DocStatus|Reason` (E.5).
- WARNING violations never enter the decision.

getInboundPlan fields read: `id`, `externalReferenceId`, `status` (DRAFT/CONFIRMED/CLOSED),
`operation.status` (IN_PROGRESS/COMPLETE/FAILED), `lineItems[].amazonReferenceId`, `lineItems[].id`,
`constraintViolations[]` (severity CRITICAL blocks; WARNING never enters the decision).

### D.2 Outcome classification

Non-terminal (no SAP write, entry kept, re-polled next tick):

| Outcome | Trigger | Action |
|---|---|---|
| NOT_READY | operation.status=IN_PROGRESS | leave entry; next tick re-polls |
| NEEDS_CONFIRM | operation.status=COMPLETE, status=DRAFT, no CRITICAL | fire confirmInboundPlan; leave entry; next tick polls toward CONFIRMED |
| OP_FAILED | operation.status=FAILED | leave entry; next tick reads the plan again; max-age bounds it (no confirm is re-sent) |

Terminal (write to SAP, then delete entry):

| Outcome | Trigger | SAP writeback |
|---|---|---|
| SUCCESS | operation.status=COMPLETE, status=CONFIRMED, no CRITICAL | Appendix E.1 |
| CONSTRAINT | operation.status=COMPLETE, any CRITICAL | Appendix E.2 |
| CLOSED | status=CLOSED | Appendix E.3 |
| TIMEOUT | entry age > `{{maxPlanAgeHours}}` and still not terminal | Appendix E.4 |

A timeout is NOT an ordinary-tick failure — polling keeps retrying until the entry's age exceeds the
max-age bound.

### D.3 CheckBapiReturn rule

BAPI_PO_CHANGE does NOT raise an RFC fault for a business error — success is judged from the RETURN
table plus the commit. The echoed document buffer is never proof of anything.

1. Parse the RETURN table. SUCCESS = no row with TYPE `E` (error) or `A` (abort). An empty RETURN is
   success; a RETURN carrying only `S`/`I`/`W` rows is success. Do NOT require a TYPE=S row (a
   successful change can return empty RETURN; verified: one real response returned empty `<RETURN/>`,
   another returned `S 06/022 "No data changed"` plus a `W` — both successful).
2. FAILURE = any row with TYPE `E` or `A`. Log, alert, and do NOT delete the Data Store entry.
3. Commit and verify. BAPI_PO_CHANGE only stages the change in the LUW; it must be committed to
   persist. **Implementation note (matches the accelerator):** in the built CPI flow the commit is
   NOT a separate `BAPI_TRANSACTION_COMMIT` Request-Reply — instead the `BAPI_PO_CHANGE` RFC receiver
   adapter has its **Transaction Commit** option enabled (`transactioncommit=1`), so the adapter
   commits the LUW on success within the same synchronous RFC call. You then check the `BAPI_PO_CHANGE`
   RETURN for E/A; a clean RETURN means the change was committed. (Conceptually this is still
   PO_CHANGE-then-COMMIT; the adapter just performs the commit for you.)
4. Only when the PO_CHANGE RETURN is clean (and thus the adapter committed) is the writeback
   successful and the entry deleted.

A text ID not defined on the client's PO text schema returns a benign `W MMPUR_BASE/004` warning and
the text is dropped — the call still succeeds. That is a one-time SPRO setup concern (the configurable
text IDs must exist on EKKO/EKPO before go-live), not a runtime failure: the rule stays "no E/A".

```groovy
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper
def Message processData(Message message) {
    def xml = new XmlSlurper().parseText(message.getBody(String))
    def bad = []
    xml.RETURN.item.each { r ->
        def type = r.TYPE.text().trim()
        if (type == 'E' || type == 'A')
            bad << "${type} ${r.ID.text()}/${r.NUMBER.text()} ${r.MESSAGE.text()}"
    }
    if (!bad.isEmpty())
        throw new Exception("BAPI_PO_CHANGE failed: " + bad.join(' | '))  // → Exception Subprocess, entry kept
    return message   // clean → adapter commits (Transaction Commit), then re-check, then delete entry
}
```

### D.4 Failure matrix

| # | Failure point | Detection | Action this tick | Entry | Retried |
|---|---|---|---|---|---|
| F1 | confirm 429/5xx/timeout | HTTP status | log, end the plan's run | keep | next tick re-polls then re-confirms |
| F2 | confirm 422 (invalid state, e.g. already CONFIRMED) | HTTP status | log, do not treat as success | keep | next tick re-polls → SUCCESS if confirmed |
| F3 | getInboundPlan 429/5xx/timeout | HTTP status | log, end the plan's run | keep | next tick |
| F4 | getInboundPlan 404 | HTTP status | log, alert; past max-age → terminal writeback then delete | keep until max-age | bounded |
| F5 | 401 token expired | HTTP status | refresh OAuth2 credential, end the plan's run | keep | next tick |
| F6 | body unparseable | Groovy exception | log, end the plan's run | keep | next tick |
| F7 | success-path BAPI fails | RFC fault / RETURN E | log + alert, do NOT delete | keep | next tick re-polls CONFIRMED, re-writes |
| F8 | constraint-path BAPI fails | RFC fault / RETURN E | log + alert, do NOT delete | keep | next tick re-evaluates, re-writes |
| F9 | plan stuck in DRAFT | max-age guard | terminal writeback (TIMEOUT), alert, delete | write then delete | bounded |
| F10 | delete fails after writeback | Data Store fault | log; next tick re-writes (idempotent) then re-deletes | keep (transient) | harmless |
| F11 | operation.status=FAILED | getInboundPlan | keep the entry, the next tick reads the plan again; no confirm is re-sent | keep (max-age backstop) | each tick; FAILURE at the age bound |
| F12 | operation.status=IN_PROGRESS | getInboundPlan | do not evaluate status/violations; end the plan's run | keep | next tick |

Submit failures (SubmitInboundPlan, no Data Store entry yet; the flow ends as Failed and Report Failure writes F01 = FAILURE and F16):

| # | Failure point | F16 | Plan at Amazon | Recovery |
|---|---|---|---|---|
| S1 | IDoc parse, unit or map problem, any error before the Amazon call | `\|\|Submit failed: <message>` | no | correct the data, set F01 to blank (F02 is blank) |
| S2 | create / update: HTTP error after the adapter retries | `\|\|Submit failed: <message>` | no, unless the error followed a processed request | correct and set F01 to blank (POST) or REPROCESS (PUT, F02 filled); on a timeout after a POST check Seller Central for the STO number |
| S3 | create succeeded, the F02 write fails | `\|\|Submit failed after create: plan <id> exists, enter the id in F02 before REPROCESS` | yes | enter the id in F02, set REPROCESS (runs as PUT) |
| S4 | create succeeded, F02 saved, the Data Store write fails | `\|\|Submit failed after create, plan <id> is in F02: <message>` | yes | set REPROCESS (runs as PUT and writes the entry) |
| S5 | Report Failure cannot write to SAP | unchanged (F01 stays IN_PROGRESS) | per S1 to S4 | read Monitor, correct, then as in R-LOCK |
| S6 | REPROCESS with a blank F02 | `\|\|Submit failed: Invalid F01/F02 state: F01='REPROCESS' F02='': REPROCESS needs the plan id in F02; set F01 to blank to create a new plan` | no | set F01 to blank (fresh POST), or enter the plan id in F02 and set REPROCESS |

Submit failures reach SAP only at the final outcome (R-ERROR). S2 is classified: class R is delivered again through the plan queue
with backoff before F01 = FAILURE is written, and every final failure sends a notification (R-ALERT) and, by `{{planDlqClasses}}`, is parked
(R-DLQ). S5 is retried like class R until the last attempt, then reported as in Flow 8.

### D.5 Confirm sequencing

confirmInboundPlan is async (returns 202 only), so the poll — not the confirm response — is the
source of truth. Confirm is fired ONLY on a plan the poll shows as COMPLETE + DRAFT + no CRITICAL. A
CONFIRMED plan routes to SUCCESS, so confirm is never sent to a plan already confirmed (confirming a
CONFIRMED plan returns 422 invalid state — tested). The one retryable conflict is 409 ResourceLocked
(wait and retry). A missed confirm is retried next tick because the entry is still present;
convergence comes from re-reading live state every tick.

---

## Appendix E — SAP writeback (BAPI_PO_CHANGE payloads)


All text IDs and the REF_1 header field are externalized (`{{textIdAction}}` F01, `{{textIdPlanId}}`
F02, `{{textIdLineItem}}` F02 item, `{{fieldAmazonRef}}` REF_1, `{{textIdStatusMsg}}` F16). The
AmazonRefId goes into the standard header FIELD REF_1 (POHEADER-REF_1 / IHREZ Customer Reference, one
per destination) via POHEADER + POHEADERX change flag — NOT a text id.

### E.1 Success (CONFIRMED + COMPLETE)

Set F01=COMPLETE (terminal success, out of IN_PROGRESS), write the three permanent identifiers
(AmazonRefId→REF_1 header field, plan id→F02 header text, line item id→F02 item text), write F16 as the
status line `COMPLETE|CONFIRMED|`, and
release the delivery block. The status line replaces the reason left by an earlier CONSTRAINT or TIMEOUT run
when a corrected REPROCESS confirms.

Each item is keyed by its SAP `PO_ITEM`, which PollInboundPlan gets from the line's
`externalReferenceId` in the getInboundPlan response — the value sent as `lineItems[].externalReferenceId`
= EBELP on the create (Appendix C.1). So the item linkage travels to Amazon and back; nothing item-level
is stored in the Data Store and no EKPO re-read is needed at writeback. The example below shows one item;
the builder (E.5) emits one POTEXTITEM / POITEM / POITEMX per returned line.

```xml
<rfc:BAPI_PO_CHANGE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <PURCHASEORDER>4500022811</PURCHASEORDER>
  <POHEADER><REF_1>AMZN-REF-NASH-001</REF_1></POHEADER>
  <POHEADERX><REF_1>X</REF_1></POHEADERX>
  <POTEXTHEADER>
    <item><TEXT_ID>F01</TEXT_ID><LANGU>E</LANGU><FORMAT_COL> </FORMAT_COL><TEXT_LINE>COMPLETE</TEXT_LINE></item>
    <item><TEXT_ID>F02</TEXT_ID><LANGU>E</LANGU><FORMAT_COL> </FORMAT_COL><TEXT_LINE>FBA-PLAN-20261022-001</TEXT_LINE></item>
    <item><TEXT_ID>F16</TEXT_ID><LANGU>E</LANGU><FORMAT_COL>*</FORMAT_COL><TEXT_LINE>COMPLETE|CONFIRMED|</TEXT_LINE></item>
  </POTEXTHEADER>
  <POTEXTITEM>
    <item><PO_ITEM>00010</PO_ITEM><TEXT_ID>F02</TEXT_ID><LANGU>E</LANGU><FORMAT_COL> </FORMAT_COL><TEXT_LINE>AMZ-LINE-ITEM-00010</TEXT_LINE></item>
  </POTEXTITEM>
  <POITEM><item><PO_ITEM>00010</PO_ITEM><BLOCK_IND></BLOCK_IND></item></POITEM>
  <POITEMX><item><PO_ITEM>00010</PO_ITEM><BLOCK_IND>X</BLOCK_IND></item></POITEMX>
</rfc:BAPI_PO_CHANGE>
```

### E.2 Constraint (FAILURE)

F01=FAILURE (terminal-blocked, out of IN_PROGRESS, not auto-reprocessed), keep F02=plan id for a
corrected PUT re-run, write F16 human-readable reason (≤132 chars), leave the delivery block set.
REF_1 / item text are NOT written (not confirmed).

```xml
<rfc:BAPI_PO_CHANGE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <PURCHASEORDER>4500022811</PURCHASEORDER>
  <POTEXTHEADER>
    <item><TEXT_ID>F01</TEXT_ID><LANGU>E</LANGU><FORMAT_COL> </FORMAT_COL><TEXT_LINE>FAILURE</TEXT_LINE></item>
    <item><TEXT_ID>F02</TEXT_ID><LANGU>E</LANGU><FORMAT_COL> </FORMAT_COL><TEXT_LINE>FBA-PLAN-20261022-001</TEXT_LINE></item>
    <item><TEXT_ID>F16</TEXT_ID><LANGU>E</LANGU><FORMAT_COL>*</FORMAT_COL><TEXT_LINE>COMPLETE|DRAFT|CONSTRAINT DESTINATION_RESTRICTION: Destination BNA6 unavailable, select a new destination for line 00010</TEXT_LINE></item>
  </POTEXTHEADER>
</rfc:BAPI_PO_CHANGE>
```

Also log the full constraintViolations list and raise an alert. Recovery is a human setting
F01=REPROCESS after fixing the data, which Flow 1 then picks as a PUT. Common CRITICAL codes:
DESTINATION_RESTRICTION, INVALID_ADDRESS, INVALID_PRODUCT_IDENTIFIER, MISSING_DESTINATION,
INVALID_UNIT_OF_MEASURE.

### E.3 CLOSED (terminal, plan dead)

F01=CLOSED (distinct from FAILURE), clear F02 (the plan id is dead — a PUT against it is rejected),
keep the delivery block set. Recovery is F01=blank → fresh POST, NOT a PUT. F16 carries the reason.

```xml
<rfc:BAPI_PO_CHANGE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <PURCHASEORDER>4500022811</PURCHASEORDER>
  <POTEXTHEADER>
    <item><TEXT_ID>F01</TEXT_ID><LANGU>E</LANGU><FORMAT_COL> </FORMAT_COL><TEXT_LINE>CLOSED</TEXT_LINE></item>
    <item><TEXT_ID>F02</TEXT_ID><LANGU>E</LANGU><FORMAT_COL> </FORMAT_COL><TEXT_LINE></TEXT_LINE></item>
    <item><TEXT_ID>F16</TEXT_ID><LANGU>E</LANGU><FORMAT_COL>*</FORMAT_COL><TEXT_LINE>COMPLETE|CLOSED|ABORTED CLOSED: Amazon closed the inbound plan before confirmation</TEXT_LINE></item>
  </POTEXTHEADER>
</rfc:BAPI_PO_CHANGE>
```

### E.4 Timeout (FAILURE, max-age)

Fires when the entry age exceeds `{{maxPlanAgeHours}}` and the plan is still not terminal. F01=FAILURE,
keep F02=plan id (audit trail; a corrected re-run can PUT), keep the delivery block set, F16 =
"ABORTED TIMEOUT: plan not confirmed within Nh".

```xml
<rfc:BAPI_PO_CHANGE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <PURCHASEORDER>4500022811</PURCHASEORDER>
  <POTEXTHEADER>
    <item><TEXT_ID>F01</TEXT_ID><LANGU>E</LANGU><FORMAT_COL> </FORMAT_COL><TEXT_LINE>FAILURE</TEXT_LINE></item>
    <item><TEXT_ID>F02</TEXT_ID><LANGU>E</LANGU><FORMAT_COL> </FORMAT_COL><TEXT_LINE>FBA-PLAN-20261022-001</TEXT_LINE></item>
    <item><TEXT_ID>F16</TEXT_ID><LANGU>E</LANGU><FORMAT_COL>*</FORMAT_COL><TEXT_LINE>IN_PROGRESS|DRAFT|ABORTED TIMEOUT: plan not confirmed within 6h</TEXT_LINE></item>
  </POTEXTHEADER>
</rfc:BAPI_PO_CHANGE>
```

### E.5 Writeback builder (Flows 3, 4 and 5)

One file, `02_WritebackBuilder.groovy` in Flow 3 and `04_WritebackBuilder.groovy` in Flows 4 and 5 (identical
content). Each Script step picks its write with the **Script Function**:

| Script Function | Flow | Writes |
|---|---|---|
| `buildLock` | 3 | `F01` = `IN_PROGRESS` |
| `buildPlanId` | 4 (POST) | `F02` = plan id |
| `buildFailure` | 4 (final submit error) | `F01` = `FAILURE`, `F16` = `\|\|Submit failed...` (E.7) |
| `buildSuccess` | 5 | E.1 |
| `buildTerminal` | 5 | E.2 (constraint), E.3 (closed), E.4 (timeout) |

Every function builds `BAPI_PO_CHANGE` with MarkupBuilder from the externalized text-id properties. The RFC receiver
has **Transaction Commit** enabled (`transactioncommit=1`), so a clean RETURN commits in the same call (no separate
`BAPI_TRANSACTION_COMMIT`). `BAPI_PO_CHANGE` reports problems in its RETURN table, so each call is followed by
CheckBapiReturn (D.3), which throws on TYPE E or A. On a RETURN error the adapter does not commit; Flow 5 keeps the entry
for the next tick, Flow 3 and Flow 4 raise into their Exception Subprocess. Flow 5 sets `wbOpStatus`,
`wbDocStatus` and `wbReason` in the evaluator (D.1); Flow 4 sets them in `06_PrepareFailure.groovy`.

```groovy
/*
 * Shared SAP writeback builder for the Inbound Plan flows (BAPI_PO_CHANGE on the PO header).
 * The same file ships in Flows 3, 4 and 5 (02_WritebackBuilder.groovy in Flow 3, 04_WritebackBuilder.groovy in
 * Flows 4 and 5); each Script step sets its Script Function:
 *   buildLock      (Flow 3)        F01 = IN_PROGRESS
 *   buildPlanId    (Flow 4, POST)  F02 = plan id, right after the create succeeded
 *   buildFailure   (Flow 4)        F01 = FAILURE, F16 = ||Submit failed...  (F02 stays as it is)
 *   buildSuccess   (Flow 5)        F01 = COMPLETE, F02 = plan id, F16 = status line, REF_1, item texts, block released
 *   buildTerminal  (Flow 5)        CONSTRAINT / TIMEOUT -> F01 = FAILURE, F02 kept; CLOSED -> F01 = CLOSED, F02 cleared;
 *                                  F16 = status line; block stays set
 * F16 (the status text) is one line, OpStatus|DocStatus|Reason, cut to 132 characters. Any '|' inside the reason becomes '/'.
 * Inputs (properties): ebeln, inboundPlanId, planOutcome, amazonReferenceId, lineItemMapJson,
 *   textIdAction, textIdPlanId, textIdLineItem, textIdStatusMsg, wbOpStatus, wbDocStatus, wbReason.
 * BAPI_PO_CHANGE reports problems in its RETURN table: each call is followed by the RFC receiver
 * (Transaction Commit = 1) and CheckBapiReturn.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonSlurper
import groovy.xml.MarkupBuilder

def String p(Message m, String k, String d = '') { (m.getProperty(k) ?: d).toString().trim() }

def Message write(Message message, Closure body) {
    def w = new StringWriter()
    def b = new MarkupBuilder(w)
    b.'rfc:BAPI_PO_CHANGE'('xmlns:rfc': 'urn:sap-com:document:sap:rfc:functions') { body.delegate = delegate; body(b) }
    message.setBody(w.toString())
    message.setHeader('Content-Type', 'application/xml')
    return message
}

// F16 text: OpStatus|DocStatus|Reason, one SAPscript line (max 132 characters)
def String statusLine(Message m) {
    def head = [p(m, 'wbOpStatus'), p(m, 'wbDocStatus')].join('|') + '|'
    def reason = p(m, 'wbReason').replace('|', '/')
    return head + reason.take(Math.max(0, 132 - head.length()))
}

// Flow 3: the pickup lock
def Message buildLock(Message message) {
    def ebeln = message.getProperty('ebeln')
    def f01Id = p(message, 'textIdAction', 'F01')
    return write(message) { b ->
        b.PURCHASEORDER(ebeln)
        b.POTEXTHEADER {
            item { TEXT_ID(f01Id); LANGU('E'); FORMAT_COL(' '); TEXT_LINE('IN_PROGRESS') }
        }
    }
}

// Flow 4, POST: the plan id, right after Amazon accepted the create
def Message buildPlanId(Message message) {
    def ebeln = message.getProperty('ebeln')
    def planId = p(message, 'inboundPlanId')
    if (!planId) throw new Exception("Writeback ${ebeln}: plan id is blank, ${p(message, 'textIdPlanId', 'F02')} not written")
    def f02Id = p(message, 'textIdPlanId', 'F02')
    return write(message) { b ->
        b.PURCHASEORDER(ebeln)
        b.POTEXTHEADER {
            item { TEXT_ID(f02Id); LANGU('E'); FORMAT_COL(' '); TEXT_LINE(planId) }
        }
    }
}

// Flow 4, final submit error: F01 = FAILURE and the reason in F16; F02 and everything else stay as they are
def Message buildFailure(Message message) {
    def ebeln = message.getProperty('ebeln')
    def f01Id = p(message, 'textIdAction', 'F01')
    def f16Id = p(message, 'textIdStatusMsg', 'F16')
    def f16 = statusLine(message)
    return write(message) { b ->
        b.PURCHASEORDER(ebeln)
        b.POTEXTHEADER {
            item { TEXT_ID(f01Id); LANGU('E'); FORMAT_COL(' '); TEXT_LINE('FAILURE') }
            item { TEXT_ID(f16Id); LANGU('E'); FORMAT_COL('*'); TEXT_LINE(f16) }
        }
    }
}

// Flow 5, SUCCESS (CONFIRMED + COMPLETE)
def Message buildSuccess(Message message) {
    def ebeln     = message.getProperty('ebeln')
    def planId    = message.getProperty('inboundPlanId')
    def amazonRef = message.getProperty('amazonReferenceId')
    def f01Id     = p(message, 'textIdAction', 'F01')
    def f02Id     = p(message, 'textIdPlanId', 'F02')
    def f02ItemId = p(message, 'textIdLineItem', 'F02')
    def f16Id     = p(message, 'textIdStatusMsg', 'F16')
    def f16       = statusLine(message)
    def lines = new JsonSlurper().parseText(message.getProperty('lineItemMapJson') ?: '[]')
    return write(message) { b ->
        b.PURCHASEORDER(ebeln)
        b.POHEADER  { REF_1(amazonRef) }
        b.POHEADERX { REF_1('X') }
        b.POTEXTHEADER {
            item { TEXT_ID(f01Id); LANGU('E'); FORMAT_COL(' '); TEXT_LINE('COMPLETE') }
            item { TEXT_ID(f02Id); LANGU('E'); FORMAT_COL(' '); TEXT_LINE(planId) }
            item { TEXT_ID(f16Id); LANGU('E'); FORMAT_COL('*'); TEXT_LINE(f16) }
        }
        b.POTEXTITEM {
            lines.each { ln -> item { PO_ITEM(ln.poItem); TEXT_ID(f02ItemId); LANGU('E'); FORMAT_COL(' '); TEXT_LINE(ln.amazonLineItemId) } }
        }
        b.POITEM  { lines.each { ln -> item { PO_ITEM(ln.poItem); BLOCK_IND('') } } }
        b.POITEMX { lines.each { ln -> item { PO_ITEM(ln.poItem); BLOCK_IND('X') } } }
    }
}

// Flow 5, CONSTRAINT / CLOSED / TIMEOUT (terminal, block stays set; REF_1 and item texts are not written)
def Message buildTerminal(Message message) {
    def ebeln   = message.getProperty('ebeln')
    def planId  = message.getProperty('inboundPlanId')
    def outcome = message.getProperty('planOutcome')
    def f01Id   = p(message, 'textIdAction', 'F01')
    def f02Id   = p(message, 'textIdPlanId', 'F02')
    def f16Id   = p(message, 'textIdStatusMsg', 'F16')
    def f16     = statusLine(message)
    def f01Val  = (outcome == 'CLOSED') ? 'CLOSED' : 'FAILURE'
    def f02Val  = (outcome == 'CLOSED') ? '' : planId   // CLOSED clears F02 (plan dead); the others keep the plan id
    return write(message) { b ->
        b.PURCHASEORDER(ebeln)
        b.POTEXTHEADER {
            item { TEXT_ID(f01Id); LANGU('E'); FORMAT_COL(' '); TEXT_LINE(f01Val) }
            item { TEXT_ID(f02Id); LANGU('E'); FORMAT_COL(' '); TEXT_LINE(f02Val) }
            item { TEXT_ID(f16Id); LANGU('E'); FORMAT_COL('*'); TEXT_LINE(f16) }
        }
    }
}
```

### E.6 State before/after (per outcome)

| Field | Before (IN_PROGRESS) | SUCCESS | CONSTRAINT | CLOSED | TIMEOUT |
|---|---|---|---|---|---|
| Header F01 | IN_PROGRESS | COMPLETE | FAILURE | CLOSED | FAILURE |
| Header F02 | plan id (set after the POST create) | plan id | plan id (kept) | blank (cleared) | plan id (kept) |
| Header REF_1 | blank | AmazonRefId | not written | not written | not written |
| Item F02 | blank | line item id | not written | not written | not written |
| Header F16 | blank or earlier reason | `COMPLETE\|CONFIRMED\|` | `COMPLETE\|DRAFT\|<constraint reason>` | `COMPLETE\|CLOSED\|ABORTED CLOSED...` | `IN_PROGRESS\|DRAFT\|ABORTED TIMEOUT...` |
| Delivery block | set | cleared | kept | kept | kept |

### E.7 Submit-time writes (Flow 4)

Both writes run once per submission, at the final outcome (R-ERROR). A class R error that is delivered again writes nothing.

**Plan id after a POST create** (`buildPlanId`). Only F02 is written; F01 stays IN_PROGRESS.

```xml
<rfc:BAPI_PO_CHANGE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <PURCHASEORDER>4500022811</PURCHASEORDER>
  <POTEXTHEADER>
    <item><TEXT_ID>F02</TEXT_ID><LANGU>E</LANGU><FORMAT_COL> </FORMAT_COL><TEXT_LINE>FBA-PLAN-20261022-001</TEXT_LINE></item>
  </POTEXTHEADER>
</rfc:BAPI_PO_CHANGE>
```

**Final submit error** (`buildFailure`, after `06_PrepareFailure.groovy`). F01 = FAILURE, F16 = status line with blank
statuses. F02, REF_1, item texts and the delivery block are not touched.

```xml
<rfc:BAPI_PO_CHANGE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <PURCHASEORDER>4500022811</PURCHASEORDER>
  <POTEXTHEADER>
    <item><TEXT_ID>F01</TEXT_ID><LANGU>E</LANGU><FORMAT_COL> </FORMAT_COL><TEXT_LINE>FAILURE</TEXT_LINE></item>
    <item><TEXT_ID>F16</TEXT_ID><LANGU>E</LANGU><FORMAT_COL>*</FORMAT_COL><TEXT_LINE>||Submit failed: HTTP operation failed invoking ... with statusCode: 400</TEXT_LINE></item>
  </POTEXTHEADER>
</rfc:BAPI_PO_CHANGE>
```

| Step | Palette element | Detail |
|---|---|---|
| Prepare Failure | Script, Script Function `prepareFailure` | sets `wbOpStatus` and `wbDocStatus` blank and `wbReason` (the cases of D.4, S1 to S4) |
| Build FAILURE Write | Script, Script Function `buildFailure` | |
| Title + Log | Content Modifier `title` = `SAPWriteFailure`, `logMessage` | |
| Save FAILURE | Request-Reply to the RFC receiver `SAP_Failure` (Transaction Commit) | `BAPI_PO_CHANGE` |
| Check FAILURE Write | Script `CheckBapiReturn` | throws on TYPE E or A |

| Where the error happens | F01 | F02 | F16 |
|---|---|---|---|
| Before the create | FAILURE | unchanged | `\|\|Submit failed: <message>` |
| After the create, F02 write failed | FAILURE | blank | `\|\|Submit failed after create: plan <id> exists, enter the id in F02 before REPROCESS` |
| After the create, F02 saved | FAILURE | plan id | `\|\|Submit failed after create, plan <id> is in F02: <message>` |
| Report Failure cannot write | IN_PROGRESS | unchanged | unchanged (error in Monitor) |

---|---|---|---|---|---|
| Header F01 | IN_PROGRESS | COMPLETE | FAILURE | CLOSED | FAILURE |
| Header F02 | (set at writeback) | plan id | plan id (kept) | blank (cleared) | plan id (kept) |
| Header REF_1 | blank | AmazonRefId | not written | not written | not written |
| Item F02 | blank | line item id | not written | not written | not written |
| Header F16 | blank or earlier reason | cleared | constraint reason | ABORTED CLOSED | ABORTED TIMEOUT |
| Delivery block | set | cleared | kept | kept | kept |

---

## Appendix F — SAP-push configuration + segment field catalog (light reference)

*Appendix F supports the SAP-push path (ReceiveInboundPlanIDoc, §3 Flow 6). The scheduler path does not need it.*

### F.1 Output determination / enhancement

For the SAP-push path (ReceiveInboundPlanIDoc, §3 Flow 6), SAP itself fires the Inbound Order IDoc on
a PO event. The output-determination enhancement fires the message type (ZBPS) only for UB STOs:

```abap
FORM KOBEV_999.
  " Fires ZBPS only when the document is a UB STO
  IF EKKO-BSART EQ 'UB'.
    " ... set the output / trigger the IDoc ...
  ELSE.
    " no output
  ENDIF.
ENDFORM.
```

This requires a custom enhancement on the IDoc population routine to populate the segments from the
STO (the same segment set the scheduler path builds in Appendix B). Two fields matter to SubmitInboundPlan:
`E1EDKA1` WE `PARTN` carries the ship-to customer number (`KUNNR`, the customer number of the receiving plant,
`T001W-KUNNR`), which `{{facilityMap}}` turns into the Amazon facility, and the F01 and F02 header texts
(`E1EDKT1`/`E1EDKT2`) carry the action and plan id as they are in SAP. When SAP fires the IDoc it also
sets the F01 IN_PROGRESS lock, so the order is already out of the scheduler's scan before the IDoc
reaches BTP.

What SubmitInboundPlan reads from the pushed IDoc:

| Segment / field | Value | Used for |
|---|---|---|
| `E1EDK02` `QUALF` 001 `BELNR` | STO number | order key, Monitor reference, writeback target |
| `E1EDKA1` WE `PARTN` | ship-to customer number `KUNNR` (receiving plant, `T001W-KUNNR`) | Amazon facility, through `{{facilityMap}}` |
| `E1EDKA1` WE `LAND1` | country of the Amazon facility | `destinationLocation` country code |
| `E1EDKA1` LF `PARTN`, `NAME1`, `STRAS`, `ORT01`, `REGIO`, `PSTLZ`, `LAND1` | the SUPPLYING plant (`EKKO-RESWK`) and its address | `origin.address` |
| `E1EDKT1`/`E1EDKT2` F01 and F02 | action marker and plan id as in SAP | POST or PUT (4.5) |
| `E1EDP01`, `E1EDP19` (QUALF 003), `E1EDP20` | items, Amazon SKU, delivery date | line items and delivery window |
| `E1EDKA1` WE `LIFNR`, `E1EDK01`/`E1EDP01` `ACTION` | not read | (the facility comes from `KUNNR` in `PARTN`) |

### F.2 IDoc population notes + text IDs

- Standard text IDs used by this design: F01 (action marker), F02 (plan id / line item id). These are
  externalized via `{{textIdAction}}` / `{{textIdPlanId}}` / `{{textIdLineItem}}`.
- An alternate custom-text-ID scheme was considered (`ZAC1, ZAC2, ZAC3, ZSHP, XCLN, ZBPH`, with ZBPH
  as the item text TDID). The design uses F01/F02; a client whose text schema differs can remap via
  the externalized parameters without touching Groovy.
- The control record for the push path carries the standard EDI_DC40 fields (MANDT, DOCREL, MESCOD
  CNC, MESFCT INB, SNDPFC AG, RCVPOR ESB_PORT, RCVPFC AG).

### F.3 Segment field catalog (fields beyond those populated today)

The flow populates only the fields in Appendix B. The broader segment inventory below is kept for
reference, for when a field needs adding later. Fields carry Technical Name + Length + Source in the
source material; the notable extras per segment:

- E1EDK01 (header general): WKURS (exchange rate), plus QUALF variants 006/007/012/013/019.
- E1EDKA1 (partner/address): full address set — ORT01, REGIO, PSTLZ, LAND1, TELF1, TELF2, TELFX,
  TELX1, SPRAS, ANRED, ORT02, HAUSN, STOCK, ISOAL, IHREZ (the REF_1 / Customer Reference source),
  BNAME, PAORG, ORGTX, PAGRU, KNREF, PFORT, SPRAS_ISO.
- E1EDP01 (item general): extended fields VPREI, NETWR, NTGEW, GEWEI, CURCY, MATKL, ABGRU, ANTLF,
  BRGEW (plus pricing KRATE, KPEIN, BETRG, KOEIN).
- E1EDP19 (material id): QUALF 001/002/003 and IDTNR_EXTERNAL, IDTNR_VERSION, IDTNR_GUID.

### F.4 SAP notes / known-issue catalog

- Text-type-not-configured returns a benign `W MMPUR_BASE/004` and the text is dropped — ensure the
  configured text IDs exist on EKKO/EKPO in SPRO before go-live (one-time setup; see Appendix D.3).
- The ADRC / address-read gotchas (BAPI_ADDRESSORG_GETDETAIL AM 164, blank NAME1/CITY1, TELF1 not on
  T001W) are catalogued in Appendix A.7.
- REF_1 (IHREZ) is a standard PO header field written via POHEADER/POHEADERX, confirmed as the
  Amazon-reference carrier (Appendix E.1), not a text id.

## Appendix G — Tech debt

### G.1 Origin phone number (SubmitInboundPlan)

Amazon requires `origin.address.phoneNumber` on the inbound-plan request. The source, `E1EDKA1-TELF1`
(LF), is blank because the supplying-plant address carries no phone (Appendix A.7). Until a phone
source is mapped in SAP, Flow 4 sends `{{defaultPhoneNumber}}` (default `5101234567`) whenever TELF1
is empty, on both POST (create) and PUT (update). `02_AssemblePayload.groovy` applies the fallback;
a Content Modifier sets the `defaultPhoneNumber` property from the externalized parameter.

Resolution: source the plant phone from SAP (ADRC `TEL_NUMBER` or a configured contact), then drop
the default or keep it only as a last-resort fallback.

### G.2 One malformed Data Store entry blocks all polling (PollInboundPlan)

PollInboundPlan reads every entry in one Data Store Select. An entry that is empty or not valid XML
fails the whole Select, so no plan is polled until that entry is deleted in Monitor → Manage Stores.

Resolution: SubmitInboundPlan writes the entry only when both `ebeln` and `inboundPlanId` are present;
otherwise it raises an error and writes nothing.

### G.3 An HTTP error on one plan ends only that plan's run (GetAndConfirmInboundPlan)

The per-entry HTTP receivers (getInboundPlan, confirmInboundPlan) raise an error on any error response. The ProcessOnePlan
Exception Subprocess logs it and ends with an End Message event, so the GetAndConfirmInboundPlan run for that plan completes, and the PollInboundPlan
splitter runs with Stop On Exception off. A 429, 5xx, 404 or 422 ends only that plan's run. Its Data Store entry stays and is retried next
tick; the plans after it in the same tick are processed. That plan's run shows Completed in Monitor, found by its STO number, and the
exception is in the run's attachments.

A plan that fails the same way every tick (for example a 404) never reaches the max-age evaluation, so it is retried every tick
until its Data Store entry expires.

Inbound Shipment's PollInboundShipment handles a failed entry the same way.

Notifications (R-ALERT) report such a plan once: class F or T at once, class R after `{{maxPlanAgeHours}}`. The entry still stays and
the max-age evaluation is still not reached.

Resolution (not built): make the per-entry HTTP receivers not raise, add a status check that logs the response, and keep the
max-age evaluation reachable.

---

## Appendix H — Error classes, notifications and the DLQ message

### H.1 Classification (`classifyAlert.groovy`)

Rules, in order; the first that matches decides.

1. The error is raised by the flow's own validation (IDoc parse, facility and unit mapping, the F01/F02 state check): **F**.
2. The Amazon error code (`errors[0].code` in the response body) is in `{{classByErrorCode}}`: that class.
3. The HTTP status is in `{{classByHttpStatus}}`: that class.
4. Nothing matches (an unlisted status, an unlisted code, no status at all such as a timeout or a connection failure): **R**. The notification
   adds the line `Unclassified: HTTP <status> / code <code>. Add it to classByHttpStatus or classByErrorCode.`
5. `finalAttempt = true` turns R into **T** for the email and F01 = FAILURE. The DLQ rule still sees R.

Both parameters are comma-separated `key:class` pairs. An entry that cannot be read is skipped with a warning in the log, and the next rule applies.
Constraint violations skip these rules: CRITICAL is F, WARNING is an information notice.

Defaults, from the UIB guide's API Errors table (the suggested action in the last column):

| Amazon code | HTTP | Class | Guide's suggested action |
|-------------|------|-------|--------------------------|
| BadRequestError | 400 | F | Check field names, types and required values |
| AccessDeniedError | 403 | T | Verify credentials and permissions |
| ResourceNotFoundError | 404 | F | Verify the resource id |
| ResourceExists | 409 | F (`classByErrorCode`) | Use a unique externalReferenceId or retrieve the existing resource |
| ResourceLocked | 409 | R (`classByErrorCode`) | Wait a moment and retry |
| PayloadTooLargeError | 413 | F | Split into smaller requests |
| CannotUpdateResource | 422 | F | Check the resource status before retrying |
| RequestRateLimited | 429 | R | Retry with exponential backoff |
| InternalServerError | 500 | R | Retry the request |
| ServiceUnavailableError | 503 | R | Retry after a short delay |
| (credentials) | 401 | T | Not in the guide's table; a failed token or a bad credential is not retried |

### H.2 What each class does

| | Class F | Class T | Class R |
|---|---|---|---|
| Delivered again by the queue | no | no | yes, until the last attempt |
| F01 = FAILURE in SAP | once, at the final outcome | once | no; on the last attempt it counts as T |
| Email | functional group | technical group | none until the last attempt |
| Parked in the DLQ | when F is in `{{planDlqClasses}}` | when T is in `{{planDlqClasses}}` | no; on the last attempt when R is in `{{planDlqClasses}}` |
| Flow 5 read error | notified at once, once | notified at once, once | silent until the entry is older than `{{maxPlanAgeHours}}`, then T |

### H.3 Notify Alert and Park In DLQ (local processes)

**Notify Alert** (in Flows 4, 5 and 8):
1. Build Mail (`buildAlertMail.groovy`): sets `CamelMailTo`, `CamelMailFrom`, `CamelEmailSubject` and the body from the class and the facts below.
2. Router: skip when `{{alertsEnabled}}` is false, or for an information notice when `{{alertInfoEnabled}}` is false.
3. Flow 5: Data Store Get on `{{alertDedupStore}}` for `<ebeln>_<planId>_<code>_<entry timestamp>`; Check Note (`checkNote`) sets `alertNoteFound` from the Data Store timestamp header; skip when the note exists.
4. Mail receiver (SMTP, STARTTLS, `{{smtpAddress}}`, alias `{{alertCredentialName}}`).
5. Flow 5: Data Store Write of the note with a 30-day expiry.
6. Own Exception Subprocess: log, then end normally.

**Park In DLQ** (in Flow 4):
1. Prepare DLQ Message (`prepareDlqMessage`): body = `Plan_OriginalBody`; headers as in 4.6; the mail headers are removed.
2. Log Rejection (`logRejection`): attaches the same facts to the run as `PlanRejected`.
3. Send to DLQ: JMS receiver, queue `{{planJmsDlq}}`.
4. Own Exception Subprocess: log, then end normally.

A router before Park In DLQ tests `${property.parkInDlq} = 'true'`.

**Scripts.** `classifyAlert.groovy` and `buildAlertMail.groovy` are in the script folder of Flows 4, 5 and 8, the same file in each.
`classifyAlert.groovy` holds `classifyError` (Flow 4), `classifyFinalFailure` (Flow 8), `classifyOutcome` and `classifyReadError` (Flow 5);
`buildAlertMail.groovy` holds `buildAlertMail` and `checkNote`. `prepareDlqMessage.groovy` is in Flow 4 and `08_QueueReader.groovy` in Flow 8
(`readQueueMeta`, `setMonitorReference`, `setFinalAttempt`). Flow 4 reads the comment in `readQueueMeta` of `01_ParseIdoc.groovy`; Flows 3 and 6
write it in `03_HandIdocToSubmit.groovy` and `01_UnwrapIdoc.groovy`.

### H.4 Email templates

Class F:

```
Subject: [UIB Plan] ACTION: STO 4500022849 - CONSTRAINT DESTINATION_RESTRICTION

Action needed in SAP.

STO: 4500022849
Amazon plan id: 2b55e595-af4b-4088-8c4c-d6946b41778c
Problem: <reason; for a constraint, every critical violation, one per line>
What to do: correct the order in SAP, then set F01 to REPROCESS
            (set F01 to blank when no plan was created).
Monitor message id: <id>
```

Class T:

```
Subject: [UIB Plan] TECHNICAL: STO 4500022849 - HTTP 503 after 4 attempts

Technical failure in the UIB integration.

STO: 4500022849
Amazon plan id: <id or blank>
Error: <message>   Amazon code: <code>   HTTP status: <status>
Attempts: 4
Monitor message id: <id>
Check: the Monitor run, the connection to Amazon and SAP, and the credentials.
For a repeated Amazon failure, contact Amazon support with the request id from the run log.
```

Information notice:

```
Subject: [UIB Plan] INFO: STO 4500022849 - plan confirmed with warnings

STO: 4500022849
Amazon plan id: <id>
Warnings: <code: message, one per line>
No action is required.
```

### H.5 To verify at build

- Verified on the tenant: the HTTP exception in the Exception Subprocess exposes the status and the response body, and the classifier reads the
  Amazon error code from it (a failure mail showed `ResourceExists`).
- Verified on the tenant: only the body crosses the JMS queue and the ProcessDirect call; headers and properties do not. The `PLANMETA`
  comment (§4.3) carries the values.
- Verified on the tenant: the Mail receiver works with the relay and the `EmailAlert` alias; a class R error is retried
  by the queue (Flow 4 ends with Error End, Flow 8 delivers again); a class F error ends Flow 4 as Completed, writes FAILURE once, sends the
  mail and parks the IDoc in `{{planJmsDlq}}`; the tenant has room for the two queues.
- Verified in the sandbox: a repeated create with the same `x-amzn-idempotency-token` and the same body returns the plan id of the first
  call; the same token with a different body returns 409 ResourceExists, which the defaults classify as F.
- Not yet verified: a second call while the first is still running returns a code the defaults classify as expected (409 ResourceLocked is R).
- Not yet verified: the DLQ message headers of 4.6 on the parked message (the `PlanRejected` attachment is the record), and the DLQ message
  retention against support's needs.
- The Monitor message id comes from the header or property `SAP_MessageProcessingLogID`; the mail shows it blank when neither is present.
- The JMS settings that are not parameters are fixed values in Flows 3, 4, 6 and 8: compress 1, encrypt 1, retention alert 2 days,
  expiration 30 days, access type Non-Exclusive, sender concurrency 1, sender dead-letter handling on.
- Whether the adapter retries a read timeout; without a retry, a timeout reaches the classifier as R.
