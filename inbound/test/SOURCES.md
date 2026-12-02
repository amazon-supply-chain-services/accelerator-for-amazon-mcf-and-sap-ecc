# Fixture sources

Every `actual_` file was copied from the tenant attachment log by `tools/extract_attachment_log.py`. The content is verbatim
apart from the redaction in the last column. Files named `synth_` are written by hand and are not listed here; each
test that uses one says what it was derived from.

| File | Log scenario | Test scenario | Flow | Attachment | Log lines | Redaction |
|---|---|---|---|---|---|---|
| `expected/plan/build/actual_plan-04_build_response.json` | 3 | plan-02, plan-04, plan-03 | CreateInboundPlanFromSTO | NotQualified | 884-885 | none |
| `expected/plan/getandconfirm/actual_plan-01_sap_write_complete.xml` | 1 | plan-01 + shipment-01 | PollInboundPlan | SAPWrite_4500022887 | 117-167 | none |
| `expected/plan/getandconfirm/actual_plan-02_email.txt` | 11 | plan-02 | (scenario body) | (none) | 1483-1500 | Gmail screen text removed |
| `expected/plan/getandconfirm/actual_plan-02_email_sto-4500022895.txt` | 10 | plan-02 (STO 4500022895) | (scenario body) | (none) | 1464-1481 | Gmail screen text removed |
| `expected/plan/getandconfirm/actual_plan-02_sap_write_failure.xml` | 3 | plan-02, plan-04, plan-03 | PollInboundPlan | SAPWrite_4500022894 | 894-918 | none |
| `expected/plan/getandconfirm/actual_plan-03_sap_write_complete.xml` | 3 | plan-02, plan-04, plan-03 | PollInboundPlan | SAPWrite_4500022894 | 1030-1081 | none |
| `expected/plan/submit/actual_plan-01_create_plan_payload.json` | 1 | plan-01 + shipment-01 | SubmitInboundPlan | CreatePlanPayload | 50-51 | none |
| `expected/plan/submit/actual_plan-01_sap_write_plan_id.xml` | 1 | plan-01 + shipment-01 | SubmitInboundPlan | SAPWritePlanId | 57-68 | none |
| `expected/plan/submit/actual_plan-02_create_plan_payload.json` | 3 | plan-02, plan-04, plan-03 | SubmitInboundPlan | CreatePlanPayload | 807-808 | none |
| `expected/plan/submit/actual_plan-02_sap_write_plan_id.xml` | 3 | plan-02, plan-04, plan-03 | SubmitInboundPlan | SAPWritePlanId | 814-826 | none |
| `expected/plan/submit/actual_plan-03_update_plan_payload.json` | 3 | plan-02, plan-04, plan-03 | SubmitInboundPlan | UpdatePlanPayload | 966-967 | none |
| `expected/plan/submit/actual_plan-05_create_plan_payload.json` | 9 | plan-05 | SubmitInboundPlan | CreatePlanPayload | 1326-1327 | none |
| `expected/plan/submit/actual_plan-05_dlq_facts.txt` | 9 | plan-05 | SubmitInboundPlan | PlanRejected | 1447-1462 | none |
| `expected/plan/submit/actual_plan-05_email.txt` | 12 | plan-05 | (scenario body) | (none) | 1502-1519 | Gmail screen text removed |
| `expected/plan/submit/actual_plan-05_sap_write_failure.xml` | 9 | plan-05 | SubmitInboundPlan | SAPWriteFailure | 1428-1445 | none |
| `expected/shipment/build/actual_shipment-01_delivery_idoc.xml` | 1 | plan-01 + shipment-01 | BuildInboundShipmentIDoc | DeliveryIDoc | 170-267 | none |
| `expected/shipment/get/actual_shipment-01_sap_write_action.xml` | 1 | plan-01 + shipment-01 | PollInboundShipment | SAPWriteAction_0080018970 | 525-544 | none |
| `expected/shipment/get/actual_shipment-01_sap_write_status.xml` | 1 | plan-01 + shipment-01 | PollInboundShipment | SAPWriteStatus_0080018970 | 505-523 | none |
| `expected/shipment/submit/actual_shipment-01_create_shipment_payload.json` | 1 | plan-01 + shipment-01 | SubmitInboundShipment | CreateShipmentPayload | 372-373 | none |
| `expected/shipment/submit/actual_shipment-01_sap_write_shipment_id.xml` | 1 | plan-01 + shipment-01 | SubmitInboundShipment | SAPWriteShipmentId | 378-396 | none |
| `expected/shipment/submit/actual_shipment-02_create_shipment_payload.json` | 2 | shipment-02 | SubmitInboundShipment | CreateShipmentPayload | 573-574 | none |
| `expected/shipment/submit/actual_shipment-02_dlq_facts.txt` | 2 | shipment-02 | SubmitInboundShipment | ShipmentRejected | 717-725 | none |
| `expected/shipment/submit/actual_shipment-02_email.txt` | 13 | shipment-02 | (scenario body) | (none) | 1521-1539 | Gmail screen text removed |
| `expected/shipment/submit/actual_shipment-02_sap_write_action.xml` | 2 | shipment-02 | SubmitInboundShipment | SAPWriteAction | 697-715 | none |
| `expected/shipment/submit/actual_shipment-02_sap_write_status.xml` | 2 | shipment-02 | SubmitInboundShipment | SAPWriteStatus | 624-642 | none |
| `samples/plan/build/actual_plan-01_rfc_t001w_response.xml` | 1 | plan-01 + shipment-01 | BuildInboundPlanIDoc | PlanIDoc | 4-6 | none |
| `samples/plan/build/actual_plan-03_rfc_t001w_response.xml` | 3 | plan-02, plan-04, plan-03 | BuildInboundPlanIDoc | PlanIDoc | 921-922 | none |
| `samples/plan/build/actual_plan-04_rfc_t001w_response.xml` | 3 | plan-02, plan-04, plan-03 | BuildInboundPlanIDoc | PlanIDoc | 880-881 | none |
| `samples/plan/getandconfirm/actual_plan-01_get_inbound_plan_response_1.json` | 1 | plan-01 + shipment-01 | PollInboundPlan | GetInboundPlanResponse_4500022887 | 111-112 | none |
| `samples/plan/getandconfirm/actual_plan-01_get_inbound_plan_response_2.json` | 1 | plan-01 + shipment-01 | PollInboundPlan | GetInboundPlanResponse_4500022887 | 114-115 | none |
| `samples/plan/getandconfirm/actual_plan-02_get_inbound_plan_response.json` | 3 | plan-02, plan-04, plan-03 | PollInboundPlan | GetInboundPlanResponse_4500022894 | 890-892 | none |
| `samples/plan/getandconfirm/actual_plan-03_confirm_plan_response.json` | 3 | plan-02, plan-04, plan-03 | PollInboundPlan | ConfirmPlanResponse_4500022894 | 1023-1024 | none |
| `samples/plan/getandconfirm/actual_plan-03_get_inbound_plan_response_1.json` | 3 | plan-02, plan-04, plan-03 | PollInboundPlan | GetInboundPlanResponse_4500022894 | 1012-1014 | none |
| `samples/plan/getandconfirm/actual_plan-03_get_inbound_plan_response_2.json` | 3 | plan-02, plan-04, plan-03 | PollInboundPlan | GetInboundPlanResponse_4500022894 | 1017-1021 | none |
| `samples/plan/getandconfirm/actual_plan-03_get_inbound_plan_response_3.json` | 3 | plan-02, plan-04, plan-03 | PollInboundPlan | GetInboundPlanResponse_4500022894 | 1027-1028 | none |
| `samples/plan/queue/actual_plan-01_queue_message.xml` | 1 | plan-01 + shipment-01 | ReadInboundPlansFromQueue | PlanQueueIncoming | 71-108 | none |
| `samples/plan/queue/actual_plan-02_queue_message.xml` | 3 | plan-02, plan-04, plan-03 | ReadInboundPlansFromQueue | PlanQueueIncoming | 829-877 | none |
| `samples/plan/queue/actual_plan-03_queue_message.xml` | 3 | plan-02, plan-04, plan-03 | ReadInboundPlansFromQueue | PlanQueueIncoming | 973-1009 | none |
| `samples/plan/submit/actual_plan-01_create_plan_response.json` | 1 | plan-01 + shipment-01 | SubmitInboundPlan | CreatePlanResponse | 53-55 | none |
| `samples/plan/submit/actual_plan-01_incoming_idoc.xml` | 1 | plan-01 + shipment-01 | SubmitInboundPlan | IncomingIDoc | 11-48 | none |
| `samples/plan/submit/actual_plan-02_create_plan_response.json` | 3 | plan-02, plan-04, plan-03 | SubmitInboundPlan | CreatePlanResponse | 810-812 | none |
| `samples/plan/submit/actual_plan-02_incoming_idoc.xml` | 3 | plan-02, plan-04, plan-03 | SubmitInboundPlan | IncomingIDoc | 757-805 | none |
| `samples/plan/submit/actual_plan-03_incoming_idoc.xml` | 3 | plan-02, plan-04, plan-03 | SubmitInboundPlan | IncomingIDoc | 928-964 | none |
| `samples/plan/submit/actual_plan-03_update_plan_response.json` | 3 | plan-02, plan-04, plan-03 | SubmitInboundPlan | UpdatePlanResponse | 969-970 | none |
| `samples/plan/submit/actual_plan-05_error_response_body.json` | 9 | plan-05 | SubmitInboundPlan | HTTP_Receiver_Adapter_Response_Body | 1338-1347 | none |
| `samples/plan/submit/actual_plan-05_exception_cause.txt` | 9 | plan-05 | SubmitInboundPlan | Exception Cause | 1372-1373 | none |
| `samples/plan/submit/actual_plan-05_exception_message.txt` | 9 | plan-05 | SubmitInboundPlan | Exception Message | 1369-1370 | none |
| `samples/plan/submit/actual_plan-05_http_request_headers.txt` | 9 | plan-05 | SubmitInboundPlan | HTTP_Receiver_Adapter_Request_Headers | 1329-1336 | 1 access token(s) |
| `samples/plan/submit/actual_plan-05_http_response_headers.txt` | 9 | plan-05 | SubmitInboundPlan | HTTP_Receiver_Adapter_Response_Headers | 1349-1367 | none |
| `samples/plan/submit/actual_plan-05_incoming_idoc.xml` | 9 | plan-05 | SubmitInboundPlan | IncomingIDoc | 1275-1324 | none |
| `samples/plan/submit/actual_plan-05_stacktrace.txt` | 9 | plan-05 | SubmitInboundPlan | Stacktrace | 1375-1426 | none |
| `samples/postman/actual_create-delivery-from-sto.xml` | 8 | postman | (scenario body) | (none) | 1245-1271 | none |
| `samples/postman/actual_create-sto_request.xml` | 4 | postman | (scenario body) | (none) | 1083-1110 | split from one capture |
| `samples/postman/actual_create-sto_response.xml` | 4 | postman | (scenario body) | (none) | 1083-1110 | split from one capture |
| `samples/postman/actual_push-delivery-idoc_request.xml` | 6 | postman | (scenario body) | (none) | 1178-1215 | split from one capture |
| `samples/postman/actual_push-delivery-idoc_response.xml` | 6 | postman | (scenario body) | (none) | 1178-1215 | split from one capture |
| `samples/postman/actual_push-plan-idoc_request.xml` | 5 | postman | (scenario body) | (none) | 1112-1176 | split from one capture |
| `samples/postman/actual_push-plan-idoc_response.xml` | 5 | postman | (scenario body) | (none) | 1112-1176 | split from one capture |
| `samples/postman/actual_reset-sto-f01-reprocess.xml` | 7 | postman | (scenario body) | (none) | 1217-1243 | none |
| `samples/shipment/get/actual_shipment-01_get_inbound_shipment_response.json` | 1 | plan-01 + shipment-01 | PollInboundShipment | GetInboundShipmentResponse_0080018970 | 501-503 | none |
| `samples/shipment/queue/actual_shipment-01_queue_message.xml` | 1 | plan-01 + shipment-01 | ReadInboundShipmentsFromQueue | ShipmentQueueIncoming | 399-498 | none |
| `samples/shipment/queue/actual_shipment-02_queue_message.xml` | 2 | shipment-02 | ReadInboundShipmentsFromQueue | ShipmentQueueIncoming | 728-752 | none |
| `samples/shipment/submit/actual_shipment-01_create_shipment_response.json` | 1 | plan-01 + shipment-01 | SubmitInboundShipment | CreateShipmentResponse | 375-376 | none |
| `samples/shipment/submit/actual_shipment-01_incoming_idoc.xml` | 1 | plan-01 + shipment-01 | SubmitInboundShipment | IncomingIDoc | 272-370 | none |
| `samples/shipment/submit/actual_shipment-02_error_response_body.json` | 2 | shipment-02 | SubmitInboundShipment | HTTP_Receiver_Adapter_Response_Body | 606-615 | none |
| `samples/shipment/submit/actual_shipment-02_exception_cause.txt` | 2 | shipment-02 | SubmitInboundShipment | Exception Cause | 620-622 | none |
| `samples/shipment/submit/actual_shipment-02_exception_message.txt` | 2 | shipment-02 | SubmitInboundShipment | Exception Message | 617-618 | none |
| `samples/shipment/submit/actual_shipment-02_http_request_headers.txt` | 2 | shipment-02 | SubmitInboundShipment | HTTP_Receiver_Adapter_Request_Headers | 576-583 | 1 access token(s) |
| `samples/shipment/submit/actual_shipment-02_http_response_headers.txt` | 2 | shipment-02 | SubmitInboundShipment | HTTP_Receiver_Adapter_Response_Headers | 585-604 | none |
| `samples/shipment/submit/actual_shipment-02_incoming_idoc.xml` | 2 | shipment-02 | SubmitInboundShipment | IncomingIDoc | 549-571 | none |
| `samples/shipment/submit/actual_shipment-02_stacktrace.txt` | 2 | shipment-02 | SubmitInboundShipment | Stacktrace | 644-695 | none |

## Pasted from a tenant run (not in the log)

| File | Test scenario | Source |
|---|---|---|
| `samples/isn/receive/actual_isn-01_incoming_notification.json` | isn-01 | ISN R3 Trace "#ISNIncoming", happy path: delivery 0080018967 (STO 4500022882), NotificationId 00482a49-...ad45015, dedup key T32H6Z4SJTTGIARNNEBK; revised log pasted 2026-11-24 |
| `expected/isn/process/actual_isn-01_duplicate_check_attachment.txt` | isn-01 | ISNDuplicateCheck attachment of the happy-path run, pasted 2026-11-24: key T32H6Z4SJTTGIARNNEBK, Duplicate false; the headers after the Data Store Get on a miss include SAP_ApplicationID (the header set by computeDedupKey) and SAP_DataStoreEntryFound |
| `expected/isn/process/actual_isn-01_delivery_request.xml` | isn-01 | ISN R3 Trace "DeliveryRequest" (BAPI_DELIVERY_GETLIST) for delivery 0080018967, revised log pasted 2026-11-24 |
| `samples/isn/process/actual_isn-01_delivery_response.xml` | isn-01 | ISN R3 Trace "#DeliveryResponse" (BAPI_DELIVERY_GETLIST) for delivery 0080018967, revised log pasted 2026-11-24: header WERKS 1200, one item NLN TG60 5.000 ST plant 1300, VGBEL 4500022882, document flow Q and R rows only (no shipment or HU rows), ET_HU_HEADER empty |
| `expected/isn/process/actual_isn-01_goods_receipt_request.xml` | isn-01 | ISN R3 Trace "#GoodsReceiptRequest" (BAPI_GOODSMVT_CREATE), revised log pasted 2026-11-24: PSTNG_DATE 20261124 (the day of the run), DOC_DATE 20261103, REF_DOC_NO 0080018967, PO 4500022882 item 00010 |
| `samples/isn/process/actual_isn-01_goods_receipt_response.xml` | isn-01 | ISN R3 Trace "#GoodsReceiptResponse", revised log pasted 2026-11-24: MAT_DOC 5000001841, year 2026, RETURN empty |
| `samples/isn/receive/actual_isn-02_incoming_notification_rejected.json` | isn-02-rejected | ISN R3 Trace "#ISNRejected" (the notification parked in the DLQ), delivery 0080018971, NotificationId 00482a49-...ad45015, pasted 2026-11-24; it is the notification of the rejected run |
| `expected/isn/process/actual_isn-02_duplicate_check_attachment.txt` | isn-02-rejected | ISNDuplicateCheck attachment of the rejected run, pasted 2026-11-24: key T32H6Z4SJTTGIARNNEBK, Duplicate false (the same text as the happy-path attachment: the two notifications share NotificationId and updatedTime) |
| `expected/isn/process/actual_isn-02_delivery_request.xml` | isn-02-rejected | BAPI_DELIVERY_GETLIST request for delivery 0080018971, from the first ISN paste of 2026-11-24 (the 014 run of the same delivery); the rejected run's own GETLIST logs were not pasted, so these reads stand in for them |
| `samples/isn/process/actual_isn-02_delivery_response.xml` | isn-02-rejected | BAPI_DELIVERY_GETLIST response for delivery 0080018971 (STO 4500022890), from the first ISN paste of 2026-11-24 (the 014 run); stands in for the rejected run's GETLIST response, which was not pasted: header WERKS 1200, one item NLN TG60 5.000 ST plant 1300, document flow with shipment, HU, Q and R rows |
| `expected/isn/process/actual_isn-02_goods_receipt_request_rejected.xml` | isn-02-rejected | ISN R3 Trace "GoodsReceiptRequest" of the run SAP rejected, pasted 2026-11-24 (the request of the response in actual_isn-02_goods_receipt_response_rejected.xml); delivery 0080018971, PO 4500022890 |
| `samples/isn/process/actual_isn-02_goods_receipt_response_rejected.xml` | isn-02-rejected | ISN R3 Trace "GoodsReceiptResponse" of the rejected run, pasted 2026-11-24 and again in the revised logs (the same text): delivery 0080018971, STO 4500022890, same item as isn-01; MAT_DOC empty, DOC_YEAR 0000, one E row M7/022 "PU Withdrawn qty exceeded by 5 PC : TG60 1200 0002" |
| `expected/isn/process/actual_isn-02_rejection_email.txt` | isn-02-rejected | The rejection email as received in the mailbox for this run (subject "[UIB ISN] Notification rejected: delivery 0080018971"), pasted 2026-11-24 with the mail client's header lines; sent by the tenant, so it also shows the Mail receiver and the alias worked |
| `samples/isn/receive/actual_isn-03_incoming_notification_duplicate.json` | isn-03-duplicate | ISN R3 Trace "ISNIncoming" of the first run of notification ...ad45014 (delivery 0080018971) and of its second run that the dedup stopped (the same text), from the first ISN paste of 2026-11-24 |
| `expected/isn/process/actual_isn-03_dedup_entry.json` | isn-03-duplicate | Content of the ISN_DEDUP Data Store entry written by the first run of notification ...ad45014 (entry id 3VRI64BOTNYDLM5PWMON; shown in Monitor, Manage Stores), pasted 2026-11-24 |
| `samples/isn/process/actual_isn-03_first_run_goods_receipt_response.xml` | isn-03-duplicate | BAPI_GOODSMVT_CREATE response of the first run of notification ...ad45014 (delivery 0080018971), from the first ISN paste of 2026-11-24: MAT_DOC 5000001840, year 2026, RETURN empty; the material document the dedup entry holds |
| `expected/isn/process/actual_isn-03_duplicate_check_attachment.txt` | isn-03-duplicate | ISNDuplicateCheck attachment of the second run, revised log pasted 2026-11-24: key 3VRI64BOTNYDLM5PWMON, Duplicate true, stored entry returned true; headers after the Get include SAP_ApplicationID, SAP_DataStoreCreatedAt, SAP_DataStoreEntryFound, SAP_DataStoreExpiresAt |
| `expected/isn/process/actual_isn-03_r3_last_error.txt` | isn-03-duplicate | R3 Last Error of the duplicate run, pasted 2026-11-24: javax.script.ScriptException ... IllegalStateException: Duplicate notification rejected: ... line 63 in checkDuplicate.groovy |
| `expected/isn/process/actual_isn-03_r3_exception_message.txt` | isn-03-duplicate | R3 "Exception Message" of the duplicate run, pasted 2026-11-24 |
| `expected/isn/process/actual_isn-03_r3_exception_cause.txt` | isn-03-duplicate | R3 "Exception Cause" of the duplicate run, pasted 2026-11-24 (the same text as the message) |
| `expected/isn/process/actual_isn-03_r3_stacktrace.txt` | isn-03-duplicate | R3 "Stacktrace" of the duplicate run, pasted 2026-11-24: the JMS listener (R2) calls R3 over ProcessDirect, and the exception starts at checkDuplicate.groovy line 63 |
| `expected/isn/process/actual_isn-03_r2_exception_message.txt` | isn-03-duplicate | R2 "Exception Message" of the same duplicate run, pasted 2026-11-24 (R2's cause and trace were stated to be the same as R3's and were not pasted): the text R3 threw reaches R2 unchanged |
| `samples/plan/getandconfirm/actual_plan-26_getandconfirm_payload_1.xml` | plan-26-getandconfirm | GetAndConfirmInboundPlan Trace, STO 4500022904: payload 1 of 4 pasted 2026-11-24 (the step each belongs to was not stated); the <messages> wrapper with the one entry, the same text as the Poller Select response |
| `samples/plan/getandconfirm/actual_plan-26_getandconfirm_payload_2.xml` | plan-26-getandconfirm | GetAndConfirmInboundPlan Trace, STO 4500022904: payload 2 of 4 pasted 2026-11-24 (the step each belongs to was not stated); the <messages> wrapper with the one entry, the same text as the Poller Select response |
| `samples/plan/getandconfirm/actual_plan-26_getandconfirm_payload_3.xml` | plan-26-getandconfirm | GetAndConfirmInboundPlan Trace, STO 4500022904: payload 3 of 4 pasted 2026-11-24 (the step each belongs to was not stated); the <messages> wrapper with the one entry, the same text as the Poller Select response |
| `samples/plan/getandconfirm/actual_plan-26_getandconfirm_payload_4.xml` | plan-26-getandconfirm | GetAndConfirmInboundPlan Trace, STO 4500022904: payload 4 of 4 pasted 2026-11-24 (the step each belongs to was not stated); the <messages> wrapper with the one entry, the same text as the Poller Select response |
| `samples/plan/poll/actual_plan-26_select_response.xml` | plan-26-poller | PollInboundPlan Trace, STO 4500022904 (plan id 37b35515-c868-469b-90ba-3544e7aebaa4): the Data Store Select response, pasted 2026-11-24 |
| `samples/plan/poll/actual_plan-26_poller_end_payload.xml` | plan-26-poller | PollInboundPlan Trace, STO 4500022904: the payload at the end of the Poller run ("this is the end"), pasted 2026-11-24; the same text as the Select response |
| `samples/plan/getandconfirm/actual_plan-26_bapi_po_change_response_complete.xml` | plan-26-poller | Trace "Message before Step" payload, STO 4500022904: the BAPI_PO_CHANGE response after the COMPLETE write (S 06/023 "S.T.O 4500022904 changed"), pasted 2026-11-24; the Header and Exchange Properties tabs were not pasted; whitespace in VALUEPART1 as the Trace view shows it |
| `samples/plan/poll/actual_plan-25_select_response.xml` | plan-25-poll-entry | PollInboundPlan, Data Store Select response for STO 4500022903 (plan id fcdb6f47-a553-4cbb-b834-aa598cf2e0e3), pasted 2026-11-24: the <messages> wrapper with one <message id> entry; what the General Splitter hands to the per-entry flow is not recorded |
| `expected/shipment/submit/actual_shipment-05_sap_write_shipment_id.xml` | shipment-05 | RFC_SAVE_TEXT request of the 0003 shipment id write for delivery 0080018976 (shipment id d15e8b8e-9bf8-4563-8cc3-759f07963421), pasted 2026-11-24 |
| `samples/shipment/submit/actual_shipment-05_rfc_save_text_response.xml` | shipment-05 | RFC_SAVE_TEXT response to that write, pasted 2026-11-24: MESSAGES empty, the saved text line echoed with MANDT 800 and COUNTER 000 |
| `samples/postman/actual_create-sto-4500022899_response.xml` | plan-23 | BAPI_PO_CREATE1 response that created STO 4500022899 (the new STO of plan-23 and shipment-03), pasted 2026-11-24 |
| `samples/plan/create/actual_plan-22_testinbound_request.json` | plan-22-testbuild | TestInboundPlan request for STO 4500022898, pasted 2026-11-24 |
| `samples/common/actual_bapi_po_change_response_po_locked.xml` | bapi-po-change-po-locked | BAPI_PO_CHANGE response for STO 4500022895 while user TESTUSR had it open in ME22N, pasted 2026-11-24: one E row (ME/006 "User TESTUSR already processing Purchase order 4500022895"); the header fields are empty and the request texts are echoed |
| `samples/common/actual_bapi_po_change_response_unknown_text_type.xml` | bapi-po-change-unknown-text-type | BAPI_PO_CHANGE response for STO 4500022894, pasted 2026-11-24 as "PO Change Error": a write with text type F99 (which does not exist) did not error. RETURN holds one S row (06/022 "No data changed") and one W row (MMPUR_BASE/004 "Text type F99 does not exist - entry will be ignored"); no E row |
| `samples/plan/create/actual_plan-24_queue_message.xml` | plan-24-testbuild | TestInboundPlan (Flow 7 to Flow 3) for STO 4500022901, the STO of the recorded plan-24 SAP reads: the message Flow 3 sends to the plan queue, pasted 2026-11-24; pretty-printed by the Monitor view, so compare it as XML |
| `samples/shipment/create/actual_shipment-04_queue_message.xml` | shipment-04-testbuild | TestInboundShipment (Flow 7 to Flow 3) for delivery 0080018975, the delivery of the recorded shipment-04 SAP reads: the message Flow 3 sends to the shipment queue, pasted 2026-11-24; pretty-printed by the Monitor view, so compare it as XML |
| `samples/shipment/build/actual_shipment-04_rfc_read_text_delivery_response.xml` | shipment-04-testbuild | BuildInboundShipmentIDoc, SAP response to the RFC_READ_TEXT 0001/0003 of the delivery read, delivery 0080018975 on STO 4500022901, pasted 2026-11-24 (Trace of a TestBuildInboundShipment run); whitespace as pasted |
| `samples/shipment/build/actual_shipment-04_rfc_getlist_response.xml` | shipment-04-testbuild | BuildInboundShipmentIDoc, SAP response to the BAPI_DELIVERY_GETLIST read, delivery 0080018975 on STO 4500022901, pasted 2026-11-24 (Trace of a TestBuildInboundShipment run); whitespace as pasted |
| `samples/shipment/build/actual_shipment-04_rfc_ekpo_response.xml` | shipment-04-testbuild | BuildInboundShipmentIDoc, SAP response to the EKPO read, delivery 0080018975 on STO 4500022901, pasted 2026-11-24 (Trace of a TestBuildInboundShipment run); whitespace as pasted |
| `samples/shipment/build/actual_shipment-04_rfc_read_text_plan_response.xml` | shipment-04-testbuild | BuildInboundShipmentIDoc, SAP response to the RFC_READ_TEXT F01/F02 of the STO read, delivery 0080018975 on STO 4500022901, pasted 2026-11-24 (Trace of a TestBuildInboundShipment run); whitespace as pasted |
| `samples/shipment/build/actual_shipment-04_rfc_vekp_response.xml` | shipment-04-testbuild | BuildInboundShipmentIDoc, SAP response to the VEKP read, delivery 0080018975 on STO 4500022901, pasted 2026-11-24 (Trace of a TestBuildInboundShipment run); whitespace as pasted |
| `samples/shipment/build/actual_shipment-04_rfc_vttk_response.xml` | shipment-04-testbuild | BuildInboundShipmentIDoc, SAP response to the VTTK read, delivery 0080018975 on STO 4500022901, pasted 2026-11-24 (Trace of a TestBuildInboundShipment run); whitespace as pasted |
| `samples/shipment/build/actual_shipment-04_rfc_lfa1_response.xml` | shipment-04-testbuild | BuildInboundShipmentIDoc, SAP response to the LFA1 read, delivery 0080018975 on STO 4500022901, pasted 2026-11-24 (Trace of a TestBuildInboundShipment run); whitespace as pasted |
| `samples/shipment/build/actual_shipment-04_rfc_vepo_response.xml` | shipment-04-testbuild | BuildInboundShipmentIDoc, SAP response to the VEPO (no rows) read, delivery 0080018975 on STO 4500022901, pasted 2026-11-24 (Trace of a TestBuildInboundShipment run); whitespace as pasted |
| `samples/shipment/build/actual_shipment-04_rfc_t001w_response.xml` | shipment-04-testbuild | BuildInboundShipmentIDoc, SAP response to the T001W supplying plant 1300 read, delivery 0080018975 on STO 4500022901, pasted 2026-11-24 (Trace of a TestBuildInboundShipment run); whitespace as pasted |
| `samples/shipment/build/actual_shipment-04_rfc_adrc_response.xml` | shipment-04-testbuild | BuildInboundShipmentIDoc, SAP response to the ADRC read, delivery 0080018975 on STO 4500022901, pasted 2026-11-24 (Trace of a TestBuildInboundShipment run); whitespace as pasted |
| `samples/plan/build/actual_plan-24_rfc_ekko_response.xml` | plan-24-testbuild | BuildInboundPlanIDoc, SAP response to the EKKO read, STO 4500022901, pasted 2026-11-24 (Trace of a TestBuildInboundPlan run); whitespace as pasted |
| `samples/plan/build/actual_plan-24_rfc_ekpo_response.xml` | plan-24-testbuild | BuildInboundPlanIDoc, SAP response to the EKPO read, STO 4500022901, pasted 2026-11-24 (Trace of a TestBuildInboundPlan run); whitespace as pasted |
| `samples/plan/build/actual_plan-24_rfc_eket_response.xml` | plan-24-testbuild | BuildInboundPlanIDoc, SAP response to the EKET read, STO 4500022901, pasted 2026-11-24 (Trace of a TestBuildInboundPlan run); whitespace as pasted |
| `samples/plan/build/actual_plan-24_rfc_read_text_response.xml` | plan-24-testbuild | BuildInboundPlanIDoc, SAP response to the RFC_READ_TEXT F01/F02 read, STO 4500022901, pasted 2026-11-24 (Trace of a TestBuildInboundPlan run); whitespace as pasted |
| `samples/plan/build/actual_plan-24_rfc_t001w_supplying_response.xml` | plan-24-testbuild | BuildInboundPlanIDoc, SAP response to the T001W supplying plant 1300 read, STO 4500022901, pasted 2026-11-24 (Trace of a TestBuildInboundPlan run); whitespace as pasted |
| `samples/plan/build/actual_plan-24_rfc_adrc_response.xml` | plan-24-testbuild | BuildInboundPlanIDoc, SAP response to the ADRC read, STO 4500022901, pasted 2026-11-24 (Trace of a TestBuildInboundPlan run); whitespace as pasted |
| `samples/plan/build/actual_plan-24_rfc_t001w_receiving_response.xml` | plan-24-testbuild | BuildInboundPlanIDoc, SAP response to the T001W receiving plant 1200 read, STO 4500022901, pasted 2026-11-24 (Trace of a TestBuildInboundPlan run); whitespace as pasted |
| `samples/shipment/create/actual_shipment-03_queue_message.xml` | shipment-03 | TestInboundShipment (Flow 7 to Flow 3) for delivery 0080018974: the message Flow 3 sends to the shipment queue, pasted 2026-11-24; pretty-printed by the Monitor view, so compare it as XML |
| `expected/shipment/build/actual_shipment-03_build_response.json` | shipment-03 | TestBuildInboundShipment response for delivery 0080018974 (STO 4500022899, the new STO), pasted 2026-11-24; the request was not pasted, the test sends {"vbeln":"0080018974"} |
| `samples/plan/create/actual_plan-23_queue_message.xml` | plan-23-testinbound | TestInboundPlan (Flow 7 to Flow 3) for STO 4500022899, the new STO: the message Flow 3 sends to the plan queue, pasted 2026-11-24; pretty-printed by the Monitor view, so compare it as XML |
| `samples/plan/create/actual_plan-22_queue_message.xml` | plan-22-testbuild | TestInboundPlan (Flow 7 to Flow 3) for STO 4500022898: the message Flow 3 sends to the plan queue, pasted 2026-11-24; pretty-printed by the Monitor view, so compare it as XML |
| `samples/plan/build/actual_plan-22_build_request.json` | plan-22-testbuild | TestBuildInboundPlan request, STO 4500022898, pasted 2026-11-24 |
| `expected/plan/build/actual_plan-22_build_response.json` | plan-22-testbuild | TestBuildInboundPlan response, STO 4500022898, pasted 2026-11-24 |
| `samples/shipment/build/actual_shipment-01b_build_request.json` | shipment-01b | TestBuildInboundShipment request, pasted 2026-11-23 |
| `expected/shipment/build/actual_shipment-01b_build_response.json` | shipment-01b | TestBuildInboundShipment response, pasted 2026-11-23 |

## Notes

- The end of `_source/AttachmentLogs.txt` (after a line of `===`) holds the raw SAP responses of the plan-24 and shipment-04 Build reads. The extractor stops at that line. The same 17 responses are saved as their own pasted files (`actual_plan-24_rfc_*`, `actual_shipment-04_rfc_*`); a check against the log text found them identical apart from whitespace.
- STO 4500022899 (created 2026-11-24 by BAPI_PO_CREATE1, pasted as `samples/postman/actual_create-sto-4500022899_response.xml`; the STO of the earlier plan-22 runs, 4500022898, had issues, so the next runs used this one): doc type UB, purchasing org 1000, supplying plant 1300, one item 00010 TG60 5.000 ST item category 7 on plant 1200, schedule line delivery date 2026-12-04, ship-to customer 0000001187, no header texts.
- shipment-02 (log scenario 2, delivery 0080018973) was captured with a temporary tenant change to Flow 4 `dimUnitMap`: `M=METER:100` instead of the shipped `M=CENTIMETER:100`, to force the Amazon 400 (`Unsupported dimension unit: METER`). The METER payload is therefore not normal behaviour. The shipment-02 test sets that value for this one case; every other test uses the shipped parameter values.
- plan-05 (log scenario 9, STO 4500022893): Amazon returned code `ResourceExists` with the message "The resource is currently being processed..." on the confirm URL. The flow classifies by the code (class F). Kept as recorded.
- The `PlanIDoc` attachment of BuildInboundPlanIDoc holds an RFC_READ_TABLE response (T001W), not the IDoc; it is used as the T001W mock.
