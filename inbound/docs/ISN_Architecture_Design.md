# Inbound Shipment Notification (ISN): Architecture and Overall Design

Amazon `INBOUND_SHIPMENT_RECEIPT` notification → SAP ECC goods receipt, SAP BTP Integration Suite (CPI)
Version: v1
Status: Design. The built flows are in `inbound/iFlows/isn/`.

---

## 0. What this document is

This is the architecture for the **Inbound Shipment Notification feature**: Amazon reports units it has
received at the fulfillment center, and SAP posts the matching goods receipt against the STO outbound
delivery.

It is the third part of the inbound process:

| Feature | Document | Result in SAP |
|---|---|---|
| Inbound Plan | `InboundPlan_Architecture_Design.md` | STO has a confirmed Amazon plan |
| Inbound Shipment | `InboundShipment_Architecture_Design.md` | Delivery has an Amazon shipment |
| **Inbound Shipment Notification (this document)** | `ISN_Architecture_Design.md` | Goods receipt posted at the receiving plant |

The feature is push-driven. Amazon sends the notification to an SQS queue. A listener flow moves it
into a BTP message queue (JMS), a queue reader hands it to the business flow, and the business flow
posts `BAPI_GOODSMVT_CREATE`. A rejection from SAP goes straight to a dead-letter queue (DLQ) in BTP; a
technical failure is retried from the JMS queue with backoff and moved to the DLQ after the configured
number of retries.

**Scope of v1**

| In scope | Out of scope |
|---|---|
| Receive `INBOUND_SHIPMENT_RECEIPT` from SQS | Subscription setup (one-time SP-API Notifications setup, §6.4) |
| Persist each notification in a BTP JMS queue; park SAP rejections in a DLQ, retry technical failures | Writing receipt status to delivery texts |
| Look up the delivery and its STO from `externalReferenceId` | Shipment `CLOSED` handling and final reconciliation |
| Post received units (total) as a goods receipt (101) against delivery and STO | Replaying missed notifications (Amazon offers no replay, §9) |
| Idempotency on `NotificationId` + `updatedTime` | |

**Design premises (decided)**

1. **One script collection for the Inbound package.** The flows reference the collection
   `Reusable_Groovy_Scripts_for_Amazon_accelerators_Inbound` (`logMessage.groovy`, `logException.groovy`), which is
   imported once with the package and used by the Plan, Shipment and ISN flows.
2. **The notification is the contract.** The format is the JSON Schema
   `InboundShipmentReceiptNotification.json` together with the behavior in the developer guide chapter
   "Inbound Notifications" (§4).
3. **The delivery number is the key into SAP.** The Inbound Shipment feature sends the delivery number
   (VBELN) as the shipment's `externalReferenceId`, and Amazon returns it on every notification.
4. **One notification posts one material document.** All lines of a notification go into one
   `BAPI_GOODSMVT_CREATE` call.
5. **Idempotency** is keyed on `NotificationId` + `updatedTime` (§7).
6. **Functional errors are parked, technical errors are retried.** When SAP answers with an error, the
   business flow parks the notification in the BTP dead-letter queue at once. When a call throws, the
   queue reader retries from the JMS queue with backoff and parks it once the retry count is reached
   (§5a). SQS is only the inbound transport.
7. **One delivery item per Amazon SKU.** Each material appears on one delivery item, so a notification
   line matches its delivery item on `amazonSku` = `MATNR` alone (tech debt T-1).

---

## 1. The four flows

| # | Flow name | Trigger | Role |
|---|---|---|---|
| R1 | **Receive Inbound Shipment Notifications via SQS** | SQS poll | Pick up each notification and store it unchanged in JMS queue `{{ISN JMS Queue Name}}` |
| R2 | **Read Inbound Shipment Notifications from Message Queue** | JMS queue | Hand each notification to R3; on failure retry with backoff, then move it to the DLQ |
| R3 | **Receive Inbound Shipment Notification from Amazon To ECC** | ProcessDirect (from R2 or R4) | Dedup check, look up delivery and STO, post the goods receipt, record the notification as processed; park SAP rejections in the DLQ |
| R4 | **TEST - ISN HTTP Test Harness** | HTTPS (Postman) | Test-only entry: post a notification JSON straight to R3 |

Production chain: **SQS → R1 → JMS `{{ISN JMS Queue Name}}` → R2 → R3 → SAP ECC**, with
**R3 → JMS `{{ISN DLQ Name}}`** for SAP rejections and **R2 → JMS `{{ISN DLQ Name}}`** for technical
failures that keep failing.

---

## 2. Architecture diagram

```
 Amazon UIB          AWS                    SAP BTP Integration Suite                                    SAP ECC
 ──────────         ─────                   ─────────────────────────                                    ───────
 INBOUND_SHIPMENT_ ► SQS queue ► R1 Receive Inbound Shipment Notifications via SQS
 RECEIPT             (ISN)        │ End → JMS receiver
                                  ▼
                           [JMS ISN_JMS01] ◄──── redeliver with backoff ────┐
                                  │ JMS sender                              │ retries left
                                  ▼                                         │
                           R2 Read Inbound Shipment Notifications from Message Queue ── retries used up ──► [JMS ISN_JMS_DLQ]
                                  │ ProcessDirect /MCF/Inbound/ShipmentNotification
                                  ▼
 Postman ─HTTPS─► R4 TEST ──► R3 Receive Inbound Shipment Notification from Amazon To ECC
                                  │ 1 Dedup gate (Data Store, NotificationId + updatedTime)
                                  │ 2 BAPI_DELIVERY_GETLIST ────────────────────────────────────►  receiving plant, items, STO
                                  │ 3 BAPI_GOODSMVT_CREATE (Transaction Commit) ────────────────►  material document
                                  │ 4 Check RETURN of GetList and GR
                                  ├─ posted ───► 5 Write dedup entry
                                  └─ rejected ─► Park In DLQ ──────────────────────────────────► [JMS ISN_JMS_DLQ]
```

---

## 3. Flow responsibilities (detail)

### R1: Receive Inbound Shipment Notifications via SQS

| Step | Palette element |
|---|---|
| Sender | AWS adapter (SQS), queue `{{ISN Queue Name}}` |
| Set Initial Parameters | Content Modifier: `enableLogging`, `title` |
| Set Monitor Reference | Groovy `setMonitorReference`: header `SAP_ApplicationID` = the delivery number (`externalReferenceId`, zero-padded to 10 digits when numeric); the body is not changed |
| Log Notification | `logMessage.groovy` (script collection) |
| End → JMS receiver | End message event to a JMS receiver, queue `{{ISN JMS Queue Name}}` |

R1 stores the **full notification unchanged**. SQS post-processing deletes the message once it is stored
in JMS. From that point the notification lives in BTP.

### R2: Read Inbound Shipment Notifications from Message Queue

Main process:

| Step | Palette element | What it does |
|---|---|---|
| Sender | JMS sender, queue `{{ISN JMS Queue Name}}`; retry interval, exponential backoff and max retry interval from config | Read one notification |
| Set Initial Parameters | Content Modifier | Logging parameters |
| Set Monitor Reference | Groovy `setMonitorReference` (the file R1 uses) | Header `SAP_ApplicationID` = the delivery number, before anything that can fail, so a retried, parked or rejected run carries it; headers do not cross the JMS queue, so R2 sets its own |
| Log Incoming Message | `logMessage.groovy` | Attach the notification (`ISNIncoming`) |
| End → ProcessDirect | End message event to a ProcessDirect receiver `{{ISN ProcessDirect Address}}` | Call R3 |

Exception Subprocess 1 (an error from R3 arrives here): Error Start → Log Exception → **Classify Error** (Groovy `classifyError`: sets `ISN_Duplicate` to `true` when the exception or one of its causes holds the text `Duplicate notification rejected`, else `false`) → **Call standard
retry handling** (local process) → End.

Local process *standard retry handling*:

| Step | Palette element | What it does |
|---|---|---|
| Max # of retries reached? | Router, routes in this order: `${property.ISN_Duplicate} = 'true'` → Duplicate; `${header.SAPJMSRetries} > '{{ISN JMS Retry Count}}'` → Yes; default → No | `SAPJMSRetries` is set by the JMS sender on each redelivery |
| Duplicate: Set custom status → End | Content Modifier (`SAP_MessageProcessingLogCustomStatus` = `Duplicate Rejected`), then End | A duplicate is rejected by R3 with an error. R2 neither retries nor parks it; ending normally removes it from `{{ISN JMS Queue Name}}`, and the error text stays in the Monitor through *Log Exception* |
| Yes: Set custom status → Send to DLQ → End | Content Modifier, then Send → JMS receiver, queue `{{ISN DLQ Name}}` | Park the notification; ending normally removes it from `{{ISN JMS Queue Name}}` |
| No: Set custom status → Error End | Content Modifier, then Error End | The JMS sender keeps the message and redelivers it after the retry interval |

Exception Subprocess 2 (inside the local process): Log Exception → Error End.

### R3: Receive Inbound Shipment Notification from Amazon To ECC

| # | Step | Palette element | What it does |
|---|---|---|---|
| 1 | Set ISN Config | Content Modifier | Copy iFlow parameters into properties |
| 1a | Set title + Log | Content Modifier + `logMessage.groovy` | Attach the notification as received (`ISNIncoming`) |
| 2 | Compute Dedup Key | Groovy `computeDedupKey` | Stash the body in `ISN_OriginalBody`, compute `ISN_DedupKey` (§7). Set the header `SAP_ApplicationID` (and property `ISN_ApplicationId`) to `externalReferenceId`, zero-padded to 10 digits when numeric, before any check that can fail: Monitor shows it as the Application Message ID and one search finds every run of a delivery. A notification without `externalReferenceId` gets no header |
| 3 | Dedup Select | Data Store Get on `{{ISN Dedup Store Name}}`, entry id `${property.ISN_DedupKey}`, a missing entry is not an error | Look up the key; a found entry replaces the body with the stored entry |
| 4 | Check Duplicate | Groovy `checkDuplicate` | Set the header `SAP_ApplicationID` again from `ISN_ApplicationId`; set `ISN_IsDuplicate`; when the Get returned this notification's stored entry (same `notificationId` and `updatedTime`) or a Data Store timestamp header is present, restore the body, attach `ISNDuplicateCheck` (key, result, matched signal, headers seen) and throw `Duplicate notification rejected: dedup key ..., NotificationId ..., updatedTime ..., already posted for delivery ... as material document .../...`. The error ends R3 in its Exception Subprocess (Last Error in the Monitor) and goes back to the caller. No SAP call is made |
| 5 | Already Processed? | Router: `${property.ISN_IsDuplicate} = 'true'` → End; default → continue | A duplicate does not reach this router while step 4 throws; the Duplicate route is the fallback |
| 6 | Parse Notification | Groovy | Read shipment id, `externalReferenceId`, `updatedTime`, unit lines (§4). Set `ISN_Result = IGNORED` for R-TYPE and a blank `externalReferenceId` |
| 7 | Relevant? | Router: `${property.ISN_Result} = 'IGNORED'` → End; default → continue | |
| 8 | Build GetList Request | Groovy | `BAPI_DELIVERY_GETLIST` for the delivery (Appendix A) |
| 8a | Set title + Log | Content Modifier + `logMessage.groovy` | Attach the GetList request (`DeliveryRequest`) |
| 9 | Get Delivery | Request Reply → RFC | |
| 9a | Set title + Log | Content Modifier + `logMessage.groovy` | Attach the GetList response (`DeliveryResponse`) |
| 10 | Parse Delivery | Groovy | Receiving plant (header WERKS) and items: POSNR, MATNR, MEINS, VGBEL (STO), VGPOS (STO item). Set `ISN_Result = REJECTED` with `ISN_ErrorText` when `RETURN` has a row of type E or A or no delivery header comes back |
| 11 | Delivery Found? | Router: `${property.ISN_Result} = 'REJECTED'` → Process Call *Park In DLQ* → End; default → continue | |
| 12 | Build GR BAPI | Groovy | Match lines to delivery items, build `BAPI_GOODSMVT_CREATE` (Appendix B). Set `ISN_Result = REJECTED` for R-AMBIGUOUS and R-DATE |
| 13 | Anything To Post? | Router: `${property.ISN_Result} = 'REJECTED'` → Process Call *Park In DLQ* → End; `${property.ISN_HasItems} = 'true'` → post; default → End | |
| 14 | Set title + Log | Content Modifier + `logMessage.groovy` | Attach the BAPI request (`GoodsReceiptRequest`) |
| 15 | Post BAPI_GOODSMVT_CREATE | Request Reply → RFC, Transaction Commit enabled | |
| 16 | Set title + Log | Content Modifier + `logMessage.groovy` | Attach the BAPI response (`GoodsReceiptResponse`) |
| 17 | Check BAPI Return | Groovy `CheckBapiReturn` | Set `ISN_Result = POSTED` with the material document, or `REJECTED` with `ISN_ErrorText` when `MATERIALDOCUMENT` is empty or `RETURN` has a row of type E or A |
| 18 | Posted? | Router: `${property.ISN_Result} = 'POSTED'` → step 19; default → Process Call *Park In DLQ* → End | |
| 19 | Write Dedup Key | Data Store Write, retention `{{ISN Dedup Retention Days}}` | Record the notification as processed (§7) |
| | Exception Subprocess | `logException.groovy` → Error End | Technical errors only: RFC failure, SAP unavailable, timeout. No dedup entry; the failure returns to R2, which retries and parks after the retry count |

Local Integration Process *Park In DLQ* (called from steps 11, 13 and 18):

| Step | Palette element | What it does |
|---|---|---|
| Prepare DLQ Message | Content Modifier | Body = `${property.ISN_OriginalBody}` (the notification as received); headers `ISN_ErrorText`, `ISN_Delivery`, `ISN_DedupKey` |
| Log Rejection | Content Modifier + `logMessage.groovy` | Attach the notification with title `ISNRejected` |
| Send to DLQ | Send → JMS receiver, queue `{{ISN DLQ Name}}` | Park the notification |
| Notify Alert | Process Call → local process *Notify Alert* | Send the rejection email after the notification is in the DLQ |

Local Integration Process *Notify Alert* (called from *Park In DLQ*; the same process as the UIB flows, without the Data Store note):

| Step | Palette element | What it does |
|---|---|---|
| Build Mail | Groovy `buildAlertMail` | Set `alertSend` to `false` when `{{ISN Alerts Enabled}}` is `false` or `{{ISN Alert Mail To}}` is blank; else set headers `CamelMailTo`, `CamelMailFrom` (`{{ISN Alert Mail From}}`), `CamelEmailSubject` (`{{ISN Alert Subject Prefix}} Notification rejected: delivery <vbeln>`) and a text body: the reason from `ISN_ErrorText` (one SAP `RETURN` row per line), the delivery, the Amazon shipment id, `NotificationId`, `updatedTime`, the dedup key and the DLQ name. The notification payload is not put in the email |
| Send? | Router: `${property.alertSend} = 'false'` → End; default → Send Mail | |
| Send Mail | Send → Mail receiver, `{{ISN SMTP Address}}`, STARTTLS, credential alias `{{ISN Alert Credential Name}}`; subject, sender and recipient from the headers, body `${in.body}` | |
| Exception Subprocess | `logException.groovy` → End | A mail problem is logged and ends normally, so it never stops the caller: the notification stays parked and R3 completes |

A parked notification gets no dedup entry, so its replay is processed as new. R3 completes normally
after parking, so R2 completes and the message leaves `{{ISN JMS Queue Name}}` without a retry.

A notification that is irrelevant (step 7), or whose lines all resolve to nothing to post (step 13),
ends without a BAPI call and without a dedup entry, the same path ICE takes for an event with no mapped
items (§5).

### R4: TEST - ISN HTTP Test Harness

| Step | Palette element |
|---|---|
| Sender | HTTPS, path `{{ISN Test HTTP Path}}`, role `ESBMessaging.send` |
| Relay To ISN Flow | External Call → ProcessDirect `{{ISN ProcessDirect Address}}` |

R4 calls R3 directly, bypassing SQS and JMS, so a technical error comes straight back in the Postman
response. A functional rejection is parked in the DLQ, as in production.
The body is the full notification JSON (§4.2). A test run uses a fresh `NotificationId` or
`updatedTime`; a repeated pair is rejected at step 4 and comes back to the caller as the error `Duplicate notification rejected: ...`.

---

---

## 4. The notification

### 4.1 Contract

Source: `InboundShipmentReceiptNotification.json` (JSON Schema) and developer guide `07-notifications.md`.

| Field | Required | Use in R3 |
|---|---|---|
| `NotificationType` | yes | Must be `INBOUND_SHIPMENT_RECEIPT` |
| `NotificationMetadata.NotificationId` | yes | Dedup key, with `updatedTime` (§7) |
| `Payload.inboundShipmentReceiptNotification.id` | yes | Amazon shipment id, logged |
| `...externalReferenceId` | no (always sent by the Inbound Shipment feature) | Delivery number (VBELN) |
| `...updatedTime` | yes | Dedup key, with `NotificationId` (§7); document date of the goods receipt. An ISO date-time (`2026-10-30T08:25:00Z`) or a Unix timestamp; Amazon sends microseconds (R-DATE) |
| `...unitSummaries[].productIdentifier.amazonSku` | yes | Material (Amazon SKU = MATNR) |
| `...unitSummaries[].planLineItem` | yes | Logged |
| `...unitSummaries[].updateAmounts.totalAmount.value` | no (treated as 0) | Quantity posted (accepted + damaged) |
| `...unitSummaries[].updateAmounts.acceptedAmount.value` / `damagedAmount.value` | no | Logged; not used for posting (O-1) |

Behavior (developer guide):

- **Amounts are increments.** Each notification carries the change since the previous one, not a running
  total. A correction arrives as a negative value.
- **One notification per shipment per period.** Once a day in production (prior midnight-to-midnight,
  America/Los_Angeles), every 5 minutes in sandbox. No notification is sent for a period with no change.
- **Notifications stop when the shipment is `CLOSED`.**
- **Amazon may send a notification more than once**, so the receiver is idempotent (§7).

### 4.2 Example (delivery 0080018944, one unit of TG60 received)

```json
{
  "NotificationVersion": "1.0",
  "NotificationType": "INBOUND_SHIPMENT_RECEIPT",
  "PayloadVersion": "1.0",
  "EventTime": "2026-10-30T08:30:00Z",
  "NotificationMetadata": {
    "ApplicationId": "amzn1.sellerapps.app.<your-app-id>",
    "SubscriptionId": "<subscription-id>",
    "PublishTime": "2026-10-30T08:30:05Z",
    "NotificationId": "d0e9e693-c3ad-4373-979f-ed4ec98dd746"
  },
  "Payload": {
    "inboundShipmentReceiptNotification": {
      "id": "<shipment id from delivery text 0003>",
      "inboundConfigurationId": "<ICID>",
      "externalReferenceId": "0080018944",
      "updatedTime": "2026-10-30T08:25:00Z",
      "unitSummaries": [
        {
          "planId": "60679b25-7698-4045-9ab7-ddba59a935a5",
          "planLineItem": "lineItem_13fdae7f-ee36-4720-bb55-585b463e6a70",
          "productIdentifier": { "amazonSku": "TG60" },
          "updateAmounts": {
            "totalAmount":    { "value": 1, "unit": "EACH" },
            "acceptedAmount": { "value": 1, "unit": "EACH" },
            "damagedAmount":  { "value": 0, "unit": "EACH" }
          }
        }
      ]
    }
  }
}
```

---

## 5. Posting rules

| Rule | Behavior |
|---|---|
| R-TYPE | `NotificationType` other than `INBOUND_SHIPMENT_RECEIPT`: logged, ends at step 7, nothing posted |
| R-DELIVERY | `externalReferenceId` blank: the shipment was not created by this accelerator; logged, ends at step 7. `BAPI_DELIVERY_GETLIST` returns no delivery or a `RETURN` row of type E or A: parked in the DLQ (§5a) |
| R-MATCH | Each unit line is matched to the delivery item whose `MATNR` equals `amazonSku` (packaging items `PSTYV = HUPM` excluded). A line with no matching item is logged and skipped; the other lines still post |
| R-AMBIGUOUS | A SKU that appears on more than one delivery item breaks premise 7: parked in the DLQ (§5a, tech debt T-1) |
| R-QTY | `totalAmount.value` > 0 posts movement type `{{ISN Movement Type}}` (101). `0` or missing skips the line |
| R-NEGATIVE | `totalAmount.value` < 0 posts the absolute value with `{{ISN Reversal Movement Type}}` (102) (open point O-2) |
| R-ONE-DOC | All posting lines of one notification go into one `BAPI_GOODSMVT_CREATE`. A line set with both 101 and 102 posts as one document with mixed movement types (open point O-2) |
| R-NOTHING | No posting lines at all: ends cleanly, no BAPI call, no dedup entry |
| R-DATE | `updatedTime` is read as an ISO date-time (the first ten characters, `yyyy-MM-dd`) or as a Unix timestamp whose unit follows the digit count (up to 11 digits seconds, 12-14 milliseconds, 15-17 microseconds, 18 or more nanoseconds; Amazon sends microseconds, for example `1793692898000000`), and converted to a UTC date `yyyyMMdd` for `DOC_DATE` (and `PSTNG_DATE` in mode `received`). Blank gives today. Any other value, an impossible date, or a year outside 2000-2100 is parked in the DLQ at once (§5a), before the BAPI call |
| R-RETURN | An empty `MATERIALDOCUMENT` in the BAPI response, or any `RETURN` row of type E or A: parked in the DLQ (§5a) |

### 5b. Monitor reference

R1, R2 and R3 set the header `SAP_ApplicationID` to the delivery number (`externalReferenceId`, zero-padded to 10 digits when numeric), in the first script that reads the notification: R1 and R2 in *Set Monitor Reference*, R3 in *Compute Dedup Key* (and again in *Check Duplicate*). Monitor shows it as the Application Message ID, and one search finds every run of a delivery in the three flows. A notification without `externalReferenceId` gets no header.

### 5a. Error handling

Two kinds of error, two paths:

| Error | Recognized by | Examples | Path |
|---|---|---|---|
| **Functional** | SAP answered, and the answer says no | `BAPI_DELIVERY_GETLIST`: `RETURN` row of type E or A, or no delivery returned. `BAPI_GOODSMVT_CREATE`: empty `MATERIALDOCUMENT` or a `RETURN` row of type E or A (`M7 022` quantity exceeded, material not maintained at the plant, posting period closed, material locked). R-AMBIGUOUS, R-DATE | R3 parks the notification in `{{ISN DLQ Name}}` at once, with the reason in header `ISN_ErrorText`, and sends a rejection email to `{{ISN Alert Mail To}}`. No retry |
| **Technical** | No usable answer: the call throws | RFC destination unreachable, SAP unavailable, timeout | R3's Exception Subprocess logs it and ends with Error End. R2 retries from `{{ISN JMS Queue Name}}` after `{{ISN JMS Retry Interval}}`, with exponential backoff up to `{{ISN JMS Max Retry Interval}}`, and parks the notification in `{{ISN DLQ Name}}` once `SAPJMSRetries` exceeds `{{ISN JMS Retry Count}}` |

With the default settings (retry count 3, interval 2 minutes, backoff on) a technical failure that does not
clear is delivered five times (`SAPJMSRetries` 0 to 4) and then reaches the DLQ. That count assumes the JMS adapter
starts `SAPJMSRetries` at 0, which is not verified on the tenant.

A temporary SAP condition reported in `RETURN`, such as a material locked by a user, is functional by
this rule and is parked at the first attempt; it is replayed once the lock is gone.

Parked notifications are visible in **Monitor → Manage Stores → Message Queues**, queue `{{ISN DLQ Name}}`,
and expire after `{{ISN DLQ Expiration Days}}`. A functional rejection carries its reason in header
`ISN_ErrorText` and in the `ISNRejected` attachment; a technical one has its reason in the exception log
of the last R3 run.

**Replay:** fix the cause in SAP, then move the message from `{{ISN DLQ Name}}` back to
`{{ISN JMS Queue Name}}` in the Message Queues monitor, or download it and post it to R4. No dedup entry
exists for a parked notification, so R3 processes it as new.

All queues are inside BTP; no AWS-side configuration beyond the inbound SQS queue is needed.

---

## 6. Configuration

### 6.1 R1 parameters

| Parameter | Default | Meaning |
|---|---|---|
| `ISN Queue Name` | `Test-Merchant0-ISN` | SQS queue the ISN subscription delivers to |
| `ISN SQS Account Number` | `123456789012` | AWS account that owns the SQS queue |
| `ISN Region Name` | `us-east-2` | Queue region |
| `ISN SQS Access Key` / `ISN SQS Secret Key` | `sqsalias_isenguard` / `sqssecret_isenguard` | Security material names |
| `ISN SQS Max Messages` | `10` | Messages per poll |
| `ISN SQS Poll Delay` | `60000` | Poll delay, ms |
| `ISN SQS Visibility Timeout` | `30` | Seconds before a message not yet stored in JMS is visible again |
| `ISN SQS Wait Time Seconds` | `20` | Long-poll wait |
| `ISN JMS Queue Name` | `ISN_JMS01` | JMS queue the notification is stored in |
| `ISN JMS Expiration Days` | `30` | Expiration period of a stored notification |
| `ISN JMS Retention Alert Days` | `2` | Retention threshold for the queue monitor alert |
| `ISN JMS Compress` / `ISN JMS Encrypt` | `1` / `1` | Compress and encrypt the stored message |
| `ISN JMS Access Type` | `Non-Exclusive` | Queue access type |
| `ISN JMS Transfer Exchange Properties` | `0` | Exchange properties not stored with the message |
| `ISN Enable Logging` | `true` | Log attachment on or off |
| `ISN Log Title` | `ISNReceived` | Title of the notification attachment |

The AWS account number on the SQS sender is fixed in the channel.

The defaults are those of the standard SQS listener and JMS persistence flow.

### 6.2 R2 parameters

| Parameter | Default | Meaning |
|---|---|---|
| `ISN JMS Queue Name` | `ISN_JMS01` | Queue read |
| `ISN JMS Retry Interval` | `2` | First retry interval, minutes |
| `ISN JMS Exponential Backoff` | `1` | Double the interval on each retry |
| `ISN JMS Max Retry Interval` | `60` | Ceiling for the retry interval, minutes |
| `ISN JMS Concurrent Processes` | `1` | Parallel consumers |
| `ISN JMS Sender DLQ` | `1` | JMS sender dead-letter setting |
| `ISN JMS Access Type` | `Non-Exclusive` | Queue access type |
| `ISN JMS Retry Count` | `3` | Retries before the DLQ |
| `ISN DLQ Name` | `ISN_JMS_DLQ` | Dead-letter queue |
| `ISN DLQ Expiration Days` | `30` | Expiration period of a parked notification |
| `ISN DLQ Retention Alert Days` | `2` | Retention threshold for the queue monitor alert |
| `ISN DLQ Compress` / `ISN DLQ Encrypt` | `1` / `1` | Compress and encrypt the parked message |
| `ISN DLQ Access Type` | `Non-Exclusive` | DLQ access type |
| `ISN DLQ Transfer Exchange Properties` | `0` | Exchange properties not stored with the parked message |
| `ISN ProcessDirect Address` | `/MCF/Inbound/ShipmentNotification` | R3 address |
| `ISN Log Title` | `ISNIncoming` | Title of the incoming-notification attachment |
| `ISN Enable Logging` | `true` | Log attachments on or off |

### 6.3 R3 parameters

| Parameter | Default | Meaning |
|---|---|---|
| `ISN ProcessDirect Address` | `/MCF/Inbound/ShipmentNotification` | Sender address |
| `ISN Dedup Store Name` | `ISN_DEDUP` | Data Store for processed notifications |
| `ISN Dedup Retention Days` | `7` | Retention of a dedup entry (ICE value) |
| `ISN GM Code` | `01` | `GOODSMVT_CODE` (goods receipt for purchase order) |
| `ISN Movement Type` | `101` | Movement type for received units |
| `ISN Reversal Movement Type` | `102` | Movement type for negative corrections |
| `ISN Movement Indicator` | `B` | `MVT_IND` (goods movement for purchase order) |
| `ISN Default Storage Location` | `0002` | `STGE_LOC` at the receiving plant |
| `ISN Posting Date Mode` | `today` | `today` or `received` (from `updatedTime`) |
| `ISN RFC Destination` | `ECC_RFC_ED3` | RFC destination of both RFC receivers (GetList and GR) |
| `ISN Enable Logging` | `true` | Log attachments on or off |
| `ISN Alerts Enabled` | `true` | Master switch for the rejection email (`true`/`false`) |
| `ISN SMTP Address` | `smtp.gmail.com:587` | SMTP host and port of the Mail receiver (STARTTLS); the value of the UIB flows |
| `ISN Alert Credential Name` | `EmailAlert` | Security Material alias (user and password) of the Mail receiver; the alias the UIB flows use |
| `ISN Alert Mail From` | `alerts@example.com` | Sender address of the rejection email; the value of the UIB flows |
| `ISN Alert Mail To` | `alerts@example.com` | Recipients of the rejection email (a blank value sends none); the value of the UIB functional recipients |
| `ISN Alert Subject Prefix` | `[UIB ISN]` | Prefix of the rejection email subject |
| `ISN DLQ Name`, `ISN DLQ Access Type`, `ISN DLQ Retention Alert Days`, `ISN DLQ Expiration Days`, `ISN DLQ Compress`, `ISN DLQ Encrypt`, `ISN DLQ Transfer Exchange Properties` | as R2 (§6.2) | JMS receiver of *Park In DLQ*; same queue as R2 |

R4: `ISN Test HTTP Path` (`/isn-test`) and `ISN ProcessDirect Address`, as the ICE test harness.

### 6.4 Subscription (one-time, outside the flows)

Developer guide "How to Subscribe":

- Notification type `INBOUND_SHIPMENT_RECEIPT`, `payloadVersion` `1.0` in the `createSubscription` body.
- Destination and subscription are created against the base URL of the target environment (sandbox or
  production).
- The SQS queue access policy grants the SP-API principal. Sandbox and production use the same principal.

---

## 7. Idempotency

Same mechanism as ICE:

```
ISN_DedupKey = base32( SHA256( NotificationId + "|" + updatedTime ) )[0:20]
```

- Step 2 computes the key before any SAP call.
- Steps 3 to 5 check the Data Store. A hit is recognised from the stored entry that the Get returns as the
  body (same `notificationId` and `updatedTime` as the notification); a Data Store timestamp header also
  marks a hit. On a miss the Get leaves the incoming notification in place (ICE lesson), and it has no
  top-level `notificationId`, so it never matches.
- A duplicate is rejected with the error `Duplicate notification rejected: ...`. R2 neither retries nor parks it; a functional rejection of a new notification (§5a) is parked in the DLQ, and a
  technical error is retried and then parked by R2.
- Step 19 writes the entry only after the goods receipt has posted. A parked or failed notification
  (§5a) gets no entry, so its retry and its replay from the DLQ are accepted.
- The entry body holds `NotificationId`, `updatedTime`, shipment id, delivery number and material
  document number, for audit in Monitor > Manage Stores.

The two inputs are the developer guide's dedup combination (FAQ "How do I detect a duplicate
notification?"). `NotificationId` is read from `NotificationMetadata`, `updatedTime` from
`Payload.inboundShipmentReceiptNotification`. The key is the base32 form of the SHA-256 hash of `NotificationId | updatedTime`, cut to 20 characters.

`REF_DOC_NO` carries the delivery number, per the agreed GR sample, so the material document points
at its delivery.

---

## 8. Logging

| Flow | After | `title` |
|---|---|---|
| R2 | Set Initial Parameters | `ISNIncoming` |
| R3 | Set ISN Config | `ISNIncoming` |
| R3 | Build GetList Request | `DeliveryRequest` |
| R3 | Get Delivery | `DeliveryResponse` |
| R3 | Build GR BAPI | `GoodsReceiptRequest` |
| R3 | Post BAPI_GOODSMVT_CREATE | `GoodsReceiptResponse` |
| R3 | Park In DLQ | `ISNRejected` |

Same pattern as the Inbound Shipment flows: a Content Modifier sets `title`, then `logMessage.groovy`
from the Reusable Groovy Scripts collection. `GoodsReceiptResponse` holds the `RETURN` table and the
material document, so every posting outcome is visible in Monitor. `DeliveryResponse` holds the delivery
header, items and `RETURN` of `BAPI_DELIVERY_GETLIST`, so a delivery rejection can be traced to what ECC returned. R2 and R3 both attach
each notification as received under `ISNIncoming`, so an R3 run shows its input even when it is rejected as a
duplicate or ends as irrelevant. The Exception Subprocesses use `logException.groovy`.

---

## 9. Design decisions and open points

| # | Topic | Status |
|---|---|---|
| D-1 | Pattern and flow shape: SQS listener, JMS persistence, queue reader and DLQ in front of the business flow | Decided |
| D-2 | Delivery and STO lookup through `BAPI_DELIVERY_GETLIST` keyed on `externalReferenceId` | Decided |
| D-3 | GR via `BAPI_GOODSMVT_CREATE`, GM code 01, movement 101, `MVT_IND = B`, delivery and PO references on each item | Decided (agreed sample) |
| D-4 | Dedup key from `NotificationId` + `updatedTime`, ICE mechanism | Decided |
| D-5 | R1 stores the full notification (no unwrap) in JMS | Decided, needed for D-4 |
| D-6 | `CheckBapiReturn` before the dedup write; an empty `MATERIALDOCUMENT` or an E/A row means rejected | Decided. BAPIs report errors in the `RETURN` table, not as RFC exceptions; the material document is filled only when the receipt posts |
| D-7 | Receiving plant from the delivery header `WERKS`; storage location from config | Decided |
| D-8 | SAP rejections (GetList or GR) parked in the BTP DLQ at once; technical failures retried from the BTP JMS queue with backoff, then parked | Decided |
| O-1 | **Damaged units.** `totalAmount` includes damaged units, so they are received into unrestricted stock with the rest. Option: split the line and post `damagedAmount` into blocked stock (`STCK_TYPE`) | Open |
| O-2 | **Negative corrections.** 102 against the delivery is the proposed reversal; behavior on ED3 not yet verified, nor whether 101 and 102 lines can share one document | Open, test on ED3 |
| O-5 | **JMS capacity.** Two JMS queues (`ISN_JMS01`, `ISN_JMS_DLQ`) need the tenant's JMS entitlement; confirm Message Queues is available on the tenant | Open, check tenant |
| O-6 | **Missed notifications.** Amazon has no replay. `getInboundShipment` returns running totals and is the reconciliation source | Out of scope v1 |

---

## Appendix A: RFC reads

### A.1 BAPI_DELIVERY_GETLIST (steps 8 to 10)

Request, as in Inbound Shipment Flow 2 (verified on ED3):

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

The delivery number is padded to 10 digits.

| Table | Field | Use |
|---|---|---|
| RETURN | TYPE, ID, NUMBER, MESSAGE | E or A row: rejected (R-DELIVERY) |
| ET_DELIVERY_HEADER | VBELN | none returned: rejected (R-DELIVERY) |
| | WERKS | `PLANT` (receiving plant) |
| ET_DELIVERY_ITEM | POSNR | `DELIV_ITEM` |
| | MATNR | match to `amazonSku`, `MATERIAL` |
| | MEINS | `ENTRY_UOM` |
| | VGBEL | `PO_NUMBER` (STO) |
| | VGPOS | `PO_ITEM`, last 5 characters (`000010` → `00010`) |
| | PSTYV | `HUPM` items excluded |

`WERKS` on the delivery item is the supplying plant; the header `WERKS` is the receiving plant
(`1200` on ED3 for delivery 0080018944).

---

## Appendix B: Goods receipt BAPI

### B.1 Field mapping

| BAPI field | Value |
|---|---|
| `GOODSMVT_HEADER.PSTNG_DATE` | today, or `updatedTime` date per `{{ISN Posting Date Mode}}` |
| `GOODSMVT_HEADER.DOC_DATE` | `updatedTime` as a UTC date, `yyyyMMdd` (R-DATE) |
| `GOODSMVT_HEADER.REF_DOC_NO` | delivery number |
| `GOODSMVT_CODE.GM_CODE` | `{{ISN GM Code}}` (01) |
| `item.MATERIAL` | delivery item MATNR |
| `item.PLANT` | delivery header WERKS |
| `item.STGE_LOC` | `{{ISN Default Storage Location}}` |
| `item.MOVE_TYPE` | 101, or 102 for a negative value |
| `item.MVT_IND` | `{{ISN Movement Indicator}}` (B) |
| `item.ENTRY_QNT` | abs(`totalAmount.value`), 3 decimals |
| `item.ENTRY_UOM` | delivery item MEINS |
| `item.DELIV_NUMB` | delivery number |
| `item.DELIV_ITEM` | POSNR |
| `item.PO_NUMBER` | VGBEL |
| `item.PO_ITEM` | VGPOS, last 5 characters |

### B.2 Example (delivery 0080018944)

```xml
<rfc:BAPI_GOODSMVT_CREATE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <GOODSMVT_HEADER>
    <PSTNG_DATE>20261030</PSTNG_DATE>
    <DOC_DATE>20261030</DOC_DATE>
    <REF_DOC_NO>0080018944</REF_DOC_NO>
  </GOODSMVT_HEADER>
  <GOODSMVT_CODE>
    <GM_CODE>01</GM_CODE>
  </GOODSMVT_CODE>
  <GOODSMVT_ITEM>
    <item>
      <MATERIAL>TG60</MATERIAL>
      <PLANT>1200</PLANT>
      <STGE_LOC>0002</STGE_LOC>
      <MOVE_TYPE>101</MOVE_TYPE>
      <MVT_IND>B</MVT_IND>
      <ENTRY_QNT>1.000</ENTRY_QNT>
      <ENTRY_UOM>ST</ENTRY_UOM>
      <DELIV_NUMB>0080018944</DELIV_NUMB>
      <DELIV_ITEM>000001</DELIV_ITEM>
      <PO_NUMBER>4500022817</PO_NUMBER>
      <PO_ITEM>00010</PO_ITEM>
    </item>
  </GOODSMVT_ITEM>
</rfc:BAPI_GOODSMVT_CREATE>
```

### B.3 Response

`MATERIALDOCUMENT` is the success flag: filled when the goods receipt posts, empty when it does not.
`CheckBapiReturn` sets `ISN_Result`:

- `POSTED`: `MATERIALDOCUMENT` filled and no `RETURN` row of type E or A. `ISN_MaterialDocument` and
  `ISN_MaterialDocumentYear` go into the dedup entry and the log.
- `REJECTED`: otherwise. `ISN_ErrorText` holds the delivery and every `RETURN` row, for the DLQ.

```groovy
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper

def Message processData(Message message) {
    def xml    = new XmlSlurper().parseText(message.getBody(String))
    def matDoc = xml.MATERIALDOCUMENT.text().trim()
    def rows   = xml.RETURN.item.collect { r ->
        "${r.TYPE.text()} ${r.ID.text()}/${r.NUMBER.text()} ${r.MESSAGE.text()}".toString() }
    def bad    = xml.RETURN.item.findAll { it.TYPE.text().trim() in ['E', 'A'] }
    if (!matDoc || bad.size() > 0) {
        message.setProperty('ISN_Result', 'REJECTED')
        message.setProperty('ISN_ErrorText', "Goods receipt not posted for delivery ${message.getProperty('vbeln')}: " +
                            (rows ? rows.join(' | ') : 'no material document returned'))
    } else {
        message.setProperty('ISN_Result', 'POSTED')
        message.setProperty('ISN_MaterialDocument', matDoc)
        message.setProperty('ISN_MaterialDocumentYear', xml.MATDOCUMENTYEAR.text().trim())
    }
    return message
}
```

Example rejection on ED3 (delivery 0080018944, already received): `MATERIALDOCUMENT` empty,
`RETURN` = `E M7/022 PU Withdrawn qty exceeded by 1 PC : TG60 1200 0002`.

---

## Appendix C: Dedup entry

Written by step 19 to `{{ISN Dedup Store Name}}`, entry id `ISN_DedupKey`:

```json
{
  "notificationId": "d0e9e693-c3ad-4373-979f-ed4ec98dd746",
  "updatedTime": "2026-10-30T08:25:00Z",
  "shipmentId": "<shipment id>",
  "vbeln": "0080018944",
  "materialDocument": "5000012345",
  "materialDocumentYear": "2026"
}
```

---

## Appendix D: Tech debt

### T-1 One delivery item per Amazon SKU

R3 matches each notification line to a delivery item on `amazonSku` = `MATNR` (premise 7). An STO with
two lines of the same material gives a delivery with two items for that SKU, and the match cannot pick
the right `DELIV_ITEM` / `PO_ITEM`; R-AMBIGUOUS parks the notification in the DLQ.

Exact match: each notification line carries `planLineItem`, and the Inbound Plan Poll success
writeback stores that Amazon line id as item text F02 on each STO item. Reading the STO item texts
(`RFC_READ_TEXT`, object `EKPO`) maps `planLineItem` → `PO_ITEM`, and `PO_ITEM` → the delivery item with
that `VGPOS`. Cost: one extra RFC read per notification.

A delivery item split into batches shares one `VGPOS`, so the `planLineItem` match does not separate
batch sub-items either.

### T-2 Dedup write after a posted receipt

If the goods receipt posts (step 15) but the dedup write (step 19) fails, the retry posts the receipt
again. A fully received delivery stops the second post with `M7 022`; a delivery with quantity still
open is posted twice. ICE has the same window. Closing it needs the dedup entry written in the same
unit of work as the post, or a check of the delivery's received quantity before posting.
