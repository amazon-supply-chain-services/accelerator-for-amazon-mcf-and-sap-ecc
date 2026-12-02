# Inventory Change Events (ICE): Architecture and Overall Design

Amazon `InventoryLevelChange` transaction → SAP ECC goods movement, SAP BTP Integration Suite (CPI)
Version: v1
Status: Design. The built flows are in `inventory/iFlows/`.

---

## 0. What this document is

This is the architecture for the **Inventory Change Events feature**: Amazon reports every change to the
inventory it holds for a merchant (receipts, shipments, losses, finds, disposition and ownership changes),
and SAP posts the matching goods movement.

It is the inventory half of the Amazon lifecycle in SAP:

| Feature | Document | Result in SAP |
|---|---|---|
| Inbound Plan | `inbound/docs/InboundPlan_Architecture_Design.md` | STO has a confirmed Amazon plan |
| Inbound Shipment | `inbound/docs/InboundShipment_Architecture_Design.md` | Delivery has an Amazon shipment |
| Inbound Shipment Notification | `inbound/docs/ISN_Architecture_Design.md` | Goods receipt posted at the receiving plant |
| **Inventory Change Events (this document)** | `ICE_Architecture_Design.md` | Stock movement posted for each Amazon inventory change |

The feature is push-driven and uses the same technical design as the Inbound Shipment Notification
feature. Amazon sends the event to an SQS queue. A listener flow moves it into a BTP message queue (JMS),
a queue reader hands it to the business flow, and the business flow posts `BAPI_GOODSMVT_CREATE`. A
rejection from SAP goes straight to a dead-letter queue (DLQ) in BTP; a technical failure is retried from
the JMS queue with backoff and moved to the DLQ after the configured number of retries. SQS is only the
inbound transport.

The movement type of each event comes from a Value Mapping that a merchant analyst maintains in the
Integration Suite web UI, so movement rules change without redeploying a flow.

**Scope of v1**

| In scope | Out of scope |
|---|---|
| Receive `InventoryLevelChange` events from SQS | Subscription setup (one-time SP-API Notifications setup, §6.4) |
| Persist each event in a BTP JMS queue; park SAP rejections in a DLQ, retry technical failures | Reconciliation of SAP stock against Amazon inventory reports |
| Resolve `MOVE_TYPE` and `MOVE_REAS` from the Value Mapping | `RESERVATION_CHANGE` and other event types without a mapping (they are ignored, §5) |
| Post one `BAPI_GOODSMVT_CREATE` per transaction | Replaying missed events (Amazon offers no replay) |
| Idempotency on `ChangeId` + first item `EventId` (§7) | Splitting a transaction by `GM_CODE` (O-4) |

**Design premises (decided)**

1. **Own script collection.** The ICE package has its own script collection,
   `Reusable_Groovy_Scripts_for_Amazon_accelerators_Inventory`, holding the `logMessage.groovy` and
   `logException.groovy` scripts the ICE flows call.
2. **The event is the contract.** The format is the JSON Schema `InventoryLevelChangeTransaction`
   (`08.07 - InventoryLevelChangeTransaction schema.json`) together with its developer documentation (§4).
3. **Business rules stay out of code.** Movement types live in the Value Mapping. Plant, storage location,
   unit of measure, GM code, header text and posting-date mode are iFlow parameters (§6).
4. **One transaction posts one material document.** All mapped items of a transaction go into one
   `BAPI_GOODSMVT_CREATE` call.
5. **Idempotency** is keyed on `ChangeId` + the first item's `EventId`, computed once and used for the
   Data Store check, the Data Store write and `REF_DOC_NO` (§7).
6. **Functional errors are parked, technical errors are retried.** When SAP answers with an error, the
   business flow parks the event in the BTP dead-letter queue at once. When a call throws, the queue
   reader retries from the JMS queue with backoff and parks it once the retry count is reached (§5a).
7. **An event without a mapping is ignored.** A composite key with no `MOVE_TYPE` in the Value Mapping is a
   deliberate no-op, per item, logged only (§5).
8. **Event shape.** The scripts read the transaction from the Amazon event (`data.InventoryLevelChangeTransaction`),
   from the SQS notification envelope (`Payload`) or as the bare transaction (`ChangeId` at the top level). A body in
   which no `ChangeId` is found raises a technical error: the event is retried and then parked in the DLQ.

---

## 1. The four flows

| # | Flow name | Trigger | Role |
|---|---|---|---|
| R1 | **Receive Inventory Change Events via SQS** | SQS poll | Pick up each event and store it unchanged in JMS queue `{{ICE JMS Queue Name}}` |
| R2 | **Read Inventory Change Events from Message Queue** | JMS queue | Hand each event to R3; on failure retry with backoff, then move it to the DLQ |
| R3 | **Receive Inventory Change Event from Amazon MCF To ECC** | ProcessDirect (from R2 or R4) | Dedup check, map to a goods movement, post it, record the event as processed; park SAP rejections in the DLQ |
| R4 | **TEST - ICE HTTP Test Harness** | HTTPS (Postman) | Test-only entry: post an event JSON straight to R3 |

Production chain: **SQS → R1 → JMS `{{ICE JMS Queue Name}}` → R2 → R3 → SAP ECC**, with
**R3 → JMS `{{ICE DLQ Name}}`** for SAP rejections and **R2 → JMS `{{ICE DLQ Name}}`** for technical
failures that keep failing.

The flow names and symbolic names of R1, R3 and R4 stay fixed, so an upload replaces the deployed
flow of the same name.

The ICE package contains the four flows, the `ICE Movement Value Mapping` artifact and the script collection
`Reusable_Groovy_Scripts_for_Amazon_accelerators_Inventory`. R1, R2 and R3 reference that collection in their script
steps and in the MANIFEST `Require-Capability`; they do not reference the collection of any other package.

---

## 2. Architecture diagram

```
 Amazon              AWS                    SAP BTP Integration Suite                                    SAP ECC
 ──────              ───                    ─────────────────────────                                    ───────
 InventoryLevel   ► SQS queue ► R1 Receive Inventory Change Events via SQS
 Change event        (ICE)       │ End → JMS receiver
                                 ▼
                          [JMS ICE_JMS01] ◄──── redeliver with backoff ────┐
                                 │ JMS sender                              │ retries left
                                 ▼                                         │
                          R2 Read Inventory Change Events from Message Queue ── retries used up ──► [JMS ICE_JMS_DLQ]
                                 │ ProcessDirect /MCF/Inventory/ChangeEvent
                                 ▼
 Postman ─HTTPS─► R4 TEST ──► R3 Receive Inventory Change Event from Amazon MCF To ECC
                                 │ 1 Dedup gate (Data Store, ChangeId + EventId)
                                 │ 2 Value Mapping: MOVE_TYPE / MOVE_REAS per item (unmapped = ignored)
                                 │ 3 BAPI_GOODSMVT_CREATE (Transaction Commit) ───────────────────►  material document
                                 │ 4 Check RETURN of the post
                                 ├─ posted ───► 5 Write dedup entry
                                 └─ rejected ─► Park In DLQ ──────────────────────────────────────► [JMS ICE_JMS_DLQ]
```

---

## 3. Flow responsibilities (detail)

### R1: Receive Inventory Change Events via SQS

| Step | Palette element |
|---|---|
| Sender | AWS adapter (SQS), queue `{{ICE Queue Name}}` |
| Set Initial Parameters | Content Modifier: `enableLogging`, `title` |
| Set Monitor Reference | `setMonitorReference.groovy`: header `SAP_ApplicationID` = first SKU of the first item (§8) |
| Log Event | `logMessage.groovy` (script collection) |
| End → JMS receiver | End message event to a JMS receiver, queue `{{ICE JMS Queue Name}}` |

R1 stores the **full event unchanged**. SQS post-processing deletes the message once it is stored in JMS.
From that point the event lives in BTP.

### R2: Read Inventory Change Events from Message Queue

Main process:

| Step | Palette element | What it does |
|---|---|---|
| Sender | JMS sender, queue `{{ICE JMS Queue Name}}`; retry interval, exponential backoff and max retry interval from config | Read one event |
| Set Initial Parameters | Content Modifier | Logging parameters |
| Set Monitor Reference | `setMonitorReference.groovy` (the file of R1) | Header `SAP_ApplicationID` = first SKU of the first item (§8) |
| Log Incoming Message | `logMessage.groovy` | Attach the event (`ICEIncoming`) |
| End → ProcessDirect | End message event to a ProcessDirect receiver `{{ICE ProcessDirect Address}}` | Call R3 |

Exception Subprocess 1 (an error from R3 arrives here): Error Start → Log Exception → **Classify Error**
(`classifyError.groovy`) → **Call standard retry handling** (local process) → End.

`classifyError.groovy` sets the property `ICE_Duplicate` to `true` when the exception, or one of its causes,
holds the text `Duplicate event rejected` (the rejection `checkDuplicate.groovy` throws in R3), else `false`.

Local process *standard retry handling*:

| Step | Palette element | What it does |
|---|---|---|
| Max # of retries reached? | Router, first route **Duplicate**: `${property.ICE_Duplicate} = 'true'`; then Yes: `${header.SAPJMSRetries} > '{{ICE JMS Retry Count}}'`; default → No | `SAPJMSRetries` is set by the JMS sender on each redelivery |
| Duplicate: Set custom status → End | Content Modifier (status `Duplicate Rejected`), then a normal End | A duplicate is consumed: no retry, nothing in the DLQ |
| Yes: Set custom status → Send to DLQ → End | Content Modifier, then Send → JMS receiver, queue `{{ICE DLQ Name}}` | Park the event; ending normally removes it from `{{ICE JMS Queue Name}}` |
| No: Set custom status → Error End | Content Modifier, then Error End | The JMS sender keeps the message and redelivers it after the retry interval |

Exception Subprocess 2 (inside the local process): Log Exception → Error End.

### R3: Receive Inventory Change Event from Amazon MCF To ECC

| # | Step | Palette element | What it does |
|---|---|---|---|
| 1 | Set ICE Config | Content Modifier | Copy the six BAPI-default parameters into the properties the transform reads, and `{{ICE Enable Logging}}` into `enableLogging` for the log steps (§6.3) |
| 1a | Set title + Log | Content Modifier + `logMessage.groovy` | Attach the event as received (`ICEIncoming`) |
| 2 | Compute Dedup Key | Groovy `computeDedupKey` | Stash the body in `ICE_OriginalBody`; read `ChangeId` and the first item `EventId` from `data.InventoryLevelChangeTransaction`, `Payload` or the top level; raise an error when no `ChangeId` is found; set `ICE_DedupKey` (§7); set header `SAP_ApplicationID` and `ICE_ApplicationId` to the first SKU of the first item (§8) |
| 3 | Dedup Select | Data Store Get, `stopOnMissingEntry=false` (a miss is not an error), `delete=false`, store `{{ICE Dedup Store Name}}`, Global | Look up the key |
| 4 | Check Duplicate | Groovy `checkDuplicate` | Set `ICE_IsDuplicate`, restore the body, attach `ICEDuplicateCheck` (§8). An event whose entry is found is **rejected with an error**: the script throws `Duplicate event rejected: dedup key …, ChangeId …, EventId …, already posted as material document …/…` after the attachment is written (§7) |
| 5 | Already Processed? | Router: `${property.ICE_IsDuplicate} = 'true'` → End; default → continue | A duplicate does not reach the router; the router passes every new event on |
| 6 | Transform To BAPI | Groovy `transformInventoryChange` | Per item: composite key, Value Mapping lookup, material, quantity; one `BAPI_GOODSMVT_CREATE` request for all mapped items (§5, Appendix A). Sets `ICE_NoMappedItems`; attach `ICEMappingResult` (§8) |
| 7 | Any Mapped Items? | Router: `${property.ICE_NoMappedItems} = 'false'` → post; default → End | |
| 8 | Set title + Log | Content Modifier + `logMessage.groovy` | Attach the BAPI request (`GoodsMovementRequest`) |
| 9 | Post BAPI_GOODSMVT_CREATE | Request Reply → RFC, Transaction Commit enabled, destination `{{ICE RFC Destination}}` | |
| 10 | Set title + Log | Content Modifier + `logMessage.groovy` | Attach the BAPI response (`GoodsMovementResponse`) |
| 11 | Check BAPI Return | Groovy `checkBapiReturn` | Set `ICE_Result = POSTED` with the material document, or `REJECTED` with `ICE_ErrorText` when `MATERIALDOCUMENT` is empty or `RETURN` has a row of type E or A (Appendix B) |
| 12 | Posted? | Router: `${property.ICE_Result} = 'POSTED'` → step 13; default → Process Call *Park In DLQ* → End | |
| 13 | Write Dedup Key | Data Store Write, store `{{ICE Dedup Store Name}}`, retention `{{ICE Dedup Retention Days}}`, entry id `${property.ICE_DedupKey}` | Record the event as processed (§7) |
| | Exception Subprocess | `logException.groovy` → Error End | Technical errors only: RFC failure, SAP unavailable, timeout, unparseable body. No dedup entry; the failure returns to R2, which retries and parks after the retry count |

Local Integration Process *Park In DLQ* (called from step 12):

| Step | Palette element | What it does |
|---|---|---|
| Prepare DLQ Message | Content Modifier | Body = `${property.ICE_OriginalBody}` (the event as received); headers `ICE_ErrorText`, `ICE_ChangeId`, `ICE_DedupKey` |
| Log Rejection | Content Modifier + `logMessage.groovy` | Attach the event with title `ICERejected` |
| Send to DLQ | Send → JMS receiver, queue `{{ICE DLQ Name}}` | Park the event |

A parked event gets no dedup entry, so its replay is processed as new. R3 completes normally after
parking, so R2 completes and the message leaves `{{ICE JMS Queue Name}}` without a retry.

An event whose items all resolve to nothing (step 7, default branch) ends without a BAPI call and without
a dedup entry. The next delivery of the same event reaches the same conclusion.

### R4: TEST - ICE HTTP Test Harness

| Step | Palette element |
|---|---|
| Sender | HTTPS, path `{{ICE Test HTTP Path}}`, role `ESBMessaging.send` |
| Relay To ICE Flow | External Call → ProcessDirect `{{ICE ProcessDirect Address}}` |

R4 calls R3 directly, bypassing SQS and JMS, so a technical error comes straight back in the Postman
response. A functional rejection is parked in the DLQ, as in production. The body is the full event
(Amazon event, notification envelope or bare transaction, §4.2). A test run uses a fresh `ChangeId` or `EventId`; a repeated pair is
rejected as a duplicate at step 4 and comes back to Postman as an error.

---

---

## 4. The event

### 4.1 Contract

Source: `08.07 - InventoryLevelChangeTransaction schema.json` (JSON Schema) and
`08.07 - InventoryLevelChangeTransactions.pdf`.

One transaction groups one or more correlated item-level changes that share `ChangeId` and `OccurredAt`.

| Field | Required | Use in R3 |
|---|---|---|
| `ChangeId` | yes | Dedup key, with the first item `EventId` (§7); logged |
| `OccurredAt` | yes | `DOC_DATE`; `PSTNG_DATE` when `{{ICE_Posting_Date_Mode}}` is `occurred` |
| `Items[]` | yes | One `GOODSMVT_ITEM` per mapped item |
| `Items[].EventId` | yes | Dedup key (first item); the schema calls it the idempotency key of the individual change |
| `Items[].TransactionType` | yes | Part of the composite key |
| `Items[].Reason` | yes | Part of the composite key |
| `Items[].Location.AmazonFacility.FacilityType` | yes for a facility, absent for `Address` | Part of the composite key; blank for country-level changes |
| `Items[].Disposition` | yes | Part of the composite key (underscore spelling, e.g. `WAREHOUSE_DAMAGED`) |
| `Items[].Amount.Value` | yes | Sign is part of the composite key; absolute value is `ENTRY_QNT` |
| `Items[].Product.Skus[0]` | yes | `MATERIAL` (Amazon SKU = SAP article) |
| `Items[].Amount.UnitOfMeasure` | yes (always `EACH`) | Logged; `ENTRY_UOM` comes from config |
| `Items[].Owner`, `Items[].References[]` | owner yes, references no | Logged only |

Schema enums:

- `TransactionType`: RECEIPT, SHIPMENT, LOST, FOUND, DISPOSITION_CHANGE, DISPOSED, OWNERSHIP_CHANGE, PRODUCT_RECLASSIFICATION, RESERVATION_CHANGE, RESEARCH.
- `Reason`: INBOUND, RETURN, TRANSSHIP, ORDER, REMOVAL, FC_PROCESS, GRADING, INVESTIGATION, STAGING.
- `Disposition`: SELLABLE, CUSTOMER_DAMAGED, CARRIER_DAMAGED, WAREHOUSE_DAMAGED, DISTRIBUTOR_DAMAGED, DEFECTIVE, EXPIRED.
- `FacilityType`: FC, IXD. `Location` is either `AmazonFacility` (with `FacilityType`) or `Address` (country-level, no `FacilityType`).

Field names are PascalCase in the master schema; the scripts also accept camelCase.

Behavior:

- **Single-item transactions are the norm.** All examples in the documentation have one item. Multi-leg
  operations (transshipment, order shipment, research, staging, ownership, reclassification) arrive as
  separate single-item transactions, each with its own `ChangeId`. The flow iterates `Items[]` for the
  multi-item form the schema allows.
- **The sign of `Amount.Value` gives the direction.** A negative value removes stock.
- **Amazon may send an event more than once**, so the receiver is idempotent (§7).

### 4.2 Example

The event as Amazon delivers it to the SQS queue (event version `2026-06-01`, values masked). R4 accepts the same
body, the same transaction in the `Payload` envelope, or the bare transaction (the content of
`data.InventoryLevelChangeTransaction`). The flow reads the transaction only; `version`, `eventId`, `eventName`,
`eventPublishTime` and `metadata` are carried along and not used. In the sandbox sample the top-level `eventId` has
the same value as the transaction `ChangeId`; the dedup key uses `ChangeId` and the item `EventId` (§7).

```json
{
  "version": "2026-06-01",
  "eventId": "chg-test-001",
  "eventName": "<subscription event name>",
  "eventPublishTime": "2026-10-30T18:45:05Z",
  "data": {
    "InventoryLevelChangeTransaction": {
      "ChangeId": "chg-test-001",
      "OccurredAt": "2026-10-30T18:45:00Z",
      "Items": [
        {
          "EventId": "evt-test-001",
          "TransactionType": "DISPOSITION_CHANGE",
          "Reason": "GRADING",
          "Amount": { "UnitOfMeasure": "EACH", "Value": 2.0 },
          "Disposition": "WAREHOUSE_DAMAGED",
          "Location": {
            "Address": null,
            "AmazonFacility": { "FacilityId": "PHX7", "FacilityType": "FC", "CountryCode": "US" }
          },
          "Product": { "Skus": ["TG60"], "Fnsku": "<fnsku>", "Asins": ["<asin>"] },
          "Owner": { "Type": "MERCHANT", "Value": "<merchant id>" },
          "References": []
        }
      ]
    }
  },
  "metadata": {
    "data": { "version": "2026-06-01", "uris": ["InventoryLevelChangeTransaction/chg-test-001"] },
    "subscription": { "subscriptionId": "<subscription id>", "applicationId": "<application id>" }
  }
}
```

---

## 5. Posting rules

### 5.1 Movement type: the Value Mapping

The decision table is the CPI **Value Mapping** artifact `ICE Movement Value Mapping`. The business flow
resolves it with `ValueMappingApi`.

Composite key, built per item:

```
TransactionType | Reason | FacilityType | Disposition | sign(Amount.Value)      sign = "+" or "-"
```

| Lookup | Source agency / id | Target agency / id | Result |
|---|---|---|---|
| Movement type | `AmazonICE` / `ICE_MOVE_TYPE`, value = composite key | `SAP` / `MOVE_TYPE` | `MOVE_TYPE`, 3 characters |
| Movement reason | `AmazonICE` / `ICE_MOVE_REAS`, value = composite key | `SAP` / `MOVE_REAS` | `MOVE_REAS`, zero-padded to 4 characters; omitted when blank |

Sample rows (values are set per merchant):

| TransactionType | Reason | FacilityType | Disposition | sign | MOVE_TYPE | MOVE_REAS |
|---|---|---|---|---|---|---|
| RECEIPT | TRANSSHIP | FC | SELLABLE | + | 343 | |
| SHIPMENT | TRANSSHIP | FC | SELLABLE | - | 344 | |
| DISPOSITION_CHANGE | GRADING | FC | WAREHOUSE_DAMAGED | + | 908 | 001 |
| LOST | FC_PROCESS | FC | SELLABLE | - | 905 | 001 |
| FOUND | FC_PROCESS | FC | SELLABLE | + | 906 | 001 |

An Amazon combination without a row, for example `RECEIPT | RETURN | FC | SELLABLE | +` when only the sample rows are
loaded, is ignored (R-UNMAPPED); the merchant adds the row for it.

The seed for the artifact is `ice_to_mvt.csv` (columns `transactionType,reason,facilityType,disposition,sign,MOVE_TYPE,MOVE_REAS`).
The CSV is the version-controlled source; the Value Mapping is the live runtime source. A merchant edits
the Value Mapping in the Integration Suite web UI with no flow redeploy. A blank `FacilityType` is a legal
part of the key. The agencies `AmazonICE` and `SAP` are fixed in the transform.

### 5.2 Rules

| Rule | Behavior |
|---|---|
| R-MAP | Each item is looked up with its composite key. `MOVE_TYPE` and `MOVE_REAS` are used as returned |
| R-UNMAPPED | No `MOVE_TYPE` for the key: the item is skipped and logged with the key, `ChangeId` and `EventId`. Mapped items of the same transaction still post |
| R-NONE | No item maps: `ICE_NoMappedItems = true`, step 7 ends the flow, no BAPI call, no dedup entry. This path absorbs events a merchant chooses not to post, such as `RESERVATION_CHANGE`; a mapping is simply never added for them |
| R-QTY | `ENTRY_QNT` = absolute value of `Amount.Value`, no trailing `.0` for whole numbers |
| R-MATERIAL | `MATERIAL` = `Product.Skus[0]` |
| R-ONE-DOC | All mapped items of a transaction go into one `BAPI_GOODSMVT_CREATE` under one header |
| R-GM | One `GM_CODE` (`{{ICE_Default_GM_Code}}`, default `04`) for the whole transaction |
| R-OMIT | A BAPI field whose resolved value is empty is left out of the request |
| R-RETURN | An empty `MATERIALDOCUMENT` in the BAPI response, or any `RETURN` row of type E or A: parked in the DLQ (§5a) |

### 5.3 Field mapping

| ICE source | Transform | BAPI target |
|---|---|---|
| `OccurredAt` | date part, `yyyyMMdd` | `GOODSMVT_HEADER.DOC_DATE` |
| config | today (UTC), or the `OccurredAt` date per `{{ICE_Posting_Date_Mode}}` | `GOODSMVT_HEADER.PSTNG_DATE` |
| step 2 | `ICE_DedupKey`, 20 characters | `GOODSMVT_HEADER.REF_DOC_NO` |
| config | `{{ICE_Default_Header_Text}}` | `GOODSMVT_HEADER.HEADER_TXT` |
| config | `{{ICE_Default_GM_Code}}` | `GOODSMVT_CODE.GM_CODE` |
| Value Mapping | `MOVE_TYPE`, as returned | `GOODSMVT_ITEM.MOVE_TYPE` |
| Value Mapping | `MOVE_REAS`, zero-padded to 4 | `GOODSMVT_ITEM.MOVE_REAS` |
| `Product.Skus[0]` | pass-through | `GOODSMVT_ITEM.MATERIAL` |
| `Amount.Value` | absolute value | `GOODSMVT_ITEM.ENTRY_QNT` |
| config | `{{ICE_Entry_UOM}}` | `GOODSMVT_ITEM.ENTRY_UOM` |
| config | `{{ICE_Default_Plant}}` | `GOODSMVT_ITEM.PLANT` |
| config | `{{ICE_Default_Storage_Location}}` | `GOODSMVT_ITEM.STGE_LOC` |

### 5a. Error handling

Three kinds of outcome, three paths. A fourth case is not an error: an item with no Value Mapping entry is ignored without a retry, an exception or a message (§5.2), and an event whose items are all ignored ends at step 7.

| Error | Recognized by | Examples | Path |
|---|---|---|---|
| **Functional** | SAP answered, and the answer says no | `BAPI_GOODSMVT_CREATE`: empty `MATERIALDOCUMENT` or a `RETURN` row of type E or A (insufficient stock, material not maintained at the plant, posting period closed, material locked) | R3 parks the event in `{{ICE DLQ Name}}` at once, with the reason in header `ICE_ErrorText`. No retry |
| **Duplicate** | The Data Store holds an entry for this `ChangeId` and `EventId` | The same event delivered again | R3 throws `Duplicate event rejected: …` (Last Error of the R3 run in Monitor). R2 sets the custom status `Duplicate Rejected` and consumes the message: no retry, nothing in the DLQ. No SAP call |
| **Technical** | No usable answer: the call throws | RFC destination unreachable, SAP unavailable, timeout, unparseable body | R3's Exception Subprocess logs it and ends with Error End. R2 retries from `{{ICE JMS Queue Name}}` after `{{ICE JMS Retry Interval}}`, with exponential backoff up to `{{ICE JMS Max Retry Interval}}`, and parks the event in `{{ICE DLQ Name}}` once `SAPJMSRetries` exceeds `{{ICE JMS Retry Count}}` |

With the default settings (retry count 3, interval 2 minutes, backoff on) a technical failure that does not
clear is delivered five times (`SAPJMSRetries` 0 to 4) and then reaches the DLQ. That count assumes the JMS adapter
starts `SAPJMSRetries` at 0, which is not verified on the tenant.

A temporary SAP condition reported in `RETURN`, such as a material locked by a user, is functional by
this rule and is parked at the first attempt; it is replayed once the lock is gone.

A transaction posts as one document, so a rejection parks the whole transaction, including its mapped
items that would have posted alone.

Parked events are visible in **Monitor → Manage Stores → Message Queues**, queue `{{ICE DLQ Name}}`, and
expire after `{{ICE DLQ Expiration Days}}`. A functional rejection carries its reason in header
`ICE_ErrorText` and in the `ICERejected` attachment; a technical one has its reason in the exception log
of the last R3 run.

**Replay:** fix the cause in SAP, then move the message from `{{ICE DLQ Name}}` back to
`{{ICE JMS Queue Name}}` in the Message Queues monitor, or download it and post it to R4. No dedup entry
exists for a parked event, so R3 processes it as new.

All queues are inside BTP; no AWS-side configuration beyond the inbound SQS queue is needed.

---

## 6. Configuration

### 6.1 R1 parameters

| Parameter | Default | Meaning |
|---|---|---|
| `ICE Queue Name` | `Test-Merchant0-ICE2` | SQS queue the ICE subscription delivers to |
| `ICE SQS Account Number` | `123456789012` | AWS account of the queue |
| `ICE Region Name` | `us-east-2` | Queue region |
| `ICE SQS Access Key` / `ICE SQS Secret Key` | `sqsalias_isenguard` / `sqssecret_isenguard` | Security material names |
| `ICE SQS Max Messages` | `10` | Messages per poll |
| `ICE SQS Poll Delay` | `60000` | Poll delay, ms |
| `ICE SQS Visibility Timeout` | `30` | Seconds before a message not yet stored in JMS is visible again |
| `ICE SQS Wait Time Seconds` | `20` | Long-poll wait |
| `ICE JMS Queue Name` | `ICE_JMS01` | JMS queue the event is stored in |
| `ICE JMS Expiration Days` | `30` | Expiration period of a stored event |
| `ICE JMS Retention Alert Days` | `2` | Retention threshold for the queue monitor alert |
| `ICE JMS Compress` / `ICE JMS Encrypt` | `1` / `1` | Compress and encrypt the stored message |
| `ICE JMS Access Type` | `Non-Exclusive` | Queue access type |
| `ICE JMS Transfer Exchange Properties` | `0` | Exchange properties not stored with the message |
| `ICE Enable Logging` | `true` | Log attachment on or off |
| `ICE Log Title` | `ICEReceived` | Title of the event attachment |

### 6.2 R2 parameters

| Parameter | Default | Meaning |
|---|---|---|
| `ICE JMS Queue Name` | `ICE_JMS01` | Queue read |
| `ICE JMS Retry Interval` | `2` | First retry interval, minutes |
| `ICE JMS Exponential Backoff` | `1` | Double the interval on each retry |
| `ICE JMS Max Retry Interval` | `60` | Ceiling for the retry interval, minutes |
| `ICE JMS Concurrent Processes` | `1` | Parallel consumers; 1 keeps events in arrival order |
| `ICE JMS Sender DLQ` | `1` | JMS sender dead-letter setting |
| `ICE JMS Access Type` | `Non-Exclusive` | Queue access type |
| `ICE JMS Retry Count` | `3` | Retries before the DLQ |
| `ICE DLQ Name` | `ICE_JMS_DLQ` | Dead-letter queue |
| `ICE DLQ Expiration Days` | `30` | Expiration period of a parked event |
| `ICE DLQ Retention Alert Days` | `2` | Retention threshold for the queue monitor alert |
| `ICE DLQ Compress` / `ICE DLQ Encrypt` | `1` / `1` | Compress and encrypt the parked message |
| `ICE DLQ Access Type` | `Non-Exclusive` | DLQ access type |
| `ICE DLQ Transfer Exchange Properties` | `0` | Exchange properties not stored with the parked message |
| `ICE ProcessDirect Address` | `/MCF/Inventory/ChangeEvent` | R3 address |
| `ICE Log Title` | `ICEIncoming` | Title of the incoming-event attachment |
| `ICE Enable Logging` | `true` | Log attachments on or off |

The defaults are those of the standard queue reader (retry count 3, interval 2 minutes, backoff on).

### 6.3 R3 parameters

| Parameter | Default | Meaning |
|---|---|---|
| `ICE ProcessDirect Address` | `/MCF/Inventory/ChangeEvent` | Sender address |
| `ICE_Default_Plant` | `1200` | `GOODSMVT_ITEM.PLANT` (single plant) |
| `ICE_Default_Storage_Location` | `0002` | `GOODSMVT_ITEM.STGE_LOC` |
| `ICE_Default_GM_Code` | `04` | `GOODSMVT_CODE.GM_CODE`, one value for all items |
| `ICE_Entry_UOM` | `ST` | `GOODSMVT_ITEM.ENTRY_UOM`; the event unit of measure (always `EACH`) is not used |
| `ICE_Default_Header_Text` | `Amazon ICE Inventory Adjustment` | `GOODSMVT_HEADER.HEADER_TXT` |
| `ICE_Posting_Date_Mode` | `today` | `today` or `occurred` (from `OccurredAt`) |
| `ICE Dedup Store Name` | `ICE_DEDUP` | Data Store for processed events, read and written |
| `ICE Dedup Retention Days` | `7` | Retention of a dedup entry |
| `ICE RFC Destination` | `ECC_RFC_ED3` | RFC destination of the BAPI receiver |
| `ICE Enable Logging` | `true` | Log attachments on or off |
| `ICE DLQ Name`, `ICE DLQ Access Type`, `ICE DLQ Retention Alert Days`, `ICE DLQ Expiration Days`, `ICE DLQ Compress`, `ICE DLQ Encrypt`, `ICE DLQ Transfer Exchange Properties` | as R2 (§6.2) | JMS receiver of *Park In DLQ*; same queue as R2 |

`Set ICE Config` copies the six `ICE_...` parameters into the properties the transform reads
(`ICE Default Plant`, `ICE Default Storage Location`, `ICE Default GM Code`, `ICE Entry UOM`,
`ICE Default Header Text`, `ICE Posting Date Mode`) and `ICE Enable Logging` into `enableLogging`.
Changing a value is a Configure-screen edit.

### 6.4 R4 parameters

`ICE Test HTTP Path` (`/ICE/Test`) and `ICE ProcessDirect Address` (`/MCF/Inventory/ChangeEvent`).

### 6.5 Maintenance summary

| What changes | Where | Redeploy a flow? |
|---|---|---|
| New or changed movement rule | Value Mapping artifact (web UI) | No |
| Plant, storage location, GM code, header text, unit, posting-date mode | Configure screen of R3 | No |
| Retry count, intervals, queue names | Configure screen of R1 and R2 | No |
| Structural change to the BAPI request | `transformInventoryChange.groovy` | Yes |

### 6.6 Subscription (one-time, outside the flows)

The ICE subscription delivers `InventoryLevelChange` notifications to the SQS queue `{{ICE Queue Name}}`.
The SQS queue access policy grants the SP-API principal. The ICE and ISN subscriptions use separate
queues.

---

## 7. Idempotency

```
ICE_DedupKey = base32( SHA256( ChangeId + "|" + first item EventId ) )[0:20]
```

- Step 2 computes the key before any SAP call, from `data.InventoryLevelChangeTransaction`, `Payload` or the top level of the body.
- Steps 3 to 5 check the Data Store. A hit is recognised when the Get returns this event's stored entry as the
  body (a JSON object with the same `changeId` and `eventId`), or when one of five Data Store timestamp header
  names is present. The Get leaves the incoming body in place on a miss, and that body has no top-level
  `changeId`, so it never matches. A hit is rejected with an error (§5a).
- Step 6 uses `ICE_DedupKey` as `REF_DOC_NO`, so the SAP audit value, the check and the write are the
  same key.
- Step 13 writes the entry only after the goods movement has posted. A parked or failed event (§5a) gets
  no entry, so its retry and its replay from the DLQ are accepted.
- The entry body holds `changeId`, `eventId`, `occurredAt` and the material document number, for audit
  in Monitor > Manage Stores (Appendix C).
- The key is item-level (it includes `EventId`), deterministic and 20 characters.
- A transaction is identified by `ChangeId` and its first item. Single-item transactions are the norm
  (§4.1); for a multi-item transaction the check covers the transaction as a whole.

`REF_DOC_NO` carries the full 20-character key. Classic ECC defines `REF_DOC_NO` (field XBLNR) with 16
characters (open point O-3).

---

## 8. Logging

**Monitor reference.** R1, R2 and R3 set the header `SAP_ApplicationID` to the first SKU of the first item
(`Product.Skus[0]`). Monitor shows it as the Application Message ID, so one search on a SKU finds its runs in
all three flows. Monitor matches the id as one exact string, so only one SKU is used. R1 and R2 set it right
after Set Initial Parameters and R3 in `computeDedupKey` (and again in `checkDuplicate`), before anything that
can fail. An event without a SKU gets no header. Headers do not cross the JMS queue or the ProcessDirect call,
so each flow sets its own.

| Flow | After | `title` |
|---|---|---|
| R1 | Set Initial Parameters | `ICEReceived` |
| R2 | Set Initial Parameters | `ICEIncoming` |
| R3 | Set ICE Config | `ICEIncoming` |
| R3 | Check Duplicate (inside the script) | `ICEDuplicateCheck` |
| R3 | Transform To BAPI (inside the script) | `ICEMappingResult` |
| R3 | Transform To BAPI | `GoodsMovementRequest` |
| R3 | Post BAPI_GOODSMVT_CREATE | `GoodsMovementResponse` |
| R3 | Park In DLQ | `ICERejected` |

A Content Modifier sets `title`, then `logMessage.groovy` from the ICE script collection
attaches the message. R2 and R3 both attach the event as received under `ICEIncoming`, so an R3 run
shows its input even when it ends as a duplicate or with no mapped items. `GoodsMovementResponse` holds the `RETURN` table and the material document, so
every posting outcome is visible in Monitor. The request and the response of the RFC call are both
attached. The Exception Subprocesses use `logException.groovy`.

Two attachments explain the quiet ends of R3, where no BAPI is called. The scripts write them
directly, without a log step, and skip them when `ICE Enable Logging` is `false`.

- `ICEDuplicateCheck` (every run): the dedup key, whether the event is a duplicate, whether the Get
  returned this event's stored entry, the Data Store header that matched, and the headers present after the
  Data Store Get. A duplicate run writes it before the error is thrown.
- `ICEMappingResult` (every run that reaches the transform): per item, the composite key and the
  result: `MAPPED` with `MOVE_TYPE`, `MOVE_REAS`, material and quantity; `NOT FOUND` when the Value
  Mapping has no `ICE_MOVE_TYPE` value for the key; `LOOKUP ERROR` with the exception message; or a
  note that the Value Mapping API is not available. The header lines give the item counts and the
  outcome (BAPI call or end).

---

## 9. Design decisions and open points

| # | Topic | Status |
|---|---|---|
| D-1 | Pattern and flow shape: JMS persistence, queue reader and DLQ in front of the business flow | Decided |
| D-2 | Movement type from the Value Mapping; unmapped = ignore, per item | Decided |
| D-3 | One `BAPI_GOODSMVT_CREATE` per transaction, single configured `GM_CODE` (`04`) | Decided |
| D-4 | Dedup key from `ChangeId` + first item `EventId`, computed once, one store for read and write | Decided |
| D-5 | R1 stores the full event; the scripts read the Amazon event, the envelope or the bare transaction; no `ChangeId` is a technical error | Decided |
| D-6 | `checkBapiReturn` before the dedup write; an empty `MATERIALDOCUMENT` or an E/A row means rejected | Decided |
| D-7 | SAP rejections parked in the BTP DLQ at once; technical failures retried from the BTP JMS queue with backoff, then parked | Decided |
| D-8 | Flow names, symbolic names and the ProcessDirect address of R1, R3 and R4 stay fixed, so an upload replaces the deployed flow; test endpoint `/ICE/Test` | Decided |
| O-1 | **JMS capacity.** Two more JMS queues (`ICE_JMS01`, `ICE_JMS_DLQ`) on top of the ISN queues; confirm Message Queues entitlement for four queues. ISN open point O-5 | Open, check tenant |
| O-2 | **Throughput and order.** `ICE JMS Concurrent Processes = 1` keeps events in arrival order. ICE event volume is not known; raise it if the queue backs up | Open, size with real volume |
| O-3 | **`REF_DOC_NO` width.** The 20-character key may be truncated or rejected where `XBLNR` is 16 characters. Options: a longer reference field, or the full key only in the Data Store | Open, confirm on the target release |
| O-4 | **Mixed `GM_CODE`.** Two items of one transaction that resolve to different GM codes cannot share one BAPI header. v1 uses one GM code; splitting a transaction by GM code is the extension | Open, revisit with real payloads |
| O-5 | **Posting date.** `today` is the UTC date, so an event processed in the Pacific evening posts with the next calendar day. A configurable timezone parameter is the fix; ISN has the same point | Open |
| O-6 | **Parked event order.** A parked event replayed after later events have posted lands out of order. Stock movements add up, but a replayed removal can be rejected again if stock is short | Operational note |
| O-7 | **Unparseable body.** A body that is not valid JSON leaves `ICE_DedupKey` empty and the transform raises an exception (local script test). The expected result is a technical error and a DLQ after the retries; the Data Store Get with an empty entry id is not covered by the local test | Open, test on the tenant |

---

## Appendix A: Goods movement BAPI

### A.1 Request (single item, `DISPOSITION_CHANGE | GRADING | FC | WAREHOUSE_DAMAGED | +`)

```xml
<rfc:BAPI_GOODSMVT_CREATE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <GOODSMVT_HEADER>
    <DOC_DATE>20261030</DOC_DATE>
    <PSTNG_DATE>20261030</PSTNG_DATE>
    <REF_DOC_NO>GKAOPTCBF2RWMYOWHG4S</REF_DOC_NO>
    <HEADER_TXT>Amazon ICE Inventory Adjustment</HEADER_TXT>
  </GOODSMVT_HEADER>
  <GOODSMVT_CODE>
    <GM_CODE>04</GM_CODE>
  </GOODSMVT_CODE>
  <GOODSMVT_ITEM>
    <item>
      <MATERIAL>TG60</MATERIAL>
      <PLANT>1200</PLANT>
      <STGE_LOC>0002</STGE_LOC>
      <MOVE_TYPE>908</MOVE_TYPE>
      <ENTRY_QNT>2</ENTRY_QNT>
      <ENTRY_UOM>ST</ENTRY_UOM>
      <MOVE_REAS>0001</MOVE_REAS>
    </item>
  </GOODSMVT_ITEM>
</rfc:BAPI_GOODSMVT_CREATE>
```

A transaction with several mapped items has one `item` per mapped item under the same header.

---

## Appendix B: BAPI response check

`MATERIALDOCUMENT` is the success flag: filled when the movement posts, empty when it does not.
`checkBapiReturn` sets `ICE_Result`:

- `POSTED`: `MATERIALDOCUMENT` filled and no `RETURN` row of type E or A. `ICE_MaterialDocument` and
  `ICE_MaterialDocumentYear` go into the dedup entry and the log. The body becomes the dedup entry
  (Appendix C) for step 13.
- `REJECTED`: otherwise. `ICE_ErrorText` holds the change id and every `RETURN` row, for the DLQ.

`ICE_ErrorText` reads
`Goods movement not posted for changeId <ChangeId>: <TYPE> <ID>/<NUMBER> <MESSAGE> | ...`, or
`no material document returned` when `RETURN` is empty.

---

## Appendix C: Dedup entry

Written by step 13 to `{{ICE Dedup Store Name}}`, entry id `ICE_DedupKey`:

```json
{
  "changeId": "chg-test-001",
  "eventId": "evt-test-001",
  "occurredAt": "2026-10-30T18:45:00Z",
  "materialDocument": "4900012345",
  "materialDocumentYear": "2026"
}
```

---

## Appendix D: Tech debt

### T-1 Dedup write after a posted movement

If the goods movement posts (step 9) but the dedup write (step 13) fails, the retry posts the movement
again. ISN has the same window (`T-2` in the ISN design). Closing it needs the dedup entry written in the
same unit of work as the post, or a check of the stock movement before posting.

### T-2 One GM code per transaction

See O-4. A transaction with items that need different GM codes needs one BAPI call per code.
