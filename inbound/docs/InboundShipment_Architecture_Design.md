# Inbound Shipment API: Architecture and Overall Design

STO outbound delivery → Amazon Unified Inbounding (UIB) Inbound Shipment, SAP BTP
Integration Suite (CPI)
Version: v1
Status: Design. The built flows and scripts are in `inbound/iFlows/shipment/`; the tests are in `inbound/test`.

---

## 0. What this document is

This is the architecture for the **Inbound Shipment feature**: the end-to-end flow that takes a
packed SAP outbound delivery for an STO, and creates the matching Amazon Inbound
Shipment against the STO's confirmed Inbound Plan, then writes the result back to the delivery.

It is the second half of the inbound process. The Inbound Plan feature
(`InboundPlan_Architecture_Design.md`) turns the STO into a confirmed plan. This feature picks up the physical execution: the delivery, its handling units
(cartons/pallets), the carrier and tracking data, and sends them to Amazon as the shipment.

The feature follows the same nine-flow shape as the Inbound Plan feature, including the plan queue, the error classes, the
notifications and the DLQ, so the two read and operate the same way. It targets the Amazon UIB API, version 2026-07-30.

**Scope of v1**

| In scope | Out of scope (separate flow / later) |
|---|---|
| Create the shipment once the delivery is packed (POST `createInboundShipment`) | Receipt tracking. Handled by a separate flow on the `INBOUND_SHIPMENT_RECEIPT` notification |
| Correct and re-send a shipment (PUT `updateInboundShipment`) | Shipment cancel (`cancelInboundShipment`) |
| Poll the create/update operation to completion and check constraint violations | Multiple deliveries per STO / per plan destination |
| Write action, operation status, shipment status, shipment id and reason back to delivery header texts | Shipment `CONFIRMED` state (not active in Private Beta) |
| Report a final submit error on the delivery (`FAILURE` and a short reason) and make every message findable in Monitor by delivery number | |
| Queue in front of Submit with retry and backoff, error classes F, T and R, email notifications to a functional and a technical group, a dead-letter queue (§7.3, Appendix H) | |

**Design premises (decided)**

1. **State lives on three delivery header texts** (text object `VBBK`): `0001` action, `0003`
   shipment id, and `0011` status (operation status, shipment status and reason on one line),
   written with `RFC_SAVE_TEXT` on an RFC receiver with Transaction Commit enabled. This is the
   method the delivery fulfillment accelerator flow already uses in production.
2. **One delivery per STO.** One delivery maps to one Amazon shipment. This matches the Private
   Beta rule "one `createInboundShipment` per confirmed destination" with one destination per plan.
3. **Trigger is a packed delivery; PGI is not required.** The shipment needs its cartons and
   units at create time, so the delivery must have handling units. PGI can follow at any point
   before the shipment is received. Freight and tracking data that are not yet in SAP raise
   WARNING violations, not errors (R-TRIGGER, §9).
4. **The objective is a `DRAFT` shipment with no CRITICAL violations.** A shipment has no confirm
   step. Poll waits only for the create/update operation to finish (`operation.status`), then checks
   the shipment's `constraintViolations[]`.
5. **Errors are reported where the user works.** Every error gets a class: F (a person fixes the data in SAP),
   T (support fixes it) or R (a transient condition that a retry may clear). A retried error goes back to the
   queue and nothing is written to SAP. A final error sets `FAILURE` and a short reason on the delivery, sends an
   email to the functional group (F) or the technical group (T) and parks the IDoc in the DLQ. Monitor finds every
   message by the delivery number. The full error and the payloads stay in BTP (§7).

---

## 1. The nine flows

| # | Flow name | Trigger | Role | Processes |
|---|-----------|---------|------|-----------|
| 1 | **InboundShipmentScheduler** | Timer | Find STO deliveries changed in the lookback window and emit one delivery number per delivery to CreateInboundShipmentFromDelivery | N deliveries per tick (a loop) |
| 2 | **BuildInboundShipmentIDoc** | ProcessDirect (from Flow 3) | For ONE delivery: RFC-collect delivery, shipment, HU, plan and address data, check it qualifies, assemble the Delivery IDoc XML. Read-only: no SAP writes, no Amazon calls | 1 delivery per call |
| 3 | **CreateInboundShipmentFromDelivery** | ProcessDirect (from Flow 1 or Flow 7) | Orchestrator for ONE delivery: call Flow 2, set the `IN_PROGRESS` lock if the delivery qualifies, then send the IDoc to the shipment queue | 1 delivery per call |
| 4 | **SubmitInboundShipment** | ProcessDirect (from Flow 8) | Accept the Delivery IDoc XML, decide POST vs PUT, call Amazon create/update, on a POST write the shipment id to `0003`, persist the shipment to the Data Store; on a final error classify it, report `FAILURE` and the reason on the delivery, notify by email and park the IDoc in the DLQ; on a retried error end with Error End so the queue delivers the message again | 1 delivery per call |
| 5 | **PollInboundShipment** | Timer | Read the Data Store and call GetInboundShipment once for each in-flight shipment | N shipments per tick (a loop) |
| 6 | **ReceiveInboundShipmentIDoc** | IDoc / SOAP (from SAP) | SAP-push entry: accept a SAP-emitted Delivery IDoc and send it to the shipment queue. Transport shim, no RFC reads | 1 IDoc per call |
| 7 | **TestInboundShipment** | HTTPS (Postman) | Test-only entry: accept one delivery number and forward it to Flow 3 | 1 delivery per call |
| 8 | **ReadInboundShipmentsFromQueue** | JMS queue (`{{shipmentJmsQueue}}`) | Read one queued IDoc, call SubmitInboundShipment, and let the queue deliver it again with backoff when SubmitInboundShipment reports a retried error | 1 IDoc per call |
| 9 | **GetInboundShipment** | ProcessDirect (from PollInboundShipment) | For ONE in-flight shipment: call `getInboundShipment`, check violations once the operation completes, write the result to the delivery texts, notify and delete the entry | 1 shipment per call |

Production call chain:
**InboundShipmentScheduler → CreateInboundShipmentFromDelivery → (BuildInboundShipmentIDoc) →
[shipment queue] → ReadInboundShipmentsFromQueue → SubmitInboundShipment → [Data Store] → PollInboundShipment → GetInboundShipment**.

PollInboundShipment and GetInboundShipment are the poll back half. The timer and the Data Store select belong to PollInboundShipment
(Flow 5). Wherever this document says PollInboundShipment or Flow 5 for something done per shipment (poll, evaluate, SAP writeback,
notification, attachments, Monitor reference), GetInboundShipment (Flow 9) does it. A loop that calls a per-item flow through ProcessDirect
gives every item its own run in Monitor.

### Why this shape

The split is the same as the Inbound Plan feature, for the same reasons:

- **The scheduler is thin.** It finds *which* deliveries to work and fires each delivery number at
  the orchestrator. It builds nothing and calls nothing outside SAP reads.
- **The builder is read-only and reusable.** Delivery number in → `{qualifies, reason, idocXml}`
  out. It can be tested on its own (Postman a delivery, inspect the XML) and reused by any future
  producer of the same IDoc.
- **The orchestrator owns the lock.** It sets `IN_PROGRESS` only after the builder reports the
  delivery qualifies, and before the Amazon round-trip, so a concurrent scheduler tick cannot
  re-pick the delivery.
- **Submit is the Amazon-write boundary with two callers.** The BTP path (Flow 3) and the SAP-push
  path (Flow 6) both put the same Delivery IDoc XML on the shipment queue, and the queue reader (Flow 8) hands it to Submit.
- **The queue reader is the retry boundary.** Flow 8 reads one message at a time and calls Submit. A retried error returns the
  message to the queue, which delivers it again after a backoff. Submit holds the classification, the SAP write, the email and the DLQ.
- **Poll is the asynchronous back half.** `createInboundShipment` and `updateInboundShipment`
  return `202` with only the shipment id. The violations are known only after the operation
  completes, so Poll owns everything after the shipment exists in the Data Store.

**How it differs from the Inbound Plan feature**

| Aspect | Inbound Plan | Inbound Shipment |
|---|---|---|
| SAP object | STO (EKKO) | Outbound delivery (LIKP / VBBK) |
| State texts | Plan action marker + plan id on EKKO, via `BAPI_PO_CHANGE` | `0001` action, `0003` shipment id, `0011` status (`OpStatus\|DocStatus\|Reason`) on VBBK, via `RFC_SAVE_TEXT` |
| Poll purpose | Wait for COMPLETE, confirm the DRAFT plan, wait for CONFIRMED | Wait for COMPLETE, check violations. No confirm |
| Amazon status in SAP | Not written as separate texts | Amazon `operation.status` and shipment `status` written as returned, in `0011` |
| WARNING violations | Logged only, never blocks | Delivery `COMPLETE`; warnings written to the reason in `0011` |

---

## 2. Architecture diagram

```
                ┌──────────────────────────────────────────────────────────────────────────┐
                │                                 SAP ECC                                    │
                │  LIKP (candidates)  BAPI_DELIVERY_GETLIST  VTTK  LFA1  VEKP  VEPO           │
                │  T001W  ADRC        (RFC_READ_TABLE / BAPI)                                │
                │  texts: VBBK 0001,0003,0011        EKKO plan texts  (RFC_READ_TEXT)        │
                │  RFC_SAVE_TEXT VBBK 0001,0003,0011 + Txn Commit                             │
                └──▲──────────────▲───────────────▲─────────────────────────────────▲────────┘
                   │ RFC read     │ RFC read      │ RFC write                        │ RFC write
                   │ (LIKP)       │ (detail+text) │ (IN_PROGRESS)                    │ (final)
 ┌─────────────────┴───┐  ┌───────┴──────────┐    │                      ┌───────────┴──────────┐
T│ FLOW 1              │  │ FLOW 2           │    │                      │ FLOW 5               │T
i│ InboundShipment     │  │ BuildInbound     │    │                      │ PollInboundShipment  │i
m│ Scheduler           │  │ ShipmentIDoc     │    │                      │ • Data Store Select  │m
e│ • LIKP: STO deliv.  │  │ (read-only)      │    │                      │ • per entry:         │e
r│   in window         │  │ • RFC reads      │    │                      │   GET shipment       │r
 │ • loop: PD {vbeln}──┼┐ │ • qualifies?     │    │                      │   classify           │
 └─────────────────────┘│ │ • build IDoc     │    │                      │   write 0011,0001    │
 ┌─────────────────────┐│ └────────▲─────────┘    │                      │   delete entry       │
P│ FLOW 7              ││          │ PD (build)    │                      └───────────▲──────────┘
o│ TestInbound         ││ ┌────────┴──────────────┴─────┐                            │ reads /
s│ Shipment            │└▶│ FLOW 3                      │                            │ deletes
t│ • HTTP {vbeln}      │  │ CreateInboundShipment       │                            │
m│ • PD ───────────────┼─▶│ FromDelivery (lock owner)   │                            │
a└─────────────────────┘  │ • qualifies → 0001=IN_PROG. │                            │
n                         │ • JMS send idocXml ─────────┼──┐                         │
                          └─────────────────────────────┘  ▼                         │
   SAP push (DESADV) ────▶ FLOW 6 ReceiveInboundShipmentIDoc ─▶ JMS queue              │
                                                                {{shipmentJmsQueue}}   │
                          ┌──────────────────────────────────────────┐                │
                          │ FLOW 8  ReadInboundShipmentsFromQueue     │                │
                          │ • reads the queue, backoff on redelivery  │                │
                          │ • PD idocXml ─────────────────────────┐   │                │
                          └───────────────────────────────────────┼───┘                │
                          ┌───────────────────────────────────────▼──┐                │
                          │ FLOW 4  SubmitInboundShipment             │                │
                          │ • parse IDoc, POST vs PUT                 │                │
                          │ • POST createInboundShipment              │                │
                          │   or PUT updateInboundShipment {id}       │                │
                          │ • POST: RFC_SAVE_TEXT 0003 = id (SAP)     │                │
                          │ • write Data Store entry ─────────────────┼────────────────┘
                          └───────────────────▲───────────────────────┘
                                              │ HTTPS (LWA token)
                          ┌───────────────────┴───────────────────────┐
                          │           Amazon UIB (SP-API)             │
                          │  createInboundShipment          POST      │
                          │  updateInboundShipment          PUT       │
                          │  getInboundShipment (poll)      GET       │
                          └───────────────────────────────────────────┘

      ┌─────────────────────────────────────────────────────────────────────────┐
      │  BTP Data Store  {{dataStoreName}}  (entry id = VBELN, Global, 7-day TTL) │
      │  <InboundShipmentEntry> vbeln, shipmentId, timestamp                     │
      │  Written by Flow 4 · Read + deleted by Flow 5                            │
      └─────────────────────────────────────────────────────────────────────────┘
```

Legend: `PD` = ProcessDirect; arrows to SAP are RFC; arrows to Amazon are HTTPS with the LWA access
token. The Data Store is the only shared state between the create side and the poll side.

Outcome of a Flow 4 call:

```
 04 SubmitInboundShipment -- success: 0003 write (POST), Data Store entry --> 05 PollInboundShipment
                          |
                          +-- R, not final --> Error End: the message returns to the queue, nothing is written to SAP
                          |
                          +-- F, T, or R on the last attempt:
                               1. Report Failure: 0011 = reason, then 0001 = FAILURE (once)
                               2. Notify Alert: functional group (F) or technical group (T) by email
                               3. Park In DLQ: the IDoc goes to {{shipmentJmsDlq}} when the class is in {{shipmentDlqClasses}}
                               4. the flow ends normally and the message leaves the queue

 05 PollInboundShipment --> 09 GetInboundShipment (one call per entry) -- terminal outcome: SAP writeback, then Notify Alert
                           (F: CONSTRAINT. T: OP_FAILED, TIMEOUT.) No DLQ.
```

Class F: a person fixes the data in SAP. Class T: support fixes it. Class R: a transient condition that a retry may clear.
The classes, the notifications and the DLQ rule are in §7.3, R-ERROR, R-ALERT and R-DLQ (§9) and Appendix H.

---

## 3. Flow responsibilities (detail)

### Flow 1: InboundShipmentScheduler

**Purpose:** scheduled discovery of STO deliveries that may need an
Amazon shipment.

**Handoffs:**
- *Invoked by:* its own Timer.
- *Calls:* **CreateInboundShipmentFromDelivery** once per candidate, over ProcessDirect, passing
  `{ vbeln, source:"SCHEDULER" }` (§4.1).

Per tick:
1. **Timer** fires on `{{Scheduler}}`.
2. **Set Initial Parameters**: load all externalized config (§6).
3. **Read LIKP (RFC_READ_TABLE)**: select deliveries of type `{{deliveryType}}` (default `NL`, the
   replenishment delivery for an STO) whose last change date `AEDAT` is within the last
   `{{deliveryLookbackDays}}` days (Appendix A.1). The shipping-point filter `{{shippingPoint}}` is
   optional. This is the candidate list only.
4. **`has data?` gateway**: zero candidates → end quietly.
5. **Looping Process Call** over the candidates: for each delivery call Flow 3 with `{ vbeln }`.

The scheduler does not read the `0001` text. The qualify check, including the `0001` action, is in
the builder (Flow 2). Deliveries already processed fall out there, at the cost of one extra builder
call per tick per delivery inside the lookback window. The window keeps that bounded. A delivery
that is not packed yet fails the `NO_HANDLING_UNITS` rule and is picked up on a later tick once its
handling units exist.

### Flow 2: BuildInboundShipmentIDoc

**Purpose:** turn ONE delivery number into the canonical Delivery IDoc XML, read-only.

**Handoffs:**
- *Invoked by:* **CreateInboundShipmentFromDelivery** over ProcessDirect, input `{ vbeln, source }`.
- *Calls:* RFC reads only. Returns `{ vbeln, qualifies, reason, idocXml }`
  (§4.2).

Per call:
0. **Parse input** (Groovy): `vbeln` from the JSON body into a property, padded to 10 digits.
1. **Read the delivery texts** `VBBK` / `0001` (action) and `0003` (shipment id) in one
   `RFC_READ_TEXT` call (Appendix A.7). Both values are passed on as they are (`E1EDL44` `ACT` and
   `SID`). Flow 2 uses them only for the qualify rules; it does not decide POST or PUT (4.5).
2. **Read the delivery** (`BAPI_DELIVERY_GETLIST`, Appendix A.2): header, items, document flow.
   From the document flow take the shipment number (`VBTYP_N=8`) when one exists. Take the STO
   number from the item reference `VGBEL`. Take the ship-to customer number `KUNNR` from the header
   (the Ship-To Party). It goes into the IDoc as `E1ADRM1` WE `PARTN` and is the key of
   `{{facilityMap}}` in Flow 4 (4.5).
2a. **Read the receiving plant** (`RFC_READ_TABLE` on `EKPO`, Appendix A.2a) for the STO item the
   delivery references (`VGBEL` / `VGPOS`). `EKPO-WERKS` is the receiving plant. A delivery whose
   receiving plant is not `{{receivingPlant}}` returns `qualifies=false` here, before any further
   read. The receiving plant goes into the IDoc as `E1ADRM1` WE `LIFNR` for information; Submit does not
   use it.
3. **Read the STO plan texts** `EKKO` F01 and F02 (RFC_READ_TEXT, Appendix A.7).
4. **Read the handling units** (`VEKP`, Appendix A.5): SSCC, weight, dimensions, parent HU.
4a. **Qualify check** (rules below). If the delivery does not qualify, return `qualifies=false`
   with a `reason` and no IDoc.
5. **Read the rest** (only when qualifies):
   - `VTTK`: carrier vendor, tracking/PRO, BOL, seal (Appendix A.3).
   - `LFA1`: carrier SCAC (Appendix A.4).
   - `VEPO`: units packed in each HU (Appendix A.6).
   - `T001W` + `ADRC`: supplying-plant origin address (Appendix A.8).
6. **Build the Delivery IDoc XML** (Groovy, Appendix B).
7. **Return** the response object to Flow 3.

**Qualify rules.** All must hold for `qualifies=true`. They are checked in this order, and each
check is followed by a Router: `${property.qualifies} = 'true'` continues, the default route goes
straight to the response, so a skipped delivery stops reading SAP at the first rule it fails.

| Rule | Source | Reason when it fails |
|---|---|---|
| `0001` action is blank or `REPROCESS` | VBBK 0001 | `ALREADY_<action>` (in progress, complete or failed) |
| A blank `0001` has no shipment id in `0003` | VBBK 0003 | `SHIPMENT_EXISTS` (a shipment is already recorded; `REPROCESS` updates it) |
| The delivery exists and has items other than packaging items | BAPI_DELIVERY_GETLIST | `DELIVERY_NOT_FOUND` |
| The receiving plant is `{{receivingPlant}}` | EKPO `WERKS` | `PLANT_NOT_IN_SCOPE` |
| The STO's plan is complete (`F01 = COMPLETE`) and has a plan id (`F02` not blank) | EKKO F01/F02 | `NO_CONFIRMED_PLAN` |
| At least one handling unit exists for the delivery | VEKP | `NO_HANDLING_UNITS` |
| Carton contents are known: VEPO has unit rows, or the delivery has exactly one carton | VEPO | `HUS_NOT_PACKED` |

Flow 2 does not decide POST or PUT. It passes the action (`0001`) and the shipment id (`0003`) to
Flow 4 as they are in SAP, and Flow 4 decodes them (4.5, R-OPERATION). `REPROCESS` always means
update: a `REPROCESS` action with no shipment id still qualifies here, and Flow 4 refuses it before
any Amazon call (R-REPROCESS), so the delivery ends as `FAILURE` with the reason on `0011`. A delivery
whose create never produced a shipment is retried by clearing `0001`, which makes it a fresh `POST`.

### Flow 3: CreateInboundShipmentFromDelivery

**Purpose:** per-delivery orchestrator and owner of the `IN_PROGRESS` lock.

**Handoffs:**
- *Invoked by:* Flow 1 (production) or Flow 7 (test), over ProcessDirect, `{ vbeln, source }`.
- *Calls:* Flow 2 over ProcessDirect, then sends the IDoc XML to the shipment queue `{{shipmentJmsQueue}}` (§4.3), only when
  `qualifies=true`. Writes the lock to SAP with `RFC_SAVE_TEXT`.

A small script step right after `Set Initial Parameters` sets `SAP_ApplicationID` to the delivery number (§7.2).

Per call:
1. **Call BuildInboundShipmentIDoc** → `{ qualifies, reason, idocXml }`.
2. **Gateway on `qualifies`**: `false` → end quietly (log the `reason`). `true` → continue.
3. **Set the lock**: `RFC_SAVE_TEXT` on `VBBK` / `0001` = `IN_PROGRESS` (Appendix E.1). `0003` and
   `0011` are left as they are until Submit (`0003`) and Poll (`0011`) write them.
4. **Send to the shipment queue.** Put the `PLANMETA` comment (§4.3) with a new UUID as `idempotencyToken` and the delivery
   number as `vbeln` in front of the IDoc XML and send it to `{{shipmentJmsQueue}}` through a JMS receiver. The flow returns once
   the message is queued; ReadInboundShipmentsFromQueue calls SubmitInboundShipment (Flow 8).

If Flow 4 fails after the lock is set, it reports the failure on the delivery (§7.3). If Flow 3
itself fails between the lock and the queue, or the failure write cannot reach SAP, the delivery
stays `IN_PROGRESS` with no Data Store entry. The error is in the BTP log, found by the delivery
number; recovery is a human action: `REPROCESS` when `0003` holds a shipment id, clearing `0001` when it
does not (R-LOCK, R-REPROCESS, §9).

### Flow 4: SubmitInboundShipment

**Purpose:** the Amazon-write boundary. Take the IDoc, call the right Amazon operation, persist the
shipment for Poll.

**Handoffs:**
- *Invoked by:* **ReadInboundShipmentsFromQueue** (Flow 8) over **ProcessDirect**, input = the Delivery IDoc XML behind the
  `PLANMETA` comment with `idempotencyToken`, `vbeln`, `finalAttempt` and `retries` (§4.3). The BTP path (Flow 3) and the SAP-push
  path (Flow 6) both reach it through the shipment queue, so Submit keeps one start and does not distinguish its callers.
- *Calls:* Amazon UIB over HTTPS, then (POST only) `RFC_SAVE_TEXT` to SAP, then the Data Store. On a final error it also writes
  `FAILURE` to SAP, sends the email and parks the IDoc in the DLQ.

Per call:
0. **Read the `PLANMETA` comment** (Groovy, first step of the parse script) and remove it: it sets the headers `idempotencyToken`,
   `x-amzn-idempotency-token`, `finalAttempt`, `SAPJMSRetries` and `ShipmentVbeln` for the rest of the flow (§4.3). The IDoc is kept
   in the property `Shipment_OriginalBody`, the body of a DLQ message (R-DLQ).
1. **Parse the IDoc** (Groovy, Appendix C.4a): every value the payload needs, plus `vbeln`. The step
   decodes the operation from `E1EDL44` `ACT` (blank is POST, `REPROCESS` is PUT) and checks the ids it
   needs (4.5). It sets the Amazon facility by looking up WE `PARTN` (the ship-to customer number
   `KUNNR`) in `{{facilityMap}}`. A missing id, an unknown action or an unmapped ship-to fails the
   submit before any Amazon call. The step also sets `SAP_ApplicationID` to `vbeln` (§7.2).
2. **Assemble the request body** (Groovy, Appendix C.4): the full `createInboundShipment` shape.
   The PUT body has the same shape as the create body.
3. **Auth preamble**: the LWA token call and `setAccessToken.groovy`, reused unchanged from the
   Inbound Plan flows.
4. **Router on `operation`**:
   - `POST` → `POST {{spapiInboundShipmentsUrl}}`.
   - `PUT` → `PUT {{spapiInboundShipmentsUrl}}/${property.shipmentId}`.
   Both send `x-amzn-inbound-configuration-id` and `x-amzn-idempotency-token`, set to the token from the `PLANMETA` comment, so
   every attempt of the same submission carries the same token (R-IDEMPOTENCY).
5. **Capture the shipment id** from the `202` response `{ "id": "..." }`.
6. **POST only: write the shipment id to SAP**: `RFC_SAVE_TEXT` on `VBBK` / `0003` = shipment id
   (Appendix E.2), on an RFC receiver with Transaction Commit. On a PUT, `0003` already holds the
   id, so no write.
7. **Write the Data Store entry** keyed on `vbeln` (§4.4).

**Errors.** An error in any step, including the Amazon calls (token, create, update), runs the Exception Subprocess (§7.3). The
three HTTP receivers retry short connection problems themselves
(`{{httpRetryOnConnectionFailure}}`, `{{httpRetryIterations}}`, `{{httpRetryIntervalSeconds}}`, `{{httpRetryResponseCodes}}`, §6).
The subprocess logs the error with `logException.groovy`, runs **Classify Error** (`classifyAlert.groovy`), which sets the class F, T or R,
and calls the local process **Handle Failure**, which acts on the class:

- **F** or **T** (and R on the last attempt, which counts as T): the local process **Report Failure** writes `0011`, then
  `0001` = `FAILURE` (Appendix E.3a). Then **Notify Alert** sends the email (R-ALERT) and **Park In DLQ** parks the IDoc when the
  class is in `{{shipmentDlqClasses}}` (R-DLQ). The flow ends normally, so the message leaves the queue. No Data Store entry is written.
- **R** (not the last attempt): nothing is written to SAP. The flow ends with Error End, the message returns to the shipment queue and
  Flow 8 delivers it again after the backoff. A call without `finalAttempt` in the comment counts as the last attempt.

After a successful create the reason says where the shipment id is. Step 7 records on a POST that the
`0003` write succeeded (`shipmentIdSaved`), and the reason takes one of three forms:

- the id is saved: `Submit failed after create, shipment <id> is in 0003: <message>`; `REPROCESS` runs as a PUT;
- the `0003` write itself failed: `Submit failed after create: shipment <id> exists, enter the id in 0003 before REPROCESS`;
- any other error: `Submit failed: <message>`.

### Flow 5: PollInboundShipment and Flow 9: GetInboundShipment

**Purpose:** resolve each in-flight shipment once Amazon finishes the operation, and write the
outcome back to the delivery. PollInboundShipment is the timer that finds the in-flight shipments;
GetInboundShipment handles one shipment per call, so every delivery has its own run in Monitor and its own Application Message ID (§7.2).

**Handoffs:**
- *PollInboundShipment is invoked by:* its own Timer. Work queue = the Data Store. *It calls:* GetInboundShipment over ProcessDirect
  (`{{pd_GetInboundShipment}}`), once per entry.
- *GetInboundShipment is invoked by:* PollInboundShipment. *It calls:* Amazon `getInboundShipment`, then `RFC_SAVE_TEXT` to SAP, then deletes the entry.
- The Data Store entry is the message body of the ProcessDirect call. A header or property does not cross the call, so GetInboundShipment sets
  its own parameters in its Set Initial Parameters step. GetInboundShipment is deployed before PollInboundShipment: a call to an address with no
  deployed flow fails for every entry, and the entries stay for the next tick.

Per tick:
1. **Timer** (PollInboundShipment) every minute, set on the Timer start event (as in the Inbound Plan Poll; the exported schedule is one minute, set per environment).
2. **Data Store Select** (PollInboundShipment, Visibility Global).
3. **Splitter** (PollInboundShipment, General Splitter on `/messages/message`, serial, Stop On Exception off) and a **Request Reply** to
   GetInboundShipment over ProcessDirect, one call per entry.
4. **GetInboundShipment, per entry:** Set Initial Parameters, then the per-entry Local Integration Process, exception-scoped per entry. Its
   Exception Subprocess logs the error, notifies once (R-ALERT) and ends with an
   End Message event, so a failed entry stays for the next tick and the entries after it are processed:
   - Parse the entry (`vbeln`, `shipmentId`, `timestamp`, age) and set `SAP_ApplicationID` to `vbeln`.
   - LWA token, then `GET {{spapiInboundShipmentsUrl}}/{shipmentId}`.
   - Evaluate (Appendix D.1) → `shipmentOutcome` and the text values.
   - Terminal outcome: write the delivery texts (Appendix E), then **Notify Alert** (R-ALERT), then delete the entry.
     Non-terminal: leave the entry, write nothing.

**Outcomes**

`operation.status` is read first. The shipment's `constraintViolations[]` are trusted only once
the operation is `COMPLETE`.

Non-terminal (entry kept, re-polled next tick):

| Outcome | Condition |
|---|---|
| **NOT_READY** | `operation.status = IN_PROGRESS` and the entry is younger than `{{maxShipmentAgeHours}}` |

Terminal (write the texts, then delete the entry). `0011` carries Amazon's `operation.status` and
shipment `status` as returned, followed by the reason. `0003` was written by Submit.

| Outcome | Condition | `0001` Action | Reason (last field of `0011`) |
|---|---|---|---|
| **COMPLETE** | `COMPLETE`, no violations | `COMPLETE` | blank |
| **COMPLETE** (with warnings) | `COMPLETE`, WARNING violations only | `COMPLETE` | warning summary |
| **CONSTRAINT** | `COMPLETE`, any CRITICAL violation | `FAILURE` | violation summary |
| **OP_FAILED** | `operation.status = FAILED` | `FAILURE` | `Amazon operation failed` |
| **TIMEOUT** | still `IN_PROGRESS` and the entry is older than `{{maxShipmentAgeHours}}` | `FAILURE` | `Timed out: operation not complete within Nh` |

**Notifications.** CONSTRAINT is class F and goes to the functional group, listing every CRITICAL violation. OP_FAILED and TIMEOUT are
class T and go to the technical group. COMPLETE with warnings is an information notice to the functional group, sent only when
`{{alertInfoEnabled}}` is true. COMPLETE without warnings and NOT_READY send nothing. Poll writes nothing to the DLQ.

**COMPLETE means no further action.** The shipment is in `DRAFT` with no CRITICAL violation.
Warnings (`MISSING_TRACKING_NUMBER`, `MISSING_PRO_NUMBER`, `MISSING_SCANNABLE_IDENTIFIERS`,
`DELIVERY_INTERVAL_INBOUND_PLAN_RESTRICTION`, ...) do not block the shipment, but receiving is
slower and manual processing fees may apply, so they are written to the reason in `0011`. To clear them, the user
corrects the data in SAP and sets `0001` = `REPROCESS`; the next scheduler tick sends a PUT.

**FAILURE covers everything that misses the objective.** The only documented CRITICAL shipment
violation is `INCONSISTENT_CARTON_CARRIER` ("shipments may be rejected"). A failed operation and a
timeout are also `FAILURE`: Poll cannot re-run a create or update, only Submit can. In each case the
entry is deleted and a human re-drives with `REPROCESS` (a PUT when `0003` holds a shipment id).

**`0011` reflects the latest result.** It is rewritten on every terminal outcome, and the reason is
empty when no violation remains, so a REPROCESS that fixes the data clears the old reason.

#### Key design facts

- **Create and update are asynchronous.** Both return `202 { "id" }`. Poll `getInboundShipment` until
  `operation.status` is `COMPLETE` or `FAILED` (dev guide, Asynchronous Operations).
- **Polling cadence.** The guide recommends polling shipments every 10 s with backoff (max 30 s) and
  not faster. The CPI Timer is flat, so 1 minute is the conservative default.
- **Violations are on the shipment resource.** `getInboundShipment` returns
  `constraintViolations[]` with `severity` (`CRITICAL` / `WARNING`), `code` and `message` (UIB
  schema `InboundShipment`, `ConstraintViolation`).
- **One shipment per confirmed destination.** All cartons and pallets for the destination go in one
  create call. Splitting a destination across several creates is not supported in Private Beta.
- **Shipments stay in `DRAFT` until they arrive.** `CONFIRMED` is not active in Private Beta. A
  `DRAFT` shipment is fully editable, which is what makes the `REPROCESS` → PUT correction path valid.
- **The writeback is judged by the RFC calls themselves.** `RFC_SAVE_TEXT` has no BAPI RETURN
  table and saves one text id per call, so Poll makes two calls: `0011`, then `0001`. The adapter
  raises on an RFC fault and rolls that call back; a clean call is committed by the adapter
  (Transaction Commit). `0001` changes from `IN_PROGRESS` only after `0011` is written, and the
  entry is deleted only after both calls are clean. A partial write is repeated in full on the next
  tick.
- **Every terminal outcome writes to SAP, and the entry is the retry anchor.** Any failure before
  the writeback (429/5xx/401, parse error, RFC fault) leaves the entry for the next tick.
- **Retries are the timer's job.** Poll's HTTP receivers make one attempt per call. A failed call
  leaves the entry, the next tick tries again, and `{{maxShipmentAgeHours}}` bounds the retrying.

### Flow 6: ReceiveInboundShipmentIDoc

**Purpose:** SAP-push entry point. When SAP emits the Delivery IDoc itself (DESADV output on the
delivery once it is packed), this flow puts it unchanged on the shipment queue; Flow 8 hands it to SubmitInboundShipment.

Per call: IDoc/SOAP sender → strip any transport envelope → put the `PLANMETA` comment (§4.3) with a new UUID as
`idempotencyToken` and `E1EDL20` `VBELN` as `vbeln` in front of the IDoc → JMS receiver, queue `{{shipmentJmsQueue}}`. SAP receives
its acknowledgement once the IDoc is queued.

On this path SAP owns the lock: the output that emits the IDoc also sets `0001` = `IN_PROGRESS`
(SAP-side enhancement, Appendix F). The IDoc carries the action and the ids (Appendix B.4). The flow makes no
SAP writes and does not change the IDoc.

What the pushed IDoc must carry for Flow 4 (the full list is in Appendix F): the ship-to customer number `KUNNR` in
`E1ADRM1` WE `PARTN` (Flow 4 maps it to the Amazon facility, 4.5), and `E1EDL44` `ACT` (the delivery action `0001` as it is
in SAP), `SID` (`0003`) and `PID` (the STO plan id). Flow 4 decodes POST or PUT from them. An IDoc with no ship-to customer in
`PARTN` is refused by Flow 4 with a clear message.

Before Flow 6 is enabled, the canonical IDoc must be aligned with the standard DELVRY07 segment
definitions on the target system (R-IDOC, §9).

### Flow 7: TestInboundShipment

**Purpose:** drive the pipeline from Postman with one delivery number.

Per call: HTTPS sender → extract `vbeln` → ProcessDirect to Flow 3 with `{ vbeln, source:"TEST" }`.
It joins the same orchestrator path as the scheduler, so the qualify gate and the lock apply.

### Flow 8: ReadInboundShipmentsFromQueue

**Purpose:** the queue reader and the retry boundary of the create side. It takes one queued IDoc at a time, calls
SubmitInboundShipment, and lets the queue deliver the message again, with backoff, when SubmitInboundShipment reports a retried
error. It follows the pattern of ReadInboundPlansFromQueue and of the Inbound Shipment Notification and Inventory Change Event readers.

**Handoffs:**
- *Invoked by:* the JMS queue `{{shipmentJmsQueue}}`, filled by CreateInboundShipmentFromDelivery (Flow 3) and
  ReceiveInboundShipmentIDoc (Flow 6).
- *Calls:* **SubmitInboundShipment** over **ProcessDirect**, passing the IDoc XML behind the `PLANMETA` comment with
  `idempotencyToken`, `vbeln`, `finalAttempt` and `retries` (§4.3).

Per message:
1. **JMS sender** reads `{{shipmentJmsQueue}}` with Retry Interval `{{shipmentJmsRetryInterval}}` minutes, Exponential Backoff
   `{{shipmentJmsExponentialBackoff}}` and Max Retry Interval `{{shipmentJmsMaxRetryInterval}}` minutes. A message is acknowledged only
   when the flow ends without an error, so a restart does not lose it.
2. **Set the Monitor reference.** The script step reads the `PLANMETA` comment of the queue message (token and delivery number),
   removes it, and sets the header `SAP_ApplicationID` to the delivery number (§7.2).
3. **Set `finalAttempt`.** `true` when `SAPJMSRetries` (0 on the first delivery, set by the JMS sender in this flow) is at least
   `{{shipmentJmsRetryCount}}`, otherwise `false`. The total number of attempts is `{{shipmentJmsRetryCount}}` + 1. The script then
   writes a new `PLANMETA` comment with `idempotencyToken`, `finalAttempt`, `retries` and `vbeln` in front of the IDoc, because only
   the body reaches SubmitInboundShipment. A queue message without a comment gets a new token.
4. **Call SubmitInboundShipment.** If it ends with an error, the message is delivered again.
5. **Exception Subprocess.** The subprocess is linear (Error Start, Log Exception, Classify Final Failure, a call of the local process **Handle Final
   Failure**, End Message); the branching sits in the local process. When `finalAttempt` is false, the process ends with Error End so
   the queue delivers the message again. When `finalAttempt` is true, it sends a class T notification (Notify Alert) and the
   subprocess ends normally, so the message cannot loop. This is the case where the failure could not be written to SAP: the
   delivery stays `IN_PROGRESS` and the error is in Monitor (R-LOCK).

Flow 8 writes nothing to SAP and parks nothing. Writing `FAILURE`, the notification and the DLQ park happen in SubmitInboundShipment
at the final outcome (R-ERROR, R-ALERT, R-DLQ).

---

## 4. Data contracts between flows

### 4.1 Flow 1 / Flow 7 → Flow 3 (ProcessDirect input)

```json
{ "vbeln": "0080018944", "source": "SCHEDULER" }
```

| Field | Required | Meaning |
|---|---|---|
| `vbeln` | yes | Outbound delivery number, the only business key carried forward |
| `source` | no | `SCHEDULER` or `TEST`. Diagnostic only |

### 4.2 Flow 3 → Flow 2 (ProcessDirect request/response)

Request: `{ vbeln, source }`. Response:

```json
{
  "vbeln": "0080018944",
  "qualifies": true,
  "reason": "",
  "idocXml": "<DELVRY07>...</DELVRY07>"
}
```

| Field | Meaning |
|---|---|
| `qualifies` | `true` when every qualify rule holds (§3 Flow 2) |
| `reason` | why the delivery does not qualify (blank when it qualifies) |
| `idocXml` | the Delivery IDoc (only when `qualifies=true`) |

### 4.3 Flow 3 or Flow 6 → shipment queue → Flow 8 → Flow 4

The complete Delivery IDoc XML (Appendix B). Submit treats the IDoc as its only contract, which is why both entry paths use the same queue.

Only the body crosses the shipment queue and the ProcessDirect call. A header or a property set before either hop is not there on the
other side. The values that must cross travel in the body, as one XML comment in front of the IDoc (after the XML declaration, when
there is one): `<!--PLANMETA {json}-->`.

The message on the shipment queue `{{shipmentJmsQueue}}` (written by Flows 3 and 6):

| Part | Content |
|------|---------|
| Body | the `PLANMETA` comment, then the Delivery IDoc XML unchanged |
| `idempotencyToken` | a new UUID per submission, created when the IDoc is queued and sent unchanged as `x-amzn-idempotency-token` on every attempt |
| `vbeln` | the delivery number (Flow 3: the delivery handled; Flow 6: `E1EDL20` `VBELN`) |

The ProcessDirect input of SubmitInboundShipment (written by Flow 8, which reads and replaces the comment):

| Part | Content |
|------|---------|
| Body | the `PLANMETA` comment, then the Delivery IDoc XML |
| `idempotencyToken` | the token from the queue message, or a new UUID when the queue message has no comment |
| `vbeln` | the delivery number |
| `finalAttempt` | `true` on the last attempt, `false` before; set by Flow 8 |
| `retries` | the value of `SAPJMSRetries` in Flow 8: 0 on the first delivery, then the number of redeliveries |

The first step of SubmitInboundShipment (the IDoc parse script, `readQueueMeta`) reads the comment, sets the headers `idempotencyToken`,
`x-amzn-idempotency-token`, `finalAttempt`, `SAPJMSRetries` and `ShipmentVbeln` for the rest of the flow, and removes the comment, so
`Shipment_OriginalBody` and the DLQ message hold the IDoc exactly as it was queued. A call without the comment gets a new token and no
`finalAttempt`, which counts as the last attempt.

### 4.4 Flow 4 → Data Store → Flow 5

```xml
<InboundShipmentEntry>
  <vbeln>0080018944</vbeln>
  <shipmentId>SHIPMENT_ID</shipmentId>
  <timestamp>2026-10-28T10:00:00Z</timestamp>
</InboundShipmentEntry>
```

| Field | Meaning |
|---|---|
| `vbeln` | Delivery number: the **entry id** and the SAP writeback key |
| `shipmentId` | Amazon shipment id returned by the create (or the id updated by the PUT) |
| `timestamp` | Submit time (UTC); drives `{{maxShipmentAgeHours}}` |

XML, because Poll reads all entries with one Select that wraps them as
`<messages><message id="VBELN">...</message></messages>`. Every Data Store step (Write, Select,
Delete) uses **Visibility = Global**. The body is set as a plain `String`. TTL =
`{{dataStoreExpiryDays}}` (default 7) as a backstop.

### 4.5 Three key mappings: destination, carton dimensions, POST or PUT

These three rules decide most of what reaches Amazon. Each is stated once here; the flow sections and
appendices refer back.

**Destination: ship-to customer to Amazon facility**

- The IDoc carries an SAP value, never an Amazon code. That value is the ship-to customer number
  `KUNNR` (for example `0000001187`), the Ship-To Party on the delivery header. SAP also holds it as the
  customer number of the receiving plant (`T001W-KUNNR`), so the Inbound Plan feature resolves the same
  number from the STO.
- Flow 2 reads `KUNNR` from the delivery header (`BAPI_DELIVERY_GETLIST`, Appendix A.2) and writes it to
  `PARTN` of `E1ADRM1` with `PARVW` = `WE`. The SAP-push IDoc carries the same field.
- Flow 4 pads it to 10 digits and looks it up in `{{facilityMap}}`
  (`0000001187=BNA6,0000001188=BNA7`). The result is `destinationLocation.amazonFacility.facilityId`.
  Map keys are padded the same way. The map is the equivalent of the custom Z-table an SAP system would
  keep for external codes: SAP owns its customer numbers, the integration owns the Amazon codes.
- A missing `PARTN` or a value that is not in the map stops the submit before any Amazon call, and the
  failure is reported on the delivery.
- The facility must be the one the STO's inbound plan was created for. The receiving plant stays in the
  IDoc (`LIFNR`) for information and for the `{{receivingPlant}}` scope check; it plays no part in the
  mapping.

**Carton dimensions: HU unit to Amazon unit**

- Each handling unit (`VEKP`, Appendix A.5) carries length, width, height and the dimension unit
  `MEABM`. Flow 2 copies them to `E1EDL25` (`LAENG`, `BREIT`, `HOEHE`, `MEABM`), one segment per HU, with
  the weight `BRGEW` and its unit `GEWEI`.
- Flow 4 converts with `{{dimUnitMap}}` (`SAPUNIT=AMAZONUNIT:factor`) to `CENTIMETER` or `INCH`, and the
  weight with `{{weightUnitMap}}` to `KILOGRAM` or `POUND` (R-UNITS-MAP). A unit that is not in the map
  stops the submit with an error naming the HU and the unit.
- A blank `MEABM` takes `{{defaultDimUnit}}` (`CM`). The BTP path applies the default in Flow 2 and the
  SAP-push path applies it in Flow 4, so the default exists in both places. In ED3 the HU has no unit
  (G.6), so the default is a stand-in for missing SAP data. Maintaining the unit on the packaging material
  removes the guess.
- The delivery list does not return dimensions; the HU table does.

**POST or PUT: decoded in Flow 4 from the raw SAP values**

- The inputs are the delivery action `0001` (blank or `REPROCESS`), the shipment id `0003`, and the plan
  id from the STO `F02`. They travel in `E1EDL44` as `ACT`, `SID` and `PID`, exactly as SAP holds them.
- Flow 2 decides only whether the delivery qualifies: `0001` blank or `REPROCESS`, and a blank `0001`
  must not already have a shipment id (otherwise `SHIPMENT_EXISTS`).
- Flow 4 decodes: `ACT` blank is POST, `REPROCESS` is PUT.
- Ids as needed: a PUT needs `SID` (the shipment to update). Both operations need `PID` (the payload carries
  the plan id). A POST that arrives with an `SID` is refused, because a second shipment would be created.
  Any other `ACT` value is an error.
- Every error is raised inside Flow 4, so Report Failure writes `0011` and `0001` = `FAILURE`
  (Appendix E.3a). Recovery: `REPROCESS` when `0003` holds the id, a blank `0001` when no shipment exists.
- The same rule serves both routes into Flow 4, the BTP path (Flow 2) and the SAP-push path (Flow 6).

### 4.6 Parked message (the DLQ)

A final failure of SubmitInboundShipment is parked on `{{shipmentJmsDlq}}` when its class is in `{{shipmentDlqClasses}}` (R-DLQ).

| Part | Content |
|------|---------|
| Body | the Delivery IDoc XML as queued (`Shipment_OriginalBody`) |
| Header `ShipmentErrorType` | `FUNCTIONAL` (class F) or `TECHNICAL` (class T, including R on the last attempt) |
| Header `ShipmentErrorText` | the reason, the same text as in `0011` |
| Header `ShipmentErrorCode` | the Amazon error code, or empty |
| Header `ShipmentHttpStatus` | the HTTP status, or empty |
| Header `ShipmentVbeln` | the delivery number |
| Header `ShipmentRetries` | `SAPJMSRetries` when the message was parked |
| Header `ShipmentFailedAt` | timestamp (UTC) |
| Header `ShipmentMonitorId` | the message id of the failing run in Monitor |

The step Log Rejection attaches the same facts to the run as `ShipmentRejected`, so the type and the reason are visible without opening the queue.
`ShipmentRejected` is the reliable record of the facts. Whether the queue keeps the headers on the parked message is not verified: headers do
not survive the hop through a JMS queue in this flow chain (§4.3), so a reader of the DLQ must not depend on them.

---

## 5. Delivery lifecycle: the delivery header texts

Three delivery header texts on `VBBK` hold the shipment state. Each is one line, written with its
own `RFC_SAVE_TEXT` call (one text id per call). Text ids are configuration (§6).

| Text | Name | Content | Written by |
|---|---|---|---|
| `0001` | Action | blank, `IN_PROGRESS`, `COMPLETE`, `FAILURE`, `REPROCESS` | Flow 3 (lock), Flow 4 (final submit error), Flow 5 (result), human (`REPROCESS`) |
| `0003` | Shipment id | Amazon shipment id | Flow 4 (Submit), right after a successful create |
| `0011` | Status | `OpStatus\|DocStatus\|Reason`, one line, max 132 characters | Flow 4 (final submit error), Flow 5 |

**`0011` layout.** Three fields separated by `|`, in this order:

| # | Field | Value |
|---|---|---|
| 1 | OpStatus | Amazon `operation.status` as returned (`IN_PROGRESS`, `COMPLETE`, `FAILED`); blank when Amazon returned none (a submit error) |
| 2 | DocStatus | Amazon shipment `status` as returned (`DRAFT` in Private Beta); blank when Amazon returned none |
| 3 | Reason | short reason, warnings included; empty when there is nothing to report |

Examples: `COMPLETE|DRAFT|WARNING MISSING_PRO_NUMBER: PRO number missing`, and for a final submit error
`||Submit failed: <exception message>`

The reason is cut to the room left after the two status fields and separators (about 110
characters), so the line never exceeds 132 characters. Any `|` inside the Amazon message is replaced
with `/` so the layout stays three fields. The full violation list is always in the
`GetInboundShipmentResponse` log attachment (§7).

**Reading back.** The builder reads `0001` on every call and `0003` only when `0001` is `REPROCESS`.
`0003` is the shipment id used for a PUT; no text means no shipment exists yet. `0011` is for the
SAP user.

**Action (`0001`)**

| Action | Meaning | Set by | Picked by the builder? |
|---|---|---|---|
| blank | Never sent → POST | (delivery created) | YES (POST) |
| `IN_PROGRESS` | Lock: being created or polled | Flow 3 (BTP path) or SAP (push path) | NO |
| `COMPLETE` | Shipment in `DRAFT` with no CRITICAL violation; no further action | Flow 5 | NO |
| `FAILURE` | CRITICAL violation, operation failed or timed out (entry deleted), or a final submit error (no entry) | Flow 4 (submit error), Flow 5 | NO |
| `REPROCESS` | Data corrected, re-send as a PUT; requires a shipment id in `0003` (without one, Flow 4 refuses it and the delivery ends as `FAILURE`) | human | YES |

```
blank ─────┐                                      ┌──▶ COMPLETE ──(optional: fix warnings)──▶ REPROCESS
           ├─ Flow 3 lock ─▶ IN_PROGRESS ─ Flow 5 ┤
REPROCESS ─┘                                      └──▶ FAILURE ──────human fixes data──────▶ REPROCESS
```

Ownership:

| Transition | Owner |
|---|---|
| blank / `REPROCESS` → `IN_PROGRESS` | Flow 3 (BTP path); SAP output (push path) |
| `IN_PROGRESS` → `COMPLETE` / `FAILURE` | Flow 5; Flow 4 for `FAILURE` on a final submit error |
| `COMPLETE` / `FAILURE` → `REPROCESS` | human, after correcting the data in SAP; `0003` holds the shipment id |
| `FAILURE` (no shipment id in `0003`) → blank | human clears `0001` after correcting the data; the next pickup is a fresh POST |
| `IN_PROGRESS` (no Data Store entry) → `REPROCESS` or blank | human, after an error logged in BTP when no failure could be written: `REPROCESS` when `0003` holds an id, blank when it does not (R-LOCK) |

Naming caution: the action `IN_PROGRESS` in `0001` and Amazon's `operation.status = IN_PROGRESS`
(field 1 of `0011`) are different things.

Relationship to the STO: this feature only **reads** the STO plan texts (the plan must be complete,
and supplies the plan id). It never writes to the STO.

---

## 6. Configuration: externalized, nothing hardcoded

Flow key: 1 Scheduler, 2 Build, 3 Create, 4 Submit, 5 Poll, 6 Receive, 7 Test, 8 Queue reader, 9 Get.
Flow 5 (Poll) uses only `{{dataStoreName}}`, the Poll Timer and `{{pd_GetInboundShipment}}`; every other parameter listed for 5 is set in Flow 9 (GetInboundShipment).

| Parameter | Example / default | Used by | Purpose |
|---|---|---|---|
| `{{eccRfcDestination}}` | ECC_RFC_ED3 | 1, 2, 3, 4, 5 | SAP RFC destination (shared with the other accelerators) |
| `{{Scheduler}}` | (schedule) | 1 | scheduler timer |
| `{{deliveryType}}` | NL | 1 | delivery type for STO replenishment deliveries |
| `{{shippingPoint}}` | * (all) | 1 | optional shipping-point filter |
| `{{deliveryLookbackDays}}` | 7 | 1 | LIKP `AEDAT` (last change date) lookback |
| `{{receivingPlant}}` | 1200 | 2 | receiving plant in scope (scope check only); deliveries to any other plant are skipped |
| `{{textIdAction}}` | 0001 | 2, 3, 4, 5 | delivery text: action |
| `{{textIdShipmentId}}` | 0003 | 2, 4 | delivery text: shipment id |
| `{{textIdStatus}}` | 0011 | 4, 5 | delivery text: status (`OpStatus\|DocStatus\|Reason`) |
| `{{textIdPlanAction}}` | F01 | 2 | STO plan marker (read only) |
| `{{textIdPlanId}}` | F02 | 2 | STO plan id (read only) |
| `{{shipModeMap}}` | 01=FULL_TRUCK_LOAD, 02=SMALL_PARCEL, 03=LESS_THAN_TRUCK_LOAD | 2 | `VSBED` (shipping condition) → Amazon `shipMode` |
| `{{scacMap}}` | UPS=UPSN, FEDEX=FDXE, DHL=DHLC, USPS=USPS | 2 | carrier name → SCAC when `LFA1-SCACD` is blank |
| `{{uomMap}}` | ST/EA/PC → EACH | 4 | packed-unit UoM → Amazon `EACH` |
| `{{weightUnitMap}}` | KG=KILOGRAM:1, G=KILOGRAM:0.001, LB=POUND:1, OZ=POUND:0.0625 | 4 | `GEWEI` → Amazon weight unit and factor |
| `{{dimUnitMap}}` | M=CENTIMETER:100, CM=CENTIMETER:1, MM=CENTIMETER:0.1, FT=INCH:12, IN=INCH:1 | 4 | `MEABM` → Amazon dimension unit and factor |
| `{{defaultDimUnit}}` | CM | 2, 4 | SAP dimension unit used when `MEABM` is blank (see G.6) |
| `{{facilityMap}}` | 0000001187=BNA6,0000001188=BNA7 | 4 | ship-to customer number (`KUNNR`, 10 digits) → Amazon facility; must name the same facility as the STO's inbound plan (4.5) |
| `{{marketplaceId}}` | ATVPDKIKX0DER | 2 | marketplace for the destination |
| `{{facilityCountry}}` | US | 2 | country of the Amazon facility (`E1ADRM1` WE `LAND1`) |
| `{{defaultRegion}}` | HE | 2 | when ADRC `REGION` is blank |
| `{{defaultPhoneNumber}}` | 5101234567 | 4 | origin phone when SAP has none (tech debt G.1) |
| `{{spapiInboundShipmentsUrl}}` | https://sandbox.sellingpartnerapi-na.amazon.com/inbound/2026-07-30/inbound-shipments | 4, 5 | full URL (base + path + version); production is `https://sellingpartnerapi-na.amazon.com/inbound/2026-07-30/inbound-shipments` |
| Auth parameters (4) | same names and values as the Inbound Plan flows | 4, 5 | LWA token |
| `{{inboundConfigurationId}}` | (config id) | 4, 5 | `x-amzn-inbound-configuration-id`; same value as the Inbound Plan flows |
| `{{httpRetryOnConnectionFailure}}` | true | 4 | HTTP receiver retry switch (token, create, update); the S/4 accelerator flows use the same setting |
| `{{httpRetryIterations}}` | 3 | 4 | number of tries (S/4 accelerator value) |
| `{{httpRetryIntervalSeconds}}` | 15 | 4 | seconds between tries (S/4 accelerator flows use 15 or 60) |
| `{{httpRetryResponseCodes}}` | 429,503 | 4 | adapter field `HTTP Error Response Codes` (300 to 599, comma separated); required when retry is on. Own choice: only codes after which Amazon has not created the shipment. S/4 sets the same adapter key, for example `500` or `500,501,502` |
| `{{dataStoreName}}` | INBOUND_SHIPMENTS | 4, 5 | shared Data Store (separate from `INBOUND_PLANS`) |
| `{{dataStoreExpiryDays}}` | 7 | 4 | entry TTL |
| Poll Timer | every minute (as exported) | 5 | set on the Timer start event, as in the Inbound Plan Poll; set per environment |
| `{{maxShipmentAgeHours}}` | 6 | 5 | operation-not-complete abort guard |
| `enableLogging` | true | 2, 4, 5 | payload logging switch (§7) |
| `{{SP_API_Token_Address}}` | https://api.amazon.com/auth/o2/token | 4, 5 | LWA token endpoint |
| `{{pd_BuildInboundShipmentIDoc}}` | /inboundshipment/build | 2, 3, 7b | ProcessDirect address of Flow 2 |
| `{{pd_CreateInboundShipmentFromDelivery}}` | /inboundshipment/create | 1, 3, 7 | ProcessDirect address of Flow 3 |
| `{{pd_SubmitInboundShipment}}` | /inboundshipment/submit | 4, 8 | ProcessDirect address of Flow 4 (called by Flow 8) |
| `{{pd_GetInboundShipment}}` | /inboundshipment/get | 5, 9 | ProcessDirect address of Flow 9 (called by Flow 5, once per Data Store entry) |
| `{{idocSenderPathShipment}}` | /inboundshipment/idoc | 6 | IDoc sender endpoint path of Flow 6 |
| `{{testHttpPath}}` | /inboundshipment/test (Flow 7), /inboundshipment/testbuild (Flow 7b) | 7, 7b | HTTPS endpoint path of the test flows |
| `{{shipmentJmsQueue}}` | SHIPMENT_JMS01 | 3, 6, 8 | JMS queue that carries the IDoc to ReadInboundShipmentsFromQueue |
| `{{shipmentJmsDlq}}` | SHIPMENT_DLQ01 | 4 | JMS queue for parked final failures (R-DLQ) |
| `{{shipmentJmsRetryCount}}` | 3 | 8 | redeliveries after the first attempt; total attempts = count + 1 |
| `{{shipmentJmsRetryInterval}}` | 2 | 8 | minutes before the first redelivery |
| `{{shipmentJmsExponentialBackoff}}` | 1 | 8 | 1 doubles the wait on each redelivery |
| `{{shipmentJmsMaxRetryInterval}}` | 60 | 8 | cap on the wait, in minutes |
| `{{classByHttpStatus}}` | `400:F,401:T,403:T,404:F,409:F,413:F,422:F,429:R,500:R,503:R` | 4, 5 | HTTP status to class F, T or R (R-ERROR) |
| `{{classByErrorCode}}` | `ResourceLocked:R,ResourceExists:F` | 4, 5 | Amazon error code to class; checked before the status, so it separates the two 409 codes |
| `{{shipmentDlqClasses}}` | F,T,R | 4 | classes parked in the DLQ; R means retry-exhausted; empty parks nothing (R-DLQ) |
| `{{alertsEnabled}}` | true | 4, 5, 8 | master switch for emails |
| `{{alertInfoEnabled}}` | false | 5 | information notices (WARNING violations on a completed shipment) |
| `{{smtpAddress}}` | smtp.example.com:587 | 4, 5, 8 | host and port of the Mail receiver (SMTP, STARTTLS) |
| `{{alertCredentialName}}` | EmailAlert | 4, 5, 8 | Security Material alias (user and password) of the Mail receiver; the same alias as the Inbound Plan flows |
| `{{alertMailFrom}}` | (per tenant) | 4, 5, 8 | sender address |
| `{{alertMailToFunctional}}` | (business group) | 4, 5 | recipients of class F notifications and information notices |
| `{{alertMailToTechnical}}` | (support group) | 4, 5, 8 | recipients of class T notifications |
| `{{alertSubjectPrefix}}` | [UIB Shipment] | 4, 5, 8 | prefix of every subject |
| `{{alertDedupStore}}` | SHIPMENT_ALERT_DEDUP | 5 | Data Store of "already notified" notes; entries expire after 30 days |

---

## 7. Logging, Monitor reference and error handling

### 7.1 Logging

Same pattern as the Inbound Plan flows: a Content Modifier sets the `title` property, followed by
`logMessage.groovy` from the **Reusable Groovy Scripts for Amazon accelerators** collection. The body
is saved as an MPL attachment, visible at INFO log level. `enableLogging=false` turns it off. The
Exception Subprocess in every flow uses `logException.groovy` from the same collection.

| Flow | After | `title` |
|---|---|---|
| 2 | Build IDoc | `DeliveryIDoc` |
| 3 | Builder response, delivery not qualified | `NotQualified` |
| 4 | Set Initial Parameters | `IncomingIDoc` |
| 4 | Assemble Payload | `CreateShipmentPayload` (POST) / `UpdateShipmentPayload` (PUT) |
| 4 | POST / PUT call | `CreateShipmentResponse` (POST) / `UpdateShipmentResponse` (PUT) |
| 4 | Build `0003` write (POST) | `SAPWriteShipmentId` |
| 4 | Build `0011` / `0001` failure write (final error) | `SAPWriteStatus`, `SAPWriteAction` |
| 4 | Park In DLQ (Log Rejection) | `ShipmentRejected` |
| 8 | After Set Initial Parameters | `ShipmentQueueIncoming` |
| 5 | `getInboundShipment` | `GetInboundShipmentResponse_<vbeln>` |
| 5 | Build `0011` write | `SAPWriteStatus_<vbeln>` |
| 5 | Build `0001` write | `SAPWriteAction_<vbeln>` |
| 5 | Per-entry Exception Subprocess, before Log Exception | `Exception_<vbeln>` (delivery, shipment id and exception message) |

Flow 4's request and response titles follow the operation: Assemble Payload sets `shipmentAction` (`Create` for POST,
`Update` for PUT), and the titles are `${property.shipmentAction}ShipmentPayload` / `...ShipmentResponse`.
GetInboundShipment names its attachments by delivery number. The
`title` values are Content Modifier expressions (`..._${property.vbeln}`, Data Type `java.lang.String`).

`GetInboundShipmentResponse` carries the full shipment including `constraintViolations[]`, so every
violation is visible in Monitor even though SAP `0011` holds only a short reason. An Amazon error on the
POST/PUT is captured by `logException.groovy` in the Exception Subprocess.

### 7.2 Monitor reference

Flows 3, 4, 8 and 9 set the header `SAP_ApplicationID` to the delivery number (`vbeln`). Flow 8 reads it from the `PLANMETA` comment (§4.3). Monitor shows it as
the Application Message ID and the message list filters on it, so every message of a delivery is
found with one search. Flow 3 reads `vbeln` from its input (`{ vbeln, source }`, §4.1) in a small
script step, `Set Monitor Reference`, directly after `Set Initial Parameters`, and sets the header
there, so the reference exists even when the builder call fails. Flow 4 sets the header in its IDoc
parse script, in the line after it reads `VBELN` and before any check that can fail, so a failed
message carries it too. The S/4 accelerator flows set the same header with a Content Modifier row when
the id sits in an XML payload; here the id sits in JSON and in a parsed IDoc, so a script sets it.

GetInboundShipment sets the header per entry in its entry-parse script, before the check that can fail. It runs once per shipment, so every
poll of a delivery is found by its delivery number. The PollInboundShipment timer run carries no delivery number. An Application Message ID
holds one value and the Monitor filter matches the whole value; a custom header property is shown on the run but cannot be searched. A run that
handled several deliveries could therefore not be found by any one of them, which is why each delivery has its own run. Each delivery's
attachments carry its number in the title (§7.1). Flow 1 handles many deliveries per run and sets no reference.

### 7.3 Error handling

Every error gets a class, the class decides the response, and the delivery number finds it in Monitor.

1. **Log first.** Every Exception Subprocess starts with `logException.groovy`, so the full error is
   in Monitor before anything else runs. An Exception Subprocess is linear (one Error Start, one end: End Message or Error End);
   every branch sits in a local process that it calls. In SubmitInboundShipment this is **Handle Failure**, in
   ReadInboundShipmentsFromQueue **Handle Final Failure**.
2. **Classify.** `classifyAlert.groovy` gives the error one of three classes (Appendix H.1): **F** (a person fixes the data in SAP),
   **T** (support fixes it), **R** (a transient condition that a retry may clear). Errors raised by the flow's own validation are F, then
   the Amazon error code, then the HTTP status, then the default R. R on the last attempt counts as T for the email and for `FAILURE`.
3. **The HTTP adapter makes a quick retry.** Flow 4's three receivers use the retry parameters of §6: on, 3 tries, 15 seconds, response
   codes 429 and 503. Whether connection errors are retried as well is open point O-5. GetInboundShipment makes one attempt per call; its retry is
   the next PollInboundShipment timer tick.
4. **Class R ends Flow 4 with Error End and writes nothing to SAP.** The message returns to the shipment queue and Flow 8 delivers it
   again after the JMS backoff (`{{shipmentJmsRetryInterval}}` minutes, doubling, up to `{{shipmentJmsMaxRetryInterval}}`). On the last
   attempt (`SAPJMSRetries` at least `{{shipmentJmsRetryCount}}`) Flow 8 sets `finalAttempt = true` and the classifier turns R into T,
   so the failure is reported. Every attempt of one submission sends the same idempotency token (R-IDEMPOTENCY).
5. **Class F and class T run the local process Report Failure:** `0011`, then `0001` = `FAILURE`, with the same builder and two-call
   sequence as the Poll result write (Appendix E.3a). Then Notify Alert (R-ALERT) and Park In DLQ (R-DLQ). The flow ends normally, so
   the message leaves the queue. `FAILURE` is written once per submission. SAP shows a short reason; BTP holds the detail.
6. **A failed write is logged and visible next to the original error.** The original error is
   logged by the first `Log Exception`. Report Failure has its own Exception Subprocess (`Log
   Exception`, then `Error End`). When SAP cannot be reached, that error is logged and Flow 4 ends with Error End; the message is
   retried like class R. When that happens on the last attempt, Flow 8 logs the error, sends a class T notification and ends normally
   so the message cannot loop; Monitor shows both errors on the message, and the delivery stays `IN_PROGRESS` (R-LOCK).
7. **GetInboundShipment ends a failed entry's run with an End Message**; the run completes and the
   failure is in its `Exception_<vbeln>` attachment, and the entry stays for the next tick. Its notifications follow R-ALERT.

| Where the error happens | Class | Written to `0011` | Shipment at Amazon | Recovery |
|---|---|---|---|---|
| IDoc parse, ship-to (`KUNNR`) missing or not in `{{facilityMap}}`, unit missing in a map (POST, no id in `0003`) | F | `\|\|Submit failed: <exception message>` | no | correct the data or configuration, clear `0001` (fresh POST) |
| Amazon rejects the create (4xx) | F | `\|\|Submit failed: <exception message>` | no | correct the data, clear `0001` (fresh POST) |
| Connection failure, 429 or 5xx on a POST, after the adapter tries | R, then T on the last attempt | after the last attempt: `\|\|Submit failed: <exception message>` | no; unknown after a timeout | check Seller Central first (R-LOCK); not found: clear `0001`; found: enter the id in `0003`, set `REPROCESS` |
| Any error on an update (`0003` holds the id) | per Appendix H.1 | `\|\|Submit failed: <exception message>` | yes, unchanged | correct the data, set `REPROCESS` (PUT) |
| `REPROCESS` with `0003` blank | F | `\|\|Submit failed: SubmitInboundShipment <vbeln>: REPROCESS needs the shipment id in 0003 (E1EDL44 SID); clear 0001 to create a new shipment` | no | clear `0001` (fresh POST), or enter the id in `0003` and set `REPROCESS` |
| The create succeeded and `0003` is saved, then the Data Store write fails | R, then T on the last attempt | after the last attempt: `\|\|Submit failed after create, shipment <id> is in 0003: <exception message>` | yes | set `REPROCESS`; the re-drive is a PUT |
| The create succeeded, then the `0003` write fails | R, then T on the last attempt | after the last attempt: `\|\|Submit failed after create: shipment <id> exists, enter the id in 0003 before REPROCESS` | yes | enter the id in `0003`, set `REPROCESS`; the re-drive is a PUT |
| Report Failure cannot write to SAP | T | none | depends on the first error | read Monitor (R-LOCK); the delivery stays `IN_PROGRESS` |

---

## 8. End-to-end sequence (happy path, POST)

```
1. Scheduler → LIKP: delivery 0080018944, type NL, AEDAT in window → PD {vbeln} → Flow 3
2. Flow 3 → Flow 2:
     0001 blank · STO 4500022817 item 00010 → receiving plant 1200 (in scope)
     · F01=COMPLETE, F02=<planId> · 1 HU
     → reads VTTK, LFA1, VEKP, VEPO, T001W, ADRC → builds IDoc
     → {qualifies:true, idocXml}
3. Flow 3 → RFC_SAVE_TEXT VBBK 0001: IN_PROGRESS → PLANMETA (new token, vbeln) + idocXml → queue SHIPMENT_JMS01
3a. Flow 8 reads the queue → PLANMETA (token, finalAttempt=false, retries=0, vbeln) + idocXml → PD → Flow 4
4. Flow 4 → POST createInboundShipment (x-amzn-idempotency-token) → 202 {id}
     → RFC_SAVE_TEXT 0003 <id>
     → Data Store <InboundShipmentEntry> (vbeln, shipmentId, timestamp)
5. Flow 5 tick → GET getInboundShipment → operation IN_PROGRESS → NOT_READY
6. Flow 5 tick → GET → operation COMPLETE, status DRAFT, constraintViolations [] → COMPLETE
     → RFC_SAVE_TEXT 0011 COMPLETE|DRAFT| · then 0001 COMPLETE
     → delete the Data Store entry. Done.
```

PUT path: the human sets `0001` to `REPROCESS` (`0003` keeps the shipment id) → the builder
passes both on in the IDoc and Submit decodes a PUT → Flow 3 locks `0001` → Submit calls
`PUT .../inbound-shipments/{id}` → Poll as above.

Failure path (Amazon rejects the create, class F):

```
4. Flow 4 → POST createInboundShipment → 400
     → Log Exception (Monitor attachment)
     → Classify Error → F
     → Handle Failure: Retry? no → Report Failure: RFC_SAVE_TEXT 0011 ||Submit failed: <message> · then 0001 FAILURE
     → Notify Alert: email to the functional group
     → Park In DLQ: the IDoc goes to SHIPMENT_DLQ01
     → the flow ends normally and the message leaves the queue; Monitor finds it by the delivery number
   The user reads the reason on the delivery, corrects the data and sets 0001 = REPROCESS.
```

Retried path (connection failure, class R):

```
4. Flow 4 → POST createInboundShipment → connection failure (after the adapter tries)
     → Log Exception, Classify Error → R, not the last attempt
     → Handle Failure: Retry? yes → Error End: nothing is written to SAP, no email
5. Flow 8 delivers the message again after the backoff with the same token and finalAttempt=false;
   on the last attempt finalAttempt=true, the error counts as T and follows the failure path above.
```

---

## 9. Design decisions and open points

- **R-STATE, three delivery header texts hold the shipment state.** `0001` action, `0003`
  shipment id, `0011` status (`OpStatus|DocStatus|Reason` on one line) (§5). They sit on the object
  the shipment describes (the delivery), and use the `RFC_SAVE_TEXT` method already proven in the
  delivery fulfillment flow, one text id per call. `0001` mirrors the Inbound Plan action marker;
  `0011` shows Amazon's own status values in SAP. `0001` and `0003` are verified on ED3. Text id `0001` is also used by the MCF outbound accelerator as
  its idempotency marker on sales-order deliveries. The two do not collide, because this feature
  selects only `{{deliveryType}}` (STO) deliveries and the MCF flows work sales-order deliveries.
  All three text ids are configurable so a client can separate them; they must exist in the delivery
  header text procedure on the target system.
- **R-LOCK, the lock is set in Flow 3 after the builder qualifies the delivery.** An orphan
  (`IN_PROGRESS` with no Data Store entry) arises when Flow 3 fails between the lock and the handoff,
  or when Flow 4's failure write cannot reach SAP on the last attempt (Flow 8 then sends a class T email). It is visible in the BTP log, found by the delivery
  number (§7.2). Recovery: a human corrects the data, then either sets `REPROCESS` or clears `0001`.
  When the create succeeded, Submit has already written `0003`, so `REPROCESS` is a PUT against the
  existing shipment. If the `0003` write itself failed right after a successful create, `0003` is
  blank and `REPROCESS` is refused by Flow 4 (R-REPROCESS), so no second shipment is created
  by mistake. The failure text names the shipment id; the operator enters it in `0003` before setting
  `REPROCESS`. When the create produced no shipment, the operator clears `0001` and the next pickup is a
  fresh POST. When the id is unknown (a timeout on the create), the operator checks Seller Central (or
  `listInboundShipments`) for a shipment with `externalReferenceId` = the delivery number: if found,
  enter its id in `0003` and set `REPROCESS`; if not found, clear `0001`.
- **R-REPROCESS, `REPROCESS` means update.** `REPROCESS` is a PUT and needs the shipment id in `0003`.
  With `0003` blank, Flow 2 passes `ACT` = `REPROCESS` and an empty `SID` on in the IDoc. Flow 4 decodes a
  PUT, finds no id and refuses it at the IDoc parse (`REPROCESS needs the shipment id in 0003 ...; clear
  0001 to create a new shipment`), before any Amazon call. The error is inside Flow 4, so Report Failure runs: it writes `0011` with that reason
  and `0001` = `FAILURE` (Appendix E.3a), and Monitor shows the message as Failed under the delivery
  number. `FAILURE` is not picked up again, so the error does not repeat on every tick. Recovery: clear
  `0001` (the next pickup is a fresh POST), or enter the shipment id in `0003` and set `REPROCESS`. The
  Inbound Plan feature applies the same rule to `F01` / `F02`.
- **R-REPROCESS-TIMING, set `REPROCESS` only after a final result.** A delivery whose shipment is still
  tracked by Flow 5 has a Data Store entry. `REPROCESS` at that point makes Flow 4 take the PUT path,
  and its Data Store Write fails on the existing entry (O-8). `REPROCESS` is meant for deliveries that
  ended in `FAILURE`, or are orphaned `IN_PROGRESS` (R-LOCK).
- **R-SUBMIT-ID, Submit writes the shipment id to SAP.** Unlike the Inbound Plan feature, where
  Submit makes no SAP write, Submit writes `0003` right after a successful create. A duplicate
  shipment is costly and shipments have no confirm step to catch it, so the id is in SAP as early
  as possible and every later re-drive is a PUT. The write is on POST only; Submit decodes the
  operation from the action and ids in the IDoc (4.5). After the write, the Data Store step sets `shipmentIdSaved`, which the
  failure reason reads (§7.3).
- **R-TRIGGER, the shipment is created once the delivery is packed; PGI is not required.** Amazon
  needs the cartons and units at create time. Freight identifiers, SCAC and carton tracking are
  operationally required only: when they are missing, the create is accepted with WARNING
  violations, and they can be added on an update before the shipment arrives (dev guide,
  Field Requirements). PGI can therefore follow at any point before Amazon receives the
  shipment. Carrier and tracking on the shipment document (VTTK) can be filled before PGI, so they
  are sent on the create when present. Data that changes in SAP after the create (tracking added
  after the create, a repack, a quantity change) reaches Amazon only when the user sets
  `REPROCESS`, which sends a PUT.
- **R-ONE, one delivery = one shipment = one STO.** A second delivery referencing the same STO
  qualifies like the first; Amazon then rejects or flags the second create. v1 does not detect it in
  SAP. Revisit before supporting split deliveries (1:N shipments is planned by Amazon for a later
  release).
- **R-ERROR, every failure gets a class, the class decides the response, and the delivery number finds it in Monitor.** The rules
  are in §7.3 and Appendix H. The classes are F (a person fixes the data in SAP), T (support) and R (retried). Class R ends Flow 4
  with Error End and the queue delivers the message again; F, T and R on the last attempt write `0011` and `0001` = `FAILURE` once
  (Appendix E.3a), notify and park. The user reads the reason, corrects the data and sets `REPROCESS`, or clears `0001`.
- **R-RETRY, two levels of retry.** The HTTP adapter makes a quick retry (`{{httpRetryOnConnectionFailure}}`, `{{httpRetryIterations}}`,
  `{{httpRetryIntervalSeconds}}`, `{{httpRetryResponseCodes}}`). When the request still fails with a class R error, the shipment queue
  delivers the message again after `{{shipmentJmsRetryInterval}}` minutes, doubling up to `{{shipmentJmsMaxRetryInterval}}`, for
  `{{shipmentJmsRetryCount}}` redeliveries. Poll's retry is the timer.
- **R-IDEMPOTENCY, every attempt of one submission sends the same `x-amzn-idempotency-token`.** The dev guide recommends the header on
  mutating requests and says to reuse the token when retrying a failed request so that the retry is not processed as a duplicate. The
  token is created when the IDoc is queued (Flows 3 and 6), travels in the `PLANMETA` comment (§4.3) and goes on the create and the
  update. A new submission (a `REPROCESS`) gets a new token. What Amazon answers to a repeated create with the same token is not
  verified for shipments (O-6): the Inbound Plan create answers a repeat of the same token and body with the plan id of the first
  call. Until the shipment behaviour is verified, the check in R-LOCK covers a POST whose first request may have reached Amazon.
- **R-ALERT, one notification per outcome, to two groups.** The local process Notify Alert builds the mail with `buildAlertMail.groovy`
  and sends it through a Mail receiver (SMTP with STARTTLS at `{{smtpAddress}}`; user and password from the Security Material alias
  `{{alertCredentialName}}`, default `EmailAlert`). The script sets the headers `CamelMailTo`, `CamelMailFrom` and `CamelEmailSubject`.
  - Class F goes to `{{alertMailToFunctional}}`. Subject: `{{alertSubjectPrefix}} ACTION: delivery <vbeln> - <reason>`. The body gives
    the delivery, the shipment id, the reason (for a constraint, every critical violation), what to do (correct the delivery in SAP,
    then set `0001` to `REPROCESS` when `0003` holds the shipment id, or clear `0001` when no shipment exists) and the Monitor message id.
  - Class T goes to `{{alertMailToTechnical}}`. Subject: `{{alertSubjectPrefix}} TECHNICAL: delivery <vbeln> - <error>`. The body gives
    the delivery, the shipment id, the error (Amazon code and HTTP status when present), the number of attempts and the Monitor message id.
  - An information notice (WARNING violations on a completed shipment) goes to the functional group with the subject prefix `INFO:`. It
    is sent only when `{{alertInfoEnabled}}` is true.
  - No payload goes into an email. `{{alertsEnabled}} = false` turns every email off.
  - SubmitInboundShipment notifies once per submission, when the failure is final (F, T, or the last attempt of R). PollInboundShipment
    notifies once per case: after the mail, a note in the Data Store `{{alertDedupStore}}` is written for 30 days with the entry id
    `<vbeln>_<shipmentId>_<code>_<entry timestamp>` (the terminal outcome, the Amazon error code, `HTTP<status>` or `ERROR`; the
    timestamp of the Data Store entry, which is new for every submission, so a `REPROCESS` that ends the same way is notified again;
    every character other than letters, digits, `_`, `-` and `.` is written as `_`), and the flow skips the email when the note exists. A
    Poll read error of class R is silent until the entry is older than `{{maxShipmentAgeHours}}`, then it is reported as T.
  - Notify Alert has its own Exception Subprocess (log, then end normally), so a mail problem never stops the SAP writeback or the DLQ park.
- **R-DLQ, every final failure of SubmitInboundShipment can be parked, and one parameter says which.** The local process Park In DLQ
  (Prepare DLQ Message, Log Rejection, Send to DLQ) sends the IDoc kept in `Shipment_OriginalBody` to `{{shipmentJmsDlq}}` with the
  headers in 4.6. The classifier sets `parkInDlq` to true when the class of the error is in `{{shipmentDlqClasses}}`, and a router
  in the failure branch tests only that property. The class tested is the one the error was given by the rules: an R that has used its
  last attempt is still R here, although the email and `FAILURE` treat it as T. `F,T,R` (the default) parks every final failure, `T,R`
  parks technical failures and retry-exhausted failures, `R` parks retry-exhausted failures only, `F` parks functional failures only,
  and an empty value parks nothing.
  - Park In DLQ has its own Exception Subprocess (log, then end normally), so a full queue never repeats the SAP write.
  - PollInboundShipment writes nothing to the DLQ.
  - A parked message is a record for support. The way back is `REPROCESS` in SAP, which builds a new IDoc from live SAP data. A later
    handler can read the headers to route a message; it does not resend the old IDoc with its old token.
- **R-MONITOR, the delivery number is the Application Message ID** in Flows 3, 4, 8 and 9 (§7.2). GetInboundShipment runs once per
  shipment, so every poll of a delivery is found by its delivery number.
- **R-IDOC, the canonical IDoc layout needs alignment before the SAP-push path.** The canonical in
  Appendix B uses DELVRY07 segment names
  (`E1EDL25`, `E1EDL26`, `E1EDL28`, `E1EDL37`, `E1EDL44`) with meanings defined for this feature
  (for example `E1EDL37` = shipment header, `E1EDL44` = plan id). That is safe for the BTP path,
  where Flow 2 builds the IDoc and Flow 4 reads it. It is **not** guaranteed to match the standard
  DELVRY07 definition that SAP emits on the push path (Flow 6). **Open point (O-1):** check the
  segment definitions in WE60 on the target system and align the canonical before enabling Flow 6.
- **R-UNITS, carton contents come from VEPO.** Each HU's units are read from VEPO (`MATNR`, `VEMNG`,
  `VEMEH`), so multi-item deliveries and mixed cartons map correctly. When VEPO has no unit rows (the
  HU exists but the item was not packed into it) and the delivery has exactly one carton, that
  carton holds every delivery item (`ET_DELIVERY_ITEM` `MATNR`, `LFIMG`, `MEINS`). With more than one
  carton and no VEPO rows the contents per carton are unknown and the delivery is skipped with
  `HUS_NOT_PACKED`. `amazonSku` = `MATNR`, the
  same mapping the Inbound Plan feature uses for the plan line items (`PRODUCT_IDENTIFIER_INBOUND_
  PLAN_RESTRICTION` otherwise).
- **R-INTERVAL, the delivery interval follows the plan's window rule.**
  `estimatedDeliveryInterval` = the Sunday on or before `LFDAT` to the Saturday six days later, the
  same rule the plan uses for its delivery window, so the shipment falls inside a planned window
  (`DELIVERY_INTERVAL_INBOUND_PLAN_RESTRICTION` otherwise). `shipInterval` = `KODAT` to `WADAT`.
  **Open point (O-2):** "Ship interval must precede delivery interval" is not defined precisely in
  the guide (start before start, or end before start). Validate in sandbox with a WADAT that falls
  inside the delivery week.
- **R-FACILITY, Submit maps the ship-to customer number to the Amazon facility.** The IDoc carries the
  ship-to customer number (`KUNNR`) in `E1ADRM1` WE `PARTN`; Submit pads it to 10 digits and looks it up in
  `{{facilityMap}}` (`0000001187=BNA6`) when it builds the Amazon payload, the way a custom Z-table maps SAP
  customers to external codes. A missing or unmapped customer number fails the submit with a clear
  error. The facility must be the one the STO's inbound plan was created for
  (`DESTINATION_INBOUND_PLAN_RESTRICTION` otherwise), see G.5 and 4.5.
- **R-OPERATION, Submit decodes POST or PUT.** SAP sends the raw delivery action (`0001`), the
  shipment id (`0003`) and the plan id (`F02`); Flow 4 decides the operation (4.5). Flow 2 only
  decides whether the delivery qualifies, so the same rule serves the BTP path and the SAP-push path.
- **R-UNITS-MAP, units are converted.** Amazon accepts only `KILOGRAM` or `POUND` for weight and
  `CENTIMETER` or `INCH` for dimensions (guide `06-errors.md` `INVALID_UNIT_OF_MEASURE`; the sandbox
  returns `400 Unsupported dimension unit: METER`). Each map entry is `SAPUNIT=AMAZONUNIT:factor`;
  Flow 4 multiplies the SAP value by the factor and rounds to 2 decimals. A SAP unit with no entry
  stops the submit with an error naming the HU and the unit.
- **R-RECEIPT, receipt is a separate flow.** Receipt progress arrives on the
  `INBOUND_SHIPMENT_RECEIPT` notification and is handled by the receipt flow, not by Poll.

---

## 10. Build detail: how the appendices are used

The appendices carry the RFC payloads, the canonical IDoc, the mapping and the rules each script applies. The scripts are
in the flow folders under `inbound/iFlows/shipment/`, and the scripts are tested locally with the harness in `inbound/test`. Where a Groovy listing in an appendix differs from
a script file, the script file is the build. Appendix H covers the error classes, the notifications and the DLQ message.

Code conventions carried over from the Inbound Plan build:
- `RFC_READ_TABLE` rows are split on the `|` delimiter with `split('\\|', -1)`, never by fixed offset.
- XML parsing uses `groovy.util.XmlSlurper`.
- Bodies are set as plain `String` (`.toString()` on templates).
- Each Script step's Script Function matches the method name in the file exactly.

---

## Appendix A: RFC read catalog


### A.1 LIKP: candidate deliveries (Flow 1)

```xml
<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>LIKP</QUERY_TABLE>
  <DELIMITER>|</DELIMITER>
  <FIELDS>
    <item><FIELDNAME>VBELN</FIELDNAME></item>
    <item><FIELDNAME>LFART</FIELDNAME></item>
    <item><FIELDNAME>AEDAT</FIELDNAME></item>
  </FIELDS>
  <OPTIONS>
    <item><TEXT>LFART EQ 'NL'</TEXT></item>
    <item><TEXT>AND AEDAT GE '20261021'</TEXT></item>
  </OPTIONS>
</rfc:RFC_READ_TABLE>
```

The date is today minus `{{deliveryLookbackDays}}` in `yyyyMMdd`. Add `AND VSTEL EQ '<x>'` when
`{{shippingPoint}}` is set. Verified on ED3; response rows:

```
0080018941|NL  |20261021
0080018944|NL  |20261023
```

`LFART` comes back padded to 4 characters, so the parse splits on `|` with `-1` and trims every
value. `AEDAT` is the "Date of Last Change". Whether a `0001` text change updates it is open point
O-3.

### A.2 BAPI_DELIVERY_GETLIST: delivery header, items, document flow (Flow 2)

```xml
<rfc:BAPI_DELIVERY_GETLIST xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <IS_DLV_DATA_CONTROL>
    <HEAD_STATUS>X</HEAD_STATUS>
    <HEAD_PARTNER>X</HEAD_PARTNER>
    <ITEM>X</ITEM>
    <ITEM_STATUS>X</ITEM_STATUS>
    <DOC_FLOW>X</DOC_FLOW>
  </IS_DLV_DATA_CONTROL>
  <IT_VBELN>
    <item><SIGN>I</SIGN><OPTION>EQ</OPTION><DELIV_NUMB_LOW>0080018944</DELIV_NUMB_LOW></item>
  </IT_VBELN>
</rfc:BAPI_DELIVERY_GETLIST>
```

Fields used:

| Table | Field | Use |
|---|---|---|
| ET_DELIVERY_HEADER | VBELN, VSTEL, VSBED, KODAT, WADAT, LFDAT, KUNNR | key, ship mode, intervals; `KUNNR` = Ship-To Party (customer number, e.g. `0000001187`), the key of `{{facilityMap}}` |
| ET_DELIVERY_ITEM | POSNR, MATNR, LFIMG, MEINS, WERKS, VGBEL, VGPOS, PSTYV | items (exclude `PSTYV = HUPM`, packaging items); `VGBEL` = STO number; `WERKS` = supplying plant |
| ET_DOCUMENT_FLOW | VBELN where `VBTYP_N = 8` and `POSNV = 000000` | shipment number (TKNUM) |

Parse (Groovy, abbreviated):

```groovy
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper

def Message processData(Message message) {
    def xml = new XmlSlurper().parseText(message.getBody(String))
    def h = xml.ET_DELIVERY_HEADER.item[0]
    def items = xml.ET_DELIVERY_ITEM.item.findAll { it.PSTYV.text().trim() != 'HUPM' }
    def tknum = ''
    xml.ET_DOCUMENT_FLOW.item.each { f ->
        def t = f.VBTYP_N.text().trim()
        if (t == '8' && f.POSNV.text().trim() == '000000') tknum = f.VBELN.text().trim()
    }
    message.setProperty('vsbed',  h.VSBED.text().trim())
    message.setProperty('kodat',  h.KODAT.text().trim())
    message.setProperty('wadat',  h.WADAT.text().trim())
    message.setProperty('lfdat',  h.LFDAT.text().trim())
    message.setProperty('kunnr',  h.KUNNR.text().trim().padLeft(10, '0'))
    message.setProperty('tknum',  tknum)
    message.setProperty('ebeln',  items ? items[0].VGBEL.text().trim() : '')
    message.setProperty('werks',  items ? items[0].WERKS.text().trim() : '')
    return message
}
```

Note: `ET_HU_HEADER` comes back empty even with `HU_HEADER=X`, so HUs are read from
VEKP (A.5), not from this BAPI.

### A.2a EKPO: receiving plant (Flow 2)

Read right after `BAPI_DELIVERY_GETLIST`, keyed on the first delivery item's `VGBEL` (STO number) and
`VGPOS` (STO item). `VGPOS` is 6 digits on the delivery (`000010`) and `EBELP` is 5 (`00010`), so
the request uses the last 5 characters of `VGPOS`.

```xml
<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>EKPO</QUERY_TABLE>
  <DELIMITER>|</DELIMITER>
  <FIELDS>
    <item><FIELDNAME>EBELN</FIELDNAME></item>
    <item><FIELDNAME>EBELP</FIELDNAME></item>
    <item><FIELDNAME>WERKS</FIELDNAME></item>
    <item><FIELDNAME>MATNR</FIELDNAME></item>
    <item><FIELDNAME>MENGE</FIELDNAME></item>
  </FIELDS>
  <OPTIONS>
    <item><TEXT>EBELN EQ '4500022817'</TEXT></item>
    <item><TEXT>AND EBELP EQ '00010'</TEXT></item>
  </OPTIONS>
</rfc:RFC_READ_TABLE>
```

Verified on ED3; response row:

```
4500022817|00010|1200|TG60              |       1.000
```

`WERKS` (field 3) is the receiving plant. Split on `|` with `-1` and trim. No row, or a `WERKS`
other than `{{receivingPlant}}`, gives `qualifies=false` with reason `PLANT_NOT_IN_SCOPE`.

```groovy
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper

def Message processData(Message message) {
    def xml  = new XmlSlurper().parseText(message.getBody(String))
    def rows = xml.DATA.item
    def werks = rows.size() > 0 ? rows[0].WA.text().split('\\|', -1)[2].trim() : ''
    def scope = (message.getProperty('receivingPlant') ?: '').toString().trim()
    message.setProperty('rcvWerks', werks)
    if (werks != scope) {
        message.setProperty('qualifies', 'false')
        message.setProperty('reason', 'PLANT_NOT_IN_SCOPE')
    }
    return message
}
```

A delivery has one ship-to, so all its items go to the same receiving plant and the first item is
enough. The plant is used for the scope check only; the Amazon facility comes from `KUNNR` (4.5).

### A.3 VTTK: shipment document (carrier, tracking, route)

```xml
<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>VTTK</QUERY_TABLE>
  <DELIMITER>|</DELIMITER>
  <FIELDS>
    <item><FIELDNAME>TKNUM</FIELDNAME></item>
    <item><FIELDNAME>TDLNR</FIELDNAME></item>
    <item><FIELDNAME>EXTI1</FIELDNAME></item>
    <item><FIELDNAME>VSART</FIELDNAME></item>
    <item><FIELDNAME>ROUTE</FIELDNAME></item>
  </FIELDS>
  <OPTIONS><item><TEXT>TKNUM EQ '0000001455'</TEXT></item></OPTIONS>
</rfc:RFC_READ_TABLE>
```

Parse with `split('\\|', -1)`: `tdlnr` (carrier vendor), `exti1` (tracking for SPD / PRO for
FTL/LTL), `vsart`, `route`. VTTK on ED3 has no bill of lading or seal number field, so
`E1EDL37-BOLNR` and `E1EDL37-SIGNN` stay blank and the payload omits `billOfLading` and
`sealNumber`. When the
delivery has no shipment document (`tknum` blank), these stay blank and Amazon returns the matching
WARNING (`MISSING_TRACKING_NUMBER` / `MISSING_PRO_NUMBER` / ...), so the delivery ends as
`COMPLETE` with the warning in the reason of `0011`.

### A.4 LFA1: carrier SCAC

```xml
<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>LFA1</QUERY_TABLE>
  <DELIMITER>|</DELIMITER>
  <FIELDS>
    <item><FIELDNAME>LIFNR</FIELDNAME></item>
    <item><FIELDNAME>NAME1</FIELDNAME></item>
    <item><FIELDNAME>SCACD</FIELDNAME></item>
  </FIELDS>
  <OPTIONS><item><TEXT>LIFNR EQ 'CEP-CR-02'</TEXT></item></OPTIONS>
</rfc:RFC_READ_TABLE>
```

Sample row: `CEP-CR-02 |UPS|`. SCAC = `SCACD` when set; otherwise `{{scacMap}}[NAME1.toUpperCase()]`;
otherwise blank. A blank SCAC on SPD means no `trackingDetails` is sent (an incomplete
`trackingDetails` is a 400), see C.3.

### A.5 VEKP: handling units

```xml
<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>VEKP</QUERY_TABLE>
  <DELIMITER>|</DELIMITER>
  <FIELDS>
    <item><FIELDNAME>VENUM</FIELDNAME></item>
    <item><FIELDNAME>EXIDV</FIELDNAME></item>
    <item><FIELDNAME>BRGEW</FIELDNAME></item>
    <item><FIELDNAME>GEWEI</FIELDNAME></item>
    <item><FIELDNAME>LAENG</FIELDNAME></item>
    <item><FIELDNAME>BREIT</FIELDNAME></item>
    <item><FIELDNAME>HOEHE</FIELDNAME></item>
    <item><FIELDNAME>MEABM</FIELDNAME></item>
    <item><FIELDNAME>UEVEL</FIELDNAME></item>
  </FIELDS>
  <OPTIONS><item><TEXT>VPOBJKEY EQ '0080018944'</TEXT></item></OPTIONS>
</rfc:RFC_READ_TABLE>
```

Sample row: `0000003915|00513005670000006335|3.000 |KG |1.000 |2.000 |3.000 |   |`.

Each row is one HU: `venum` → `referenceId`, `exidv` → SSCC, `brgew`/`gewei` → weight,
`laeng`/`breit`/`hoehe`/`meabm` → dimensions, `uevel` → parent HU (`VENUM` of the HU it sits in).

Classification:
- `UEVEL` blank and the HU has child HUs → **pallet**.
- Any other HU → **carton**; when `UEVEL` is set, `parentReferenceId` = that parent `VENUM`.
- `SMALL_PARCEL`: every HU is a carton and `parentReferenceId` is not sent (SPD does not allow
  pallets; `INVALID_PACKING_STRUCTURE` otherwise).

Lessons: `MATNR` is not on VEKP; filter by `VPOBJKEY` = delivery number; `MEABM` can be blank
(→ `{{defaultDimUnit}}`, G.6). On ED3 it is blank for HU `0000003915`.

### A.6 VEPO: units packed in each HU

```xml
<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>VEPO</QUERY_TABLE>
  <DELIMITER>|</DELIMITER>
  <FIELDS>
    <item><FIELDNAME>VENUM</FIELDNAME></item>
    <item><FIELDNAME>MATNR</FIELDNAME></item>
    <item><FIELDNAME>VEMNG</FIELDNAME></item>
    <item><FIELDNAME>VEMEH</FIELDNAME></item>
  </FIELDS>
  <OPTIONS>
    <item><TEXT>VENUM EQ '0000003915'</TEXT></item>
  </OPTIONS>
</rfc:RFC_READ_TABLE>
```

For several HUs add one `OPTIONS` row per HU joined with `OR` (`OR VENUM EQ '...'`). Sample row:
`0000003915|TG60|1.000|ST`. Rows with an empty `MATNR` are HU-in-HU entries and are skipped (the
nesting comes from VEKP `UEVEL`). Lessons: the fields are `VEMNG`/`VEMEH`, not `MENGE`/`MEINS`;
`CHARG` is not on VEPO.

No unit rows (`<DATA/>`) means the HU was created without packing the item (seen on ED3 for HU
`0000003915` of delivery `0080018944`). A carton is an HU that is not the `UEVEL` parent of another HU.
One carton: its `E1EDL26` rows come from the delivery items (`VENUM` = the carton, `MATNR`, `VEMNG` =
`LFIMG`, `VEMEH` = `MEINS`). More than one carton: `qualifies = false`, reason `HUS_NOT_PACKED`, and the
Router after the VEPO step goes to the response.

### A.7 RFC_READ_TEXT: delivery state and STO plan texts

Delivery texts: one call reads `0001` (action) and `0003` (shipment id), the same way the Inbound
Plan builder reads F01 and F02 together:

```xml
<rfc:RFC_READ_TEXT xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <TEXT_LINES>
    <item>
      <TDOBJECT>VBBK</TDOBJECT>
      <TDNAME>0080018944</TDNAME>
      <TDID>0001</TDID>
      <TDSPRAS>E</TDSPRAS>
    </item>
    <item>
      <TDOBJECT>VBBK</TDOBJECT>
      <TDNAME>0080018944</TDNAME>
      <TDID>0003</TDID>
      <TDSPRAS>E</TDSPRAS>
    </item>
  </TEXT_LINES>
</rfc:RFC_READ_TEXT>
```

Each text is one line. No text, or an empty line, = blank.

STO plan texts: the same call with `TDOBJECT = EKKO`, `TDNAME = ebeln` and two items, `TDID = F01`
and `TDID = F02` (as in the Inbound Plan feature, Appendix A.4 there). F01 must be
`COMPLETE` (the value PollInboundPlan writes); F02 is the plan id. Lesson: `TDID` is at most 4 characters.

### A.8 T001W + ADRC: origin address

The same reads and parsers as the Inbound Plan feature (Plan Appendix A.5 and A.6; here `10_ParseT001wPlant.groovy` and
`11_ParseAdrcAddress.groovy`), keyed on the delivery item's `WERKS`, the supplying plant. ADRC rows are split on `|` with `-1`. Fallbacks: `NAME1`/`CITY1` blank → T001W `NAME1`;
`REGION` blank → `{{defaultRegion}}`.

### A.9 Gotchas

| Table / call | Wrong | Right |
|---|---|---|
| BAPI_DELIVERY_GETLIST | `ET_HU_HEADER` for HUs | VEKP by `VPOBJKEY` |
| VEKP | `MATNR` | not on VEKP, use VEPO |
| VEPO | `MENGE`, `MEINS`, `CHARG` | `VEMNG`, `VEMEH`; no batch on VEPO |
| RFC_READ_TEXT | `TDID = REF_1` | max 4 characters (`F02`, `0001`) |
| T001W | `TELF1` | not on T001W (phone, tech debt G.1) |
| BAPI_ADDRESSORG_GETDETAIL | for the plant address | fails with AM 164; use T001W + ADRC |
| Delivery item | packaging item `PSTYV = HUPM` | excluded from units |
| PGI | packaging item with a quantity | set the delivery quantity of the packaging item to 0 so PGI can post |

---

## Appendix B: Delivery IDoc canonical (DELVRY07 / DESADV)

*The layout is defined by this feature (R-IDOC). Units come from VEPO per HU (one `E1EDL26` per VEPO row; a single unpacked carton
takes its rows from the delivery items, A.6); there is one `E1EDL28` per delivery item; the action and ids are carried in
`E1EDL44` as they are in SAP.*

### B.1 Control record

| Field | Value |
|---|---|
| `IDOCTYP` | DELVRY07 |
| `MESTYP` | DESADV |
| `DOCNUM` | `BTP_<vbeln>` on the BTP path |
| `DIRECT` | 1 |
| `CREDAT` / `CRETIM` | build time |

### B.2 Segment hierarchy

```
EDI_DC40                         control record
E1EDL20   delivery header        VBELN, VSTEL, VSBED, SHIPMODE, KODAT, WADAT, LFDAT, TKNUM
E1ADRM1   PARVW=LF               origin: NAME1, STRAS, ORT01, PSTLZ, REGIO, LAND1, TELF1
E1ADRM1   PARVW=WE               destination: PARTN=ship-to customer KUNNR, LIFNR=receiving plant (info), LAND1, KNREF=marketplaceId
E1EDL41   QUALF=15 / 02          BELNR = shipment number (TKNUM) / STO number (VGBEL)
E1EDL44   QUALF=PID              BELNR = Amazon plan id (STO F02)
E1EDL44   QUALF=ACT              BELNR = delivery action 0001 as in SAP (blank or REPROCESS)
E1EDL44   QUALF=SID              BELNR = delivery text 0003 as in SAP (Amazon shipment id, may be empty)
E1EDL37   shipment header        TKNUM, VSART, TDLNR, EXTI1, BOLNR, SIGNN, SCACD
E1EDL28   per delivery item      POSNR, MATNR, LFIMG, MEINS, WERKS, VGBEL, VGPOS
E1EDL25   per HU                 VENUM, EXIDV, BRGEW, GEWEI, LAENG, BREIT, HOEHE, MEABM, UEVEL, HUTYP
E1EDL26   per VEPO row (A.6)     VENUM, MATNR, VEMNG, VEMEH
```

`HUTYP` (`PALLET` / `CARTON`) is set by the builder from the A.5 classification, so Submit does not
re-derive the hierarchy.

### B.3 Example (delivery 0080018944, SPD, one carton)

```xml
<DELVRY07>
  <IDOC BEGIN="1">
    <EDI_DC40 SEGMENT="1">
      <TABNAM>EDI_DC40</TABNAM><DOCNUM>BTP_0080018944</DOCNUM><IDOCTYP>DELVRY07</IDOCTYP>
      <MESTYP>DESADV</MESTYP><DIRECT>1</DIRECT><CREDAT>20261028</CREDAT><CRETIM>100000</CRETIM>
    </EDI_DC40>
    <E1EDL20 SEGMENT="1">
      <VBELN>0080018944</VBELN><VSTEL>1300</VSTEL><VSBED>02</VSBED><SHIPMODE>SMALL_PARCEL</SHIPMODE>
      <KODAT>20261028</KODAT><WADAT>20261030</WADAT><LFDAT>20261102</LFDAT>
      <TKNUM>0000001455</TKNUM>
    </E1EDL20>
    <E1ADRM1 SEGMENT="1">
      <PARVW>LF</PARVW><NAME1>Frankfurt</NAME1><STRAS>Theodor-Stern-Kai 2</STRAS>
      <ORT01>Frankfurt</ORT01><PSTLZ>60596</PSTLZ><REGIO>HE</REGIO><LAND1>DE</LAND1><TELF1></TELF1>
    </E1ADRM1>
    <E1ADRM1 SEGMENT="2">
      <PARVW>WE</PARVW><PARTN>0000001187</PARTN><LIFNR>1200</LIFNR><LAND1>US</LAND1><KNREF>ATVPDKIKX0DER</KNREF>
    </E1ADRM1>
    <E1EDL41 SEGMENT="1"><QUALF>15</QUALF><BELNR>0000001455</BELNR></E1EDL41>
    <E1EDL41 SEGMENT="2"><QUALF>02</QUALF><BELNR>4500022817</BELNR></E1EDL41>
    <E1EDL44 SEGMENT="1"><QUALF>PID</QUALF><BELNR>PLAN_ID</BELNR></E1EDL44>
    <E1EDL44 SEGMENT="2"><QUALF>ACT</QUALF><BELNR></BELNR></E1EDL44>
    <E1EDL44 SEGMENT="3"><QUALF>SID</QUALF><BELNR></BELNR></E1EDL44>
    <E1EDL37 SEGMENT="1">
      <TKNUM>0000001455</TKNUM><VSART>01</VSART><TDLNR>CEP-CR-02</TDLNR>
      <EXTI1>1435678</EXTI1><BOLNR></BOLNR><SIGNN></SIGNN><SCACD>UPSN</SCACD>
    </E1EDL37>
    <E1EDL28 SEGMENT="1">
      <POSNR>000001</POSNR><MATNR>TG60</MATNR><LFIMG>1.000</LFIMG><MEINS>ST</MEINS>
      <WERKS>1300</WERKS><VGBEL>4500022817</VGBEL><VGPOS>000010</VGPOS>
    </E1EDL28>
    <E1EDL25 SEGMENT="1">
      <VENUM>0000003915</VENUM><EXIDV>00513005670000006335</EXIDV>
      <BRGEW>3.000</BRGEW><GEWEI>KG</GEWEI>
      <LAENG>1.000</LAENG><BREIT>2.000</BREIT><HOEHE>3.000</HOEHE><MEABM>CM</MEABM>
      <UEVEL></UEVEL><HUTYP>CARTON</HUTYP>
    </E1EDL25>
    <E1EDL26 SEGMENT="1">
      <VENUM>0000003915</VENUM><MATNR>TG60</MATNR><VEMNG>1.000</VEMNG><VEMEH>ST</VEMEH>
    </E1EDL26>
  </IDOC>
</DELVRY07>
```

### B.4 Action and ids (decoded in Flow 4)

The IDoc carries the SAP values as they are. Flow 4 decodes the operation (4.5):

| `E1EDL44 ACT` (`0001`) | `E1EDL44 SID` (`0003`) | Flow 4 decodes | Result |
|---|---|---|---|
| blank | blank | POST | create |
| blank | `<id>` | error | a shipment is already recorded; Flow 2 does not send this case, and on the push path Flow 4 refuses it |
| `REPROCESS` | `<id>` | PUT | update that shipment |
| `REPROCESS` | blank | error | `REPROCESS needs the shipment id in 0003` (R-REPROCESS) |
| any other value | any | error | `ACT must be blank or REPROCESS` |

`E1EDL44 PID` (the plan id from the STO `F02`) is needed for both operations, because the payload carries
the plan id. A missing `PID` is an error.

On the SAP-push path, the SAP output populates the same three segments.

### B.5 Builder

The builder follows `07_BuildIdocXml.groovy` from the Inbound Plan Flow 2: a `groovy.xml.MarkupBuilder`
over the collected properties (`hus`, `hupos`, `items`, address, carrier), with every value escaped
by the builder. The HU list and VEPO rows are passed as JSON properties between the parse steps
(`JsonOutput.toJson` / `JsonSlurper`), not as Groovy objects.

---

## Appendix C: IDoc → Amazon createInboundShipment JSON

### C.1 Field mapping

| IDoc | Amazon field | Sample |
|---|---|---|
| E1EDL20-VBELN | `externalReferenceId` | 0080018944 |
| E1EDL44 PID | `planId` | PLAN_ID |
| E1EDL20-SHIPMODE | `shipMode` | SMALL_PARCEL |
| E1EDL20-KODAT | `shipInterval.startTime` | 2026-10-28T00:00:00Z |
| E1EDL20-WADAT | `shipInterval.endTime` | 2026-10-30T00:00:00Z |
| E1EDL20-LFDAT → Sunday on/before | `estimatedDeliveryInterval.startTime` | 2026-11-01T00:00:00Z |
| E1EDL20-LFDAT → Saturday after that Sunday | `estimatedDeliveryInterval.endTime` | 2026-11-07T00:00:00Z |
| E1ADRM1 LF NAME1 / STRAS / ORT01 / PSTLZ / REGIO / LAND1 | `origin.address` name / addressLine1 / city / postalCode / stateOrProvinceCode / countryCode | Frankfurt, ... |
| E1ADRM1 LF TELF1, else `{{defaultPhoneNumber}}` | `origin.address.phoneNumber` | 5101234567 |
| E1ADRM1 WE PARTN (ship-to customer `KUNNR`) → `{{facilityMap}}` | `destinationLocation.amazonFacility.facilityId` | 0000001187 → BNA6 |
| E1ADRM1 WE LAND1 / KNREF | `destinationLocation.amazonFacility.countryCode` / `marketplaceId` | US / ATVPDKIKX0DER |
| (constant) | `containsStackedPallets` | false |
| E1EDL25 (`HUTYP=PALLET`) | `pallets[]` | |
| E1EDL25 (`HUTYP=CARTON`) | `cartons[]` | |
| E1EDL25-VENUM | `referenceId` | 0000003915 |
| E1EDL25-UEVEL (cartons, not SPD) | `cartons[].parentReferenceId` | |
| E1EDL25-EXIDV | `scannableIdentifiers[0]` `{ type: "SSCC", value }` | 00513005670000006335 |
| E1EDL25-BRGEW × factor / GEWEI → `{{weightUnitMap}}` | `weight` `{ value, unit }` | 3.00 KILOGRAM |
| E1EDL25-LAENG / BREIT / HOEHE × factor / MEABM → `{{dimUnitMap}}` | `dimensions` `{ length, width, height, unit }` | 1, 2, 3 CENTIMETER |
| E1EDL26-MATNR | `cartons[].units[].productIdentifier.amazonSku` | TG60 |
| E1EDL26-VEMNG / VEMEH → `{{uomMap}}` | `cartons[].units[].amount` `{ value, unit }` | 1.0 EACH |
| E1EDL37-SCACD | SPD: `cartons[].trackingDetails.standardCarrierAlphaCode`; FTL/LTL: `freightDetails.standardCarrierAlphaCode` | UPSN |
| E1EDL37-EXTI1 | SPD: `cartons[].trackingDetails.trackingId`; FTL/LTL: `freightDetails.proNumber` | 1435678 |
| E1EDL37-BOLNR | `freightDetails.billOfLading` (FTL/LTL) | |
| E1EDL37-SIGNN | `freightDetails.sealNumber` (FTL only) | |

### C.2 Ship mode

The builder (Flow 2) maps `VSBED` through `{{shipModeMap}}` to `FULL_TRUCK_LOAD`,
`LESS_THAN_TRUCK_LOAD` or `SMALL_PARCEL` (the UIB `ShipMode` enum) and carries the result in
`E1EDL20-SHIPMODE`, next to the raw `VSBED`. Submit uses `SHIPMODE` as is, so the map is configured
in one flow only. An unmapped `VSBED` fails the build with a clear error instead of defaulting,
because a wrong ship mode changes which freight fields are valid.

### C.3 Freight and tracking rules

| Ship mode | Rule |
|---|---|
| `SMALL_PARCEL` | No `pallets`. `freightDetails` = `{}`. Per carton, `trackingDetails` = `{ standardCarrierAlphaCode, trackingId }` only when **both** are present; otherwise omit `trackingDetails` (an incomplete object is a 400; a missing one is the `MISSING_TRACKING_NUMBER` WARNING) |
| `LESS_THAN_TRUCK_LOAD` | `freightDetails` = SCAC, `proNumber`, `billOfLading`; blank values are omitted |
| `FULL_TRUCK_LOAD` | as LTL plus `sealNumber` |

**SPD tracking per carton.** VTTK `EXTI1` is one value per shipment document. With one carton it is
that carton's tracking id. With several cartons, sending the same id on each carton returns
`DUPLICATE_TRACKING_NUMBER` (WARNING). Per-carton tracking needs a per-HU source (tech debt G.3).

### C.4a Parse the IDoc (Flow 4)

Reads the IDoc into properties: header fields, LF/WE partners (WE `PARTN` = `KUNNR`, padded to 10 digits →
`{{facilityMap}}` → `facilityId`), `E1EDL44` (PID, ACT, SID; decoded to `operation` as in B.4),
`E1EDL37`, and the `E1EDL25`/`E1EDL26` lists. Uses `groovy.util.XmlSlurper`; same structure as the
Inbound Plan `01_ParseIdoc.groovy`.

### C.4 Payload assembly (Flow 4)

```groovy
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.text.SimpleDateFormat
import java.util.Calendar

def Message processData(Message message) {
    def p = { k -> (message.getProperty(k) ?: '').toString().trim() }
    def hus   = new JsonSlurper().parseText(p('husJson') ?: '[]')     // from C.4a
    def hupos = new JsonSlurper().parseText(p('huposJson') ?: '[]')
    def weightMap = parseUnitMap(p('weightUnitMap'))   // KG=KILOGRAM:1 -> [KG: [unit, factor]]
    def dimMap    = parseUnitMap(p('dimUnitMap'))
    def uomMap    = parseMap(p('uomMap'))
    def shipMode  = p('shipMode')
    def spd       = shipMode == 'SMALL_PARCEL'
    def scac = p('scacd'); def exti1 = p('exti1')

    def container = { h ->
        def c = [ referenceId: h.venum ]
        if (h.exidv) c.scannableIdentifiers = [[ type: 'SSCC', value: h.exidv ]]
        if (h.brgew) {
            def wu = unit(weightMap, h.gewei, 'weight', h.venum)      // throws when unmapped
            c.weight = [ value: conv(h.brgew, wu.factor), unit: wu.unit ]
        }
        if (h.laeng) {
            def du = unit(dimMap, h.meabm ?: p('defaultDimUnit'), 'dimension', h.venum)
            c.dimensions = [ length: conv(h.laeng, du.factor), width: conv(h.breit, du.factor),
                             height: conv(h.hoehe, du.factor), unit: du.unit ]
        }
        return c
    }

    def pallets = spd ? [] : hus.findAll { it.hutyp == 'PALLET' }.collect { container(it) }
    def cartons = hus.findAll { spd || it.hutyp == 'CARTON' }.collect { h ->
        def c = container(h)
        if (!spd && h.uevel) c.parentReferenceId = h.uevel
        c.units = hupos.findAll { it.venum == h.venum }.collect { u ->
            [ productIdentifier: [ amazonSku: u.matnr ],
              amount: [ value: (u.vemng as BigDecimal), unit: uomMap[u.vemeh] ?: 'EACH' ] ]
        }
        if (spd && scac && exti1) c.trackingDetails = [ standardCarrierAlphaCode: scac, trackingId: exti1 ]
        return c
    }

    def freight = [:]
    if (!spd) {
        if (scac)          freight.standardCarrierAlphaCode = scac
        if (exti1)         freight.proNumber   = exti1
        if (p('bolnr'))    freight.billOfLading = p('bolnr')
        if (shipMode == 'FULL_TRUCK_LOAD' && p('signn')) freight.sealNumber = p('signn')
    }

    def body = [
        externalReferenceId: p('vbeln'),
        planId: p('planId'),
        shipMode: shipMode,
        containsStackedPallets: false,
        freightDetails: freight,
        shipInterval: [ startTime: iso(p('kodat')), endTime: iso(p('wadat')) ],
        estimatedDeliveryInterval: [ startTime: sundayBefore(p('lfdat')), endTime: saturdayAfter(p('lfdat')) ],
        origin: [ address: [
            name: p('addrName'), addressLine1: p('addrStreet'), city: p('addrCity'),
            postalCode: p('addrZip'), stateOrProvinceCode: p('addrRegion'), countryCode: p('addrCountry'),
            phoneNumber: p('addrPhone') ?: p('defaultPhoneNumber') ] ],
        destinationLocation: [ amazonFacility: [
            facilityId: p('facilityId'), countryCode: p('facilityCountry'), marketplaceId: p('marketplaceId') ] ],
        cartons: cartons
    ]
    if (pallets) body.pallets = pallets

    message.setBody(JsonOutput.toJson(body).toString())
    message.setHeader('Content-Type', 'application/json')
    return message
}

def Map parseMap(String s) {   // "KG=KILOGRAM,LB=POUND"
    (s ?: '').split(',').findAll { it.contains('=') }.collectEntries { e ->
        def kv = e.split('=', 2); [(kv[0].trim()): kv[1].trim()] }
}
def String iso(String d) { def x = d.replace('-', ''); "${x[0..3]}-${x[4..5]}-${x[6..7]}T00:00:00Z".toString() }
def Calendar cal(String d) { def c = Calendar.getInstance(TimeZone.getTimeZone('UTC'))
    c.setTime(new SimpleDateFormat('yyyyMMdd').parse(d.replace('-', ''))); c }
def String fmt(Calendar c) { String.format('%04d-%02d-%02dT00:00:00Z', c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DATE)) }
def String sundayBefore(String d) { def c = cal(d); while (c.get(Calendar.DAY_OF_WEEK) != Calendar.SUNDAY) c.add(Calendar.DATE, -1); fmt(c) }
def String saturdayAfter(String d) { def c = cal(d); while (c.get(Calendar.DAY_OF_WEEK) != Calendar.SUNDAY) c.add(Calendar.DATE, -1); c.add(Calendar.DATE, 6); fmt(c) }
```

### C.5 Endpoints

| Operation | Method + path | Headers | Response |
|---|---|---|---|
| createInboundShipment | `POST {{spapiInboundShipmentsUrl}}` | config id, access token | `202 { id }` |
| updateInboundShipment | `PUT {{spapiInboundShipmentsUrl}}/{id}` | config id, access token | `202 { id }` |
| getInboundShipment | `GET {{spapiInboundShipmentsUrl}}/{id}` | config id, access token | `200` shipment |

### C.6 Example payload (delivery 0080018944, SPD)

```json
{
  "externalReferenceId": "0080018944",
  "planId": "PLAN_ID",
  "shipMode": "SMALL_PARCEL",
  "containsStackedPallets": false,
  "freightDetails": {},
  "shipInterval": { "startTime": "2026-10-28T00:00:00Z", "endTime": "2026-10-30T00:00:00Z" },
  "estimatedDeliveryInterval": { "startTime": "2026-11-01T00:00:00Z", "endTime": "2026-11-07T00:00:00Z" },
  "origin": { "address": {
    "name": "Frankfurt", "addressLine1": "Theodor-Stern-Kai 2", "city": "Frankfurt",
    "postalCode": "60596", "stateOrProvinceCode": "HE", "countryCode": "DE",
    "phoneNumber": "5101234567" } },
  "destinationLocation": { "amazonFacility": {
    "facilityId": "BNA6", "countryCode": "US", "marketplaceId": "ATVPDKIKX0DER" } },
  "cartons": [ {
    "referenceId": "0000003915",
    "scannableIdentifiers": [ { "type": "SSCC", "value": "00513005670000006335" } ],
    "weight": { "value": 3.0, "unit": "KILOGRAM" },
    "dimensions": { "length": 1.00, "width": 2.00, "height": 3.00, "unit": "CENTIMETER" },
    "units": [ { "productIdentifier": { "amazonSku": "TG60" }, "amount": { "value": 1.0, "unit": "EACH" } } ],
    "trackingDetails": { "standardCarrierAlphaCode": "UPSN", "trackingId": "1435678" }
  } ]
}
```

This payload has not been sent to Amazon yet. The first sandbox run validates it (open point O-2).

---

## Appendix D: PollInboundShipment logic

These steps run in GetInboundShipment, once per shipment.

### D.1 Evaluator

```groovy
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonSlurper

def Message processData(Message message) {
    def s       = new JsonSlurper().parseText(message.getBody(String))
    def opSt    = (s.operation?.status ?: '').toString()
    def status  = (s.status ?: '').toString()
    def vs      = (s.constraintViolations ?: []) as List
    def ageH    = (message.getProperty('ageHours') ?: 0) as long
    def maxH    = (message.getProperty('maxShipmentAgeHours') ?: 6) as long
    def crit    = vs.findAll { it.severity == 'CRITICAL' }
    def warn    = vs.findAll { it.severity == 'WARNING' }

    def outcome, action = '', reason = ''
    if (opSt == 'IN_PROGRESS' && ageH < maxH) { outcome = 'NOT_READY' }
    else if (opSt == 'IN_PROGRESS')           { outcome = 'TIMEOUT';    action = 'FAILURE'
                                                reason  = "Timed out: operation not complete within ${maxH}h" }
    else if (opSt == 'FAILED')                { outcome = 'OP_FAILED';  action = 'FAILURE'
                                                reason  = 'Amazon operation failed' }
    else if (opSt == 'COMPLETE' && crit)      { outcome = 'CONSTRAINT'; action = 'FAILURE'
                                                reason  = summary(crit + warn) }
    else if (opSt == 'COMPLETE')              { outcome = 'COMPLETE';   action = 'COMPLETE'
                                                reason  = warn ? summary(warn) : '' }
    else                                      { outcome = 'NOT_READY' }

    message.setProperty('shipmentOutcome', outcome)
    message.setProperty('wbAction',    action)
    message.setProperty('wbOpStatus',  opSt)
    message.setProperty('wbDocStatus', status)
    message.setProperty('wbReason',    reason.toString())   // fitted to the line in E.4
    return message
}

def String summary(List v) {
    def first = "${v[0].severity} ${v[0].code}: ${v[0].message}"
    (v.size() == 1 ? first : "${v.size()} CONSTRAINTS; 1st ${first}").toString()
}
```


### D.2 Outcome → writeback

| `shipmentOutcome` | `0001` | `0011` (`OpStatus\|DocStatus\|Reason`) | Delete entry |
|---|---|---|---|
| NOT_READY | (no write) | (no write) | no |
| COMPLETE | `COMPLETE` | `COMPLETE\|<status>\|` or `...\|<warning summary>` | yes |
| CONSTRAINT | `FAILURE` | `COMPLETE\|<status>\|<violation summary>` | yes |
| OP_FAILED | `FAILURE` | `FAILED\|<status>\|Amazon operation failed` | yes |
| TIMEOUT | `FAILURE` | `IN_PROGRESS\|<status>\|Timed out: ...` | yes |

Router: one condition route, `${property.shipmentOutcome} = 'COMPLETE' or ${property.shipmentOutcome}
= 'CONSTRAINT' or ${property.shipmentOutcome} = 'OP_FAILED' or ${property.shipmentOutcome} = 'TIMEOUT'`,
goes to the writeback. The default route ends with no write, so `NOT_READY`, or any other value, keeps
the entry for the next tick (the same shape as the Inbound Plan Poll router).

### D.3 Failure matrix

| Failure | Effect |
|---|---|
| 401 / 429 / 5xx on GET | entry kept, retried next tick |
| GET returns 404 for the shipment id | exception; entry kept and visible in the log. Resolve by hand (delete the entry, set `REPROCESS`) |
| RFC fault on any `RFC_SAVE_TEXT` call | that call rolled back by the adapter; the later steps do not run (a fault on `0011` skips `0001` and the Delete); entry kept; both texts rewritten next tick |
| Malformed entry | the whole Select fails (G.2) |

---

## Appendix E: SAP writeback (RFC_SAVE_TEXT on VBBK)

RFC receiver: destination `{{eccRfcDestination}}`, **Transaction Commit = 1** (same as the delivery
fulfillment flow). `TDNAME` = delivery number padded to 10. One call per text id; each call sends
one line.

### E.1 Lock (Flow 3)

One call: `0001` = `IN_PROGRESS`.

```xml
<rfc:RFC_SAVE_TEXT xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <HEADER>
    <TDOBJECT>VBBK</TDOBJECT>
    <TDNAME>0080018944</TDNAME>
    <TDID>0001</TDID>
    <TDSPRAS>E</TDSPRAS>
  </HEADER>
  <TEXT_LINES>
    <item>
      <TDOBJECT>VBBK</TDOBJECT><TDNAME>0080018944</TDNAME><TDID>0001</TDID><TDSPRAS>E</TDSPRAS>
      <TDFORMAT>*</TDFORMAT><TDLINE>IN_PROGRESS</TDLINE>
    </item>
  </TEXT_LINES>
</rfc:RFC_SAVE_TEXT>
```

### E.2 Shipment id (Flow 4, POST only)

One call right after the `202`: `0003` = the shipment id.

```xml
<rfc:RFC_SAVE_TEXT xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <HEADER>
    <TDOBJECT>VBBK</TDOBJECT><TDNAME>0080018944</TDNAME><TDID>0003</TDID><TDSPRAS>E</TDSPRAS>
  </HEADER>
  <TEXT_LINES>
    <item>
      <TDOBJECT>VBBK</TDOBJECT><TDNAME>0080018944</TDNAME><TDID>0003</TDID><TDSPRAS>E</TDSPRAS>
      <TDFORMAT>*</TDFORMAT><TDLINE>7fccf273-4b45-4be9-8931-4b56de1b94d5</TDLINE>
    </item>
  </TEXT_LINES>
</rfc:RFC_SAVE_TEXT>
```

### E.3 Poll result (Flow 5)

Two calls in this order: `0011`, then `0001`. Example, a COMPLETE shipment with one warning:

| Text | Line |
|---|---|
| `0011` | `COMPLETE\|DRAFT\|WARNING MISSING_PRO_NUMBER: PRO number missing` |
| `0001` | `COMPLETE` |

Palette: two steps in sequence, each a Script step (E.4), a Content Modifier that sets `title`, a
`logMessage` Script step, and a **Request-Reply** to its own RFC receiver with Transaction Commit:
`buildResultStatus` → title `SAPWriteStatus` → log → `RFC_SAVE_TEXT` `0011`, then
`buildResultAction` → title `SAPWriteAction` → log → `RFC_SAVE_TEXT` `0001`. The Data Store **Delete** runs once, after the second
call.

### E.3a Final submit error (Flow 4)

The Exception Subprocess of Flow 4 runs `Log Exception`, `Classify Error`, then a Process Call to the local process **Handle Failure**.
For class F, class T and class R on the last attempt, Handle Failure calls the local process **Report Failure**, then
Notify Alert and Park In DLQ (§7.3). Report Failure makes the two writes of E.3, in the same order:

| Step | Palette element | Detail |
|---|---|---|
| Prepare Failure | Script, Script Function `prepareFailure` | sets `wbOpStatus` and `wbDocStatus` blank, `wbReason`, `wbAction` = `FAILURE` |
| Title + Log | Content Modifier `title` = `SAPWriteStatus`, `logMessage` | |
| Write `0011` | Script `buildResultStatus`, then Request-Reply to the RFC receiver | `\|\|Submit failed: ...` |
| Title + Log | Content Modifier `title` = `SAPWriteAction`, `logMessage` | |
| Write `0001` | Script `buildResultAction`, then Request-Reply to the RFC receiver | `FAILURE` |

Report Failure has its own Exception Subprocess (`Log Exception`, then `Error End`). A failed write
is logged there and ends Flow 4 with the write error, so the queue retries the message like class R; the original error is already
logged by the first `Log Exception`, so Monitor shows both. The reason is the exception message, cut to the room
left on the 132-character line by `buildResultStatus`; after a successful POST create it names the
shipment id and says whether `0003` holds it (`prepareFailure`, file `06_PrepareFailure.groovy`, reads
the property `shipmentIdSaved` that `05_BuildDataStoreEntry.groovy` sets on a POST; §7.3).

### E.4 Writeback builder (Flow 3, 4 and 5)

One file, `02_WritebackBuilder.groovy` in Flow 3 and `04_WritebackBuilder.groovy` in Flows 4 and 5
(identical content). Each Script step picks its call with the **Script Function**:

| Script Function | Flow | Writes |
|---|---|---|
| `buildLock` | 3 | `0001` = `IN_PROGRESS` |
| `buildShipmentId` | 4 (POST) | `0003` = shipment id |
| `buildResultStatus` | 4 (failure), 5 | `0011` = `OpStatus\|DocStatus\|Reason`, fitted to 132 characters |
| `buildResultAction` | 4 (failure), 5 | `0001` = `COMPLETE` or `FAILURE` |

```groovy
/*
 * Shared writeback builder for the Inbound Shipment flows (design Appendix E.4).
 * One RFC_SAVE_TEXT per text id on VBBK; the RFC receiver runs with Transaction Commit = 1.
 * The same file ships in Flows 3, 4 and 5; each Script step sets its Script Function:
 *   buildLock       (Flow 3)        0001 = IN_PROGRESS
 *   buildShipmentId (Flow 4, POST)  0003 = <shipmentId>
 *   buildResultStatus (Flow 4 failure, Flow 5)  0011 = OpStatus|DocStatus|Reason   (first call)
 *   buildResultAction (Flow 4 failure, Flow 5)  0001 = wbAction                    (second call)
 * Inputs: properties vbeln, textIdAction, textIdShipmentId, textIdStatus, shipmentId,
 *         wbOpStatus, wbDocStatus, wbReason, wbAction.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.xml.MarkupBuilder

def String p(Message m, String k, String d = '') { (m.getProperty(k) ?: d).toString().trim() }

def String vbelnOf(Message m) {
    def v = p(m, 'vbeln')
    return v.isNumber() ? v.padLeft(10, '0') : v
}

def void saveText(MarkupBuilder b, String vbeln, String id, String line) {
    b.'rfc:RFC_SAVE_TEXT'('xmlns:rfc': 'urn:sap-com:document:sap:rfc:functions') {
        HEADER { TDOBJECT('VBBK'); TDNAME(vbeln); TDID(id); TDSPRAS('E') }
        TEXT_LINES {
            item { TDOBJECT('VBBK'); TDNAME(vbeln); TDID(id); TDSPRAS('E'); TDFORMAT('*'); TDLINE(line) }
        }
    }
}

def Message write(Message message, String id, String line) {
    def w = new StringWriter()
    saveText(new MarkupBuilder(w), vbelnOf(message), id, line)
    message.setBody(w.toString())
    message.setHeader('Content-Type', 'application/xml')
    return message
}

// Flow 3: the pickup lock
def Message buildLock(Message message) {
    return write(message, p(message, 'textIdAction', '0001'), 'IN_PROGRESS')
}

// Flow 4: the shipment id, right after the 202 on a POST
def Message buildShipmentId(Message message) {
    def id = p(message, 'shipmentId')
    if (!id) throw new Exception("Writeback ${vbelnOf(message)}: shipmentId is blank, 0003 not written")
    return write(message, p(message, 'textIdShipmentId', '0003'), id)
}

// Flow 5, first call: 0011 = OpStatus|DocStatus|Reason, fitted to one 132-character line
def Message buildResultStatus(Message message) {
    def head = [p(message, 'wbOpStatus'), p(message, 'wbDocStatus')].join('|') + '|'
    def reason = p(message, 'wbReason').replace('|', '/')
    reason = reason.take(Math.max(0, 132 - head.length()))
    return write(message, p(message, 'textIdStatus', '0011'), head + reason)
}

// Flow 5, second call: 0001 = COMPLETE | FAILURE
def Message buildResultAction(Message message) {
    def action = p(message, 'wbAction')
    if (!(action in ['COMPLETE', 'FAILURE'])) throw new Exception("Writeback ${vbelnOf(message)}: unexpected action '${action}'")
    return write(message, p(message, 'textIdAction', '0001'), action)
}
```

The builder file is identical in Flows 3, 4 and 5. The failure inputs are prepared by a separate
file in Flow 4, `06_PrepareFailure.groovy`, Script Function `prepareFailure`:

```groovy
import com.sap.gateway.ip.core.customdev.util.Message

def String p(Message m, String k, String d = '') { (m.getProperty(k) ?: d).toString().trim() }

def Message prepareFailure(Message message) {
    def ex = message.getProperty('CamelExceptionCaught')
    def detail = (ex ? (ex.getMessage() ?: ex.getClass().getSimpleName()) : 'unknown error').toString().replaceAll(/\s+/, ' ').trim()
    def id = p(message, 'shipmentId')
    def t0003 = p(message, 'textIdShipmentId', '0003')
    def afterCreate = (p(message, 'operation') == 'POST') && id
    def reason
    if (afterCreate && p(message, 'shipmentIdSaved') == 'true') {
        reason = "Submit failed after create, shipment ${id} is in ${t0003}: ${detail}"
    } else if (afterCreate) {
        reason = "Submit failed after create: shipment ${id} exists, enter the id in ${t0003} before REPROCESS"
    } else {
        reason = "Submit failed: ${detail}"
    }
    message.setProperty('wbOpStatus', '')
    message.setProperty('wbDocStatus', '')
    message.setProperty('wbReason', reason.toString())
    message.setProperty('wbAction', 'FAILURE')
    return message
}
```

### E.5 State before/after

| Step | `0001` before | `0001` after | `0003` | `0011` |
|---|---|---|---|---|
| Lock (Flow 3) | blank / `REPROCESS` | `IN_PROGRESS` | unchanged | unchanged |
| Create accepted (Flow 4, POST) | `IN_PROGRESS` | `IN_PROGRESS` | shipment id | unchanged |
| Final submit error (Flow 4, E.3a) | `IN_PROGRESS` | `FAILURE` | unchanged, or the shipment id after a successful create | `\|\|Submit failed: ...`, or `\|\|Submit failed after create, ...` (§7.3) |
| Final submit error and SAP unreachable | `IN_PROGRESS` | `IN_PROGRESS` | unchanged | unchanged (error in the BTP log) |
| COMPLETE (Flow 5) | `IN_PROGRESS` | `COMPLETE` | unchanged | written per D.2 |
| CONSTRAINT, OP_FAILED, TIMEOUT (Flow 5) | `IN_PROGRESS` | `FAILURE` | unchanged | written per D.2 |

---

## Appendix F: SAP-push configuration (light reference)

For Flow 6 only:
- Output type for DESADV on the delivery, triggered once the delivery is packed, partner profile to the CPI IDoc/SOAP
  endpoint.
- The same output routine sets `VBBK` / `0001` = `IN_PROGRESS` and populates `E1EDL44` (PID
  from the STO F02, ACT = `0001` as it was before the lock, SID = `0003`) per B.4.
- The output also fills the fields the BTP builder (Flow 2) derives on the BTP path, because
  Submit reads them from the IDoc as is:

  | Segment / field | Value |
  |---|---|
  | `E1EDL20-SHIPMODE` | Amazon ship mode (`SMALL_PARCEL`, `LESS_THAN_TRUCK_LOAD`, `FULL_TRUCK_LOAD`) for the delivery's `VSBED` |
  | `E1ADRM1` WE `PARTN` | ship-to customer number `KUNNR` (the customer number of the receiving plant, `T001W-KUNNR`); Submit maps it with `{{facilityMap}}` |
  | `E1ADRM1` WE `LAND1` / `KNREF` | Amazon facility country / marketplace id |
  | `E1ADRM1` WE `LIFNR` | not read by Flow 4 (the receiving plant, for information) |
  | `E1EDL44` `ACT` / `SID` / `PID` | delivery action `0001` (blank or `REPROCESS`) / shipment id `0003` / STO plan id; Flow 4 decodes POST or PUT (4.5, B.4) |
  | `E1EDL25-HUTYP` | `PALLET` or `CARTON` per HU, classified as in A.5 |
  | `E1EDL37-SCACD` | carrier SCAC (A.4 rule) |

  A missing or invalid `SHIPMODE`, `ACT`, `PID` or `KUNNR` makes Submit fail with a clear error
  before any Amazon call.
- Segment layout aligned per R-IDOC / O-1 before go-live.

---

## Appendix G: Tech debt and open points

### G.1 Origin phone number

Same as the Inbound Plan feature: T001W has no phone and the ADRC phone is not read yet, so
`{{defaultPhoneNumber}}` is sent when TELF1 is blank. Resolution: read the plant phone (ADR2 /
ADRC `TEL_NUMBER`) and keep the default as a fallback.

### G.2 One malformed Data Store entry blocks all polling

Same as the Inbound Plan feature: Poll reads every entry in one Data Store Select, so an entry that
is empty or not valid XML fails the whole Select, and no shipment is polled until that entry is
deleted in Monitor → Manage Stores.

Resolution: Submit writes the entry only when both `vbeln` and `shipmentId` are present; otherwise
it raises an error and writes nothing.

### G.3 SPD tracking per carton

VTTK `EXTI1` is one value per shipment document. Multi-carton SPD deliveries need a per-HU tracking
number (for example the HU's own tracking field, or a carrier integration). Until then a multi-carton
SPD delivery ends as `COMPLETE` with `DUPLICATE_TRACKING_NUMBER` or `MISSING_TRACKING_NUMBER` in the reason of `0011`.

### G.4 Amazon SKU = MATNR

Same as the Inbound Plan feature. A material-to-SKU cross-reference replaces it when the client's
Amazon SKUs differ from SAP material numbers.

### G.5 Facility and marketplace from config

The shipment maps the ship-to customer number through `{{facilityMap}}` (R-FACILITY, 4.5). The Inbound
Plan flows resolve the same customer number (`T001W-KUNNR` of the receiving plant) and map it with their
own `{{facilityMap}}` in Submit. The two maps must name the same facility for the same customer number,
or Amazon rejects the shipment against the plan (`DESTINATION_INBOUND_PLAN_RESTRICTION`).

### G.6 Blank dimension unit on VEKP

VEKP `MEABM` is blank when the packaging material has no dimension unit (ED3: HU `0000003915`,
packaging material PK-100). Flow 2 then writes `{{defaultDimUnit}}` (`CM`) into `E1EDL25-MEABM`, and
Flow 4 sends the dimensions as centimetres with factor 1. The values are only correct if the HU
dimensions really are in centimetres. Maintaining the dimension unit on the packaging material
master makes VEKP carry the real unit, and `{{dimUnitMap}}` converts it.

### Open points

| # | Point | How to close |
|---|---|---|
| O-1 | Canonical IDoc vs standard DELVRY07 segments (push path) | WE60 on the target system |
| O-2 | Exact meaning of "ship interval must precede delivery interval" | Sandbox test with WADAT inside the delivery week |
| O-3 | Setting `0001` = `REPROCESS` updates `LIKP-AEDAT`, so a re-drive of an older delivery comes back into the window | VL02N text change on an older delivery, then re-run A.1 |
| O-4 | Text id `0011` exists in the delivery header text procedure on ED3 | Verified: the Flow 4 failure write (E.3a) wrote `0011` and `0001 = FAILURE` on the tenant |
| O-5 | Which errors the HTTP receiver adapter retries with `Retry Failed Requests` plus `HTTP Error Response Codes` (`{{httpRetryResponseCodes}}`, default 429,503): connection errors as well, or only the listed response codes | Test flow against an unreachable host, a 503 and a 429; count the calls in Monitor |
| O-6 | What `createInboundShipment` answers to a repeated call with the same `x-amzn-idempotency-token`: the dev guide recommends reusing the token on a retry, and the Inbound Plan create answers a repeat of the same token and body with the first plan id, but the shipment behaviour is not verified | Sandbox: send one create twice with the same token and body, then once more with a different body; record the status and the shipment id |
| O-9 | Whether the DLQ message keeps the headers of 4.6 on the queue (headers do not cross the JMS queue between the flows); `ShipmentRejected` is the record | Park one message in the sandbox and read the queue entry in Monitor |
| O-7 | Accepted: Flow 3 has no failure write. A Flow 4 error after the call starts is reported by Flow 4 itself (E.3a). Errors before the lock leave `0001` blank, so Flow 1 selects the delivery again. What remains is a call that never reaches Flow 4 (Flow 4 undeployed or stopped): the queue delivers the message again, and after the last attempt Flow 8 sends a class T email and ends normally; the delivery stays `IN_PROGRESS` with `0011` empty | Recovery is R-LOCK: read Monitor, deploy Flow 4, set `REPROCESS`. Reopen if the case appears outside deployments |
| O-8 | The Flow 4 Data Store Write keeps `override=false` (the Plan 04 setting). A second write for the same delivery fails with an existing-entry error. Seen in testing: `REPROCESS` set while Flow 5 still tracked the shipment. Normal operation has no entry at that point, because Flow 5 deletes it after COMPLETE or FAILURE | Delete the entry in Monitor (Data Stores, `{{dataStoreName}}`) before a test re-run. Setting `override=true` is the alternative if the case appears outside testing |

---

## Appendix H: Error classes, notifications and the DLQ message

### H.1 Classification (`classifyAlert.groovy`)

Rules, in order; the first that matches decides.

1. The error is raised by the flow's own validation (IDoc parse, facility and unit mapping, the `0001` / `0003` state check): **F**.
2. The Amazon error code (`errors[0].code` in the response body) is in `{{classByErrorCode}}`: that class.
3. The HTTP status is in `{{classByHttpStatus}}`: that class.
4. Nothing matches (an unlisted status, an unlisted code, no status at all such as a timeout, a connection failure or an RFC fault): **R**.
   The notification adds the line `Unclassified: HTTP <status> / code <code>. Add it to classByHttpStatus or classByErrorCode.`
5. `finalAttempt = true` turns R into **T** for the email and `FAILURE`. The DLQ rule still sees R.

Both parameters are comma-separated `key:class` pairs. An entry that cannot be read is skipped with a warning in the log, and the next
rule applies. Constraint violations skip these rules: CRITICAL is F, WARNING is an information notice.

Defaults, from the UIB guide's API Errors table (the same table serves the Inbound Plan flows):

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

An RFC fault on the `0003` write or on a Data Store write has no HTTP status and no Amazon code, so it is R.

### H.2 What each class does

| | Class F | Class T | Class R |
|---|---|---|---|
| Delivered again by the queue | no | no | yes, until the last attempt |
| `0001` = `FAILURE` in SAP | once, at the final outcome | once | no; on the last attempt it counts as T |
| Email | functional group | technical group | none until the last attempt |
| Parked in the DLQ | when F is in `{{shipmentDlqClasses}}` | when T is in `{{shipmentDlqClasses}}` | no; on the last attempt when R is in `{{shipmentDlqClasses}}` |
| Flow 5 read error | notified at once, once | notified at once, once | silent until the entry is older than `{{maxShipmentAgeHours}}`, then T |

### H.3 Notify Alert and Park In DLQ (local processes)

**Notify Alert** (in Flows 4, 5 and 8):
1. Build Mail (`buildAlertMail.groovy`): sets `CamelMailTo`, `CamelMailFrom`, `CamelEmailSubject` and the body from the class and the facts below.
2. Router: skip when `{{alertsEnabled}}` is false, or for an information notice when `{{alertInfoEnabled}}` is false.
3. Flow 5: Data Store Get on `{{alertDedupStore}}` for `<vbeln>_<shipmentId>_<code>_<entry timestamp>`; Check Note (`checkNote`) sets `alertNoteFound` from the Data Store timestamp header; skip when the note exists.
4. Mail receiver (SMTP, STARTTLS, `{{smtpAddress}}`, alias `{{alertCredentialName}}`).
5. Flow 5: Data Store Write of the note with a 30-day expiry.
6. Own Exception Subprocess: log, then end normally.

**Park In DLQ** (in Flow 4):
1. Prepare DLQ Message (`prepareDlqMessage`): body = `Shipment_OriginalBody`; headers as in 4.6; the mail headers are removed.
2. Log Rejection (`logRejection`): attaches the same facts to the run as `ShipmentRejected`.
3. Send to DLQ: JMS receiver, queue `{{shipmentJmsDlq}}`.
4. Own Exception Subprocess: log, then end normally.

A router before Park In DLQ tests `${property.parkInDlq} = 'true'`. Every router condition in these processes compares a `${property.X}`
to a single-quoted literal.

**Scripts.** `classifyAlert.groovy` and `buildAlertMail.groovy` are in the script folder of Flows 4, 5 and 8, the same file in each.
`classifyAlert.groovy` holds `classifyError` (Flow 4), `classifyFinalFailure` (Flow 8), `classifyOutcome` and `classifyReadError` (Flow 5);
`buildAlertMail.groovy` holds `buildAlertMail` and `checkNote`. `prepareDlqMessage.groovy` is in Flow 4 and `08_QueueReader.groovy` in Flow 8
(`readQueueMeta`, `setMonitorReference`, `setFinalAttempt`). Flow 4 reads the comment in `readQueueMeta` of its IDoc parse script; Flows 3
and 6 write it in their hand-off and unwrap scripts.

### H.4 Email templates

Class F:

```
Subject: [UIB Shipment] ACTION: delivery 0080018944 - CONSTRAINT INCONSISTENT_CARTON_CARRIER

Action needed in SAP.

Delivery: 0080018944
Amazon shipment id: 7fccf273-4b45-4be9-8931-4b56de1b94d5
Problem: <reason; for a constraint, every critical violation, one per line>
What to do: correct the delivery in SAP, then set 0001 to REPROCESS
            (clear 0001 when no shipment was created).
Monitor message id: <id>
```

Class T:

```
Subject: [UIB Shipment] TECHNICAL: delivery 0080018944 - HTTP 503 after 4 attempts

Technical failure in the UIB integration.

Delivery: 0080018944
Amazon shipment id: <id or blank>
Error: <message>   Amazon code: <code>   HTTP status: <status>
Attempts: 4
Monitor message id: <id>
Check: the Monitor run, the connection to Amazon and SAP, and the credentials.
For a repeated Amazon failure, contact Amazon support with the request id from the run log.
```

Information notice:

```
Subject: [UIB Shipment] INFO: delivery 0080018944 - shipment completed with warnings

Delivery: 0080018944
Amazon shipment id: <id>
Warnings: <code: message, one per line>
No action is required.
```

### H.5 To verify at build

- The mechanics below were verified on the tenant with the Inbound Plan flows (ReadInboundPlansFromQueue, SubmitInboundPlan): only the body
  crosses the JMS queue and the ProcessDirect call; the Mail receiver works with the relay and the `EmailAlert`
  alias; the HTTP exception in the Exception Subprocess exposes the status and the response body, so the classifier reads the Amazon error
  code; a class R error is retried by the queue; a class F error ends Flow 4 as Completed, writes the failure once, sends the mail and parks
  the IDoc. They are to be repeated for the shipment flows.
- Not yet verified for shipments: the answer of `createInboundShipment` to a repeated token (O-6); the DLQ message headers of 4.6 on the
  parked message, where `ShipmentRejected` is the record (O-9); whether the adapter retries a read timeout or a DNS failure (O-5).
- The Monitor message id comes from the header or property `SAP_MessageProcessingLogID`; the mail shows it blank when neither is present.
- The JMS settings that are not parameters are fixed values in Flows 3, 4, 6 and 8: compress 1, encrypt 1, retention alert 2 days,
  expiration 30 days, access type Non-Exclusive, sender concurrency 1, sender dead-letter handling on.
- The tenant has room for the two shipment queues, next to the two plan queues: to be checked at the first deploy.
