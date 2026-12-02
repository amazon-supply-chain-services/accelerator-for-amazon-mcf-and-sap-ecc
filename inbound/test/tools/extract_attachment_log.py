#!/usr/bin/env python3
"""Split the tenant attachment log into test fixtures.

Usage: python3 tools/extract_attachment_log.py            (run from inbound/test/)

Input   _source/AttachmentLogs.txt (git-ignored: it holds live access tokens)
        Structure: '###' starts a scenario, '##' a flow, '#' an attachment (CPI MPL attachment title).
Output  _source/extracted/      every attachment as its own file, for review (git-ignored)
        samples/, expected/     the attachments the tests use, named actual_<scenario>_<what>.<ext>
        SOURCES.md              where every actual_ file came from (log lines, scenario, flow, attachment, redaction)

actual_ files are verbatim apart from the redaction listed in SOURCES.md. Attachments that are not mapped below
(HTTP request and response headers, stack traces) are not copied, so the access tokens in the request headers never leave _source/.
"""
import os, re, sys

TEST = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(TEST, '_source', 'AttachmentLogs.txt')
RAW = os.path.join(TEST, '_source', 'extracted')

# (log scenario number, flow, attachment title, occurrence of that flow+attachment inside the scenario) -> fixture path
# Log scenarios: 1 happy path (plan + shipment), 2 shipment 400, 3 plan CV then REPROCESS, 4 to 8 Postman, 9 plan 409, 10 to 13 emails.
MAP = {
    # 1  happy path, STO 4500022887 and delivery 0080018970
    (1, 'BuildInboundPlanIDoc', 'PlanIDoc', 1): 'samples/plan/build/actual_plan-01_rfc_t001w_response.xml',
    (1, 'SubmitInboundPlan', 'IncomingIDoc', 1): 'samples/plan/submit/actual_plan-01_incoming_idoc.xml',
    (1, 'SubmitInboundPlan', 'CreatePlanPayload', 1): 'expected/plan/submit/actual_plan-01_create_plan_payload.json',
    (1, 'SubmitInboundPlan', 'CreatePlanResponse', 1): 'samples/plan/submit/actual_plan-01_create_plan_response.json',
    (1, 'SubmitInboundPlan', 'SAPWritePlanId', 1): 'expected/plan/submit/actual_plan-01_sap_write_plan_id.xml',
    (1, 'ReadInboundPlansFromQueue', 'PlanQueueIncoming', 1): 'samples/plan/queue/actual_plan-01_queue_message.xml',
    (1, 'PollInboundPlan', 'GetInboundPlanResponse_4500022887', 1): 'samples/plan/getandconfirm/actual_plan-01_get_inbound_plan_response_1.json',
    (1, 'PollInboundPlan', 'GetInboundPlanResponse_4500022887', 2): 'samples/plan/getandconfirm/actual_plan-01_get_inbound_plan_response_2.json',
    (1, 'PollInboundPlan', 'SAPWrite_4500022887', 1): 'expected/plan/getandconfirm/actual_plan-01_sap_write_complete.xml',
    (1, 'BuildInboundShipmentIDoc', 'DeliveryIDoc', 1): 'expected/shipment/build/actual_shipment-01_delivery_idoc.xml',
    (1, 'SubmitInboundShipment', 'IncomingIDoc', 1): 'samples/shipment/submit/actual_shipment-01_incoming_idoc.xml',
    (1, 'SubmitInboundShipment', 'CreateShipmentPayload', 1): 'expected/shipment/submit/actual_shipment-01_create_shipment_payload.json',
    (1, 'SubmitInboundShipment', 'CreateShipmentResponse', 1): 'samples/shipment/submit/actual_shipment-01_create_shipment_response.json',
    (1, 'SubmitInboundShipment', 'SAPWriteShipmentId', 1): 'expected/shipment/submit/actual_shipment-01_sap_write_shipment_id.xml',
    (1, 'ReadInboundShipmentsFromQueue', 'ShipmentQueueIncoming', 1): 'samples/shipment/queue/actual_shipment-01_queue_message.xml',
    (1, 'PollInboundShipment', 'GetInboundShipmentResponse_0080018970', 1): 'samples/shipment/get/actual_shipment-01_get_inbound_shipment_response.json',
    (1, 'PollInboundShipment', 'SAPWriteStatus_0080018970', 1): 'expected/shipment/get/actual_shipment-01_sap_write_status.xml',
    (1, 'PollInboundShipment', 'SAPWriteAction_0080018970', 1): 'expected/shipment/get/actual_shipment-01_sap_write_action.xml',
    # 2  shipment create 400, delivery 0080018973
    (2, 'SubmitInboundShipment', 'IncomingIDoc', 1): 'samples/shipment/submit/actual_shipment-02_incoming_idoc.xml',
    (2, 'SubmitInboundShipment', 'CreateShipmentPayload', 1): 'expected/shipment/submit/actual_shipment-02_create_shipment_payload.json',
    (2, 'SubmitInboundShipment', 'HTTP_Receiver_Adapter_Response_Body', 1): 'samples/shipment/submit/actual_shipment-02_error_response_body.json',
    (2, 'SubmitInboundShipment', 'Exception Message', 1): 'samples/shipment/submit/actual_shipment-02_exception_message.txt',
    (2, 'SubmitInboundShipment', 'HTTP_Receiver_Adapter_Request_Headers', 1): 'samples/shipment/submit/actual_shipment-02_http_request_headers.txt',
    (2, 'SubmitInboundShipment', 'HTTP_Receiver_Adapter_Response_Headers', 1): 'samples/shipment/submit/actual_shipment-02_http_response_headers.txt',
    (2, 'SubmitInboundShipment', 'Exception Cause', 1): 'samples/shipment/submit/actual_shipment-02_exception_cause.txt',
    (2, 'SubmitInboundShipment', 'Stacktrace', 1): 'samples/shipment/submit/actual_shipment-02_stacktrace.txt',
    (2, 'SubmitInboundShipment', 'SAPWriteStatus', 1): 'expected/shipment/submit/actual_shipment-02_sap_write_status.xml',
    (2, 'SubmitInboundShipment', 'SAPWriteAction', 1): 'expected/shipment/submit/actual_shipment-02_sap_write_action.xml',
    (2, 'SubmitInboundShipment', 'ShipmentRejected', 1): 'expected/shipment/submit/actual_shipment-02_dlq_facts.txt',
    (2, 'ReadInboundShipmentsFromQueue', 'ShipmentQueueIncoming', 1): 'samples/shipment/queue/actual_shipment-02_queue_message.xml',
    # 3  plan: constraint violation (plan-02), not qualified (plan-04), REPROCESS to COMPLETE (plan-03), STO 4500022894
    (3, 'SubmitInboundPlan', 'IncomingIDoc', 1): 'samples/plan/submit/actual_plan-02_incoming_idoc.xml',
    (3, 'SubmitInboundPlan', 'CreatePlanPayload', 1): 'expected/plan/submit/actual_plan-02_create_plan_payload.json',
    (3, 'SubmitInboundPlan', 'CreatePlanResponse', 1): 'samples/plan/submit/actual_plan-02_create_plan_response.json',
    (3, 'SubmitInboundPlan', 'SAPWritePlanId', 1): 'expected/plan/submit/actual_plan-02_sap_write_plan_id.xml',
    (3, 'ReadInboundPlansFromQueue', 'PlanQueueIncoming', 1): 'samples/plan/queue/actual_plan-02_queue_message.xml',
    (3, 'BuildInboundPlanIDoc', 'PlanIDoc', 1): 'samples/plan/build/actual_plan-04_rfc_t001w_response.xml',
    (3, 'CreateInboundPlanFromSTO', 'NotQualified', 1): 'expected/plan/build/actual_plan-04_build_response.json',
    (3, 'PollInboundPlan', 'GetInboundPlanResponse_4500022894', 1): 'samples/plan/getandconfirm/actual_plan-02_get_inbound_plan_response.json',
    (3, 'PollInboundPlan', 'SAPWrite_4500022894', 1): 'expected/plan/getandconfirm/actual_plan-02_sap_write_failure.xml',
    (3, 'BuildInboundPlanIDoc', 'PlanIDoc', 2): 'samples/plan/build/actual_plan-03_rfc_t001w_response.xml',
    (3, 'SubmitInboundPlan', 'IncomingIDoc', 2): 'samples/plan/submit/actual_plan-03_incoming_idoc.xml',
    (3, 'SubmitInboundPlan', 'UpdatePlanPayload', 1): 'expected/plan/submit/actual_plan-03_update_plan_payload.json',
    (3, 'SubmitInboundPlan', 'UpdatePlanResponse', 1): 'samples/plan/submit/actual_plan-03_update_plan_response.json',
    (3, 'ReadInboundPlansFromQueue', 'PlanQueueIncoming', 2): 'samples/plan/queue/actual_plan-03_queue_message.xml',
    (3, 'PollInboundPlan', 'GetInboundPlanResponse_4500022894', 2): 'samples/plan/getandconfirm/actual_plan-03_get_inbound_plan_response_1.json',
    (3, 'PollInboundPlan', 'GetInboundPlanResponse_4500022894', 3): 'samples/plan/getandconfirm/actual_plan-03_get_inbound_plan_response_2.json',
    (3, 'PollInboundPlan', 'ConfirmPlanResponse_4500022894', 1): 'samples/plan/getandconfirm/actual_plan-03_confirm_plan_response.json',
    (3, 'PollInboundPlan', 'GetInboundPlanResponse_4500022894', 4): 'samples/plan/getandconfirm/actual_plan-03_get_inbound_plan_response_3.json',
    (3, 'PollInboundPlan', 'SAPWrite_4500022894', 2): 'expected/plan/getandconfirm/actual_plan-03_sap_write_complete.xml',
    # 4 to 8  Postman requests (live setup in SAP and the Flow 6 pushes)
    (4, '', '', 1): 'samples/postman/actual_create-sto.xml',
    (5, '', '', 1): 'samples/postman/actual_push-plan-idoc.xml',
    (6, '', '', 1): 'samples/postman/actual_push-delivery-idoc.xml',
    (7, '', '', 1): 'samples/postman/actual_reset-sto-f01-reprocess.xml',
    (8, '', '', 1): 'samples/postman/actual_create-delivery-from-sto.xml',
    # 9  plan 409 ResourceExists, STO 4500022893
    (9, 'SubmitInboundPlan', 'IncomingIDoc', 1): 'samples/plan/submit/actual_plan-05_incoming_idoc.xml',
    (9, 'SubmitInboundPlan', 'CreatePlanPayload', 1): 'expected/plan/submit/actual_plan-05_create_plan_payload.json',
    (9, 'SubmitInboundPlan', 'HTTP_Receiver_Adapter_Response_Body', 1): 'samples/plan/submit/actual_plan-05_error_response_body.json',
    (9, 'SubmitInboundPlan', 'Exception Message', 1): 'samples/plan/submit/actual_plan-05_exception_message.txt',
    (9, 'SubmitInboundPlan', 'HTTP_Receiver_Adapter_Request_Headers', 1): 'samples/plan/submit/actual_plan-05_http_request_headers.txt',
    (9, 'SubmitInboundPlan', 'HTTP_Receiver_Adapter_Response_Headers', 1): 'samples/plan/submit/actual_plan-05_http_response_headers.txt',
    (9, 'SubmitInboundPlan', 'Exception Cause', 1): 'samples/plan/submit/actual_plan-05_exception_cause.txt',
    (9, 'SubmitInboundPlan', 'Stacktrace', 1): 'samples/plan/submit/actual_plan-05_stacktrace.txt',
    (9, 'SubmitInboundPlan', 'SAPWriteFailure', 1): 'expected/plan/submit/actual_plan-05_sap_write_failure.xml',
    (9, 'SubmitInboundPlan', 'PlanRejected', 1): 'expected/plan/submit/actual_plan-05_dlq_facts.txt',
    # 10 to 13  the alert emails as received (subject and body)
    (10, '', '', 1): 'expected/plan/getandconfirm/actual_plan-02_email_sto-4500022895.txt',
    (11, '', '', 1): 'expected/plan/getandconfirm/actual_plan-02_email.txt',
    (12, '', '', 1): 'expected/plan/submit/actual_plan-05_email.txt',
    (13, '', '', 1): 'expected/shipment/submit/actual_shipment-02_email.txt',
}

SCENARIO_OF_LOG = {1: 'plan-01 + shipment-01', 2: 'shipment-02', 3: 'plan-02, plan-04, plan-03', 4: 'postman', 5: 'postman', 6: 'postman',
                   7: 'postman', 8: 'postman', 9: 'plan-05', 10: 'plan-02 (STO 4500022895)', 11: 'plan-02', 12: 'plan-05', 13: 'shipment-02'}

# actual_ files that did not come from the log (pasted from a tenant run); listed in SOURCES.md, never written by this tool
PASTED = [
    # ---- ISN, revised logs of 2026-11-24 (they replace the first ISN pastes of the same day)
    # isn-01: happy path, delivery 0080018967 on STO 4500022882, NotificationId ...ad45015, material document 5000001841
    ('samples/isn/receive/actual_isn-01_incoming_notification.json', 'isn-01',
     'ISN R3 Trace "#ISNIncoming", happy path: delivery 0080018967 (STO 4500022882), NotificationId 00482a49-...ad45015, dedup key T32H6Z4SJTTGIARNNEBK; revised log pasted 2026-11-24'),
    ('expected/isn/process/actual_isn-01_duplicate_check_attachment.txt', 'isn-01',
     'ISNDuplicateCheck attachment of the happy-path run, pasted 2026-11-24: key T32H6Z4SJTTGIARNNEBK, Duplicate false; the headers after the Data Store Get on a miss include SAP_ApplicationID (the header set by computeDedupKey) and SAP_DataStoreEntryFound'),
    ('expected/isn/process/actual_isn-01_delivery_request.xml', 'isn-01',
     'ISN R3 Trace "DeliveryRequest" (BAPI_DELIVERY_GETLIST) for delivery 0080018967, revised log pasted 2026-11-24'),
    ('samples/isn/process/actual_isn-01_delivery_response.xml', 'isn-01',
     'ISN R3 Trace "#DeliveryResponse" (BAPI_DELIVERY_GETLIST) for delivery 0080018967, revised log pasted 2026-11-24: header WERKS 1200, one item NLN TG60 5.000 ST plant 1300, VGBEL 4500022882, document flow Q and R rows only (no shipment or HU rows), ET_HU_HEADER empty'),
    ('expected/isn/process/actual_isn-01_goods_receipt_request.xml', 'isn-01',
     'ISN R3 Trace "#GoodsReceiptRequest" (BAPI_GOODSMVT_CREATE), revised log pasted 2026-11-24: PSTNG_DATE 20261124 (the day of the run), DOC_DATE 20261103, REF_DOC_NO 0080018967, PO 4500022882 item 00010'),
    ('samples/isn/process/actual_isn-01_goods_receipt_response.xml', 'isn-01',
     'ISN R3 Trace "#GoodsReceiptResponse", revised log pasted 2026-11-24: MAT_DOC 5000001841, year 2026, RETURN empty'),
    # isn-02: functional rejection, delivery 0080018971 (STO 4500022890), NotificationId ...ad45015, sent to the DLQ
    ('samples/isn/receive/actual_isn-02_incoming_notification_rejected.json', 'isn-02-rejected',
     'ISN R3 Trace "#ISNRejected" (the notification parked in the DLQ), delivery 0080018971, NotificationId 00482a49-...ad45015, pasted 2026-11-24; it is the notification of the rejected run'),
    ('expected/isn/process/actual_isn-02_duplicate_check_attachment.txt', 'isn-02-rejected',
     'ISNDuplicateCheck attachment of the rejected run, pasted 2026-11-24: key T32H6Z4SJTTGIARNNEBK, Duplicate false (the same text as the happy-path attachment: the two notifications share NotificationId and updatedTime)'),
    ('expected/isn/process/actual_isn-02_delivery_request.xml', 'isn-02-rejected',
     'BAPI_DELIVERY_GETLIST request for delivery 0080018971, from the first ISN paste of 2026-11-24 (the 014 run of the same delivery); the rejected run\'s own GETLIST logs were not pasted, so these reads stand in for them'),
    ('samples/isn/process/actual_isn-02_delivery_response.xml', 'isn-02-rejected',
     'BAPI_DELIVERY_GETLIST response for delivery 0080018971 (STO 4500022890), from the first ISN paste of 2026-11-24 (the 014 run); stands in for the rejected run\'s GETLIST response, which was not pasted: header WERKS 1200, one item NLN TG60 5.000 ST plant 1300, document flow with shipment, HU, Q and R rows'),
    ('expected/isn/process/actual_isn-02_goods_receipt_request_rejected.xml', 'isn-02-rejected',
     'ISN R3 Trace "GoodsReceiptRequest" of the run SAP rejected, pasted 2026-11-24 (the request of the response in actual_isn-02_goods_receipt_response_rejected.xml); delivery 0080018971, PO 4500022890'),
    ('samples/isn/process/actual_isn-02_goods_receipt_response_rejected.xml', 'isn-02-rejected',
     'ISN R3 Trace "GoodsReceiptResponse" of the rejected run, pasted 2026-11-24 and again in the revised logs (the same text): delivery 0080018971, STO 4500022890, same item as isn-01; MAT_DOC empty, DOC_YEAR 0000, one E row M7/022 "PU Withdrawn qty exceeded by 5 PC : TG60 1200 0002"'),
    ('expected/isn/process/actual_isn-02_rejection_email.txt', 'isn-02-rejected',
     'The rejection email as received in the mailbox for this run (subject "[UIB ISN] Notification rejected: delivery 0080018971"), pasted 2026-11-24 with the mail client\'s header lines; sent by the tenant, so it also shows the Mail receiver and the alias worked'),
    # isn-03: duplicate, delivery 0080018971, NotificationId ...ad45014, dedup key 3VRI64BOTNYDLM5PWMON
    ('samples/isn/receive/actual_isn-03_incoming_notification_duplicate.json', 'isn-03-duplicate',
     'ISN R3 Trace "ISNIncoming" of the first run of notification ...ad45014 (delivery 0080018971) and of its second run that the dedup stopped (the same text), from the first ISN paste of 2026-11-24'),
    ('expected/isn/process/actual_isn-03_dedup_entry.json', 'isn-03-duplicate',
     'Content of the ISN_DEDUP Data Store entry written by the first run of notification ...ad45014 (entry id 3VRI64BOTNYDLM5PWMON; shown in Monitor, Manage Stores), pasted 2026-11-24'),
    ('samples/isn/process/actual_isn-03_first_run_goods_receipt_response.xml', 'isn-03-duplicate',
     'BAPI_GOODSMVT_CREATE response of the first run of notification ...ad45014 (delivery 0080018971), from the first ISN paste of 2026-11-24: MAT_DOC 5000001840, year 2026, RETURN empty; the material document the dedup entry holds'),
    ('expected/isn/process/actual_isn-03_duplicate_check_attachment.txt', 'isn-03-duplicate',
     'ISNDuplicateCheck attachment of the second run, revised log pasted 2026-11-24: key 3VRI64BOTNYDLM5PWMON, Duplicate true, stored entry returned true; headers after the Get include SAP_ApplicationID, SAP_DataStoreCreatedAt, SAP_DataStoreEntryFound, SAP_DataStoreExpiresAt'),
    ('expected/isn/process/actual_isn-03_r3_last_error.txt', 'isn-03-duplicate',
     'R3 Last Error of the duplicate run, pasted 2026-11-24: javax.script.ScriptException ... IllegalStateException: Duplicate notification rejected: ... line 63 in checkDuplicate.groovy'),
    ('expected/isn/process/actual_isn-03_r3_exception_message.txt', 'isn-03-duplicate',
     'R3 "Exception Message" of the duplicate run, pasted 2026-11-24'),
    ('expected/isn/process/actual_isn-03_r3_exception_cause.txt', 'isn-03-duplicate',
     'R3 "Exception Cause" of the duplicate run, pasted 2026-11-24 (the same text as the message)'),
    ('expected/isn/process/actual_isn-03_r3_stacktrace.txt', 'isn-03-duplicate',
     'R3 "Stacktrace" of the duplicate run, pasted 2026-11-24: the JMS listener (R2) calls R3 over ProcessDirect, and the exception starts at checkDuplicate.groovy line 63'),
    ('expected/isn/process/actual_isn-03_r2_exception_message.txt', 'isn-03-duplicate',
     'R2 "Exception Message" of the same duplicate run, pasted 2026-11-24 (R2\'s cause and trace were stated to be the same as R3\'s and were not pasted): the text R3 threw reaches R2 unchanged'),
] + [('samples/plan/getandconfirm/actual_plan-26_getandconfirm_payload_%d.xml' % i, 'plan-26-getandconfirm',
      'GetAndConfirmInboundPlan Trace, STO 4500022904: payload %d of 4 pasted 2026-11-24 (the step each belongs to was not stated); the <messages> wrapper with the one entry, the same text as the Poller Select response' % i)
     for i in (1, 2, 3, 4)] + [
    ('samples/plan/poll/actual_plan-26_select_response.xml', 'plan-26-poller',
     'PollInboundPlan Trace, STO 4500022904 (plan id 37b35515-c868-469b-90ba-3544e7aebaa4): the Data Store Select response, pasted 2026-11-24'),
    ('samples/plan/poll/actual_plan-26_poller_end_payload.xml', 'plan-26-poller',
     'PollInboundPlan Trace, STO 4500022904: the payload at the end of the Poller run ("this is the end"), pasted 2026-11-24; the same text as the Select response'),
    ('samples/plan/getandconfirm/actual_plan-26_bapi_po_change_response_complete.xml', 'plan-26-poller',
     'Trace "Message before Step" payload, STO 4500022904: the BAPI_PO_CHANGE response after the COMPLETE write (S 06/023 "S.T.O 4500022904 changed"), pasted 2026-11-24; the Header and Exchange Properties tabs were not pasted; whitespace in VALUEPART1 as the Trace view shows it'),
    ('samples/plan/poll/actual_plan-25_select_response.xml', 'plan-25-poll-entry',
     'PollInboundPlan, Data Store Select response for STO 4500022903 (plan id fcdb6f47-a553-4cbb-b834-aa598cf2e0e3), pasted 2026-11-24: the <messages> wrapper with one <message id> entry; what the General Splitter hands to the per-entry flow is not recorded'),
    ('expected/shipment/submit/actual_shipment-05_sap_write_shipment_id.xml', 'shipment-05',
     'RFC_SAVE_TEXT request of the 0003 shipment id write for delivery 0080018976 (shipment id d15e8b8e-9bf8-4563-8cc3-759f07963421), pasted 2026-11-24'),
    ('samples/shipment/submit/actual_shipment-05_rfc_save_text_response.xml', 'shipment-05',
     'RFC_SAVE_TEXT response to that write, pasted 2026-11-24: MESSAGES empty, the saved text line echoed with MANDT 800 and COUNTER 000'),
    ('samples/postman/actual_create-sto-4500022899_response.xml', 'plan-23',
     'BAPI_PO_CREATE1 response that created STO 4500022899 (the new STO of plan-23 and shipment-03), pasted 2026-11-24'),
    ('samples/plan/create/actual_plan-22_testinbound_request.json', 'plan-22-testbuild',
     'TestInboundPlan request for STO 4500022898, pasted 2026-11-24'),
    ('samples/common/actual_bapi_po_change_response_po_locked.xml', 'bapi-po-change-po-locked',
     'BAPI_PO_CHANGE response for STO 4500022895 while user TESTUSR had it open in ME22N, pasted 2026-11-24: one E row (ME/006 "User TESTUSR already processing Purchase order 4500022895"); the header fields are empty and the request texts are echoed'),
    ('samples/common/actual_bapi_po_change_response_unknown_text_type.xml', 'bapi-po-change-unknown-text-type',
     'BAPI_PO_CHANGE response for STO 4500022894, pasted 2026-11-24 as "PO Change Error": a write with text type F99 (which does not exist) did not error. RETURN holds one S row (06/022 "No data changed") and one W row (MMPUR_BASE/004 "Text type F99 does not exist - entry will be ignored"); no E row'),
    ('samples/plan/create/actual_plan-24_queue_message.xml', 'plan-24-testbuild',
     'TestInboundPlan (Flow 7 to Flow 3) for STO 4500022901, the STO of the recorded plan-24 SAP reads: the message Flow 3 sends to the plan queue, pasted 2026-11-24; pretty-printed by the Monitor view, so compare it as XML'),
    ('samples/shipment/create/actual_shipment-04_queue_message.xml', 'shipment-04-testbuild',
     'TestInboundShipment (Flow 7 to Flow 3) for delivery 0080018975, the delivery of the recorded shipment-04 SAP reads: the message Flow 3 sends to the shipment queue, pasted 2026-11-24; pretty-printed by the Monitor view, so compare it as XML'),
] + [('samples/shipment/build/actual_shipment-04_rfc_%s_response.xml' % t, 'shipment-04-testbuild',
      'BuildInboundShipmentIDoc, SAP response to the %s read, delivery 0080018975 on STO 4500022901, pasted 2026-11-24 (Trace of a TestBuildInboundShipment run); whitespace as pasted' % w)
     for t, w in [('read_text_delivery', 'RFC_READ_TEXT 0001/0003 of the delivery'), ('getlist', 'BAPI_DELIVERY_GETLIST'), ('ekpo', 'EKPO'),
                  ('read_text_plan', 'RFC_READ_TEXT F01/F02 of the STO'), ('vekp', 'VEKP'), ('vttk', 'VTTK'), ('lfa1', 'LFA1'), ('vepo', 'VEPO (no rows)'),
                  ('t001w', 'T001W supplying plant 1300'), ('adrc', 'ADRC')]] + [('samples/plan/build/actual_plan-24_rfc_%s_response.xml' % t, 'plan-24-testbuild',
      'BuildInboundPlanIDoc, SAP response to the %s read, STO 4500022901, pasted 2026-11-24 (Trace of a TestBuildInboundPlan run); whitespace as pasted' % w)
     for t, w in [('ekko', 'EKKO'), ('ekpo', 'EKPO'), ('eket', 'EKET'), ('read_text', 'RFC_READ_TEXT F01/F02'),
                  ('t001w_supplying', 'T001W supplying plant 1300'), ('adrc', 'ADRC'), ('t001w_receiving', 'T001W receiving plant 1200')]] + [
    ('samples/shipment/create/actual_shipment-03_queue_message.xml', 'shipment-03',
     'TestInboundShipment (Flow 7 to Flow 3) for delivery 0080018974: the message Flow 3 sends to the shipment queue, pasted 2026-11-24; pretty-printed by the Monitor view, so compare it as XML'),
    ('expected/shipment/build/actual_shipment-03_build_response.json', 'shipment-03',
     'TestBuildInboundShipment response for delivery 0080018974 (STO 4500022899, the new STO), pasted 2026-11-24; the request was not pasted, the test sends {"vbeln":"0080018974"}'),
    ('samples/plan/create/actual_plan-23_queue_message.xml', 'plan-23-testinbound',
     'TestInboundPlan (Flow 7 to Flow 3) for STO 4500022899, the new STO: the message Flow 3 sends to the plan queue, pasted 2026-11-24; pretty-printed by the Monitor view, so compare it as XML'),
    ('samples/plan/create/actual_plan-22_queue_message.xml', 'plan-22-testbuild',
     'TestInboundPlan (Flow 7 to Flow 3) for STO 4500022898: the message Flow 3 sends to the plan queue, pasted 2026-11-24; pretty-printed by the Monitor view, so compare it as XML'),
    ('samples/plan/build/actual_plan-22_build_request.json', 'plan-22-testbuild', 'TestBuildInboundPlan request, STO 4500022898, pasted 2026-11-24'),
    ('expected/plan/build/actual_plan-22_build_response.json', 'plan-22-testbuild', 'TestBuildInboundPlan response, STO 4500022898, pasted 2026-11-24'),
    ('samples/shipment/build/actual_shipment-01b_build_request.json', 'shipment-01b', 'TestBuildInboundShipment request, pasted 2026-11-23'),
    ('expected/shipment/build/actual_shipment-01b_build_response.json', 'shipment-01b', 'TestBuildInboundShipment response, pasted 2026-11-23'),
]

# Facts about how a capture was made that a reader needs before using it
NOTES = [
    'The end of `_source/AttachmentLogs.txt` (after a line of `===`) holds the raw SAP responses of the plan-24 and shipment-04 Build reads. The extractor stops at that line. '
    'The same 17 responses are saved as their own pasted files (`actual_plan-24_rfc_*`, `actual_shipment-04_rfc_*`); a check against the log text found them identical apart from whitespace.',
    'STO 4500022899 (created 2026-11-24 by BAPI_PO_CREATE1, pasted as `samples/postman/actual_create-sto-4500022899_response.xml`; the STO of the earlier plan-22 runs, 4500022898, had issues, so the next runs used this one): '
    'doc type UB, purchasing org 1000, supplying plant 1300, one item 00010 TG60 5.000 ST item category 7 on plant 1200, schedule line delivery date 2026-12-04, '
    'ship-to customer 0000001187, no header texts.',
    'shipment-02 (log scenario 2, delivery 0080018973) was captured with a temporary tenant change to Flow 4 `dimUnitMap`: '
    '`M=METER:100` instead of the shipped `M=CENTIMETER:100`, to force the Amazon 400 (`Unsupported dimension unit: METER`). '
    'The METER payload is therefore not normal behaviour. The shipment-02 test sets that value for this one case; every other test '
    'uses the shipped parameter values.',
    'plan-05 (log scenario 9, STO 4500022893): Amazon returned code `ResourceExists` with the message "The resource is currently being '
    'processed..." on the confirm URL. The flow classifies by the code (class F). Kept as recorded.',
    'The `PlanIDoc` attachment of BuildInboundPlanIDoc holds an RFC_READ_TABLE response (T001W), not the IDoc; it is used as the T001W mock.',
]

TOKEN = re.compile(r'Atza\|[A-Za-z0-9_\-|=+/]+')
EMAIL = re.compile(r'[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}')
MAIL_UI = {'Inbox', 'to me'}   # Gmail screen text around the message, not part of the mail
MAIL_TIME = re.compile(r'^\d{1,2}:\d{2}[\s\u202f\u00a0]*(AM|PM)\b')
SPLIT = re.compile(r'^and response\s*$', re.M)   # Postman captures: the request, a line 'and response', then the response


def outputs(target, text):
    """[(path, body)]: a Postman capture becomes <name>_request and <name>_response; a leading '--' separator line is dropped."""
    text = re.sub(r'\A--\n', '', text)
    if '/postman/' in target and SPLIT.search(text):
        req, resp = SPLIT.split(text, 1)
        base, ext = os.path.splitext(target)
        return [(base + '_request' + ext, req.strip()), (base + '_response' + ext, resp.strip())]
    return [(target, text)]


def parse(lines):
    """Yield (scenario_no, scenario_title, flow, attachment, first_line, last_line, text)."""
    sc_no, sc, flow, att, start, buf = 0, '', '', None, 0, []

    def emit():
        text = '\n'.join(buf).strip('\n')
        if att is not None and text.strip():
            return [(sc_no, sc, flow, att, start, start + len(buf) - 1, text)]
        return []

    out = []
    for i, line in enumerate(lines, 1):
        if line.startswith('###'):
            out += emit()
            sc_no, sc, flow, att, start, buf = sc_no + 1, line[3:].strip(), '', '', i + 1, []
        elif line.startswith('##'):
            out += emit()
            flow, att, start, buf = re.sub(r'\s*\(.*\)$', '', line[2:].strip()), None, i + 1, []
        elif line.startswith('#') and not line.startswith('#!'):
            out += emit()
            att, start, buf = line[1:].strip(), i + 1, []
        else:
            buf.append(line)
    out += emit()
    return out


def clean_email(text):
    lines = text.split('\n')
    keep = [l for l in lines if l.strip() not in MAIL_UI and not MAIL_TIME.match(l.strip())
            and not EMAIL.fullmatch(l.strip())]
    return '\n'.join(keep).strip('\n')


def redact(text):
    notes = []
    t, n = TOKEN.subn('<REDACTED_ACCESS_TOKEN>', text)
    if n:
        notes.append('%d access token(s)' % n)
    t, n = EMAIL.subn('<EMAIL>', t)
    if n:
        notes.append('%d email address(es)' % n)
    return t, notes


def slug(s):
    return re.sub(r'[^A-Za-z0-9]+', '-', s).strip('-')[:60] or 'body'


def main():
    if not os.path.isfile(SRC):
        sys.exit('missing ' + SRC)
    raw = open(SRC, encoding='utf-8').read()
    # AttachmentLogs.txt may end with raw SAP responses appended after a line of '===' (the Build reads of plan-24 and shipment-04). They are
    # saved as their own pasted files (see PASTED); the structured log, and its last attachment (the email), end at that line.
    raw = re.split(r'\n===\s*\n', raw, maxsplit=1)[0] + '\n'
    lines = raw.split('\n')
    parts = parse(lines)
    seen, used, manifest = {}, set(), []
    for sc_no, sc, flow, att, a, b, text in parts:
        key = (sc_no, flow, att)
        seen[key] = seen.get(key, 0) + 1
        n = seen[key]
        raw = os.path.join(RAW, '%02d_%s' % (sc_no, slug(sc)), slug(flow) if flow else '_', '%02d_%s.txt' % (n, slug(att)))
        os.makedirs(os.path.dirname(raw), exist_ok=True)
        open(raw, 'w', encoding='utf-8').write(text + '\n')
        target = MAP.get((sc_no, flow, att, n))
        if not target:
            continue
        used.add((sc_no, flow, att, n))
        body = clean_email(text) if sc_no >= 10 else text
        body, notes = redact(body)
        extra = (['Gmail screen text removed'] if sc_no >= 10 else [])
        for out, part in outputs(target, body):
            if out.endswith('.json') or out.endswith('.xml'):
                part = part.strip()
            path = os.path.join(TEST, out)
            os.makedirs(os.path.dirname(path), exist_ok=True)
            open(path, 'w', encoding='utf-8').write(part + '\n')
            split = ['split from one capture'] if out != target else []
            manifest.append((out, sc_no, SCENARIO_OF_LOG.get(sc_no, ''), flow or '(scenario body)', att or '(none)', a, b,
                             ', '.join(notes + extra + split) or 'none'))
    missing = sorted(set(MAP) - used, key=str)
    if missing:
        sys.exit('mapped attachments not found in the log: %s' % missing)
    with open(os.path.join(TEST, 'SOURCES.md'), 'w', encoding='utf-8') as f:
        f.write('# Fixture sources\n\n')
        f.write('Every `actual_` file was copied from the tenant attachment log by `tools/extract_attachment_log.py`. The content is verbatim\n')
        f.write('apart from the redaction in the last column. Files named `synth_` are written by hand and are not listed here; each\n')
        f.write('test that uses one says what it was derived from.\n\n')
        f.write('| File | Log scenario | Test scenario | Flow | Attachment | Log lines | Redaction |\n|---|---|---|---|---|---|---|\n')
        for m in sorted(manifest):
            f.write('| `%s` | %d | %s | %s | %s | %d-%d | %s |\n' % m)
        f.write('\n## Pasted from a tenant run (not in the log)\n\n| File | Test scenario | Source |\n|---|---|---|\n')
        for p, sc, note in PASTED:
            assert os.path.isfile(os.path.join(TEST, p)), 'missing pasted fixture ' + p
            f.write('| `%s` | %s | %s |\n' % (p, sc, note))
        f.write('\n## Notes\n\n')
        for n in NOTES:
            f.write('- %s\n' % n)
    print('%d attachments split to _source/extracted/, %d fixtures written, SOURCES.md updated' % (len(parts), len(manifest)))


if __name__ == '__main__':
    main()
