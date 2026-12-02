#!/usr/bin/env python3
"""Write SOURCES.md: where every actual_ fixture came from.

Usage: python3 tools/write_sources.py            (run from inventory/test/)

The ICE logs were pasted from Monitor one attachment at a time (2026-11-25), each into its own file; there is no raw log file to split.
This list is the record. Every file named here must exist, and DataConsistencyTest fails when an actual_ file is not listed.
The text is verbatim apart from the note in the last column: the paste of a Monitor attachment carries a one-space indent on every line
(the Monitor view), which was removed.
"""
import os, sys

TEST = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# scenario ids: ice-01 happy path, ice-02 duplicate event, ice-03 no Value Mapping entry, ice-04 SAP rejects the goods movement
PASTED = [
    # ---- ice-01 happy path: ChangeId ...ad556, SKU TG60, material document 4900000121/2026
    ('samples/ice/process/actual_ice-01_incoming_event.json', 'ice-01-happy', 'R3', 'ICEIncoming',
     'the event as R3 received it (Amazon event, version 2026-06-01); ChangeId a0c5ce82d66e0d32079fbc321db8fde05ad556, one item FOUND|FC_PROCESS|FC|DEFECTIVE, SKU TG60, amount 1'),
    ('expected/ice/process/actual_ice-01_duplicate_check_attachment.txt', 'ice-01-happy', 'R3', 'ICEDuplicateCheck',
     'dedup key NPB3LMX7MK3H7NYUAXBM, not a duplicate; the headers after the Data Store Get (a miss): no SAP_DataStoreCreatedAt, SAP_DataStoreExpiresAt'),
    ('expected/ice/process/actual_ice-01_goods_movement_request.xml', 'ice-01-happy', 'R3', 'GoodsMovementRequest',
     'BAPI_GOODSMVT_CREATE request: MOVE_TYPE 322 (the tenant\'s Value Mapping value, not the shipped 908), no MOVE_REAS, PSTNG_DATE 20261125 (the day of the run); indent of the Monitor view removed'),
    ('expected/ice/process/actual_ice-01_mapping_result_attachment.txt', 'ice-01-happy', 'R3', 'ICEMappingResult',
     'one item MAPPED, MOVE_TYPE=322 MOVE_REAS=(none) MATERIAL=TG60 QTY=1; indent of the Monitor view removed'),
    ('samples/ice/process/actual_ice-01_goods_movement_response.xml', 'ice-01-happy', 'R3', 'GoodsMovementResponse',
     'BAPI_GOODSMVT_CREATE response: MATERIALDOCUMENT 4900000121, year 2026, RETURN empty'),
    # ---- ice-02 duplicate: the same event delivered again
    ('samples/ice/process/actual_ice-02_incoming_event.json', 'ice-02-duplicate', 'R3', 'ICEIncoming',
     'the same event as ice-01 (same text), delivered again'),
    ('expected/ice/process/actual_ice-02_duplicate_check_attachment.txt', 'ice-02-duplicate', 'R3', 'ICEDuplicateCheck',
     'Duplicate: true, stored entry of this event returned: true, matched header (none); the headers after the Get now include SAP_DataStoreCreatedAt and SAP_DataStoreExpiresAt'),
    ('expected/ice/process/actual_ice-02_r3_last_error.txt', 'ice-02-duplicate', 'R3', 'Last Error (Monitor, message processing run)',
     'javax.script.ScriptException ... Duplicate event rejected: dedup key NPB3LMX7MK3H7NYUAXBM ... already posted as material document 4900000121/2026@ line 65 in checkDuplicate.groovy, cause: ...'),
    ('expected/ice/process/actual_ice-02_r3_exception_message.txt', 'ice-02-duplicate', 'R3', 'Exception Message',
     'as pasted: the text is the ICEDuplicateCheck attachment (Dedup key, Duplicate: true, ...), not an exception message. The exception text is in Last Error and Exception Cause. Kept as pasted; the Monitor probably showed the last attachment under this heading'),
    ('expected/ice/process/actual_ice-02_r3_exception_cause.txt', 'ice-02-duplicate', 'R3', 'Exception Cause',
     'java.lang.Exception: java.lang.IllegalStateException: Duplicate event rejected: ...@ line 65 in checkDuplicate.groovy'),
    ('expected/ice/process/actual_ice-02_r3_stacktrace.txt', 'ice-02-duplicate', 'R3', 'Stacktrace',
     'the JMS listener (R2) > ProcessDirect > R3 > checkDuplicate__Script.checkDuplicate(checkDuplicate__Script.groovy:65)'),
    ('expected/ice/queue/actual_ice-02_r2_exception_message.txt', 'ice-02-duplicate', 'R2', 'Exception Message',
     'the text R3 threw reaches R2 unchanged (java.lang.Exception: java.lang.IllegalStateException: Duplicate event rejected: ...)'),
    ('expected/ice/queue/actual_ice-02_r2_exception_cause.txt', 'ice-02-duplicate', 'R2', 'Exception Cause',
     'the same text as R2\'s Exception Message'),
    ('expected/ice/queue/actual_ice-02_r2_stacktrace.txt', 'ice-02-duplicate', 'R2', 'Stacktrace',
     'pasted with the same text as the R3 stack trace (the same frames: R2\'s JMS listener calls R3 over ProcessDirect)'),
    # ---- ice-03 no Value Mapping entry: ChangeId ...ad557, TransactionType FOUND123
    ('samples/ice/queue/actual_ice-03_r2_incoming_event.json', 'ice-03-no-mapping', 'R2', 'ICEIncoming',
     'the event with TransactionType FOUND123 (no Value Mapping entry), ChangeId ...ad557, as R2 received it; R3\'s own ICEIncoming of this run was not pasted (R3 gets this body from R2)'),
    ('expected/ice/process/actual_ice-03_duplicate_check_attachment.txt', 'ice-03-no-mapping', 'R3', 'ICEDuplicateCheck',
     'dedup key TINQYNPU2WLF6IJFTFHC, not a duplicate'),
    ('expected/ice/process/actual_ice-03_mapping_result_attachment.txt', 'ice-03-no-mapping', 'R3', 'ICEMappingResult',
     'key FOUND123|FC_PROCESS|FC|DEFECTIVE|+: NOT FOUND, item skipped; Outcome: no mapped items, flow ends without a BAPI call; indent of the Monitor view removed'),
    # ---- ice-04 SAP rejects: same ChangeId ...ad557, SKU TG602 (not maintained in plant 1200)
    ('samples/ice/process/actual_ice-04_incoming_event.json', 'ice-04-sap-reject', 'R3', 'ICEIncoming',
     'the event with FOUND|FC_PROCESS|FC|DEFECTIVE, SKU TG602, ChangeId ...ad557 (the same ChangeId and EventId as ice-03, so the same dedup key)'),
    ('expected/ice/process/actual_ice-04_duplicate_check_attachment.txt', 'ice-04-sap-reject', 'R3', 'ICEDuplicateCheck',
     'dedup key TINQYNPU2WLF6IJFTFHC, not a duplicate (the ice-03 run wrote no entry)'),
    ('expected/ice/process/actual_ice-04_mapping_result_attachment.txt', 'ice-04-sap-reject', 'R3', 'ICEMappingResult',
     'one item MAPPED, MOVE_TYPE=322 MOVE_REAS=(none) MATERIAL=TG602 QTY=1; indent of the Monitor view removed'),
    ('expected/ice/process/actual_ice-04_goods_movement_request.xml', 'ice-04-sap-reject', 'R3', 'GoodsMovementRequest',
     'BAPI_GOODSMVT_CREATE request for TG602, REF_DOC_NO TINQYNPU2WLF6IJFTFHC, PSTNG_DATE 20261125; indent of the Monitor view removed'),
    ('samples/ice/process/actual_ice-04_goods_movement_response_rejected.xml', 'ice-04-sap-reject', 'R3', 'GoodsMovementResponse',
     'BAPI_GOODSMVT_CREATE response: MATERIALDOCUMENT empty, one RETURN row E M3/351 "Material TG602 not maintained in plant 1200"'),
    ('expected/ice/process/actual_ice-04_rejected_attachment.json', 'ice-04-sap-reject', 'R3', 'ICERejected',
     'the original event as parked in the DLQ (the same text as ice-04\'s ICEIncoming); indent of the Monitor view removed'),
]

NOTES = [
    'The Value Mapping on the tenant held `FOUND|FC_PROCESS|FC|DEFECTIVE|+` -> MOVE_TYPE 322 with no MOVE_REAS in these runs. The shipped artifact (`inventory/iFlows/ICE Value Mapping/value_mapping.xml`) maps that key to 908 and MOVE_REAS 0001. '
    'The tests that compare with the recorded requests use the shipped table with that one row replaced by the tenant\'s values (the way shipment-02 of the Inbound harness sets a temporary tenant value for one case).',
    'ice-03 and ice-04 carry the same ChangeId (...ad557) and the same first EventId, so they have the same dedup key TINQYNPU2WLF6IJFTFHC. The ice-03 run posted nothing and wrote no entry, so ice-04 was not a duplicate.',
    'Not pasted, so not recorded: R1 `ICEReceived`, the R2 `ICEIncoming` of the happy path, the Data Store entry of ice-01, the DLQ message headers of ice-04, the R3 `ICEIncoming` of ice-03, any `GoodsMovementRequest` of ice-03 (there is none: no item mapped). The tests derive these and say so (see SOURCES_SYNTH.md for the files).',
    'PSTNG_DATE in both recorded requests is 20261125, the day the tester ran them (posting date mode `today`); the tests replace it with the day the test runs.',
]


def main():
    missing = [p for p, *_ in PASTED if not os.path.isfile(os.path.join(TEST, p))]
    if missing:
        sys.exit('missing pasted fixtures: %s' % missing)
    with open(os.path.join(TEST, 'SOURCES.md'), 'w', encoding='utf-8') as f:
        f.write('# Fixture sources\n\n')
        f.write('Every `actual_` file is a Monitor attachment (or an exception text) pasted from the tenant on 2026-11-25, saved as its own file by hand and listed here by `tools/write_sources.py`. '
                'The content is verbatim apart from the note in the last column. Files named `synth_` are listed in [SOURCES_SYNTH.md](SOURCES_SYNTH.md).\n\n')
        f.write('| File | Scenario | Flow | Attachment | What it is |\n|---|---|---|---|---|\n')
        for p, sc, flow, att, note in PASTED:
            f.write('| `%s` | %s | %s | %s | %s |\n' % (p, sc, flow, att, note))
        f.write('\n## Notes\n\n')
        for n in NOTES:
            f.write('- %s\n' % n)
    print('%d recorded fixtures listed in SOURCES.md' % len(PASTED))


if __name__ == '__main__':
    main()
