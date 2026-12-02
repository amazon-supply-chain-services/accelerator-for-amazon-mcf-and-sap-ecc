# Test results

Written by `tools/write_test_results.py` from the JUnit results of `./gradlew test --rerun`.

- Run: 2026-11-25 00:40:27 UTC
- Tests: 140, failed: 0, skipped: 0

What each layer proves, and what it cannot, is in [TEST_STRATEGY.md](TEST_STRATEGY.md).

## Inventory Change Events (ICE)

### ReadIceFromQueueTest (22 of 22 passed)

| Test | Result | Fixtures read |
|---|---|---|
| SAPJMSRetries 4 (above the retry count 3): status "Max Retries Exceeded", the event goes to the DLQ ICE_JMS_DLQ as R2 read it | passed | `ice/process/actual_ice-01_incoming_event.json` |
| R4 relays directly to R3: a duplicate comes back to the caller as an error naming the key and the material document (no retry, no DLQ) | passed | `ice/process/actual_ice-02_incoming_event.json`<br>`ice/process/synth_ice-02_dedup_entry.json` |
| R1: the SQS sender reads queue Test-Merchant0-ICE2 of AWS account 123456789012 (region us-east-2) with the aliases sqsalias_isenguard and sqssecret_isenguard, and sends to the JMS queue R2 reads; queue and account are parameters | passed | - |
| Classify Error (classifyError.groovy) sets ICE_Duplicate true for the duplicate rejection (the text R2 recorded on the tenant, also wrapped as a cause) and false for any other error or none, including the ISN duplicate text | passed | `ice/queue/actual_ice-02_r2_exception_message.txt` |
| with retry count 3, a message that keeps failing is delivered 5 times (SAPJMSRetries 0 to 4) before it reaches the DLQ; assumes the adapter starts SAPJMSRetries at 0 (not verified on the tenant) | passed | `ice/process/actual_ice-01_incoming_event.json` |
| ice-03: an event with no Value Mapping entry is not an error to R2: delivered, no retry, no DLQ message, no custom status, nothing for anyone to look at except the ICEMappingResult | passed | `ice/queue/actual_ice-03_r2_incoming_event.json` |
| the Set Monitor Reference step sits right after Set Initial Parameters and before the Log step in R1 and R2, and is a script of the flow itself; the script is the same file in both | passed | - |
| ice-02: R3's rejection of a duplicate is neither retried nor parked by R2, at any SAPJMSRetries: first route "Duplicate", status "Duplicate Rejected", the message is consumed | passed | `ice/process/actual_ice-02_incoming_event.json`<br>`ice/process/synth_ice-02_dedup_entry.json` |
| ice-04: a rejection R3 parks itself (recorded E M3/351) is not an error to R2: delivered, no R2 retry, nothing in the R2 DLQ call; R3 holds the DLQ message | passed | `ice/process/actual_ice-04_goods_movement_response_rejected.xml`<br>`ice/process/actual_ice-04_incoming_event.json` |
| R4: the HTTPS sender at /ICE/Test (role ESBMessaging.send, no XSRF check) relays the body to the ProcessDirect address of R3 with no step in between | passed | - |
| R4 relays directly to R3: a technical error comes back to the caller (no R2 retry, no R2 DLQ), a rejection is parked in the R3 DLQ, an unmapped event ends quietly | passed | `ice/process/actual_ice-01_incoming_event.json`<br>`ice/process/actual_ice-04_goods_movement_response_rejected.xml`<br>`ice/process/actual_ice-04_incoming_event.json`<br>`ice/queue/actual_ice-03_r2_incoming_event.json` |
| a body that is not JSON is a technical error of R3: retried 5 times, then parked in the R2 DLQ (it is not a functional rejection) | passed | - |
| R2 sets the log title ICEIncoming and enableLogging true, sets the Monitor reference, then calls R3: the recorded ice-01 event is posted and the message is consumed | passed | `ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-01_incoming_event.json` |
| R1 and R2 set SAP_ApplicationID to the first SKU of the first item (TG60 for ice-01, TG602 for ice-04) and leave the body unchanged | passed | `ice/process/actual_ice-01_incoming_event.json`<br>`ice/process/actual_ice-02_incoming_event.json`<br>`ice/process/actual_ice-04_incoming_event.json`<br>`ice/queue/actual_ice-03_r2_incoming_event.json` |
| setMonitorReference: the first SKU of the first item of the Amazon event, the Payload envelope and the bare transaction; trimmed; camelCase; no header and no error for no SKU, a body that is not JSON, an empty body or a JSON array; the body is never changed | passed | `ice/process/actual_ice-01_incoming_event.json`<br>`ice/process/synth_ice-05_incoming_event_two_items.json`<br>`ice/process/synth_ice-07_incoming_event_no_sku.json` |
| R2 runs that end in a retry, the DLQ or a rejected duplicate carry SAP_ApplicationID too (the step runs before anything that can fail) | passed | `ice/process/actual_ice-01_incoming_event.json`<br>`ice/process/actual_ice-02_incoming_event.json`<br>`ice/process/actual_ice-04_incoming_event.json`<br>`ice/process/synth_ice-02_dedup_entry.json` |
| the Duplicate route is the first outgoing flow of the router and comes first in the file; its condition is ${property.ICE_Duplicate} = 'true' (the form the designer accepts), the other is as before | passed | - |
| R1, R2 and R3 have no mail step and no alert parameter: ICE sends no email | passed | - |
| R2 parameters reach the adapters: main queue ICE_JMS01, DLQ ICE_JMS_DLQ, retry interval 2, exponential backoff, max interval 60, sender DLQ on, one process, ProcessDirect address of R3 | passed | - |
| the retry count parameter drives the router: with ICE JMS Retry Count 1, SAPJMSRetries 2 goes to the DLQ and 1 is retried | passed | `ice/process/actual_ice-01_incoming_event.json` |
| a technical error in R3 (SAP not reachable) on deliveries 0 to 3 (SAPJMSRetries <= 3): status "Automatic Retry", Error End, nothing sent to the DLQ | passed | `ice/process/actual_ice-01_incoming_event.json` |
| R1 passes the event on to the JMS queue as received, with the Monitor reference set | passed | `ice/process/actual_ice-01_incoming_event.json` |

### ReceiveIceEventTest (80 of 80 passed)

| Test | Result | Fixtures read |
|---|---|---|
| V/D the SAP answers that reject: no material document and no RETURN row (ice-08), a row of type A (ice-10), the E row (ice-04); one row of type W alone posts (ice-09) | passed | `ice/process/actual_ice-01_incoming_event.json`<br>`ice/process/synth_ice-08_goods_movement_response_no_material_document.xml`<br>`ice/process/synth_ice-09_goods_movement_response_warning_only.xml`<br>`ice/process/synth_ice-10_goods_movement_response_abort_row.xml` |
| V no ChangeId anywhere in the body is a technical error (retry, then the DLQ), never a quiet end; the application id is set before the check that fails | passed | - |
| the Data Store Get leaves SAP_DataStoreEntryFound on a miss and a hit; SAP_DataStoreCreatedAt and SAP_DataStoreExpiresAt appear on a hit only (the four recorded ICEDuplicateCheck attachments) | passed | `ice/process/actual_ice-01_duplicate_check_attachment.txt`<br>`ice/process/actual_ice-02_duplicate_check_attachment.txt`<br>`ice/process/actual_ice-03_duplicate_check_attachment.txt`<br>`ice/process/actual_ice-04_duplicate_check_attachment.txt` |
| V the Amazon event, the SQS notification envelope (transaction under Payload) and the bare transaction give the same key, the same application id and the same request | passed | `ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-01_incoming_event.json` |
| application id: checkDuplicate sets the header again when the Data Store step did not keep it (the tenant keeps it: all four recorded ICEDuplicateCheck attachments list SAP_ApplicationID) | passed | `ice/process/actual_ice-01_duplicate_check_attachment.txt`<br>`ice/process/actual_ice-02_duplicate_check_attachment.txt`<br>`ice/process/actual_ice-03_duplicate_check_attachment.txt`<br>`ice/process/actual_ice-04_duplicate_check_attachment.txt` |
| ice-03 and ice-04 carry the same ChangeId and EventId, so they have the same dedup key TINQYNPU2WLF6IJFTFHC; the ice-03 run wrote no entry, so ice-04 is not a duplicate | passed | `ice/process/actual_ice-04_goods_movement_response_rejected.xml`<br>`ice/process/actual_ice-04_incoming_event.json`<br>`ice/queue/actual_ice-03_r2_incoming_event.json` |
| D ice-05: two items, both mapped: one BAPI call with two items (MOVE_TYPE 322 and 905), quantity of the second is abs(-3), the key and the application id come from the first item | passed | `ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/synth_ice-05_incoming_event_two_items.json` |
| one of the five timestamp header names set on the Get result marks a duplicate whatever the body holds; the text has no material document | passed | `ice/process/actual_ice-01_incoming_event.json` |
| ice-01: the attachments equal the recorded ones: ICEMappingResult, the first four lines of ICEDuplicateCheck and its header names, ICEIncoming (the event), GoodsMovementRequest and GoodsMovementResponse | passed | `ice/process/actual_ice-01_duplicate_check_attachment.txt`<br>`ice/process/actual_ice-01_goods_movement_request.xml`<br>`ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-01_incoming_event.json`<br>`ice/process/actual_ice-01_mapping_result_attachment.txt` |
| ice-02: the ICEDuplicateCheck lines equal the recorded attachment (Duplicate: true, stored entry returned, no matched header) and the header names are the recorded hit set with SAP_DataStoreCreatedAt and SAP_DataStoreExpiresAt | passed | `ice/process/actual_ice-01_duplicate_check_attachment.txt`<br>`ice/process/actual_ice-02_duplicate_check_attachment.txt`<br>`ice/process/actual_ice-02_incoming_event.json`<br>`ice/process/synth_ice-02_dedup_entry.json` |
| a lookup that throws (the Value Mapping artifact is not deployed) is treated as "not found": the run ends quietly, the ICEMappingResult says LOOKUP ERROR; the same when the ValueMappingApi is not available | passed | `ice/process/actual_ice-01_incoming_event.json` |
| V a technical error (the RFC destination is not reachable) is an error of the run: Error End, no DLQ message and no dedup entry; R2 retries it and parks it after the retry count | passed | `ice/process/actual_ice-01_incoming_event.json` |
| ice-01: Monitor reference: SAP_ApplicationID is the first SKU of the first item, TG60 (header and property ICE_ApplicationId); the ICEDuplicateCheck run lists the header after the Data Store Get | passed | `ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-01_incoming_event.json` |
| ice-03: the ICEMappingResult equals the recorded one (key FOUND123/FC_PROCESS/FC/DEFECTIVE/+ NOT FOUND, no mapped items) and the ICEDuplicateCheck lines equal the recorded ones (key TINQYNPU2WLF6IJFTFHC) | passed | `ice/process/actual_ice-03_duplicate_check_attachment.txt`<br>`ice/process/actual_ice-03_mapping_result_attachment.txt`<br>`ice/queue/actual_ice-03_r2_incoming_event.json` |
| ice-04: the attachments equal the recorded ones: ICEMappingResult (MAPPED, MOVE_TYPE=322, MATERIAL=TG602), the first four lines of ICEDuplicateCheck and its header names, GoodsMovementResponse with the E row | passed | `ice/process/actual_ice-04_duplicate_check_attachment.txt`<br>`ice/process/actual_ice-04_goods_movement_response_rejected.xml`<br>`ice/process/actual_ice-04_incoming_event.json`<br>`ice/process/actual_ice-04_mapping_result_attachment.txt` |
| ice-01: the dedup key of the event is NPB3LMX7MK3H7NYUAXBM (SHA-256 of ChangeId/EventId, base32, 20 characters; computed again inside the test) and is REF_DOC_NO and the key of the recorded ICEDuplicateCheck | passed | `ice/process/actual_ice-01_duplicate_check_attachment.txt`<br>`ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-01_incoming_event.json` |
| ice-04: the DLQ message holds the original event as received (equal to the recorded ICERejected attachment) and the headers ICE_ErrorText, ICE_ChangeId and ICE_DedupKey | passed | `ice/process/actual_ice-04_goods_movement_response_rejected.xml`<br>`ice/process/actual_ice-04_incoming_event.json`<br>`ice/process/actual_ice-04_rejected_attachment.json` |
| a stored entry of another ChangeId or another EventId (tenant headers, no timestamp header the script knows) is not a duplicate; neither is an entry that is not JSON | passed | `ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-01_incoming_event.json` |
| V camelCase field names are read like the PascalCase ones of the master schema | passed | `ice/process/actual_ice-01_goods_movement_response.xml` |
| the dedup key is made from ChangeId and the first EventId only: a second event with the same two ids and another SKU or amount is a duplicate of the first | passed | `ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-01_incoming_event.json` |
| ice-02: the error text is inside the recorded R3 Last Error, R3 Exception Cause and R2 Exception Message, so it reaches R2 unchanged; the recorded text ends "@ line 65 in checkDuplicate.groovy" | passed | `ice/process/actual_ice-02_incoming_event.json`<br>`ice/process/actual_ice-02_r3_exception_cause.txt`<br>`ice/process/actual_ice-02_r3_last_error.txt`<br>`ice/process/synth_ice-02_dedup_entry.json`<br>`ice/queue/actual_ice-02_r2_exception_cause.txt`<br>`ice/queue/actual_ice-02_r2_exception_message.txt` |
| ice-02: the recorded stack trace runs from the JMS listener (R2) over ProcessDirect into R3 and ends in checkDuplicate.groovy line 65; line 65 of the local script is the throw, so the tenant runs this version | passed | `ice/process/actual_ice-02_r3_stacktrace.txt`<br>`ice/queue/actual_ice-02_r2_stacktrace.txt` |
| replay from the DLQ after SAP is fixed: the same event posts (a parked event has no entry); the entry it writes then makes the next delivery of the original event a duplicate (the key has no SKU) | passed | `ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-04_incoming_event.json` |
| ice-02: the pasted "Exception Message" of R3 is the ICEDuplicateCheck text (not an exception message); the recorded file and the harness attachment agree on it | passed | `ice/process/actual_ice-02_duplicate_check_attachment.txt`<br>`ice/process/actual_ice-02_incoming_event.json`<br>`ice/process/actual_ice-02_r3_exception_message.txt`<br>`ice/process/synth_ice-02_dedup_entry.json` |
| ice-03: TransactionType FOUND123 has no Value Mapping entry: the item is ignored quietly: no error, no retry, no DLQ message, no email, no SAP call and no dedup entry; the run ends at "Any Mapped Items? -> Skip" | passed | `ice/queue/actual_ice-03_r2_incoming_event.json` |
| D ice-06: the first item has no Value Mapping entry and the second has: the unmapped item is ignored, the mapped one posts; the dedup key and the application id come from the FIRST item | passed | `ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/synth_ice-06_incoming_event_first_item_unmapped.json` |
| D ice-07: an event without a SKU gets no SAP_ApplicationID and no error from the Monitor reference; the transform posts an item without MATERIAL (SAP decides) | passed | `ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/synth_ice-07_incoming_event_no_sku.json` |
| R3 has no mail step: a functional rejection parks the event and nothing else (no email, no alert parameters); a mail problem cannot exist | passed | - |
| ice-02: the entry belongs to the first run: its ChangeId and EventId are those of the event and its material document is the one in the ice-01 response | passed | `ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-01_incoming_event.json`<br>`ice/process/actual_ice-02_incoming_event.json`<br>`ice/process/synth_ice-02_dedup_entry.json` |
| ice-01: the entry written after the post holds changeId, eventId, occurredAt and material document 4900000121/2026; the derived file synth_ice-02_dedup_entry.json is that entry | passed | `ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-01_incoming_event.json`<br>`ice/process/synth_ice-02_dedup_entry.json` |
| with ICE Enable Logging = false the scripts write no ICEDuplicateCheck and no ICEMappingResult attachment, and the collection log steps attach nothing | passed | `ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-01_incoming_event.json` |
| a duplicate of a run in the harness: the entry the happy-path run wrote makes a second delivery of the same event a duplicate, naming material document 4900000121/2026 | passed | `ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-01_incoming_event.json`<br>`ice/process/actual_ice-02_incoming_event.json` |
| ice-01: DOC_DATE 20261113 comes from OccurredAt; posting date mode "today" gives the day of the run, mode "occurred" gives PSTNG_DATE = DOC_DATE = 20261113 | passed | `ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-01_incoming_event.json` |
| V an empty body ends without a BAPI call (empty key, nothing to post); a body that is not JSON is a technical error of the transform (retry, then the DLQ) | passed | - |
| ice-02: the same event again, with the entry the first run wrote: rejected with an error naming the key and material document 4900000121/2026; no SAP call, no mapping, no DLQ message | passed | `ice/process/actual_ice-02_incoming_event.json`<br>`ice/process/synth_ice-02_dedup_entry.json` |
| the shipped Value Mapping gives MOVE_TYPE 908 and MOVE_REAS 0001 for FOUND/FC_PROCESS/FC/DEFECTIVE/+; the tenant runs recorded 322 and no reason (a tenant change to that row) | passed | `ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-01_incoming_event.json` |
| ice-03: an ignored event writes no dedup entry, so each redelivery evaluates it again and reaches the same quiet end (also after the Value Mapping gains the row, the next delivery posts) | passed | `ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/queue/actual_ice-03_r2_incoming_event.json` |
| ice-04: SAP answers E M3/351 (material TG602 not maintained in plant 1200): the event is parked in the DLQ at once, with no dedup entry, no email and no retry; the request equals the recorded one | passed | `ice/process/actual_ice-04_goods_movement_request.xml`<br>`ice/process/actual_ice-04_goods_movement_response_rejected.xml`<br>`ice/process/actual_ice-04_incoming_event.json` |
| the tenant's real Get header names (SAP_DataStoreCreatedAt, SAP_DataStoreEntryFound, SAP_DataStoreExpiresAt, SapDataStoreId) alone do not mark a duplicate: only the stored entry does (the five guessed names never appear on the tenant) | passed | `ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-01_incoming_event.json` |
| application id: the first SKU of the first item: TG60 when the item lists one SKU, FIRST when it lists several, the first item's SKU when there are several items (ice-05) | passed | `ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-01_incoming_event.json`<br>`ice/process/synth_ice-05_incoming_event_two_items.json` |
| DISPOSITION_CHANGE/GRADING/FC/SELLABLE/- | passed | - |
| DISPOSITION_CHANGE/GRADING/FC/WAREHOUSE_DAMAGED/+ | passed | - |
| DISPOSITION_CHANGE/GRADING/FC/DEFECTIVE/+ | passed | - |
| DISPOSITION_CHANGE/GRADING/FC/CUSTOMER_DAMAGED/+ | passed | - |
| DISPOSITION_CHANGE/GRADING/FC/CARRIER_DAMAGED/+ | passed | - |
| FOUND/FC_PROCESS/FC/SELLABLE/+ | passed | - |
| FOUND/FC_PROCESS/FC/WAREHOUSE_DAMAGED/+ | passed | - |
| FOUND/FC_PROCESS/FC/DEFECTIVE/+ | passed | - |
| FOUND/FC_PROCESS/FC/CUSTOMER_DAMAGED/+ | passed | - |
| FOUND/FC_PROCESS/FC/CARRIER_DAMAGED/+ | passed | - |
| FOUND/FC_PROCESS/FC/UNSELLABLE/+ | passed | - |
| LOST/FC_PROCESS/FC/SELLABLE/- | passed | - |
| LOST/FC_PROCESS/IXD/SELLABLE/- | passed | - |
| LOST/FC_PROCESS/FC/WAREHOUSE_DAMAGED/- | passed | - |
| LOST/FC_PROCESS/FC/DEFECTIVE/- | passed | - |
| LOST/FC_PROCESS/FC/CUSTOMER_DAMAGED/- | passed | - |
| LOST/FC_PROCESS/FC/CARRIER_DAMAGED/- | passed | - |
| LOST/FC_PROCESS/FC/UNSELLABLE/- | passed | - |
| OWNERSHIP_CHANGE/FC_PROCESS/FC/SELLABLE/+ | passed | - |
| OWNERSHIP_CHANGE/FC_PROCESS/FC/SELLABLE/- | passed | - |
| OWNERSHIP_CHANGE/FC_PROCESS/FC/WAREHOUSE_DAMAGED/+ | passed | - |
| OWNERSHIP_CHANGE/FC_PROCESS/FC/DEFECTIVE/+ | passed | - |
| OWNERSHIP_CHANGE/FC_PROCESS/FC/CUSTOMER_DAMAGED/+ | passed | - |
| OWNERSHIP_CHANGE/FC_PROCESS/FC/CARRIER_DAMAGED/+ | passed | - |
| OWNERSHIP_CHANGE/FC_PROCESS/FC/UNSELLABLE/+ | passed | - |
| OWNERSHIP_CHANGE/FC_PROCESS/FC/WAREHOUSE_DAMAGED/- | passed | - |
| OWNERSHIP_CHANGE/FC_PROCESS/FC/DEFECTIVE/- | passed | - |
| OWNERSHIP_CHANGE/FC_PROCESS/FC/CUSTOMER_DAMAGED/- | passed | - |
| OWNERSHIP_CHANGE/FC_PROCESS/FC/CARRIER_DAMAGED/- | passed | - |
| OWNERSHIP_CHANGE/FC_PROCESS/FC/UNSELLABLE/- | passed | - |
| RECEIPT/TRANSSHIP/FC/SELLABLE/+ | passed | - |
| SHIPMENT/TRANSSHIP/FC/SELLABLE/- | passed | - |
| RESEARCH/INVESTIGATION//SELLABLE/+ | passed | - |
| RESEARCH/INVESTIGATION//SELLABLE/- | passed | - |
| PRODUCT_RECLASSIFICATION/FC_PROCESS/FC/SELLABLE/+ | passed | - |
| PRODUCT_RECLASSIFICATION/FC_PROCESS/FC/SELLABLE/- | passed | - |
| ice-01: the recorded event gives the recorded GoodsMovementRequest (MOVE_TYPE 322 from the tenant table, PSTNG_DATE = the day the test runs) and posts material document 4900000121/2026 | passed | `ice/process/actual_ice-01_goods_movement_request.xml`<br>`ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-01_incoming_event.json` |
| R3 configuration: plant, storage location, GM code, unit and header text of the request come from the six ICE_ parameters of the Configure tab | passed | `ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-01_incoming_event.json` |
| ice-03: through R3 alone every unmapped event ends quietly whatever its shape: other Reason, a Disposition not in the table, another FacilityType, a sign with no row (all V) | passed | `ice/process/actual_ice-01_incoming_event.json` |
| V quantities: whole numbers lose ".0", decimals are kept, a negative amount posts as its absolute value under the "-" key | passed | `ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-01_incoming_event.json` |

## Harness and cross-flow checks

### DataConsistencyTest (8 of 8 passed)

| Test | Result | Fixtures read |
|---|---|---|
| No fixture holds an access token (Atza/...), a client secret or an email address | passed | - |
| ice-01: the event, the BAPI request, the BAPI response and the mapping result carry the same ChangeId, EventId, SKU, plant, movement type and quantity; the material document of the response is the one the duplicate run names | passed | `ice/process/actual_ice-01_duplicate_check_attachment.txt`<br>`ice/process/actual_ice-01_goods_movement_request.xml`<br>`ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-01_incoming_event.json`<br>`ice/process/actual_ice-01_mapping_result_attachment.txt`<br>`ice/process/actual_ice-02_r3_last_error.txt` |
| ice-02: the duplicate event is the same text as the ice-01 event; the dedup key, ChangeId and EventId in every recorded duplicate text (Last Error, causes, R2 message, attachment) are those of the event | passed | `ice/process/actual_ice-01_incoming_event.json`<br>`ice/process/actual_ice-02_duplicate_check_attachment.txt`<br>`ice/process/actual_ice-02_incoming_event.json`<br>`ice/process/actual_ice-02_r3_exception_cause.txt`<br>`ice/process/actual_ice-02_r3_last_error.txt`<br>`ice/process/actual_ice-02_r3_stacktrace.txt`<br>`ice/queue/actual_ice-02_r2_exception_cause.txt`<br>`ice/queue/actual_ice-02_r2_exception_message.txt`<br>`ice/queue/actual_ice-02_r2_stacktrace.txt` |
| ice-03 and ice-04: same ChangeId ...ad557 and EventId, hence the same dedup key TINQYNPU2WLF6IJFTFHC in every recorded attachment and in the BAPI request; they differ in TransactionType, SKU and plant answer | passed | `ice/process/actual_ice-03_duplicate_check_attachment.txt`<br>`ice/process/actual_ice-03_mapping_result_attachment.txt`<br>`ice/process/actual_ice-04_duplicate_check_attachment.txt`<br>`ice/process/actual_ice-04_goods_movement_request.xml`<br>`ice/process/actual_ice-04_goods_movement_response_rejected.xml`<br>`ice/process/actual_ice-04_incoming_event.json`<br>`ice/process/actual_ice-04_mapping_result_attachment.txt`<br>`ice/queue/actual_ice-03_r2_incoming_event.json` |
| Every actual_ file is listed in SOURCES.md and every synth_ file in SOURCES_SYNTH.md; no other file sits in samples/ or expected/ | passed | - |
| the derived fixtures follow the recorded ones: synth_ice-02_dedup_entry.json, the two-item, first-item-unmapped and no-SKU events keep the recorded ChangeId and EventId (except where the file says otherwise) | passed | `ice/process/actual_ice-01_incoming_event.json`<br>`ice/process/synth_ice-02_dedup_entry.json`<br>`ice/process/synth_ice-05_incoming_event_two_items.json`<br>`ice/process/synth_ice-06_incoming_event_first_item_unmapped.json`<br>`ice/process/synth_ice-07_incoming_event_no_sku.json` |
| the recorded requests of ice-01 and ice-04 differ only in the dedup key and the material (same header, same plant, storage location, movement type, quantity and unit) | passed | `ice/process/actual_ice-01_goods_movement_request.xml`<br>`ice/process/actual_ice-04_goods_movement_request.xml` |
| the Monitor view's header names in the four recorded ICEDuplicateCheck attachments: the miss list is the hit list without SAP_DataStoreCreatedAt and SAP_DataStoreExpiresAt, and none of the five names checkDuplicate guessed appears | passed | `ice/process/actual_ice-01_duplicate_check_attachment.txt`<br>`ice/process/actual_ice-02_duplicate_check_attachment.txt`<br>`ice/process/actual_ice-03_duplicate_check_attachment.txt`<br>`ice/process/actual_ice-04_duplicate_check_attachment.txt` |

### HarnessSmokeTest (5 of 5 passed)

| Test | Result | Fixtures read |
|---|---|---|
| The Value Mapping stand-in reads the shipped artifact (908 and 001 for FOUND DEFECTIVE); the tenant table has 322 and no reason for that key and equals the shipped table elsewhere | passed | - |
| Set ICE Config is applied from the flow configuration (R3): the six BAPI defaults and enableLogging | passed | - |
| The comparison helpers catch a difference (a changed value, a missing key) and accept number scale | passed | - |
| Every script of every ICE flow compiles in the harness, and so does the collection's logMessage.groovy | passed | - |
| ice-01: the recorded event through the real R3 scripts gives the recorded BAPI_GOODSMVT_CREATE request (PSTNG_DATE = the day the test runs) | passed | `ice/process/actual_ice-01_goods_movement_request.xml`<br>`ice/process/actual_ice-01_goods_movement_response.xml`<br>`ice/process/actual_ice-01_incoming_event.json` |

### IflowWiringTest (25 of 25 passed)

25 static checks over every ICE .iflw.

