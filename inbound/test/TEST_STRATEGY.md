# Test strategy: Inbound Plan, Inbound Shipment and Inbound Shipment Notification (ISN) flows

This harness tests the Inbound Plan flows (`inbound/iFlows/plan`), the Inbound Shipment flows (`inbound/iFlows/shipment`) and the Inbound Shipment Notification flows (`inbound/iFlows/isn`) without SAP and without Amazon. Every test runs the real Groovy scripts from the iFlow folders, in the step order of the `.iflw`, and replaces each adapter call (RFC, HTTP, JMS, Data Store, Mail, ProcessDirect) with a stand-in. Routers are decided by their own conditions in the `.iflw`, not by the test.

This folder is `inbound/test`. The Inventory Change Event flows (ICE, `inventory/iFlows`) are tested from their own folder, `inventory/test`, with the same structure.

## 1. Test levels

| Level | What it runs | What it proves | Classes |
|---|---|---|---|
| Static wiring | Reads every `.iflw` and `parameters.prop`; runs no message | Each Script step points to a script file and function that exist. Each `{{param}}` is defined. No parameter is unused, except the listed ones. Each router tests a property or header that a step of the same flow sets. Flows that call each other share the ProcessDirect address, the JMS queue and the Data Store name. | `IflowWiringTest` |
| Flow | One flow, its scripts in `.iflw` order, adapters replaced | For one input: the outbound request (Amazon payload, SAP RFC), the SAP writes, the Data Store entry, the email, the DLQ message and the branch each router takes | `*Test` in `plan/`, `isn/` and `shipment/` |
| Journey | Several flows chained: each flow's output is the next flow's input | A recorded scenario end to end, Scheduler to the final SAP write. SAP is modelled as the status texts of the document (F01/F02 or 0001/0003); every write the flows send changes them and Build reads them back | `PlanJourneyTest`, `ShipmentJourneyTest` |
| Tenant | The deployed flows on the CPI tenant | What the harness cannot prove (section 6) | Manual, section 6 |

The harness does not emulate the CPI runtime. The drivers (`PlanFlows`, `ShipmentFlows`, `IsnFlows`) state the step order by hand, and `tools/iflw_steps.py` prints the `.iflw` order so the two can be compared. If a step is added to a flow, the driver must be updated; `IflowWiringTest` does not detect a missing step in a driver.

The steps that only write to the Monitor are not run: the Set Title Content Modifiers, and `logMessage` and `logException` from the tenant script collection `Reusable_Groovy_Scripts_for_Amazon_accelerators_Inbound`. That collection is not in this repository, so `IflowWiringTest` checks only its name and file names.

## 2. Fixtures

| Prefix | Meaning | Where it comes from |
|---|---|---|
| `actual_` | Recorded on the tenant or pasted from a tenant run | `tools/extract_attachment_log.py` reads the Monitor attachment log (`_source/AttachmentLogs.txt`, not committed: it holds live LWA tokens). Every file and its log lines are listed in `SOURCES.md`. |
| `synth_` | Made for a case no run recorded | `tools/derive_synth_fixtures.py` writes them all: derived from an `actual_` file by listed edits, worked back from a recorded IDoc, or written from the UIB developer guide. Each one and its origin is listed in `SOURCES_SYNTH.md`; synth XML files also carry a `<!-- synth: ... -->` comment. |

`TestSupport.sample` and `TestSupport.expected` refuse any file without one of the two prefixes, and every test prints the fixtures it read (shown in `TEST_RESULTS.md`).

For synth cases, the expected result comes from the design rules (the outcome and error tables of the design document), not from running the code first.

The SAP data that Build reads is synth for every case except plan-24 and shipment-04: EKKO, EKPO, EKET, T001W, ADRC and texts are worked back from the recorded IDocs that Build produced (for Shipment also BAPI_DELIVERY_GETLIST, VEKP, VTTK, LFA1, VEPO). For plan-24 (STO 4500022901) all seven Plan Build reads are recorded SAP responses (`samples/plan/build/actual_plan-24_rfc_*_response.xml`), and for shipment-04 (delivery 0080018975 on the same STO) all ten Shipment Build reads (`samples/shipment/build/actual_shipment-04_rfc_*_response.xml`); both were pasted from a Trace of the TestBuild flows. The recorded Build cases of the other STOs prove that the builder rebuilds the tenant's IDoc from rows consistent with it; they do not prove what SAP returned. plan-24 and shipment-04 are the exception: real SAP responses go in, and the tenant's real queue message (from the TestInboundPlan / TestInboundShipment run on the same STO and delivery) is compared with what Flows 2 and 3 produce from them. The recorded receiving plant T001W responses (Plan) and the TestBuildInboundShipment responses (shipment-01b, shipment-03) are real.

What plan-24 showed (SAP answers, not assumptions):
- Each RFC_READ_TABLE response echoes the requested `FIELDS` and `OPTIONS`; `BuildInboundPlanIDocTest.plan24` checks that Build asks for exactly those fields and where clauses.
- The `WA` rows are `|`-delimited with values trimmed to at most one trailing space (`UB `, ` 5.000 `, `TG60 `); the parsers trim every value.
- The ADRC row of plant 1300 has a blank NAME1, CITY1, REGION and HOUSE_NUM1. The IDoc's name Frankfurt, city Frankfurt and region HE come from the fallbacks (T001W name, `defaultRegion`), and the street is the whole `Theodor-Stern-Kai 2`. Build produces the recorded IDoc from these rows.
- RFC_READ_TEXT for a text that was never saved returns an item per requested ID with an empty `TDLINE` and a message of type E ("Text ... not found"), not an empty list. `SapTables` now answers that way; F01 and F02 read as blank and the order qualifies. The same holds for the delivery texts 0001 and 0003 (shipment-04).

What shipment-04 showed:
- **VEKP:** MEABM (dimension unit) is blank, so every HU's unit comes from `defaultDimUnit` (CM). The recorded shipment-01 and shipment-03 IDocs show MEABM CM for that reason. The weights are in KG and the dimensions in the HU's numbers, as the IDoc carries them.
- **VEPO:** no rows for the HU. Build puts the delivery items into the single carton (`huposSource` DELIVERY_ITEMS), which is how the recorded E1EDL26 segments came about.
- **LFA1:** SCACD is blank, the name is `UPS`; the scacMap gives UPSN.
- **VTTK, EKPO, the STO texts, BAPI_DELIVERY_GETLIST:** as the parsers expect. The delivery item category is `NLN`, and the document flow holds the shipment as the `VBTYP_N` 8 row of position 000000.
- The requests ask for exactly the fields and keys SAP echoed, and Build produces the IDoc recorded for delivery 0080018974 apart from its numbers.

## 3. Scenario catalogue: Inbound Plan

Source: A = recorded run, S = synth. SAP write lists the F01 values written (F02 = plan id write). Email: F = functional, T = technical, I = information.

| Scenario | Source | Flows | SAP write | Email | DLQ | Test |
|---|---|---|---|---|---|---|
| plan-01-create-confirmed | A | 1, 2, 3, 8, 4, 9 | IN_PROGRESS, F02, COMPLETE | none | no | `PlanJourneyTest.plan01` and each flow test |
| plan-02-constraint-violation | A | 4, 9 | F02, FAILURE | F (recorded text) | no | `PlanJourneyTest.plan02to03` |
| plan-03-reprocess-update-confirm | A | 2, 3, 8, 4 (PUT), 9 (confirm) | IN_PROGRESS, COMPLETE | none | no | `PlanJourneyTest.plan02to03` |
| plan-04-not-qualified | A (response) | 2 | none | none | no | `BuildInboundPlanIDocTest.plan04` |
| plan-05-submit-resource-exists (409) | A | 8, 4 | FAILURE | F (recorded text) | yes (recorded facts) | `PlanJourneyTest.plan05` |
| plan-06-sap-push | S (from the recorded Postman push) | 6, 8, 4 | none | none | no | `ReceiveInboundPlanIDocTest` |
| plan-07-submit-retry-throttled (429, 503) | S | 4 | none | none | no (retried) | `SubmitInboundPlanTest.plan07` |
| plan-08-submit-retry-exhausted | S | 4 | FAILURE | T | yes | `SubmitInboundPlanTest` |
| plan-09-poll-read-error | S | 9 | none | F once; T after the age limit | no | `GetAndConfirmInboundPlanTest.plan09` |
| plan-10-poll-timeout | S | 9 | FAILURE | T | no | `GetAndConfirmInboundPlanTest.plan10` |
| plan-11-plan-closed | S | 9 | CLOSED, F02 cleared | F | no | `GetAndConfirmInboundPlanTest.plan11` |
| plan-12-reprocess-without-id | S | 2, 4 | FAILURE | F | yes | `SubmitInboundPlanTest`, `BuildInboundPlanIDocTest` |
| plan-15-submit-unmapped-ship-to | S | 4 | FAILURE | F | yes | `SubmitInboundPlanTest` |
| plan-16-submit-auth-error (403) | S | 4 | FAILURE | T | yes | `SubmitInboundPlanTest` |
| plan-17-submit-resource-locked (409 ResourceLocked) | S | 4 | none | none | no (retried) | `SubmitInboundPlanTest` |
| plan-18-poll-not-ready | A | 9 | none | none | no | `GetAndConfirmInboundPlanTest.plan01Poll1` |
| plan-19-success-with-warnings | S | 9 | COMPLETE | I, only if `alertInfoEnabled` | no | `GetAndConfirmInboundPlanTest.plan19` |
| plan-20-lock-write-rejected (PO open in ME22N) | A (real BAPI_PO_CHANGE E response) | 3 | lock refused by SAP | none | no (Error End) | `BapiReturnCheckTest.lockWriteRejected` |
| plan-21-submit-unfinished | S | 8 | none | T on the last attempt | no | `ReadInboundPlansFromQueueTest` |
| F02 write refused by a locked PO after a successful POST: retry, then Flow 8 final failure | A (real E response), S (queue body on its last attempt) | 4, 8 | none | T on the last attempt | no | `BapiReturnCheckTest.f02WriteLockedBeforeLastAttempt`, `f02WriteLockedOnLastAttempt` |
| Write to an unknown text type (W row, no error) | A (real response) | 3, 4, 9 | ignored by SAP | none | no | `BapiReturnCheckTest.unknownTextTypePasses` |
| OP_FAILED before the age limit | S | 9 | none | none | no | `GetAndConfirmInboundPlanTest.opFailed` |
| Not qualified: F01 IN_PROGRESS, COMPLETE, FAILURE, CLOSED, other; F01 blank with F02; no open items; STO not found; two plants | S | 2 | none | none | no | `BuildInboundPlanIDocTest` |
| Build content: two items, schedule lines, window edges (Sunday, Saturday, year end), ADRC fallbacks, no customer number, no supplying plant | S | 2 | none | none | no | `BuildInboundPlanIDocTest` |
| plan-22-testbuild (TestBuildInboundPlan, STO 4500022898) | A (pasted request and response) | 7b, 2 | none | none | no | `BuildInboundPlanIDocTest.plan22` |
| plan-22 (TestInboundPlan, STO 4500022898) | A (pasted Flow 3 queue message) | 7, 3, 8, 4 | IN_PROGRESS | none | no | `CreateInboundPlanFromSTOTest.plan22`, `ReadInboundPlansFromQueueTest.plan22RealCreateOutput` |
| plan-24 (TestBuildInboundPlan, STO 4500022901, real SAP responses) | A (seven pasted SAP responses) | 2 | none | none | no | `BuildInboundPlanIDocTest.plan24`, `textNeverSaved` |
| plan-24 (TestInboundPlan, same STO): real SAP reads to the real Flow 3 queue message | A (SAP reads and queue message) | 7, 2, 3, 8, 4 | IN_PROGRESS | none | no | `CreateInboundPlanFromSTOTest.plan24` |
| plan-23 (TestInboundPlan, new STO 4500022899) | A (pasted Flow 3 queue message) | 7, 2, 3, 8, 4 | IN_PROGRESS | none | no | `CreateInboundPlanFromSTOTest.plan23`, `plan23Queue` |
| plan-23 journey: queue message to COMPLETE | A (queue message), S (Amazon responses of plan-01 with the new ids) | 8, 4, 9 | F02, COMPLETE | none | no | `PlanJourneyTest.plan23` |
| plan-25 (Poll Select response, STO 4500022903) | A (pasted Select response) | 5, 9 | COMPLETE (with the recorded plan-01 GET response, ids swapped, S) | none | no | `GetAndConfirmInboundPlanTest.realSelectEntry`, `realSelectEntryToSuccess`, `submitEntryMatchesRealSelect` |
| plan-26 (Poller and GetAndConfirm Trace, STO 4500022904) | A (Select response, the Poller end payload, 4 Get flow payloads, the BAPI_PO_CHANGE response of the COMPLETE write), S (the GET response: plan-01's with the ids of this STO) | 5, 9 | COMPLETE | none | no | `GetAndConfirmInboundPlanTest.plan26RealWriteMatchesSapState` |
| Scheduler: scan request, candidates, none, doc type, loop cap | S | 1 | none | none | no | `InboundPlanSchedulerTest` |

## 4. Scenario catalogue: Inbound Shipment

SAP write lists the 0001 values written (0003 = shipment id write; every FAILURE or COMPLETE also writes 0011 first).

| Scenario | Source | Flows | SAP write | Email | DLQ | Test |
|---|---|---|---|---|---|---|
| shipment-01-create | A | 1, 2, 3, 8, 4, 9 | IN_PROGRESS, 0003, COMPLETE | none | no | `ShipmentJourneyTest.shipment01` and each flow test |
| shipment-01b (TestBuild) | A | 7b, 2, 3 | IN_PROGRESS | none | no | `BuildInboundShipmentIDocTest.shipment01b`, `ShipmentHandoffTest.create01b` |
| shipment-03 (TestBuild, delivery 0080018974 on STO 4500022899) | A (pasted Build response) | 7b, 2, 3, 8, 4 | IN_PROGRESS, 0003 | none | no | `BuildInboundShipmentIDocTest.shipment03`, `ShipmentJourneyTest.shipment03` |
| shipment-04 (TestBuildInboundShipment, delivery 0080018975 on STO 4500022901, real SAP responses) | A (ten pasted SAP responses) | 2 | none | none | no | `BuildInboundShipmentIDocTest.shipment04` |
| shipment-04 (TestInboundShipment, same delivery): real SAP reads to the real Flow 3 queue message | A (SAP reads and queue message) | 7, 2, 3, 8, 4 | IN_PROGRESS | none | no | `ShipmentHandoffTest.create04` |
| shipment-03 (TestInboundShipment, same delivery) | A (pasted Flow 3 queue message) | 7, 3, 8, 4 | IN_PROGRESS | none | no | `ShipmentHandoffTest.create03`, `queue03` |
| shipment-03 journey: queue message to COMPLETE | A (queue message), S (Amazon responses of shipment-01 with the new ids and a made-up shipment id) | 8, 4, 9 | 0003, 0011, COMPLETE | none | no | `ShipmentJourneyTest.shipment03Real` |
| shipment-02-bad-unit (400, tenant `dimUnitMap` M=METER:100) | A | 4 | FAILURE | F (recorded text) | yes (recorded facts) | `SubmitInboundShipmentTest.shipment02` |
| shipment-02 then clear 0001 | S | 4, 2, 3, 8, 4 | FAILURE, then a new POST | F | yes | `ShipmentJourneyTest.shipment02ThenRetry` |
| shipment-05 (RFC_SAVE_TEXT 0003 write, delivery 0080018976) | A (pasted request and response) | 4 | 0003 | none | no | `SubmitInboundShipmentTest.shipment05SaveText` |
| shipment-reprocess | S | 2, 3, 8, 4 (PUT) | IN_PROGRESS | none | no | `ShipmentJourneyTest.reprocess` |
| shipment-ltl-pallet (LTL, pallet, LB and IN) | S | 2, 3, 8, 4 | IN_PROGRESS | none | no | `ShipmentJourneyTest.ltlPallet` |
| shipment-06-sap-push | S (from the recorded Postman push) | 6, 8, 4 | none | none | no | `ShipmentHandoffTest.receive` |
| Refused before Amazon: REPROCESS without id, blank action with id, no plan id, bad ship mode, unmapped ship-to, unmapped unit | S | 4 | FAILURE | F | yes | `SubmitInboundShipmentTest.refused` |
| Retry (429, 503), retry exhausted, 403, 409 ResourceLocked, no shipment id | S | 4 | none / FAILURE | T when final | yes when final | `SubmitInboundShipmentTest` |
| Poll: NOT_READY, TIMEOUT, OP_FAILED, CONSTRAINT, COMPLETE with warning, read errors | S | 9 | FAILURE or COMPLETE when terminal | T, F, I as in the design | no | `GetInboundShipmentTest` |
| Submit unfinished | S | 8 | none | T on the last attempt | no | `ShipmentHandoffTest.queueFinalFailure` |
| Not qualified: SHIPMENT_EXISTS, ALREADY_IN_PROGRESS, ALREADY_COMPLETE, ALREADY_FAILURE, DELIVERY_NOT_FOUND, PLANT_NOT_IN_SCOPE, NO_CONFIRMED_PLAN, NO_HANDLING_UNITS, HUS_NOT_PACKED | S | 2 | none | none | no | `BuildInboundShipmentIDocTest.notQualified` |
| Build content: REPROCESS, one carton without VEPO, packing items, no shipment document, SCAC by name, default dimension unit, unknown VSBED, LTL pallet, small parcel nesting | S | 2 | none | none | no | `BuildInboundShipmentIDocTest` |
| Scheduler: scan request, parameters, duplicates, none | S | 1 | none | none | no | `InboundShipmentSchedulerTest` |

## 4a. Scenario catalogue: Inbound Shipment Notification (ISN, flow R3)

R1 (SQS receive) only logs the notification and passes it on, so it has no test of its own. The tests drive R3 (`IsnFlows.process`), R2 (`IsnFlows.queue`: the retry router and the DLQ send, calling R3) and check R4's settings. A = recorded (isn-01 happy path: delivery 0080018967 on STO 4500022882; isn-02 rejected and isn-03 duplicate: delivery 0080018971 on STO 4500022890); V = a variant made inside the test from the recorded text (a field changed or a row added, not stored as a file; the SAP answer is then made up by the test).

| Scenario | Source | Result | SAP call | Dedup entry | DLQ | Test |
|---|---|---|---|---|---|---|
| isn-01: recorded notification to the recorded GETLIST and goods receipt requests (PSTNG_DATE = the day the test runs); dedup key T32H6Z4SJTTGIARNNEBK; the dedup entry written (material document 5000001841/2026; derived, the entry was not pasted) | A | posted | GETLIST, GOODSMVT_CREATE | yes | no | `ReceiveIsnNotificationTest.isn01`, `isn01DedupKey`, `dedupEntryDerivedFromTheRun` |
| isn-01 DOC_DATE from updatedTime in microseconds; posting date mode `received` | A | posted | both | yes | no | `docDate`, `postingDateReceived` |
| The recorded payloads of isn-01 and of isn-02 agree (delivery, STO, receiving plant, material, quantity, unit) | A | n/a | n/a | n/a | n/a | `recordedLinks`, `isn02Links` |
| Dedup key in the Data Store: a duplicate is rejected with the error `Duplicate notification rejected: dedup key ..., already posted for delivery ... as material document .../...` (also when only a header marks it); a miss leaves the body; the key changes with NotificationId and updatedTime | A, V | duplicate (error) / posted | none when duplicate | none | no | `duplicate`, `duplicateByHeaderText`, `missLeavesBody`, `dedupKeys` |
| Other NotificationType; blank externalReferenceId; short delivery number padded | V | ignored / posted | none / GETLIST | none | no | `otherType`, `noExternalReference`, `padsDelivery` |
| Quantity: total posted (accepted 3 + damaged 2), a later delta, negative gives 102, 0 skipped, SKU not on the delivery skipped, two lines in one document | A, V | posted / nothing-to-post | GOODSMVT_CREATE or none | yes or none | no | `totalIsPosted`, `secondNotificationIsDelta`, `negative`, `zero`, `unknownSku`, `twoLines` |
| Parked: delivery not found, GETLIST E row, packaging items only, SKU on two items, bad updatedTime, GOODSMVT_CREATE E row, no material document | V | parked | as far as reached | none | yes (original notification, ISN_ErrorText, ISN_Delivery, ISN_DedupKey); one email to the UIB default address | `deliveryNotFound`, `deliveryReturnError`, `packagingOnly`, `ambiguousSku`, `badUpdatedTime`, `grError`, `grNoDocument` |
| isn-02: the recorded rejected run (E M7/022 "PU Withdrawn qty exceeded by 5 PC : TG60 1200 0002"): parked, no dedup entry, the original notification in the DLQ; GETLIST and goods receipt requests equal the recorded ones (the GETLIST response is the isn-03 run's, a stand-in); the ISNDuplicateCheck lines equal the recorded attachment | A | parked | GETLIST, GOODSMVT_CREATE | none | yes | `isn02Rejected`, `isn02DuplicateCheckLines` |
| isn-02 and isn-01 share NotificationId and updatedTime and so the dedup key; the key does not include the delivery, so the happy-path entry makes the rejected notification a duplicate | A | duplicate (error) | none | none | no | `sameKeyDifferentDelivery` |
| RFC connection error; body not JSON | V | error (Error End; R2 retries, then its DLQ) | none | none | no | `rfcConnectionError`, `notJson` |
| Monitor reference: SAP_ApplicationID = the delivery number on every kind of R3 run; padding, trimming, no header and no error for a bad body; R1 and R2 set it too, also on retried, parked and rejected runs; the same script file in R1 and R2 | A (isn-01), V | all | as the run | as the run | as the run | `applicationIdOnEveryRun`, `applicationIdFormats`, `applicationIdAfterDataStoreGet`, `ReadIsnFromQueueTest.applicationIdInR1AndR2`, `applicationIdOnFailedR2Runs`, `setMonitorReferenceFormats`, `monitorReferenceStructure` |
| Configuration: `Set ISN Config` values; a changed storage location | A | n/a | n/a | n/a | n/a | `config`, `storageLocation` |
| isn-03: the duplicate (notification ...014, key 3VRI64BOTNYDLM5PWMON), recorded entry, the tenant's real Get headers; the error text equals the recorded R3 Last Error, exception message, cause and R2 exception message; the recorded stack trace points to line 63 of the local `checkDuplicate.groovy`; the entry belongs to the first run | A | duplicate (error) | none | none | no | `duplicate`, `duplicateErrorEqualsTheRecordedTexts`, `stackTraceMatchesTheLocalScript`, `recordedEntryMatchesTheFirstRun`, `isn03TenantDuplicate`, `tenantHeadersAloneDoNotMatch` |
| isn-01 on the tenant's real miss headers (SAP_ApplicationID kept, SAP_DataStoreEntryFound present, no CreatedAt/ExpiresAt); the headers of the three recorded attachments compared | A | posted | both | yes | no | `isn01TenantMiss`, `entryFoundIsOnBoth` |
| R2: delivered; a rejection R3 parks itself is not retried by R2 | A (isn-01, isn-02) | delivered | as R3 | as R3 | R3 only | `ReadIsnFromQueueTest.delivered`, `rejectionIsNotRetried` |
| R2: R3 rejects a duplicate with an error: first route Duplicate, status Duplicate Rejected, consumed, no retry, no DLQ, at any SAPJMSRetries; `classifyError` also recognises the R2 exception text recorded on the tenant | A (isn-03, entry, R2 exception message), V | duplicate-rejected | none | none | no | `duplicateIsRejectedNotRetried`, `duplicateRouteIsFirst`, `classifyError` |
| Rejection email: the email R3 builds equals the email received on the tenant for isn-02 (subject `[UIB ISN] Notification rejected: delivery 0080018971`), several SAP rows, only for functional rejections, off by switch or blank recipient, a mail failure never stops the caller, defaults equal the UIB flows | A (isn-02), V | parked | as reached | none | yes | `isn02EmailEqualsReceived`, `rejectionMailRows`, `mailOnlyForRejections`, `alertsOff`, `mailFailureIsSwallowed`, `sameDefaultsAsUib`, `parkThenNotifyStructure` |
| R2: technical error in R3: SAPJMSRetries 0 to 3 retry (status Automatic Retry), above the count goes to ISN_JMS_DLQ (status Max Retries Exceeded); the count is a parameter; 5 deliveries in all | V (SAP not reachable is made up) | retry / dlq | none | none | yes (R2) | `retries`, `maxRetries`, `retryCountParameter`, `deliveriesBeforeDlq` |
| R2 and R4 settings: queues, retry interval 2, backoff, max interval 60, ProcessDirect address; R4 path `/isn-test`, role `ESBMessaging.send` | A (.iflw and parameters) | n/a | n/a | n/a | n/a | `adapterSettings`, `r4Relay`, `r4Outcomes` |

## 5. Known limits and findings

These are what the tests found or rely on. None of the flows was changed by the harness work.

1. **The F16 / 0011 status text is cut to 132 characters**, so the HTTP status and error code of a long Submit failure never reach SAP. Seen in plan-05 (`...inbound-plans/con`) and shipment-02 (`...inbound-shipments`). The email and the DLQ message carry the full text.
2. **Plan Build gives every item the first item's delivery date.** EKET is read for the first open item only (`BuildInboundPlanIDocTest.twoItems`).
3. **Parameters that no step reads:** Submit and GetAndConfirm `SP_API_Token_Method`; Poll `PollScheduler` and `pollIntervalMinutes` (the Poll timer in the local `.iflw` is fixed to every minute); GetAndConfirm `logSuccessEvents`, which the design describes as a logging switch. Listed in `IflowWiringTest.KNOWN_UNUSED`.
4. **Flow 6 (Plan) script header says it unwraps the inbound envelope.** The code does not need to: the IDoc SOAP sender adapter removes the SOAP envelope. If an envelope did reach Flow 4, `01_ParseIdoc` would refuse the body (no ship-to customer).
5. **The recorded `*_queue_message.xml` files are Flow 8's output** (PlanQueueIncoming and ShipmentQueueIncoming are logged after Set Final Attempt), so they equal the `*_incoming_idoc.xml` files. For Plan, the pasted plan-22 run gives the real Flow 3 output (`samples/plan/create/actual_plan-22_queue_message.xml`): its comment holds exactly `{idempotencyToken, ebeln}`, as the queue tests assume. For Shipment, the pasted shipment-03 run gives the real Flow 3 output (`samples/shipment/create/actual_shipment-03_queue_message.xml`): its comment holds exactly `{idempotencyToken, vbeln}`, as the tests assume.
6. **Plan `TestBuildInboundPlan`** reports its missing-number error as `TestInboundPlan: ...` (the script is a copy of Flow 7's).
7. **groovy-dateutil**: Plan Flow 2 uses `Date.format(String)`, which Groovy 4 keeps in a separate module. The harness adds it to the test classpath; the tenant runs the script, so its runtime has it.
8. **A write to an unknown text type is not an error.** The recorded BAPI_PO_CHANGE response (STO 4500022894, text type F99) holds an S row ("No data changed") and a W row (MMPUR_BASE/004 "Text type F99 does not exist - entry will be ignored"), and no E row. `CheckBapiReturn` throws only for E and A, so it passes (`BapiReturnCheckTest`). If `textIdAction`, `textIdPlanId` or `textIdStatusMsg` (or the Shipment 0001, 0003, 0011 ids) were wrong, SAP would ignore the write, the run would go on, and the lock or the status would never be set. The Create flow would then pick the same STO up again on every run. A real E row (a PO open in ME22N, `ME/006 User TESTUSR already processing Purchase order ...`) is recorded in `actual_bapi_po_change_response_po_locked.xml`; the check throws on it. What the flows do with it is in finding 9.
9. **A locked PO (`BapiReturnCheckTest`).** (a) Flow 3 lock write: Error End, nothing queued, the next scheduler run tries again. (b) Flow 4 F02 write after a successful POST: the error has no HTTP status, so it is unclassified and class R; before the last attempt the queue redelivers and Flow 4 POSTs again with the same idempotency token (what Amazon answers to that repeat is not recorded). (c) On the last attempt Flow 4 cannot write its FAILURE either, since the PO is still locked, so the exception leaves Flow 4 and Flow 8 sends a technical email; SAP is left with F01 IN_PROGRESS and no F02, and nothing is parked in the DLQ.

ISN findings (from the recorded isn-01, isn-02 and isn-03 runs and the R3 scripts):

10. **PSTNG_DATE in mode `today` is the day the flow runs (UTC).** The recorded request holds 20261124, the day the tester ran it. The test replaces it with the day the test runs; mode `received` gives the date of `updatedTime` (20261103 for the recording, the same day as `EventTime`).
11. **The notification holds a delta, and the flow posts `totalAmount`**, which includes damaged units (design open point O-1). The recorded notification has damaged 0, so it does not show the difference; the tests with accepted 3 and damaged 2 are made up.
12. **The recorded notification matches by SKU only.** `planLineItem` is empty and `planId` holds a `lineItem_` id; the flow matches `amazonSku` to the delivery item's MATNR and uses neither field.
13. **The receiving plant is the delivery header's WERKS (1200).** The delivery item's WERKS (1300) is the supplying plant. The recorded goods receipt request uses 1200.
14. **A notification that ends at "Nothing To Post"** (SKU not on the delivery, total 0) **writes no dedup entry**, so each delivery of the same notification runs the GETLIST again. Nothing is posted.
15. **Duplicate check (`checkDuplicate`), confirmed on the tenant.** A duplicate is recognised when the Get returns this notification's stored entry as the body (same `notificationId` and `updatedTime`), or when one of five guessed Data Store timestamp header names is present. The first duplicate seen on the tenant was processed again and SAP refused the second goods receipt (M7/022): the ISN_DEDUP entry of the first run existed (id `3VRI64BOTNYDLM5PWMON`, content `actual_isn-03_dedup_entry.json`), but the old script looked only for the guessed header names. The recorded `ISNDuplicateCheck` attachment of the duplicate run (isn-03) shows the headers the tenant leaves after the Get: `SAP_DataStoreCreatedAt`, `SAP_DataStoreEntryFound`, `SAP_DataStoreExpiresAt`, `SapDataStoreId` (and the script headers); none is one of the five guessed names, and the run was recognised as a duplicate through the stored-entry check (`isn03TenantDuplicate`; the attachment shows "flow ends without a BAPI call"). The header check therefore never fires on the tenant (`tenantHeadersAloneDoNotMatch`). Whether `SAP_DataStoreEntryFound` is present on a miss is not recorded.
16. **The Get result of a miss carries `SAP_DataStoreEntryFound`; a hit adds `SAP_DataStoreCreatedAt` and `SAP_DataStoreExpiresAt`** (isn-01 and isn-02 against isn-03, the recorded `ISNDuplicateCheck` attachments). `SAP_DataStoreEntryFound` is therefore not a hit signal by its presence; its value on a hit or a miss is not recorded. `checkDuplicate` does not use it. The two other names appear on a hit only, but the script does not look for them yet.
17. **R2 retries.** The router sends a message to the DLQ when `SAPJMSRetries` is above `ISN JMS Retry Count` (3), so a message that keeps failing is delivered 5 times (SAPJMSRetries 0 to 4) if the JMS adapter starts the header at 0 (not verified; on the tenant checklist). The harness compares the header with the count as numbers; how the tenant compares them is not verified. A rejection that R3 parks itself, and a duplicate, are not errors to R2 and are not retried.
18. **The body R2 sends to the DLQ after a technical error is not recorded.** When R3 fails at the SAP call, R3's body is the BAPI request, not the notification (`bodyAtErrorIsTheRequest`; the notification is in `ISN_OriginalBody`). The R2 driver assumes R2 sends the notification it read. If the tenant hands R3's changed body back to R2, the DLQ message would hold the request and a replay would fail. To check it: cause a technical error (for example a wrong RFC destination), let R2 retry to the DLQ and read the message in `ISN_JMS_DLQ`.
19. **A duplicate is rejected with an error, and R2 has a route for it.** `checkDuplicate` throws `Duplicate notification rejected: ...` (R3's Last Error in the Monitor; R4 returns it to the caller). In R2, Exception Subprocess 1 runs `classifyError.groovy` (property `ISN_Duplicate` = true when the exception or a cause holds that text; `classifyError`), and the router's first route `Duplicate` tests `${property.ISN_Duplicate} = 'true'` and leads to a Set custom status "Duplicate Rejected" and a normal End, so R2 neither retries nor parks it (`duplicateIsRejectedNotRetried`). The first version of the route tested `${exception.message} contains '...'`; the designer rejected it on import ("Invalid format of condition expression value", 2026-11-24), so the router uses the property form of the other flows (`duplicateRouteIsFirst` fails if `contains` returns). Not verified: the designer has not opened the corrected R2, and the property `CamelExceptionCaught` holding the R3 error after the ProcessDirect hop. Tenant evidence (isn-03): R2's exception message holds R3's text unchanged, prefixed `java.lang.Exception: java.lang.IllegalStateException: ` and suffixed `@ line 63 in checkDuplicate.groovy`, so `classifyError` finds the marker (`classifyError` runs on the recorded text). Whether the router then takes the Duplicate route on the tenant is not recorded.
20. **The rejection email** (R3, local process Notify Alert after Send to DLQ) is built from the UIB Notify Alert process and the Mail receiver with the `EmailAlert` alias. The harness replaces the Mail step with a stand-in, so SMTP, the credential alias `EmailAlert` and the sender restrictions of the mail server are on the tenant checklist.
21. **The UIB alert note check uses the same guessed header names.** `checkNote` in the UIB `buildAlertMail.groovy` looks for five names, none of the tenant's `SAP_DataStoreCreatedAt`, `SAP_DataStoreEntryFound`, `SAP_DataStoreExpiresAt`, `SapDataStoreId`. Whether it misses an existing note on the tenant is not tested here; the UIB flows are unchanged.
22. **SAP_ApplicationID (the delivery number) is set in R1, R2 and R3.** The Data Store Get keeps the header: it is in the headers list of all three recorded `ISNDuplicateCheck` attachments (`entryFoundIsOnBoth`); R3 sets it again in `checkDuplicate` either way. R1 sets it from the one notification it passes on; whether the SQS adapter hands R1 one message per run (it is set to fetch up to 10 per poll) is not verified, and a body with several notifications would get no header.

23. **The dedup key does not include the delivery.** It is made from NotificationId and updatedTime. isn-01 (delivery 0080018967) and isn-02 (delivery 0080018971) carry the same two values, so they share the key `T32H6Z4SJTTGIARNNEBK`: once isn-01 has posted, the entry it writes makes isn-02 a duplicate (`sameKeyDifferentDelivery`). The recorded attachment of isn-02 says "not a duplicate" for that key, so no entry existed when it ran. Whether Amazon can send one NotificationId for two deliveries, or the test data was edited, is not known.

## 6. Tenant checklist (what the harness cannot prove)

Run these on the tenant after a change that touches them:

| Area | Check |
|---|---|
| Adapters | RFC destinations, LWA credentials in the Secure Store, the SP-API host, the SMTP mail adapter and its credential. |
| IDoc sender (Flow 6) | The IDoc SOAP adapter hands over the bare IDoc (envelope removed) and the endpoint `{{idocSenderPath}}` / `{{idocSenderPathShipment}}` is reachable from SAP. |
| JMS | Queue and DLQ exist; retry count and backoff of the JMS sender; `SAPJMSRetries` starts at 0. |
| Data Store | Delete removes the entry. The Get flow receives the whole `<messages>` wrapper with the one entry (plan-26, Trace of GetAndConfirm); the harness feeds that form. The header names `checkNote` looks for are not recorded (the Trace headers tab was not pasted). |
| Script collection | `Reusable_Groovy_Scripts_for_Amazon_accelerators_Inbound` is deployed with `logMessage.groovy` and `logException.groovy`. |
| Looping Process Call | What CPI does when a Scheduler run has more than `loopMaximum` (500) candidates. |
| Timer | The Scheduler and Poll schedules on the tenant. |
| SAP responses | The RFC_SAVE_TEXT response to a failed write (Shipment) is not recorded; the successful one is (shipment-05: empty MESSAGES, the saved line echoed), and nothing in Flows 3, 4 or 9 reads the response. All Plan and Shipment Build reads and the BAPI_PO_CHANGE success, warning and locked-PO responses are recorded. |
| Mail | The Mail receiver of ISN R3 (`smtp.gmail.com:587`, alias `EmailAlert`) sends the rejection email; the alias exists in the tenant (the UIB flows use it). |
| Monitor | `SAP_ApplicationID` shows the STO or delivery number for each per-entry run of Flow 9. |

## 7. Adding a case

1. Put the input in `samples/<feature>/<flow>/` and the expected output in `expected/<feature>/<flow>/`, with the `actual_` or `synth_` prefix. A recorded case: add it to the extractor map and run `tools/extract_attachment_log.py`. A synth case: add it to `tools/derive_synth_fixtures.py` and run it.
2. Add a test method to the flow's test class, named after the scenario (`plan-NN-...` / `shipment-...`), and say in its display name what goes to SAP, the email and the DLQ.
3. Run `./gradlew test --rerun`, then `python3 tools/write_test_results.py`, and add the row to section 3 or 4.
