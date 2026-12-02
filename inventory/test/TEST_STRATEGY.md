# Test strategy: Inventory Change Events (ICE)

## 1. Test levels

| Level | What runs | What it proves | What it cannot prove |
|---|---|---|---|
| Script | One real Groovy script on a `Message` stub (`HarnessSmokeTest`, `ReadIceFromQueueTest.classifyError`, `setMonitorReferenceFormats`) | The script's own logic: keys, mapping, quantities, return rules, text of the rejection | Anything that depends on CPI adapters |
| Flow | R3, R2 and R1 through `IceFlows`: the real scripts in the `.iflw` step order, the Set Title and Log steps, the routers decided by their own conditions, the Content Modifiers run from the `.iflw` | The wiring of one flow: which branch is taken, which attachments and headers result, what is sent to SAP and to the DLQ | What the tenant's adapters do (Data Store, JMS, RFC, SQS) |
| Static | `IflowWiringTest` over R1 to R4 | Each script step has its file and function; every `{{param}}` is defined and used; each router tests a value a step sets; each condition has the form the designer accepts; the ProcessDirect addresses, queues and Data Store match across flows | Adapter credentials and tenant-only settings |
| Data | `DataConsistencyTest` on the files | The recorded payloads agree with each other; every fixture is listed in SOURCES.md or SOURCES_SYNTH.md; no secret in a fixture | That the recording is complete |

Stand-ins replace: the Data Store Get (`dedup`), BAPI_GOODSMVT_CREATE (`rfc`), the Value Mapping API (`vm`), the DLQ send, the JMS redelivery (the test sets `SAPJMSRetries`). Every stand-in answer is a recorded (`actual_`) or a made-up (`synth_`) text; the test output names each fixture it read.

## 2. Fixtures

- `actual_` files are the tenant logs pasted on 2026-11-25, one file per Monitor attachment ([SOURCES.md](SOURCES.md)). `synth_` files are derived from them by `tools/derive_synth_fixtures.py` ([SOURCES_SYNTH.md](SOURCES_SYNTH.md)).
- A test that needs a variant of a recorded text builds it inside the test (marked V in the catalogue) and does not store a file.
- Where a log was not pasted, the test derives it from the flow's own output and says so (for example the dedup entry of the happy path, the DLQ headers of the rejection).
- The recorded requests carry `PSTNG_DATE` 20261125, the day of the run (posting date mode `today`). The tests replace it with the day the test runs.
- The Value Mapping: the tenant held 322 and no MOVE_REAS for `FOUND|FC_PROCESS|FC|DEFECTIVE|+` in the recorded runs; the shipped artifact has 908 and 0001. The default stand-in is the tenant table (finding 1).

## 3. Scenario catalogue (R3 unless the column says R2, R1 or R4)

A = recorded; D = derived (`synth_` file); V = a variant built inside the test.

| Scenario | Source | Result | SAP call | Dedup entry | DLQ | Test |
|---|---|---|---|---|---|---|
| ice-01: the recorded event gives the recorded GoodsMovementRequest (322, no reason, TG60, qty 1), posts 4900000121/2026; branches New, Post, Posted | A | posted | BAPI_GOODSMVT_CREATE | yes | no | `ice01Request` |
| ice-01: dedup key NPB3LMX7MK3H7NYUAXBM, computed again in the test; REF_DOC_NO is the key | A | n/a | n/a | n/a | n/a | `ice01DedupKey` |
| ice-01: ICEMappingResult, ICEDuplicateCheck (first four lines and the header names), ICEIncoming, GoodsMovementRequest and GoodsMovementResponse equal the recorded ones | A | posted | both | yes | no | `ice01Attachments` |
| ice-01: the entry written holds changeId, eventId, occurredAt and the material document (D file is that entry) | A, D | posted | | yes | no | `ice01DedupEntry`, `ice02EntryBelongsToTheFirstRun` |
| ice-01: SAP_ApplicationID = TG60 (first SKU of the first item) | A | posted | | | | `ice01ApplicationId` |
| DOC_DATE from OccurredAt; posting date mode today or occurred; the six ICE_ parameters of the Configure tab | A, V | posted | | | | `postingDate`, `configuration` |
| The shipped table gives 908 and 0001 where the tenant gave 322 | A, V | posted | | | | `shippedTableDiffersFromTheTenantOnOneRow` |
| Every one of the 36 rows of the shipped table posts its MOVE_TYPE and MOVE_REAS (padded to 4, absent when none) | V | posted | | | | `everyShippedRow` (36 tests) |
| ice-02: the same event again, entry present: rejected with `Duplicate event rejected: dedup key ..., already posted as material document 4900000121/2026`; no SAP call, no mapping | A, D | duplicate (error) | none | none | no | `ice02Duplicate`, `duplicateOfAPostedRun` |
| ice-02: the error text is inside the recorded Last Error, Exception Cause and R2 Exception Message; the trace ends in `checkDuplicate.groovy:65`, which is the throw line of the local script | A | | | | | `ice02ErrorEqualsTheRecordedTexts`, `ice02StackTraceMatchesTheLocalScript`, `ice02ExceptionMessageIsTheAttachment` |
| ice-02: the ICEDuplicateCheck lines and the hit header names equal the recorded attachment | A | duplicate | none | none | no | `ice02DuplicateCheckLines`, `entryFoundIsOnBoth` |
| An entry of another ChangeId or EventId, a non-JSON entry: not a duplicate; a timestamp header alone: a duplicate; the tenant's real header names alone: not a duplicate | V | posted / duplicate | | | | `entryOfAnotherEventIsNotADuplicate`, `duplicateByHeaderOnly`, `tenantHeadersAloneDoNotMatch` |
| The key has no SKU or amount: another SKU with the same ids is a duplicate | V | duplicate | none | none | no | `keyIgnoresSkuAndAmount` |
| ICE Enable Logging = false: no attachments from the scripts or the log steps | V | posted | | | | `loggingOff` |
| ice-03: FOUND123 has no Value Mapping entry: ignored quietly, branch Skip, no error, no retry, no DLQ, no email, no entry; attachments equal the recorded ones | A | nothing-to-post | none | none | no | `ice03IgnoredQuietly`, `ice03Attachments` |
| ice-03: an ignored event is evaluated again on redelivery and posts once the Value Mapping has the row | A, V | nothing-to-post / posted | | | | `ice03RedeliveryIsEvaluatedAgain` |
| Other unmapped keys (Reason, Disposition, FacilityType, sign) end quietly | V | nothing-to-post | none | none | no | `unmappedKeysAreIgnored` |
| Value Mapping lookup throws, or the API is not available: the run ends quietly; the ICEMappingResult says LOOKUP ERROR or "not available" | V | nothing-to-post | none | none | no | `valueMappingMissingEndsQuietly` |
| First item unmapped, second mapped: the mapped one posts; key and application id from the first item | D | posted | one item | yes | no | `firstItemUnmappedSecondMapped` |
| ice-04: SAP answers E M3/351: parked; request, mapping result, duplicate check and the response equal the recorded ones; ICE_ErrorText names the ChangeId and the E row; no entry, no email | A | parked | BAPI_GOODSMVT_CREATE | none | yes | `ice04Rejected`, `ice04Attachments` |
| ice-04: the DLQ body is the original event (the recorded ICERejected); headers ICE_ErrorText, ICE_ChangeId, ICE_DedupKey | A | parked | | none | yes | `ice04DlqMessage` |
| ice-03 and ice-04 share the key TINQYNPU2WLF6IJFTFHC; ice-04 is not a duplicate because ice-03 wrote no entry | A | | | | | `ice03AndIce04ShareTheKey` |
| Replay of ice-04 after SAP knows TG602 posts; the entry it writes then makes the original ice-04 event a duplicate | V | posted / duplicate | | yes | no | `replayAfterTheFix` |
| No mail step, no mail adapter and no alert parameter in R1 to R4 | A (.iflw) | n/a | | | | `noEmailOnRejection`, `noEmailAnywhere` |
| No material document and no RETURN row, a row of type A: rejected; a W row alone: posted | D | parked / posted | | none / yes | yes / no | `bapiReturnRules` |
| RFC destination not reachable: Error End; no DLQ message from R3 | V | error | request sent | none | no | `rfcConnectionError` |
| Amazon event, Payload envelope and bare transaction give the same key, application id and request; camelCase; quantities (2.0 gives 2, 2.5 kept, negative absolute) | V | posted | | | | `threeShapesGiveTheSameResult`, `camelCase`, `quantities` |
| Two mapped items: one call with two items | D | posted | one call | yes | no | `twoMappedItems` |
| No ChangeId: a technical error; empty body: quiet end; body not JSON: a technical error | V | error / nothing-to-post | none | none | no | `noChangeId`, `emptyAndUnparseableBodies` |
| Monitor reference: first SKU of the first item; several SKUs; several items; no SKU: no header, no error | A, D, V | | | | | `applicationIdIsTheFirstSku`, `noSkuNoHeader`, `applicationIdAfterTheGet` |
| R2: delivered; ice-03 is delivered quietly; ice-04 parked in R3 is not retried by R2 | A | delivered | as R3 | as R3 | R3 only | `delivered`, `noMappingIsDeliveredQuietly`, `rejectionIsNotRetried` |
| R2: R3 rejects a duplicate: first route Duplicate, status Duplicate Rejected, consumed, no retry, no DLQ, at any SAPJMSRetries | A, D | duplicate-rejected | none | none | no | `duplicateIsRejectedNotRetried`, `duplicateRouteIsFirst` |
| R2: Classify Error recognises the recorded R2 exception text (also wrapped), not the ISN text, not other errors | A | | | | | `classifyError` |
| R2: technical error: SAPJMSRetries 0 to 3 retry, above the count goes to ICE_JMS_DLQ; the count is a parameter; 5 deliveries in all; a non-JSON body is retried then parked | V | retry / dlq | none | none | yes (R2) | `retries`, `maxRetries`, `retryCountParameter`, `deliveriesBeforeDlq`, `notJsonIsRetriedThenParked` |
| R2 and R4 settings: queues, retry interval 2, backoff, max interval 60, address; R4 path `/ICE/Test`, role `ESBMessaging.send` | A (.iflw) | n/a | | | | `adapterSettings`, `r4Relay` |
| R1: queue Test-Merchant0-ICE2, account 123456789012 (a parameter, no literal), aliases sqsalias_isenguard and sqssecret_isenguard; the event passes on unchanged | A (.iflw) | queued | | | | `r1SqsSettings`, `r1PassesTheEventOn` |
| R1 and R2 Monitor reference: first SKU, also on retried, parked and rejected runs; the same script file in both; the step sits between Set Initial Parameters and the Log step | A, V | | | | | `applicationIdInR1AndR2`, `applicationIdOnFailedR2Runs`, `setMonitorReferenceFormats`, `monitorReferenceStructure` |
| R4 relays to R3: duplicate returns an error, technical error returns an error, rejection parks, unmapped ends quietly | A | | | | | `r4Duplicate`, `r4Outcomes` |

## 4. Findings

From the recorded runs and the scripts. "Not verified" says what the harness cannot see.

1. **The tenant's Value Mapping differs from the shipped artifact in one row.** `FOUND|FC_PROCESS|FC|DEFECTIVE|+` gave MOVE_TYPE 322 and no MOVE_REAS on the tenant (`ICEMappingResult`: `MOVE_REAS=(none)`, request without MOVE_REAS); `ICE Value Mapping/value_mapping.xml` has 908 and 0001. Which of the two is intended is for the owner of the table to say; the harness uses the tenant's value for the recorded runs and the shipped value for the all-rows test.
2. **PSTNG_DATE in mode `today` is the day the flow runs (UTC).** The recorded requests hold 20261125, the day of the run.
3. **The duplicate check works on the tenant.** The ICE run found the stored entry (`Stored entry of this event returned: true`, `Matched header: (none)`); the five guessed timestamp header names never appear (finding 5). The error names the dedup key, ChangeId, EventId and the material document of the first run.
4. **The tenant runs this version of `checkDuplicate.groovy`.** The recorded stack trace ends in `checkDuplicate__Script.groovy:65`, and line 65 of the local script is the `throw`. The text R3 throws reaches R2 unchanged, prefixed `java.lang.Exception: java.lang.IllegalStateException: ` and suffixed `@ line 65 in checkDuplicate.groovy`; R3's Last Error wraps it in a `javax.script.ScriptException` and adds `, cause: ...`. `classifyError.groovy` finds the marker in that text (`classifyError`). Whether R2's router then took the Duplicate route on the tenant is not recorded.
5. **Headers the Data Store Get leaves.** On a miss: `functionName, SAP_ApplicationID, SAP_DataStoreEntryFound, SAP_MessageProcessingLogID, SAP_MplCorrelationId, SAP_PregeneratedMplId, SapDataStoreId, sapFunctionName, scriptFile, scriptFileType`. A hit adds `SAP_DataStoreCreatedAt` and `SAP_DataStoreExpiresAt`. `SAP_DataStoreEntryFound` is on both, so it is not a hit signal. None of the five names `checkDuplicate.groovy` still looks for appears (`headerLists`, `tenantHeadersAloneDoNotMatch`). The same holds for ISN. `SAP_ApplicationID` survives the Get on a hit and a miss.
6. **The pasted R3 "Exception Message" of ice-02 is the ICEDuplicateCheck text, not an exception message.** Kept as pasted. The exception text is in Last Error and Exception Cause.
7. **The dedup key is ChangeId and the first EventId only.** ice-03 and ice-04 are different events (other TransactionType, SKU) with the same two ids and so the same key. An ignored (ice-03) or parked (ice-04) event writes no entry, so neither blocks the other and a replay posts. Once an event has posted, any later event with the same two ids is a duplicate, whatever its SKU or amount (`keyIgnoresSkuAndAmount`, `replayAfterTheFix`). Whether Amazon can send one ChangeId and EventId for two different changes is not known.
8. **A missing or failing Value Mapping looks like "no mapping".** `vmLookup` treats a thrown lookup, and a null ValueMappingApi, as "not found": every item is ignored, the run completes without an error, and the only trace is `LOOKUP ERROR` or `Value Mapping API not available` in the `ICEMappingResult` attachment. A Value Mapping artifact that is not deployed therefore drops every event quietly (`valueMappingMissingEndsQuietly`). Not verified on the tenant.
9. **A quietly ignored event is evaluated again on every delivery.** It writes no dedup entry (`ice03RedeliveryIsEvaluatedAgain`). With R2 and SQS this means one evaluation per delivery, no more.
10. **REF_DOC_NO carries 20 characters.** The recorded requests send the 20-character dedup key and SAP answered with a material document and no RETURN row. Classic ECC defines the field with 16 characters (design open point O-3); what was stored in the material document header is not recorded.
11. **R2 retries.** The router sends a message to the DLQ when `SAPJMSRetries` is above `ICE JMS Retry Count` (3), so a message that keeps failing is delivered 5 times (SAPJMSRetries 0 to 4) if the JMS adapter starts the header at 0 (not verified). A functional rejection, an ignored event and a duplicate are not errors to R2 and are not retried.
12. **A body that is not JSON is a technical error**, not a functional one: `computeDedupKey` leaves the key empty and the transform throws, so R2 retries it and parks it after the retry count.
13. **The body R2 sends to the DLQ after a technical error is not recorded.** When R3 fails at the SAP call, R3's body is the BAPI request; the original event is in `ICE_OriginalBody`. The R2 driver assumes R2 sends the event it read. To check it: cause a technical error, let R2 retry to the DLQ and read the message in `ICE_JMS_DLQ`.
14. **Monitor shows one application id per run.** `SAP_ApplicationID` is the first SKU of the first item; a run with several SKUs is found under the first only (Monitor matches the id as one exact string, from the earlier Poll test).
15. **The Log steps use the collection's `logMessage.groovy`.** The harness runs `script-collection/logMessage.groovy`, the same text as the one in the package's own collection (`inventory/iFlows/common`, id `Reusable_Groovy_Scripts_for_Amazon_accelerators_Inventory`, which the ICE flows reference). The collection on the tenant that recorded the runs had another id (`..._ICE`); that it holds the same `logMessage.groovy` is not verified (the recorded attachments are consistent with it).
16. **ICE sends no email.** R1 to R4 have no Mail adapter and no alert parameter (`noEmailAnywhere`). A functional rejection is visible in `ICE_JMS_DLQ` and in the `ICERejected` attachment only.

## 5. Known limits

- The Data Store, JMS and RFC adapters are stand-ins. The tests assume the Get returns the entry as the body on a hit and leaves the body on a miss, which the recorded `Stored entry of this event returned` lines support.
- Router conditions are evaluated by the harness's reading of the grammar, not by the tenant's Camel Simple engine; the static test checks the form the designer accepts.
- The harness runs Groovy 4; the tenant runs an older Groovy. Syntax that differs would not show here.
- The SAP answers are the three recorded ones and the made-up ones; other BAPI messages are not covered.

## 6. Tenant checklist (what the harness cannot prove)

1. Import R1, R2 and R3, deploy, and post the recorded duplicate through R4 (`/ICE/Test`) and through the queue: the R2 monitor shows the status `Duplicate Rejected` and the message leaves `ICE_JMS01` without a retry.
2. Cause a technical error (a wrong RFC destination): five deliveries, then a message in `ICE_JMS_DLQ`; read the message body (finding 13).
3. Compare the tenant's Value Mapping with the shipped one (finding 1) and decide which is intended.
4. Open R1 and R2 in the designer: the new steps and the Duplicate route load without a message.
5. Confirm `SAP_ApplicationID` shows the SKU in R1, R2 and R3 runs of the Monitor, and that one SKU search finds them.
6. Find out what SAP stored in the material document header for the 20-character REF_DOC_NO (finding 10).

## 7. Adding a case

1. Paste the Monitor attachments into files under `samples/ice/<flow>/` or `expected/ice/<flow>/`, named `actual_ice-NN_<what>.<ext>`, and add a line to `tools/write_sources.py`; run it.
2. A made-up variant: add it to `tools/derive_synth_fixtures.py` (derived from an actual_ file), run it, or build it inside the test.
3. Add the test to `ReceiveIceEventTest` (R3) or `ReadIceFromQueueTest` (R2, R1, R4), a catalogue line here, and a row in DATA_MAP.md.
4. `./gradlew test --rerun`, then `python3 tools/write_test_results.py`.
