# Test results

Written by `tools/write_test_results.py` from the JUnit results of `./gradlew test --rerun`.

- Run: 2026-11-24 23:29:07 UTC
- Tests: 369, failed: 0, skipped: 0

What each layer proves, and what it cannot, is in [TEST_STRATEGY.md](TEST_STRATEGY.md).

## Inbound Plan

### BapiReturnCheckTest (7 of 7 passed)

| Test | Result | Fixtures read |
|---|---|---|
| Real BAPI_PO_CHANGE response to a write with an unknown text type: only S and W rows, so the check passes and the write is silently ignored by SAP | passed | `common/actual_bapi_po_change_response_unknown_text_type.xml` |
| plan-20-lock-write-rejected (real response): the IN_PROGRESS lock write hits a locked PO; Flow 3 ends in Error End, nothing is queued; the next scheduler run tries again | passed | `common/actual_bapi_po_change_response_po_locked.xml`<br>`plan/create/synth_plan-01_build_response.json` |
| A locked PO on the last attempt: Flow 4 cannot write its FAILURE either, so the error leaves Flow 4; Flow 8 reports it as T by email, with no SAP write and no DLQ message | passed | `common/actual_bapi_po_change_response_po_locked.xml`<br>`plan/submit/actual_plan-01_create_plan_response.json`<br>`plan/submit/synth_plan-08_incoming_idoc_last_attempt.xml` |
| Real BAPI_PO_CHANGE response for a PO open in ME22N (E ME/006): the check throws in all three flows; the response echoes the request texts | passed | `common/actual_bapi_po_change_response_po_locked.xml` |
| A locked PO when Submit writes F02 after a successful POST: unclassified, so class R; before the last attempt the queue redelivers (nothing written, mailed or parked) | passed | `common/actual_bapi_po_change_response_po_locked.xml`<br>`plan/submit/actual_plan-01_create_plan_response.json`<br>`plan/submit/actual_plan-01_incoming_idoc.xml` |
| The real response also shows the PO texts SAP holds after a plan-03 style run: F01 COMPLETE, F02 the plan id, F16 "COMPLETE/CONFIRMED/" | passed | `common/actual_bapi_po_change_response_unknown_text_type.xml` |
| The empty RETURN the stand-ins send by default passes | passed | - |

### BuildInboundPlanIDocTest (27 of 27 passed)

| Test | Result | Fixtures read |
|---|---|---|
| plan-12 at Build: F01 = REPROCESS with F02 blank qualifies (SubmitInboundPlan refuses it and writes FAILURE) | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json` |
| ADRC with blank name, city and region: plant name and {{defaultRegion}} (HE) are used; no house number keeps the street | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json` |
| Several schedule lines: the earliest EINDT sets the dates | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json` |
| No open items (all delivered or deleted): not qualified; the plant reads still run and do not fail | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json` |
| plan-01-create-confirmed (Build step): F01 and F02 blank, one open item; the IDoc equals the recorded one | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json`<br>`plan/submit/actual_plan-01_incoming_idoc.xml` |
| plan-03-reprocess-update-confirm (Build step): F01 = REPROCESS with the plan id in F02 qualifies; the IDoc equals the recorded one | passed | `plan/build/actual_plan-03_rfc_t001w_response.xml`<br>`plan/build/synth_plan-03_sap_tables.json`<br>`plan/submit/actual_plan-03_incoming_idoc.xml` |
| plan-04-not-qualified: after plan-02 wrote F01 = FAILURE (F02 kept), Build answers exactly the recorded response | passed | `plan/build/actual_plan-03_rfc_t001w_response.xml`<br>`plan/build/actual_plan-04_build_response.json`<br>`plan/build/synth_plan-03_sap_tables.json` |
| plan-22-testbuild (TestBuildInboundPlan, pasted run, STO 4500022898): the request goes through the test entry flow; the whole Build response equals the recorded one | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/actual_plan-22_build_request.json`<br>`plan/build/actual_plan-22_build_response.json`<br>`plan/build/synth_plan-22_sap_tables.json` |
| plan-24 (real SAP responses, STO 4500022901): Build asks for exactly the fields and keys SAP echoed back, and builds the IDoc recorded for the same data on STO 4500022898 | passed | `plan/build/actual_plan-22_build_response.json`<br>`plan/build/actual_plan-24_rfc_adrc_response.xml`<br>`plan/build/actual_plan-24_rfc_eket_response.xml`<br>`plan/build/actual_plan-24_rfc_ekko_response.xml`<br>`plan/build/actual_plan-24_rfc_ekpo_response.xml`<br>`plan/build/actual_plan-24_rfc_read_text_response.xml`<br>`plan/build/actual_plan-24_rfc_t001w_receiving_response.xml`<br>`plan/build/actual_plan-24_rfc_t001w_supplying_response.xml` |
| Open items but no supplying plant on the PO (EKKO-RESWK blank): the run fails before the T001W read (Error End) | passed | `plan/build/synth_plan-01_sap_tables.json` |
| delivery window for EINDT 20261127: 2026-11-22T00:00:00Z to 2026-11-28T00:00:00Z | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json` |
| delivery window for EINDT 20261129: 2026-11-29T00:00:00Z to 2026-12-05T00:00:00Z | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json` |
| delivery window for EINDT 20261128: 2026-11-22T00:00:00Z to 2026-11-28T00:00:00Z | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json` |
| delivery window for EINDT 20261231: 2026-12-27T00:00:00Z to 2027-01-02T00:00:00Z | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json` |
| not qualified: F01 = IN_PROGRESS, F02 =  | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json` |
| not qualified: F01 = COMPLETE, F02 = plan-id | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json` |
| not qualified: F01 = FAILURE, F02 = plan-id | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json` |
| not qualified: F01 = FAILURE, F02 =  | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json` |
| not qualified: F01 = CLOSED, F02 =  | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json` |
| not qualified: F01 = SOMETHING, F02 =  | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json` |
| not qualified: F01 = , F02 = plan-id | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json` |
| plan-23: the PO values of the recorded BAPI_PO_CREATE1 response for STO 4500022899 are the ones the Build rows for plan-23 hold | passed | `plan/build/synth_plan-23_sap_tables.json`<br>`postman/actual_create-sto-4500022899_response.xml` |
| Real RFC_READ_TEXT for a text never saved: SAP answers an item with an empty TDLINE plus an E message; F01 and F02 read as blank and the order qualifies | passed | `plan/build/actual_plan-24_rfc_adrc_response.xml`<br>`plan/build/actual_plan-24_rfc_eket_response.xml`<br>`plan/build/actual_plan-24_rfc_ekko_response.xml`<br>`plan/build/actual_plan-24_rfc_ekpo_response.xml`<br>`plan/build/actual_plan-24_rfc_read_text_response.xml`<br>`plan/build/actual_plan-24_rfc_t001w_receiving_response.xml`<br>`plan/build/actual_plan-24_rfc_t001w_supplying_response.xml` |
| STO not found (or deleted): EKKO and EKPO return nothing; not qualified | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json` |
| Open items on two receiving plants: not qualified (a plan has one destination) | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json` |
| Two open items on one plant: two item blocks, SUMME 2 and 7.0; every item gets the first item's delivery date (EKET is read for the first item) | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json` |
| Receiving plant with no customer number: WE PARTN blank (SubmitInboundPlan refuses it: no ship-to customer) | passed | `plan/build/synth_plan-01_sap_tables.json` |

### CreateInboundPlanFromSTOTest (8 of 8 passed)

| Test | Result | Fixtures read |
|---|---|---|
| plan-23 (recorded Flow 3 output): Flow 8 and Submit read it; POST for STO 4500022899 to BNA6 with the recorded token | passed | `plan/create/actual_plan-23_queue_message.xml` |
| plan-01-create-confirmed (Create step): qualifies; F01 = IN_PROGRESS lock, then the IDoc goes to the queue with a new token | passed | `plan/create/synth_plan-01_build_response.json`<br>`plan/queue/actual_plan-01_queue_message.xml` |
| plan-04-not-qualified (Create step): the recorded Build response says no; no lock, no queue message | passed | `plan/build/actual_plan-04_build_response.json` |
| plan-22 (TestInboundPlan, pasted run, STO 4500022898): the recorded Build response gives the lock and the queue message Flow 3 really sent | passed | `plan/build/actual_plan-22_build_response.json`<br>`plan/create/actual_plan-22_queue_message.xml` |
| plan-23 (TestInboundPlan, new STO 4500022899): Flow 2 then Flow 3 reproduce the recorded queue message; the lock, the token and the Monitor reference are right | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-23_sap_tables.json`<br>`plan/create/actual_plan-23_queue_message.xml` |
| plan-24 (real SAP reads and real Flow 3 output, STO 4500022901): Flow 2 then Flow 3 give the queue message the tenant sent; Flow 8 and Submit read it | passed | `plan/build/actual_plan-24_rfc_adrc_response.xml`<br>`plan/build/actual_plan-24_rfc_eket_response.xml`<br>`plan/build/actual_plan-24_rfc_ekko_response.xml`<br>`plan/build/actual_plan-24_rfc_ekpo_response.xml`<br>`plan/build/actual_plan-24_rfc_read_text_response.xml`<br>`plan/build/actual_plan-24_rfc_t001w_receiving_response.xml`<br>`plan/build/actual_plan-24_rfc_t001w_supplying_response.xml`<br>`plan/create/actual_plan-24_queue_message.xml` |
| Monitor reference: the STO number is padded to 10 digits; an unreadable body leaves it unset | passed | - |
| plan-01 Create then Queue: Flow 8 turns the Create queue message into the recorded Flow 4 input, the token aside | passed | `plan/create/synth_plan-01_build_response.json`<br>`plan/submit/actual_plan-01_incoming_idoc.xml` |

### GetAndConfirmInboundPlanTest (13 of 13 passed)

| Test | Result | Fixtures read |
|---|---|---|
| OP_FAILED before the age limit: entry kept, nothing written or sent, no confirm | passed | `plan/getandconfirm/synth_plan-op-failed_get_inbound_plan_response.json` |
| plan-02-constraint-violation: CRITICAL violations are CONSTRAINT; FAILURE writeback and functional email equal the recorded ones | passed | `plan/getandconfirm/actual_plan-02_email.txt`<br>`plan/getandconfirm/actual_plan-02_get_inbound_plan_response.json`<br>`plan/getandconfirm/actual_plan-02_sap_write_failure.xml` |
| plan-03-reprocess-update-confirm: NOT_READY, then NEEDS_CONFIRM sends the confirm, then SUCCESS with the recorded writeback | passed | `plan/getandconfirm/actual_plan-03_confirm_plan_response.json`<br>`plan/getandconfirm/actual_plan-03_get_inbound_plan_response_1.json`<br>`plan/getandconfirm/actual_plan-03_get_inbound_plan_response_2.json`<br>`plan/getandconfirm/actual_plan-03_get_inbound_plan_response_3.json`<br>`plan/getandconfirm/actual_plan-03_sap_write_complete.xml` |
| plan-09-poll-read-error: getInboundPlan fails; F/T notify once, R is silent until the age limit; the entry always stays | passed | `common/synth_error_503_service_unavailable.json` |
| plan-10-poll-timeout: still IN_PROGRESS after maxPlanAgeHours is TIMEOUT; FAILURE writeback, technical email, entry deleted | passed | `plan/getandconfirm/actual_plan-01_get_inbound_plan_response_1.json` |
| plan-11-plan-closed: plan status CLOSED; F01 = CLOSED, F02 cleared, functional email, entry deleted | passed | `plan/getandconfirm/synth_plan-11_get_inbound_plan_response_closed.json` |
| plan-19-success-with-warnings: SUCCESS writeback; information email only when alertInfoEnabled is true | passed | `plan/getandconfirm/synth_plan-19_get_inbound_plan_response_warnings.json` |
| plan-25 (real entry, CONFIRMED plan): the per-entry flow reads the real entry, GETs the plan and ends in SUCCESS with the COMPLETE write; the GET response is the recorded plan-01 one with the plan id and STO swapped in | passed | `plan/getandconfirm/actual_plan-01_get_inbound_plan_response_2.json`<br>`plan/poll/actual_plan-25_select_response.xml` |
| plan-25: the entry Submit writes to the Data Store has the same elements, in the same order, as the real Select response (the timestamp aside) | passed | `plan/poll/actual_plan-25_select_response.xml`<br>`plan/submit/actual_plan-01_incoming_idoc.xml` |
| plan-25 (real Data Store Select response, STO 4500022903): Parse Entry reads the entry, whether it gets the split part or the whole <messages> wrapper | passed | `plan/poll/actual_plan-25_select_response.xml` |
| plan-26 (real Get flow input and real BAPI_PO_CHANGE response, STO 4500022904): the flow, given the Trace payload, writes what SAP holds afterwards: F01, F02, F16, the line item text and REF_1 | passed | `plan/getandconfirm/actual_plan-26_bapi_po_change_response_complete.xml`<br>`plan/getandconfirm/actual_plan-26_getandconfirm_payload_1.xml`<br>`plan/getandconfirm/actual_plan-26_getandconfirm_payload_2.xml`<br>`plan/getandconfirm/actual_plan-26_getandconfirm_payload_3.xml`<br>`plan/getandconfirm/actual_plan-26_getandconfirm_payload_4.xml`<br>`plan/getandconfirm/synth_plan-26_get_inbound_plan_response_2.json`<br>`plan/poll/actual_plan-26_poller_end_payload.xml`<br>`plan/poll/actual_plan-26_select_response.xml` |
| plan-01 / plan-18-poll-not-ready: operation IN_PROGRESS is NOT_READY; entry kept, nothing written | passed | `plan/getandconfirm/actual_plan-01_get_inbound_plan_response_1.json` |
| plan-01-create-confirmed: CONFIRMED is SUCCESS; the COMPLETE writeback equals the recorded one; no email; entry deleted | passed | `plan/getandconfirm/actual_plan-01_get_inbound_plan_response_2.json`<br>`plan/getandconfirm/actual_plan-01_sap_write_complete.xml` |

### InboundPlanSchedulerTest (5 of 5 passed)

| Test | Result | Fixtures read |
|---|---|---|
| Three candidates: three calls to CreateInboundPlanFromSTO, in EKKO order, body {ebeln, source: SCHEDULER} | passed | - |
| Scan request: UB orders not deleted, changed since yesterday (aedatFrom = now - 1 day) | passed | - |
| No candidates: the loop does not run | passed | - |
| More candidates than loopMaximum (500): the harness stops at 500 (what CPI does at the cap is on the tenant checklist) | passed | - |
| A different document type parameter goes into the scan (amazonDocType = ZUB) | passed | - |

### PlanJourneyTest (4 of 4 passed)

| Test | Result | Fixtures read |
|---|---|---|
| plan-01-create-confirmed: Scheduler to COMPLETE; payload and both SAP writes equal the recorded ones; a later scan does not resubmit | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json`<br>`plan/getandconfirm/actual_plan-01_get_inbound_plan_response_1.json`<br>`plan/getandconfirm/actual_plan-01_get_inbound_plan_response_2.json`<br>`plan/getandconfirm/actual_plan-01_sap_write_complete.xml`<br>`plan/submit/actual_plan-01_create_plan_payload.json`<br>`plan/submit/actual_plan-01_create_plan_response.json`<br>`plan/submit/actual_plan-01_sap_write_plan_id.xml` |
| plan-05-submit-resource-exists: Read From Queue then Submit; 409 ResourceExists writes FAILURE, emails and parks in the DLQ; nothing reaches the Data Store | passed | `plan/build/actual_plan-01_rfc_t001w_response.xml`<br>`plan/build/synth_plan-01_sap_tables.json`<br>`plan/submit/actual_plan-05_error_response_body.json`<br>`plan/submit/actual_plan-05_exception_message.txt`<br>`plan/submit/actual_plan-05_incoming_idoc.xml` |
| plan-23 (new STO 4500022899): the recorded Flow 3 queue message to COMPLETE, with the recorded plan-01 Amazon responses carrying the new ids (synth); the F02 written is the plan id of the recorded shipment-03 IDoc | passed | `plan/create/actual_plan-23_queue_message.xml`<br>`plan/getandconfirm/actual_plan-01_sap_write_complete.xml`<br>`plan/getandconfirm/synth_plan-23_get_inbound_plan_response_1.json`<br>`plan/getandconfirm/synth_plan-23_get_inbound_plan_response_2.json`<br>`plan/submit/actual_plan-01_sap_write_plan_id.xml`<br>`plan/submit/synth_plan-23_create_plan_response.json`<br>`shipment/build/actual_shipment-03_build_response.json` |
| plan-02 -> plan-04 -> plan-03: CONSTRAINT writes FAILURE; Build then refuses (recorded response); after F01 = REPROCESS the PUT and confirm reach COMPLETE | passed | `plan/build/actual_plan-03_rfc_t001w_response.xml`<br>`plan/build/actual_plan-04_build_response.json`<br>`plan/build/synth_plan-03_sap_tables.json`<br>`plan/getandconfirm/actual_plan-02_get_inbound_plan_response.json`<br>`plan/getandconfirm/actual_plan-03_confirm_plan_response.json`<br>`plan/getandconfirm/actual_plan-03_get_inbound_plan_response_1.json`<br>`plan/getandconfirm/actual_plan-03_get_inbound_plan_response_2.json`<br>`plan/getandconfirm/actual_plan-03_get_inbound_plan_response_3.json`<br>`plan/getandconfirm/actual_plan-03_sap_write_complete.xml`<br>`plan/submit/actual_plan-02_create_plan_response.json`<br>`plan/submit/actual_plan-02_incoming_idoc.xml`<br>`plan/submit/actual_plan-03_incoming_idoc.xml`<br>`plan/submit/actual_plan-03_update_plan_payload.json`<br>`plan/submit/actual_plan-03_update_plan_response.json`<br>`postman/actual_reset-sto-f01-reprocess.xml` |

### ReadInboundPlansFromQueueTest (8 of 8 passed)

| Test | Result | Fixtures read |
|---|---|---|
| Final failure with alertsEnabled = false: no email | passed | `plan/queue/actual_plan-01_queue_message.xml` |
| plan-22 (recorded Flow 3 output): Flow 8 keeps the token, adds finalAttempt and retries, and Submit reads it as a POST for STO 4500022898 | passed | `plan/create/actual_plan-22_queue_message.xml` |
| plan-01: Flow 8 output equals the recorded Flow 4 input | passed | `plan/queue/actual_plan-01_queue_message.xml`<br>`plan/submit/actual_plan-01_incoming_idoc.xml` |
| plan-02: Flow 8 output equals the recorded Flow 4 input | passed | `plan/queue/actual_plan-02_queue_message.xml`<br>`plan/submit/actual_plan-02_incoming_idoc.xml` |
| plan-03: Flow 8 output equals the recorded Flow 4 input | passed | `plan/queue/actual_plan-03_queue_message.xml`<br>`plan/submit/actual_plan-03_incoming_idoc.xml` |
| plan-21-submit-unfinished (synth): SubmitInboundPlan raised (its FAILURE write failed); retry before the last attempt, technical email on it; no SAP write, no DLQ | passed | `plan/queue/actual_plan-01_queue_message.xml` |
| plan-08-submit-last-attempt (Queue step): SAPJMSRetries = planJmsRetryCount (3) sets finalAttempt = true; the token is kept | passed | `plan/queue/actual_plan-01_queue_message.xml` |
| A queue message without the comment: a new token, no STO number, no Monitor reference; the IDoc is unchanged | passed | `plan/queue/actual_plan-02_queue_message.xml` |

### ReceiveInboundPlanIDocTest (4 of 4 passed)

| Test | Result | Fixtures read |
|---|---|---|
| plan-06-sap-push (bare ORDERS05, as the IDoc SOAP adapter delivers it): queued with PLANMETA ebeln 4500022895; Submit reads it | passed | `plan/receive/synth_plan-06_bare_orders05.xml` |
| plan-06-sap-push: the IDoc SOAP sender adapter removes the envelope; the synth bare ORDERS05 is the recorded Postman push without it | passed | `plan/receive/synth_plan-06_bare_orders05.xml`<br>`postman/actual_push-plan-idoc_request.xml` |
| Envelope left on (not what the adapter delivers): Flow 6 still finds the STO number; Flow 4 would refuse the body | passed | `postman/actual_push-plan-idoc_request.xml` |
| A body without an IDoc: Error End, nothing queued | passed | - |

### SubmitInboundPlanTest (10 of 10 passed)

| Test | Result | Fixtures read |
|---|---|---|
| plan-01-create-confirmed: POST payload and F02 plan id write equal the recorded ones; Data Store entry written | passed | `plan/submit/actual_plan-01_create_plan_payload.json`<br>`plan/submit/actual_plan-01_create_plan_response.json`<br>`plan/submit/actual_plan-01_incoming_idoc.xml`<br>`plan/submit/actual_plan-01_sap_write_plan_id.xml` |
| plan-02-constraint-violation (submit part): POST payload and F02 plan id write equal the recorded ones | passed | `plan/submit/actual_plan-02_create_plan_payload.json`<br>`plan/submit/actual_plan-02_create_plan_response.json`<br>`plan/submit/actual_plan-02_incoming_idoc.xml`<br>`plan/submit/actual_plan-02_sap_write_plan_id.xml` |
| plan-03-reprocess-update-confirm (submit part): REPROCESS sends a PUT with the recorded payload; no F02 write | passed | `plan/submit/actual_plan-03_incoming_idoc.xml`<br>`plan/submit/actual_plan-03_update_plan_payload.json`<br>`plan/submit/actual_plan-03_update_plan_response.json` |
| plan-05-submit-resource-exists: 409 ResourceExists is class F; FAILURE write, email and DLQ message equal the recorded ones | passed | `plan/submit/actual_plan-05_create_plan_payload.json`<br>`plan/submit/actual_plan-05_dlq_facts.txt`<br>`plan/submit/actual_plan-05_email.txt`<br>`plan/submit/actual_plan-05_error_response_body.json`<br>`plan/submit/actual_plan-05_exception_message.txt`<br>`plan/submit/actual_plan-05_incoming_idoc.xml`<br>`plan/submit/actual_plan-05_sap_write_failure.xml` |
| plan-07-submit-retry-throttled: 429 (and 503) before the last attempt end with Error End; nothing written, sent or parked | passed | `common/synth_error_429_request_rate_limited.json`<br>`common/synth_error_503_service_unavailable.json`<br>`plan/submit/actual_plan-01_incoming_idoc.xml` |
| plan-08-submit-retry-exhausted: 429 on the last attempt is reported as T; FAILURE write, technical email, DLQ | passed | `common/synth_error_429_request_rate_limited.json`<br>`plan/submit/synth_plan-08_incoming_idoc_last_attempt.xml` |
| plan-12-reprocess-without-id: REPROCESS with F02 blank is refused before Amazon (class F); FAILURE write, functional email, DLQ | passed | `plan/submit/synth_plan-12_incoming_idoc_reprocess_without_id.xml` |
| plan-15-submit-unmapped-ship-to: a ship-to not in facilityMap is refused before Amazon (class F); FAILURE write, functional email, DLQ | passed | `plan/submit/synth_plan-15_incoming_idoc_unmapped_ship_to.xml` |
| plan-16-submit-auth-error: 403 AccessDenied is class T at once (no retry); FAILURE write, technical email, DLQ | passed | `common/synth_error_403_access_denied.json`<br>`plan/submit/actual_plan-01_incoming_idoc.xml` |
| plan-17-submit-resource-locked: 409 ResourceLocked before the last attempt is class R (the code decides, not the 409); retried | passed | `common/synth_error_409_resource_locked.json`<br>`plan/submit/actual_plan-01_incoming_idoc.xml` |

## Inbound Shipment

### BuildInboundShipmentIDocTest (23 of 23 passed)

| Test | Result | Fixtures read |
|---|---|---|
| shipment-01b (TestBuildInboundShipment, pasted run): the whole Build response equals the recorded one | passed | `shipment/build/actual_shipment-01b_build_response.json`<br>`shipment/build/synth_shipment-01b_sap_tables.json` |
| Carrier without SCAC in LFA1: scacMap by carrier name (UPS -> UPSN) | passed | `shipment/build/synth_shipment-01_sap_tables.json` |
| VSBED with no entry in shipModeMap: the run fails (Error End) | passed | `shipment/build/synth_shipment-01_sap_tables.json` |
| not qualified: SHIPMENT_EXISTS | passed | `shipment/build/synth_shipment-01_sap_tables.json` |
| not qualified: ALREADY_IN_PROGRESS | passed | `shipment/build/synth_shipment-01_sap_tables.json` |
| not qualified: ALREADY_COMPLETE | passed | `shipment/build/synth_shipment-01_sap_tables.json` |
| not qualified: ALREADY_FAILURE | passed | `shipment/build/synth_shipment-01_sap_tables.json` |
| not qualified: DELIVERY_NOT_FOUND | passed | `shipment/build/synth_shipment-01_sap_tables.json` |
| not qualified: PLANT_NOT_IN_SCOPE | passed | `shipment/build/synth_shipment-01_sap_tables.json` |
| not qualified: NO_CONFIRMED_PLAN | passed | `shipment/build/synth_shipment-01_sap_tables.json` |
| not qualified: NO_CONFIRMED_PLAN | passed | `shipment/build/synth_shipment-01_sap_tables.json` |
| not qualified: NO_HANDLING_UNITS | passed | `shipment/build/synth_shipment-01_sap_tables.json` |
| not qualified: HUS_NOT_PACKED | passed | `shipment/build/synth_shipment-01_sap_tables.json` |
| One carton and no VEPO rows: the delivery items are put in that carton (huposSource DELIVERY_ITEMS) | passed | `shipment/build/synth_shipment-01_sap_tables.json` |
| HU without a dimension unit (MEABM blank): {{defaultDimUnit}} (CM) is used | passed | `shipment/build/synth_shipment-01_sap_tables.json` |
| shipment-reprocess at Build: 0001 = REPROCESS with 0003 qualifies; ACT and SID go into E1EDL44 | passed | `shipment/build/synth_shipment-01_sap_tables.json` |
| Small parcel with nested HUs: UEVEL is not passed on and nothing is a PALLET | passed | `shipment/build/synth_shipment-01_sap_tables.json` |
| Packing items (PSTYV HUPM) are not delivery lines | passed | `shipment/build/synth_shipment-01_sap_tables.json` |
| shipment-ltl-pallet: VSBED 03 (LESS_THAN_TRUCK_LOAD) with a carton on a pallet; the parent is a PALLET, the carton keeps UEVEL | passed | `shipment/build/synth_shipment-01_sap_tables.json` |
| No shipment document (no doc flow row): no TKNUM, no E1EDL41 15, VTTK and LFA1 return nothing; the IDoc still builds | passed | `shipment/build/synth_shipment-01_sap_tables.json` |
| shipment-01-create (Build step): qualifies; the IDoc equals the recorded one; each read asks for the right keys | passed | `shipment/build/actual_shipment-01_delivery_idoc.xml`<br>`shipment/build/synth_shipment-01_sap_tables.json` |
| shipment-03 (TestBuildInboundShipment, new delivery 0080018974 on STO 4500022899): the request goes through the test entry flow; the whole Build response equals the recorded one | passed | `shipment/build/actual_shipment-03_build_response.json`<br>`shipment/build/synth_shipment-03_sap_tables.json` |
| shipment-04 (real SAP responses, delivery 0080018975 on STO 4500022901): Build asks for the fields and keys SAP echoed, and builds the IDoc recorded for the same data on delivery 0080018974 | passed | `shipment/build/actual_shipment-03_build_response.json`<br>`shipment/build/actual_shipment-04_rfc_adrc_response.xml`<br>`shipment/build/actual_shipment-04_rfc_ekpo_response.xml`<br>`shipment/build/actual_shipment-04_rfc_getlist_response.xml`<br>`shipment/build/actual_shipment-04_rfc_lfa1_response.xml`<br>`shipment/build/actual_shipment-04_rfc_read_text_delivery_response.xml`<br>`shipment/build/actual_shipment-04_rfc_read_text_plan_response.xml`<br>`shipment/build/actual_shipment-04_rfc_t001w_response.xml`<br>`shipment/build/actual_shipment-04_rfc_vekp_response.xml`<br>`shipment/build/actual_shipment-04_rfc_vepo_response.xml`<br>`shipment/build/actual_shipment-04_rfc_vttk_response.xml` |

### GetInboundShipmentTest (7 of 7 passed)

| Test | Result | Fixtures read |
|---|---|---|
| shipment-op-failed: operation FAILED; 0001 FAILURE, technical email, entry deleted | passed | `shipment/get/synth_shipment-op-failed_get_inbound_shipment_response.json` |
| shipment-timeout: still IN_PROGRESS after 6 hours; 0001 FAILURE, technical email, entry deleted | passed | `shipment/get/synth_shipment-in-progress_get_inbound_shipment_response.json` |
| shipment-poll-read-error: 404 is F, notified once; 503 is silent before 6 hours and T after; the entry always stays, nothing written | passed | `common/synth_error_503_service_unavailable.json` |
| shipment-constraint: a CRITICAL violation; 0001 FAILURE, 0011 names it, functional email, entry deleted | passed | `shipment/get/synth_shipment-constraint_get_inbound_shipment_response.json` |
| shipment-warnings: COMPLETE with a WARNING; 0001 COMPLETE; information email only when alertInfoEnabled is true | passed | `shipment/get/synth_shipment-warnings_get_inbound_shipment_response.json` |
| shipment-not-ready: operation IN_PROGRESS before maxShipmentAgeHours (6); entry kept, nothing written or sent | passed | `shipment/get/synth_shipment-in-progress_get_inbound_shipment_response.json` |
| shipment-01-create (poll): COMPLETE; the 0011 and 0001 writes equal the recorded ones; no email; entry deleted | passed | `shipment/get/actual_shipment-01_get_inbound_shipment_response.json`<br>`shipment/get/actual_shipment-01_sap_write_action.xml`<br>`shipment/get/actual_shipment-01_sap_write_status.xml` |

### InboundShipmentSchedulerTest (4 of 4 passed)

| Test | Result | Fixtures read |
|---|---|---|
| Two deliveries, one listed twice: two calls, in LIKP order, body {vbeln, source: SCHEDULER} | passed | - |
| Scan request: deliveries of type NL changed in the last 7 days (deliveryLookbackDays); shippingPoint * adds no filter | passed | - |
| No deliveries: Has Deliveries? ends the run; no call | passed | - |
| A shipping point and a shorter lookback go into the scan | passed | - |

### ShipmentHandoffTest (11 of 11 passed)

| Test | Result | Fixtures read |
|---|---|---|
| shipment-01: Flow 8 output equals the recorded Flow 4 input | passed | `shipment/queue/actual_shipment-01_queue_message.xml`<br>`shipment/submit/actual_shipment-01_incoming_idoc.xml` |
| shipment-02: Flow 8 output equals the recorded Flow 4 input | passed | `shipment/queue/actual_shipment-02_queue_message.xml`<br>`shipment/submit/actual_shipment-02_incoming_idoc.xml` |
| shipment-submit-unfinished (synth): Submit raised; retry before the last attempt, technical email on it; no SAP write, no DLQ | passed | `shipment/queue/actual_shipment-01_queue_message.xml` |
| shipment-01b (Create step): the recorded Build response qualifies; 0001 = IN_PROGRESS lock, then the IDoc goes to the queue with a new token | passed | `shipment/build/actual_shipment-01b_build_response.json` |
| shipment-03 (recorded Flow 3 output): Flow 8 keeps the token and adds finalAttempt and retries; Submit reads a POST to BNA6 with the recorded token | passed | `shipment/create/actual_shipment-03_queue_message.xml` |
| A body without a Delivery IDoc: Error End, nothing queued | passed | `plan/receive/synth_plan-06_bare_orders05.xml` |
| Create, not qualified (synth Build response with a reason): no lock, nothing queued | passed | - |
| shipment-06-sap-push (bare DELVRY07, as the IDoc SOAP adapter delivers it): queued with vbeln 0080018973; Submit reads it | passed | `shipment/receive/synth_shipment-06_bare_delvry07.xml` |
| shipment-03 (TestInboundShipment, delivery 0080018974): the recorded Build response gives the lock and the queue message Flow 3 really sent | passed | `shipment/build/actual_shipment-03_build_response.json`<br>`shipment/create/actual_shipment-03_queue_message.xml` |
| shipment-04 (real SAP reads and real Flow 3 output, delivery 0080018975): Flow 2 then Flow 3 give the queue message the tenant sent; Flow 8 and Submit read it | passed | `shipment/build/actual_shipment-04_rfc_adrc_response.xml`<br>`shipment/build/actual_shipment-04_rfc_ekpo_response.xml`<br>`shipment/build/actual_shipment-04_rfc_getlist_response.xml`<br>`shipment/build/actual_shipment-04_rfc_lfa1_response.xml`<br>`shipment/build/actual_shipment-04_rfc_read_text_delivery_response.xml`<br>`shipment/build/actual_shipment-04_rfc_read_text_plan_response.xml`<br>`shipment/build/actual_shipment-04_rfc_t001w_response.xml`<br>`shipment/build/actual_shipment-04_rfc_vekp_response.xml`<br>`shipment/build/actual_shipment-04_rfc_vepo_response.xml`<br>`shipment/build/actual_shipment-04_rfc_vttk_response.xml`<br>`shipment/create/actual_shipment-04_queue_message.xml` |
| Last delivery: SAPJMSRetries 3 sets finalAttempt = true; the token is kept | passed | `shipment/queue/actual_shipment-01_queue_message.xml` |

### ShipmentJourneyTest (6 of 6 passed)

| Test | Result | Fixtures read |
|---|---|---|
| shipment-reprocess: after COMPLETE, 0001 = REPROCESS sends a PUT with the 0003 id; no new 0003 write | passed | `shipment/build/synth_shipment-01_sap_tables.json`<br>`shipment/submit/actual_shipment-01_create_shipment_response.json` |
| shipment-03 (new delivery 0080018974): the recorded Flow 3 queue message to COMPLETE, with the recorded shipment-01 Amazon responses carrying the new ids (synth); the writes equal shipment-01 with the new ids | passed | `shipment/create/actual_shipment-03_queue_message.xml`<br>`shipment/get/actual_shipment-01_sap_write_action.xml`<br>`shipment/get/actual_shipment-01_sap_write_status.xml`<br>`shipment/get/synth_shipment-03_get_inbound_shipment_response.json`<br>`shipment/submit/actual_shipment-01_sap_write_shipment_id.xml`<br>`shipment/submit/synth_shipment-03_create_shipment_response.json` |
| shipment-02 then REPROCESS: 400 writes FAILURE (0003 blank); Build refuses until 0001 is cleared; then a new POST | passed | `shipment/build/synth_shipment-01_sap_tables.json`<br>`shipment/submit/actual_shipment-01_create_shipment_response.json`<br>`shipment/submit/actual_shipment-02_error_response_body.json`<br>`shipment/submit/actual_shipment-02_exception_message.txt`<br>`shipment/submit/actual_shipment-02_incoming_idoc.xml` |
| shipment-01-create: Scheduler to COMPLETE; the payload, 0003, 0011 and 0001 writes equal the recorded ones; a later scan does not resubmit | passed | `shipment/build/actual_shipment-01_delivery_idoc.xml`<br>`shipment/build/synth_shipment-01_sap_tables.json`<br>`shipment/get/actual_shipment-01_get_inbound_shipment_response.json`<br>`shipment/get/actual_shipment-01_sap_write_action.xml`<br>`shipment/get/actual_shipment-01_sap_write_status.xml`<br>`shipment/submit/actual_shipment-01_create_shipment_payload.json`<br>`shipment/submit/actual_shipment-01_create_shipment_response.json`<br>`shipment/submit/actual_shipment-01_sap_write_shipment_id.xml` |
| shipment-03 journey: Build, Create, Queue and Submit for the new delivery; the POST payload carries the recorded IDoc values, tracking and the plan id | passed | `shipment/build/synth_shipment-03_sap_tables.json` |
| shipment-ltl-pallet: Build to Submit for an LTL delivery; one pallet, the carton names it as parent, freight has SCAC and PRO, no carton tracking | passed | `shipment/build/synth_shipment-01_sap_tables.json`<br>`shipment/submit/actual_shipment-01_create_shipment_response.json` |

### SubmitInboundShipmentTest (16 of 16 passed)

| Test | Result | Fixtures read |
|---|---|---|
| shipment-retry-exhausted: 429 on the last attempt is reported as T; 0011 + 0001 FAILURE, technical email, DLQ | passed | `common/synth_error_429_request_rate_limited.json`<br>`shipment/submit/synth_shipment-last-attempt_incoming_idoc.xml` |
| shipment-02 with the shipped dimUnitMap (M=CENTIMETER:100): the same HU (50 M) goes out as 5000 CENTIMETER; only the unit differs from the recorded payload | passed | `shipment/submit/actual_shipment-01_create_shipment_response.json`<br>`shipment/submit/actual_shipment-02_create_shipment_payload.json`<br>`shipment/submit/actual_shipment-02_incoming_idoc.xml` |
| A create response without a shipment id: class R (unclassified); on the last attempt FAILURE, technical email, DLQ | passed | `shipment/submit/actual_shipment-01_incoming_idoc.xml`<br>`shipment/submit/synth_shipment-last-attempt_incoming_idoc.xml` |
| shipment-reprocess: 0001 = REPROCESS with 0003 sends a PUT; no 0003 write; the entry keeps the shipment id | passed | `shipment/submit/actual_shipment-01_create_shipment_response.json`<br>`shipment/submit/synth_shipment-reprocess_incoming_idoc.xml` |
| shipment-resource-locked: 409 ResourceLocked before the last attempt is class R by its code (classByErrorCode); retried | passed | `common/synth_error_409_resource_locked.json`<br>`shipment/submit/actual_shipment-01_incoming_idoc.xml` |
| shipment-05 (real RFC_SAVE_TEXT, delivery 0080018976): the 0003 write Flow 4 builds equals the recorded request; the stand-in answers as SAP did | passed | `shipment/submit/actual_shipment-05_rfc_save_text_response.xml`<br>`shipment/submit/actual_shipment-05_sap_write_shipment_id.xml` |
| shipment-retry: 429 and 503 before the last attempt end with Error End; nothing written, sent or parked | passed | `common/synth_error_429_request_rate_limited.json`<br>`common/synth_error_503_service_unavailable.json`<br>`shipment/submit/actual_shipment-01_incoming_idoc.xml` |
| synth_shipment-reprocess-without-id_incoming_idoc.xml: refused before Amazon (class F); 0011 + 0001 FAILURE, functional email, DLQ | passed | `shipment/submit/synth_shipment-reprocess-without-id_incoming_idoc.xml` |
| synth_shipment-blank-action-with-id_incoming_idoc.xml: refused before Amazon (class F); 0011 + 0001 FAILURE, functional email, DLQ | passed | `shipment/submit/synth_shipment-blank-action-with-id_incoming_idoc.xml` |
| synth_shipment-no-plan-id_incoming_idoc.xml: refused before Amazon (class F); 0011 + 0001 FAILURE, functional email, DLQ | passed | `shipment/submit/synth_shipment-no-plan-id_incoming_idoc.xml` |
| synth_shipment-bad-ship-mode_incoming_idoc.xml: refused before Amazon (class F); 0011 + 0001 FAILURE, functional email, DLQ | passed | `shipment/submit/synth_shipment-bad-ship-mode_incoming_idoc.xml` |
| synth_shipment-unmapped-ship-to_incoming_idoc.xml: refused before Amazon (class F); 0011 + 0001 FAILURE, functional email, DLQ | passed | `shipment/submit/synth_shipment-unmapped-ship-to_incoming_idoc.xml` |
| synth_shipment-unmapped-unit_incoming_idoc.xml: refused before Amazon (class F); 0011 + 0001 FAILURE, functional email, DLQ | passed | `shipment/submit/synth_shipment-unmapped-unit_incoming_idoc.xml` |
| shipment-auth-error: 403 is class T at once (no retry); technical email, DLQ | passed | `common/synth_error_403_access_denied.json`<br>`shipment/submit/actual_shipment-01_incoming_idoc.xml` |
| shipment-01-create: POST payload and the 0003 shipment id write equal the recorded ones; Data Store entry written | passed | `shipment/submit/actual_shipment-01_create_shipment_payload.json`<br>`shipment/submit/actual_shipment-01_create_shipment_response.json`<br>`shipment/submit/actual_shipment-01_incoming_idoc.xml`<br>`shipment/submit/actual_shipment-01_sap_write_shipment_id.xml` |
| shipment-02-bad-unit (dimUnitMap M=METER:100, the temporary tenant value): 400 is class F; 0011 and 0001 writes, email and DLQ equal the recorded ones | passed | `shipment/submit/actual_shipment-02_create_shipment_payload.json`<br>`shipment/submit/actual_shipment-02_dlq_facts.txt`<br>`shipment/submit/actual_shipment-02_email.txt`<br>`shipment/submit/actual_shipment-02_error_response_body.json`<br>`shipment/submit/actual_shipment-02_exception_message.txt`<br>`shipment/submit/actual_shipment-02_incoming_idoc.xml`<br>`shipment/submit/actual_shipment-02_sap_write_action.xml`<br>`shipment/submit/actual_shipment-02_sap_write_status.xml` |

## Inbound Shipment Notification (ISN)

### ReadIsnFromQueueTest (18 of 18 passed)

| Test | Result | Fixtures read |
|---|---|---|
| SAPJMSRetries 4 (above the retry count 3): status "Max Retries Exceeded", the notification goes to the DLQ ISN_JMS_DLQ | passed | `isn/receive/actual_isn-01_incoming_notification.json` |
| R4 relays directly to R3: a duplicate comes back to the caller as an error naming the key and the material document (no retry, no DLQ) | passed | `isn/process/actual_isn-03_dedup_entry.json`<br>`isn/receive/actual_isn-03_incoming_notification_duplicate.json` |
| R1: the SQS sender reads queue Test-Merchant0-ISN of AWS account 123456789012 (region us-east-2) with the aliases sqsalias_isenguard and sqssecret_isenguard, and sends to the JMS queue R2 reads; queue and account are parameters | passed | - |
| Classify Error (classifyError.groovy) sets ISN_Duplicate true for the duplicate rejection, also when it is wrapped as the cause of another exception, and false for any other error or none | passed | `isn/process/actual_isn-03_r2_exception_message.txt` |
| with retry count 3, a message that keeps failing is delivered 5 times (SAPJMSRetries 0 to 4) before it reaches the DLQ; assumes the adapter starts SAPJMSRetries at 0 | passed | `isn/receive/actual_isn-01_incoming_notification.json` |
| the Set Monitor Reference step sits right after Set Initial Parameters and before the Log step in R1 and R2; the script is the same file in both | passed | - |
| R3's rejection of a duplicate is neither retried nor parked by R2, at any SAPJMSRetries: first route "Duplicate", status "Duplicate Rejected", the message is consumed | passed | `isn/process/actual_isn-03_dedup_entry.json`<br>`isn/receive/actual_isn-03_incoming_notification_duplicate.json` |
| a rejection R3 parks itself (recorded E M7/022) is not an error to R2: delivered, no R2 retry, nothing in the R2 DLQ call; R3 holds the DLQ message | passed | `isn/process/actual_isn-02_delivery_response.xml`<br>`isn/process/actual_isn-02_goods_receipt_response_rejected.xml`<br>`isn/receive/actual_isn-02_incoming_notification_rejected.json` |
| R4: the HTTPS sender at /isn-test (role ESBMessaging.send, no XSRF check) relays the body to the ProcessDirect address of R3 with no step in between | passed | - |
| R4 relays directly to R3: a technical error comes back to the caller (no retry and no R2 DLQ), a rejection is parked in the R3 DLQ | passed | `isn/process/actual_isn-02_delivery_response.xml`<br>`isn/process/actual_isn-02_goods_receipt_response_rejected.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json`<br>`isn/receive/actual_isn-02_incoming_notification_rejected.json` |
| R2 sets the log title ISNIncoming and enableLogging true, then calls R3: the recorded notification is posted and the message is consumed | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| R1 and R2 set SAP_ApplicationID to the delivery number (0080018967) from externalReferenceId and leave the body unchanged; R1 passes the notification on to the JMS queue as received | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| setMonitorReference: padded to 10 digits, trimmed, a non-numeric reference kept; no header and no error for a blank reference, a body that is not JSON, an empty body or a JSON array | passed | - |
| R2 runs that end in a retry, the DLQ or a rejected duplicate carry SAP_ApplicationID too (the step runs before anything that can fail) | passed | `isn/process/actual_isn-03_dedup_entry.json`<br>`isn/receive/actual_isn-01_incoming_notification.json`<br>`isn/receive/actual_isn-03_incoming_notification_duplicate.json` |
| the Duplicate route is the first outgoing flow of the router and comes first in the file; its condition is ${property.ISN_Duplicate} = 'true' (the form the designer accepts), the other condition is as before | passed | - |
| R2 parameters of parameters.prop reach the adapters: main queue ISN_JMS01, DLQ ISN_JMS_DLQ, retry interval 2, exponential backoff, max interval 60, sender DLQ on, one process, ProcessDirect address of R3 | passed | - |
| the retry count parameter drives the router: with ISN JMS Retry Count 1, SAPJMSRetries 2 goes to the DLQ and 1 is retried | passed | `isn/receive/actual_isn-01_incoming_notification.json` |
| a technical error in R3 (SAP not reachable) on deliveries 0 to 3 (SAPJMSRetries <= 3): status "Automatic Retry", Error End, nothing sent to the DLQ | passed | `isn/receive/actual_isn-01_incoming_notification.json` |

### ReceiveIsnNotificationTest (59 of 59 passed)

| Test | Result | Fixtures read |
|---|---|---|
| another NotificationType is ignored at "Relevant?"; no SAP call | passed | `isn/receive/actual_isn-01_incoming_notification.json` |
| the header is set again before checkDuplicate can reject a duplicate, so it survives a Data Store step that drops it (the tenant keeps it, see entryFoundIsOnBoth) | passed | `isn/process/actual_isn-03_dedup_entry.json`<br>`isn/receive/actual_isn-03_incoming_notification_duplicate.json` |
| isn-01: the dedup key of the notification is T32H6Z4SJTTGIARNNEBK (SHA-256 of NotificationId/updatedTime, base32, 20 characters, confirmed by an independent calculation) and is the key of the recorded ISNDuplicateCheck attachment | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_duplicate_check_attachment.txt`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| the tenant keeps SAP_ApplicationID through the Data Store Get, on a hit and on a miss (all three recorded ISNDuplicateCheck attachments list it); SAP_DataStoreEntryFound is on both, SAP_DataStoreCreatedAt and SAP_DataStoreExpiresAt on a hit only | passed | `isn/process/actual_isn-01_duplicate_check_attachment.txt`<br>`isn/process/actual_isn-02_duplicate_check_attachment.txt`<br>`isn/process/actual_isn-03_duplicate_check_attachment.txt` |
| ISN Alerts Enabled = false, or a blank ISN Alert Mail To, sends no email; the message is still parked | passed | `isn/process/actual_isn-02_delivery_response.xml`<br>`isn/process/actual_isn-02_goods_receipt_response_rejected.xml`<br>`isn/receive/actual_isn-02_incoming_notification_rejected.json` |
| a reason with several SAP rows is shown one row per line in the email | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| the duplicate check writes an ISNDuplicateCheck attachment to the run: key, result, which signal matched, the headers seen | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/process/actual_isn-03_dedup_entry.json`<br>`isn/receive/actual_isn-01_incoming_notification.json`<br>`isn/receive/actual_isn-03_incoming_notification_duplicate.json` |
| Set ISN Config gives the posting parameters of parameters.prop: GM code 01, movement 101 and 102, indicator B, storage location 0002, mode today | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| the alert parameters have the values the UIB Plan and Shipment flows have today: sender, recipient, SMTP address, credential alias | passed | - |
| isn-01: the dedup entry R3 writes after the post holds the notification id, updatedTime, shipment id, delivery 0080018967 and the material document 5000001841/2026 of the recorded response (the entry itself was not pasted) | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| isn-02: the recorded payloads agree with each other (notification, GETLIST, goods receipt request and response: delivery 0080018971, STO 4500022890) | passed | `isn/process/actual_isn-02_delivery_request.xml`<br>`isn/process/actual_isn-02_delivery_response.xml`<br>`isn/process/actual_isn-02_goods_receipt_request_rejected.xml`<br>`isn/process/actual_isn-02_goods_receipt_response_rejected.xml`<br>`isn/receive/actual_isn-02_incoming_notification_rejected.json` |
| a Get result that is not JSON, with no header, is not a duplicate | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| quantity: a second notification with a later updatedTime and 2 more units posts only 2.000 (the notification is a delta) | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| R3 structure: Park In DLQ sends to the DLQ, then calls Notify Alert, then ends; the Mail receiver reads the subject, sender and recipient from the headers the script sets | passed | - |
| a duplicate found only through a timestamp header (no stored entry in the body) is rejected too; the text has no material document | passed | `isn/receive/actual_isn-01_incoming_notification.json` |
| isn-02: the email R3 builds equals the email received on the tenant (subject and body), sent to and from the UIB default address | passed | `isn/process/actual_isn-02_delivery_response.xml`<br>`isn/process/actual_isn-02_goods_receipt_response_rejected.xml`<br>`isn/process/actual_isn-02_rejection_email.txt`<br>`isn/receive/actual_isn-02_incoming_notification_rejected.json` |
| a miss leaves the incoming body in place (as a Data Store Get with ignore-not-found does); the flow still treats it as new | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| isn-03: the recorded stack trace shows the path JMS listener (R2) > ProcessDirect > R3 > checkDuplicate.groovy line 63, and line 63 of the local checkDuplicate.groovy is the throw: the tenant runs this version of the script | passed | `isn/process/actual_isn-03_r3_stacktrace.txt` |
| isn-01: a new notification with the tenant's real miss headers (SAP_ApplicationID kept through the Get, SAP_DataStoreEntryFound present, no SAP_DataStoreCreatedAt or SAP_DataStoreExpiresAt): not a duplicate; the ISNDuplicateCheck lines equal the recorded ones, key included | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_duplicate_check_attachment.txt`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| a connection error on the SAP call ends the run at Error End (R2 retries, then parks); nothing is written, no dedup entry | passed | `isn/receive/actual_isn-01_incoming_notification.json` |
| isn-02 and isn-01 share NotificationId and updatedTime, so they share the dedup key; the dedup entry of the happy-path run (delivery 0080018967) makes the rejected notification (delivery 0080018971) a duplicate: the key does not include the delivery | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json`<br>`isn/receive/actual_isn-02_incoming_notification_rejected.json` |
| GETLIST RETURN with an E row: parked with the SAP message | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| when R3 ends in a technical error at the GETLIST call, its body is the GETLIST request, not the notification (the notification is in ISN_OriginalBody) | passed | `isn/receive/actual_isn-01_incoming_notification.json` |
| isn-02: the recorded rejection (E M7/022): parked with the SAP row, no dedup entry, the original notification in the DLQ; the GETLIST and goods receipt requests equal the recorded ones | passed | `isn/process/actual_isn-02_delivery_request.xml`<br>`isn/process/actual_isn-02_delivery_response.xml`<br>`isn/process/actual_isn-02_goods_receipt_request_rejected.xml`<br>`isn/process/actual_isn-02_goods_receipt_response_rejected.xml`<br>`isn/receive/actual_isn-02_incoming_notification_rejected.json` |
| isn-01: the recorded payloads agree with each other (delivery, STO, plant, material, quantity, unit, material document) | passed | `isn/process/actual_isn-01_delivery_request.xml`<br>`isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_request.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| with ISN Enable Logging = false the duplicate check writes no attachment | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| a timestamp header on the Get result still marks a duplicate, whatever the body holds | passed | `isn/receive/actual_isn-01_incoming_notification.json` |
| quantity: totalAmount is posted (accepted 3 + damaged 2 = total 5 gives 5.000); a delta posted as 101 each time | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| quantity: total 0 posts nothing; no BAPI_GOODSMVT_CREATE call and no dedup entry | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| isn-01: posting date mode "received" gives PSTNG_DATE = DOC_DATE = 20261103 | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_request.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| a numeric externalReferenceId shorter than 10 digits is padded with zeros for the GETLIST request | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| isn-01: the recorded notification gives the recorded GETLIST request and the recorded goods receipt request (PSTNG_DATE = today) | passed | `isn/process/actual_isn-01_delivery_request.xml`<br>`isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_request.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| BAPI_GOODSMVT_CREATE with an E row and no material document: parked with the SAP rows; no dedup entry, so a replay is accepted | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| the email is sent for each functional rejection (delivery not found, ambiguous SKU, bad updatedTime), not for a post, an ignored notification, a duplicate or a technical error | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| an updatedTime that is not a date is parked before the BAPI call | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| isn-03: the error text equals the text the tenant recorded: it is inside R3's Last Error, Exception Message and Exception Cause and R2's Exception Message, so it reaches R2 unchanged | passed | `isn/process/actual_isn-03_dedup_entry.json`<br>`isn/process/actual_isn-03_r2_exception_message.txt`<br>`isn/process/actual_isn-03_r3_exception_cause.txt`<br>`isn/process/actual_isn-03_r3_exception_message.txt`<br>`isn/process/actual_isn-03_r3_last_error.txt`<br>`isn/process/actual_isn-03_r3_stacktrace.txt`<br>`isn/receive/actual_isn-03_incoming_notification_duplicate.json` |
| isn-03: the recorded dedup entry belongs to the first run: its notification id, updatedTime, shipment id and delivery are those of the notification, and its material document 5000001840/2026 is the one in the first run's goods receipt response | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/process/actual_isn-03_dedup_entry.json`<br>`isn/process/actual_isn-03_first_run_goods_receipt_response.xml`<br>`isn/receive/actual_isn-03_incoming_notification_duplicate.json` |
| SAP_ApplicationID is the delivery number from externalReferenceId on every kind of run: posted and ignored and nothing to post and technical error (0080018967), parked and duplicate (0080018971) | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/process/actual_isn-02_delivery_response.xml`<br>`isn/process/actual_isn-02_goods_receipt_response_rejected.xml`<br>`isn/process/actual_isn-03_dedup_entry.json`<br>`isn/receive/actual_isn-01_incoming_notification.json`<br>`isn/receive/actual_isn-02_incoming_notification_rejected.json`<br>`isn/receive/actual_isn-03_incoming_notification_duplicate.json` |
| a blank externalReferenceId (a shipment this accelerator did not create) is ignored | passed | `isn/receive/actual_isn-01_incoming_notification.json` |
| a duplicate of a posted run: the entry the happy-path run wrote makes a second post of that notification a duplicate, naming delivery 0080018967 and material document 5000001841/2026 | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| isn-02: the ISNDuplicateCheck lines of the rejected run equal the recorded attachment (key T32H6Z4SJTTGIARNNEBK, not a duplicate) | passed | `isn/process/actual_isn-02_delivery_response.xml`<br>`isn/process/actual_isn-02_duplicate_check_attachment.txt`<br>`isn/process/actual_isn-02_goods_receipt_response_rejected.xml`<br>`isn/receive/actual_isn-02_incoming_notification_rejected.json` |
| isn-03: the recorded ISN_DEDUP entry as the Get result, with no timestamp header: duplicate; no SAP call, no second posting | passed | `isn/process/actual_isn-03_dedup_entry.json`<br>`isn/receive/actual_isn-03_incoming_notification_duplicate.json` |
| delivery not found (no ET_DELIVERY_HEADER row): parked with the delivery number in the text | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| a changed storage location parameter reaches STGE_LOC | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| quantity: a negative total posts the absolute value as movement type 102 | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| a SKU that is not on the delivery is skipped; nothing is posted and nothing is parked | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| isn-03: a notification whose dedup key is in the Data Store (the recorded entry) is rejected with an exception from checkDuplicate: the error names the key and the material document; no SAP call, no write, no DLQ message | passed | `isn/process/actual_isn-03_dedup_entry.json`<br>`isn/receive/actual_isn-03_incoming_notification_duplicate.json` |
| isn-03: the recorded second run (the recorded entry, the tenant's real Get headers incl. SAP_ApplicationID, SAP_DataStoreCreatedAt and SAP_DataStoreExpiresAt): duplicate; the ISNDuplicateCheck lines equal the recorded attachment | passed | `isn/process/actual_isn-03_dedup_entry.json`<br>`isn/process/actual_isn-03_duplicate_check_attachment.txt`<br>`isn/receive/actual_isn-03_incoming_notification_duplicate.json` |
| BAPI_GOODSMVT_CREATE without a material document and without an E row: parked as "no material document returned" | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| the tenant's real Get header names alone (body not the entry) do not mark a duplicate: none of them is in the header list checkDuplicate looks for | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| a different NotificationId or a different updatedTime gives a different dedup key; the same pair gives the same key | passed | `isn/receive/actual_isn-01_incoming_notification.json`<br>`isn/receive/actual_isn-02_incoming_notification_rejected.json` |
| a delivery with packaging items only (PSTYV HUPM) is parked as having no items | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| a SKU on two delivery items is parked (ambiguous), before any BAPI_GOODSMVT_CREATE call | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| a failure of the Send Mail step never stops the caller: the message stays parked in the DLQ and the run ends as parked | passed | `isn/process/actual_isn-02_delivery_response.xml`<br>`isn/process/actual_isn-02_goods_receipt_response_rejected.xml`<br>`isn/receive/actual_isn-02_incoming_notification_rejected.json` |
| the same entry id holding another notification (other updatedTime) is not a duplicate | passed | `isn/process/actual_isn-02_delivery_response.xml`<br>`isn/process/actual_isn-02_goods_receipt_response_rejected.xml`<br>`isn/process/actual_isn-03_dedup_entry.json`<br>`isn/receive/actual_isn-03_incoming_notification_duplicate.json` |
| two notification lines for two delivery items post both in one BAPI_GOODSMVT_CREATE | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| isn-01: DOC_DATE 20261103 comes from updatedTime 1793692898000000 (microseconds), the day of EventTime 2026-11-03 | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| a numeric externalReferenceId shorter than 10 digits is padded the same way as the delivery number; a non-numeric one is kept; none or an unreadable body sets no header and raises no error | passed | `isn/process/actual_isn-01_delivery_response.xml`<br>`isn/process/actual_isn-01_goods_receipt_response.xml`<br>`isn/receive/actual_isn-01_incoming_notification.json` |
| a body that is not JSON ends at Error End | passed | - |

## Harness and cross-flow checks

### DataConsistencyTest (8 of 8 passed)

| Test | Result | Fixtures read |
|---|---|---|
| No recorded file holds an access token (Atza/...) or a client secret | passed | - |
| plan-24, STO 4500022901: the five reads, the text read and the queue message Flow 3 sent carry the same STO, plants, address, customer and date | passed | `plan/build/actual_plan-24_rfc_adrc_response.xml`<br>`plan/build/actual_plan-24_rfc_eket_response.xml`<br>`plan/build/actual_plan-24_rfc_ekko_response.xml`<br>`plan/build/actual_plan-24_rfc_ekpo_response.xml`<br>`plan/build/actual_plan-24_rfc_read_text_response.xml`<br>`plan/build/actual_plan-24_rfc_t001w_receiving_response.xml`<br>`plan/build/actual_plan-24_rfc_t001w_supplying_response.xml`<br>`plan/create/actual_plan-24_queue_message.xml` |
| shipment-05: the RFC_SAVE_TEXT response echoes the request (delivery, text id, text line) | passed | `shipment/submit/actual_shipment-05_rfc_save_text_response.xml`<br>`shipment/submit/actual_shipment-05_sap_write_shipment_id.xml` |
| Every actual_ file is listed in SOURCES.md and every synth_ file in SOURCES_SYNTH.md; no other file sits in samples/ or expected/ | passed | - |
| plan-25: the entry id of the Select response is the STO number in the entry | passed | `plan/poll/actual_plan-25_select_response.xml` |
| STO 4500022901 in both features: the plan-24 reads and the shipment-04 reads share the STO, the address and the receiving plant | passed | `plan/build/actual_plan-24_rfc_adrc_response.xml`<br>`plan/build/actual_plan-24_rfc_ekpo_response.xml`<br>`plan/build/actual_plan-24_rfc_t001w_supplying_response.xml`<br>`plan/create/actual_plan-24_queue_message.xml`<br>`shipment/build/actual_shipment-04_rfc_adrc_response.xml`<br>`shipment/build/actual_shipment-04_rfc_ekpo_response.xml`<br>`shipment/build/actual_shipment-04_rfc_t001w_response.xml`<br>`shipment/create/actual_shipment-04_queue_message.xml` |
| shipment-04, delivery 0080018975: the ten reads and the queue message Flow 3 sent carry the same delivery, STO, shipment, HU, carrier, plants and plan id | passed | `shipment/build/actual_shipment-04_rfc_adrc_response.xml`<br>`shipment/build/actual_shipment-04_rfc_ekpo_response.xml`<br>`shipment/build/actual_shipment-04_rfc_getlist_response.xml`<br>`shipment/build/actual_shipment-04_rfc_lfa1_response.xml`<br>`shipment/build/actual_shipment-04_rfc_read_text_delivery_response.xml`<br>`shipment/build/actual_shipment-04_rfc_read_text_plan_response.xml`<br>`shipment/build/actual_shipment-04_rfc_t001w_response.xml`<br>`shipment/build/actual_shipment-04_rfc_vekp_response.xml`<br>`shipment/build/actual_shipment-04_rfc_vepo_response.xml`<br>`shipment/build/actual_shipment-04_rfc_vttk_response.xml`<br>`shipment/create/actual_shipment-04_queue_message.xml` |
| STO 4500022899 and delivery 0080018974: the BAPI_PO_CREATE1 response, the plan queue message, the Build response and the shipment queue message agree on STO, plan id and numbers | passed | `plan/create/actual_plan-23_queue_message.xml`<br>`postman/actual_create-sto-4500022899_response.xml`<br>`shipment/build/actual_shipment-03_build_response.json`<br>`shipment/create/actual_shipment-03_queue_message.xml` |

### HarnessSmokeTest (4 of 4 passed)

| Test | Result | Fixtures read |
|---|---|---|
| shipment-01: recorded IDoc through the real Flow 4 parse and payload scripts gives the recorded createInboundShipment payload | passed | `shipment/submit/actual_shipment-01_create_shipment_payload.json`<br>`shipment/submit/actual_shipment-01_incoming_idoc.xml` |
| Set Initial Parameters is applied from the flow configuration (Shipment Flow 4) | passed | - |
| The comparison helpers catch a difference (a changed value, a missing key) and accept number scale | passed | - |
| Every script of every Plan and Shipment flow compiles in the harness | passed | - |

### IflowWiringTest (116 of 116 passed)

116 static checks over every Plan and Shipment .iflw.

### LwaTokenRequestTest (8 of 8 passed)

| Test | Result | Fixtures read |
|---|---|---|
| plan submit: form body built from the Secure Store, values URL-encoded | passed | - |
| plan getandconfirm: form body built from the Secure Store, values URL-encoded | passed | - |
| shipment submit: form body built from the Secure Store, values URL-encoded | passed | - |
| shipment get: form body built from the Secure Store, values URL-encoded | passed | - |
| plan submit: missing Security Material fails with a message naming it | passed | - |
| plan getandconfirm: missing Security Material fails with a message naming it | passed | - |
| shipment submit: missing Security Material fails with a message naming it | passed | - |
| shipment get: missing Security Material fails with a message naming it | passed | - |

### TestEntryFlowsTest (3 of 3 passed)

| Test | Result | Fixtures read |
|---|---|---|
| shipment-01b: the recorded TestBuildInboundShipment request reaches Build as delivery 0080018971 | passed | `shipment/build/actual_shipment-01b_build_request.json` |
| Shipment test flows: {"vbeln"} body or header becomes {vbeln, source: TEST}, padded to 10 digits; nothing given fails | passed | - |
| Plan test flows: {"ebeln"} body or ebeln header becomes {ebeln, source: TEST}; nothing given fails | passed | - |

