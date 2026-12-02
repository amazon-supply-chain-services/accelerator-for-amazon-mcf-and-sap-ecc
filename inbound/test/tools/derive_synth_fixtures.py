#!/usr/bin/env python3
"""Write the synth_ fixtures and SOURCES_SYNTH.md.

Usage: python3 tools/derive_synth_fixtures.py            (run from inbound/test/, after extract_attachment_log.py)

A synth_ fixture is either
  - derived: an actual_ fixture with the listed edits (each edit must match exactly once, so a changed capture fails here), or
  - written: content stated below, with the source it follows (the UIB developer guide, the design document).
XML fixtures get a comment saying what they were derived from. JSON cannot hold a comment, so SOURCES_SYNTH.md is the record for all.
"""
import json, os, re, sys

TEST = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

PLAN_IDOC = 'samples/plan/submit/actual_plan-01_incoming_idoc.xml'
PLAN_R1 = 'samples/plan/getandconfirm/actual_plan-01_get_inbound_plan_response_1.json'
PLAN_R2 = 'samples/plan/getandconfirm/actual_plan-01_get_inbound_plan_response_2.json'
SHIP_GET = 'samples/shipment/get/actual_shipment-01_get_inbound_shipment_response.json'
SHIP_IDOC = 'samples/shipment/submit/actual_shipment-01_incoming_idoc.xml'
SHIP_ACT = '<QUALF>ACT</QUALF>\n      <BELNR></BELNR>'
SHIP_SID = '<QUALF>SID</QUALF>\n      <BELNR></BELNR>'
SHIP_ID = 'a60285a7-a09e-44e9-95a6-0b57bc90c84e'
META_S01 = '{"idempotencyToken":"88690e3b-8bad-454f-a20f-580f40ada4af","finalAttempt":"false","retries":"0","vbeln":"0080018970"}'

# Shipment queue bodies derived from the recorded shipment-01 body (target, edits, why); added to DERIVED below
SHIP_DERIVED = [
    ('synth_shipment-reprocess_incoming_idoc.xml',
     [(SHIP_ACT, '<QUALF>ACT</QUALF>\n      <BELNR>REPROCESS</BELNR>'), (SHIP_SID, '<QUALF>SID</QUALF>\n      <BELNR>' + SHIP_ID + '</BELNR>')],
     'shipment REPROCESS: 0001 = REPROCESS with the recorded shipment id in 0003 (an update, PUT)'),
    ('synth_shipment-reprocess-without-id_incoming_idoc.xml', [(SHIP_ACT, '<QUALF>ACT</QUALF>\n      <BELNR>REPROCESS</BELNR>')],
     'shipment REPROCESS with 0003 blank (an update without a shipment id)'),
    ('synth_shipment-blank-action-with-id_incoming_idoc.xml', [(SHIP_SID, '<QUALF>SID</QUALF>\n      <BELNR>' + SHIP_ID + '</BELNR>')],
     'shipment 0001 blank but a shipment id in 0003'),
    ('synth_shipment-no-plan-id_incoming_idoc.xml',
     [('<QUALF>PID</QUALF>\n      <BELNR>6f2f0f70-ea23-4d21-8431-bc01a9811ee0</BELNR>', '<QUALF>PID</QUALF>\n      <BELNR></BELNR>')],
     'shipment with no inbound plan id (E1EDL44 PID blank)'),
    ('synth_shipment-bad-ship-mode_incoming_idoc.xml', [('<SHIPMODE>SMALL_PARCEL</SHIPMODE>', '<SHIPMODE>OCEAN</SHIPMODE>')],
     'shipment with a ship mode Amazon does not accept'),
    ('synth_shipment-unmapped-ship-to_incoming_idoc.xml', [('<PARTN>0000001187</PARTN>', '<PARTN>0000001199</PARTN>')],
     'shipment ship-to customer 0000001199, which has no entry in {{facilityMap}}'),
    ('synth_shipment-unmapped-unit_incoming_idoc.xml', [('<MEABM>CM</MEABM>', '<MEABM>YD</MEABM>')],
     'shipment HU dimension unit YD, which has no entry in {{dimUnitMap}}'),
    ('synth_shipment-last-attempt_incoming_idoc.xml',
     [(META_S01, META_S01.replace('"finalAttempt":"false","retries":"0"', '"finalAttempt":"true","retries":"3"'))],
     'shipment queue body on its last delivery (PLANMETA finalAttempt=true, retries=3)'),
]
META_01 = '{"idempotencyToken":"e15ba1bb-232a-4bc7-8419-002b2a2cb270","finalAttempt":"false","retries":"0","ebeln":"4500022887"}'

PLAN_ID_01 = '6f2f0f70-ea23-4d21-8431-bc01a9811ee0'
PLAN_ID_23 = '0a658a6f-a8d5-47e0-9d55-70391fe99ba9'   # from the recorded shipment-03 IDoc (E1EDL44 PID) and Build response
SHIP_ID_FAKE = 'a0000000-0000-4000-8000-000000000074'   # obviously not a real id: no run recorded the shipment id of delivery 0080018974

# Plan and Shipment recorded responses with the ids of the new STO 4500022899 / delivery 0080018974 swapped in (journeys plan-23 and shipment-03)
SWAPPED = [
    ('samples/plan/getandconfirm/synth_plan-26_get_inbound_plan_response_2.json', PLAN_R2,
     [(PLAN_ID_01, '37b35515-c868-469b-90ba-3544e7aebaa4'), ('"externalReferenceId":"4500022887"', '"externalReferenceId":"4500022904"'),
      ('FBA19XF9W69M', 'FBA19Y6MG3JG'), ('lineItem_a16b23e1-9374-4925-8ffa-4e384a9157e3', 'lineItem_a5080434-f17d-4ced-abed-48e1dd47a92f')],
     'plan-26: the recorded confirmed poll of plan-01 with the plan id, STO, Amazon reference id (FBA19Y6MG3JG) and line item id of STO 4500022904, as the BAPI_PO_CHANGE response of its COMPLETE write shows them'),
    ('samples/plan/submit/synth_plan-23_create_plan_response.json', 'samples/plan/submit/actual_plan-01_create_plan_response.json',
     [(PLAN_ID_01, PLAN_ID_23)], 'plan-23: the recorded create response of plan-01 with the plan id of STO 4500022899'),
    ('samples/plan/getandconfirm/synth_plan-23_get_inbound_plan_response_1.json', PLAN_R1,
     [(PLAN_ID_01, PLAN_ID_23), ('"externalReferenceId":"4500022887"', '"externalReferenceId":"4500022899"')],
     'plan-23: the recorded first poll of plan-01 (IN_PROGRESS) with the plan id and STO number of STO 4500022899'),
    ('samples/plan/getandconfirm/synth_plan-23_get_inbound_plan_response_2.json', PLAN_R2,
     [(PLAN_ID_01, PLAN_ID_23), ('"externalReferenceId":"4500022887"', '"externalReferenceId":"4500022899"')],
     'plan-23: the recorded second poll of plan-01 (CONFIRMED) with the plan id and STO number of STO 4500022899'),
    ('samples/shipment/submit/synth_shipment-03_create_shipment_response.json', 'samples/shipment/submit/actual_shipment-01_create_shipment_response.json',
     [('a60285a7-a09e-44e9-95a6-0b57bc90c84e', SHIP_ID_FAKE)], 'shipment-03: the recorded create response of shipment-01 with a made-up shipment id'),
    ('samples/shipment/get/synth_shipment-03_get_inbound_shipment_response.json', SHIP_GET,
     [('a60285a7-a09e-44e9-95a6-0b57bc90c84e', SHIP_ID_FAKE), (PLAN_ID_01, PLAN_ID_23), ('"externalReferenceId":"0080018970"', '"externalReferenceId":"0080018974"'),
      ('"referenceId":"0000003952"', '"referenceId":"0000003973"'), ('00513005670000006601', '00513005670000006717'),
      ('123456887454001', '1223344443310001')],
     'shipment-03: the recorded poll of shipment-01 (COMPLETE) with the ids of delivery 0080018974 (plan id, delivery, HU, SSCC and tracking number from its recorded IDoc) and a made-up shipment id'),
]

# (target, source actual_ file, [(old, new), ...], why)
DERIVED = SWAPPED + [
    ('samples/plan/submit/synth_plan-08_incoming_idoc_last_attempt.xml', PLAN_IDOC,
     [(META_01, '{"idempotencyToken":"e15ba1bb-232a-4bc7-8419-002b2a2cb270","finalAttempt":"true","retries":"3","ebeln":"4500022887"}')],
     'plan-08: the same queue body on its last delivery (PLANMETA finalAttempt=true, retries=3), as Flow 8 passes it after 3 redeliveries'),
    ('samples/plan/submit/synth_plan-12_incoming_idoc_reprocess_without_id.xml', PLAN_IDOC,
     [('<E1EDKT2 SEGMENT="1"><TDLINE></TDLINE></E1EDKT2>', '<E1EDKT2 SEGMENT="1"><TDLINE>REPROCESS</TDLINE></E1EDKT2>')],
     'plan-12: F01 = REPROCESS with F02 blank (an update without a plan id)'),
    ('samples/plan/submit/synth_plan-15_incoming_idoc_unmapped_ship_to.xml', PLAN_IDOC,
     [('<PARVW>WE</PARVW><PARTN>0000001187</PARTN>', '<PARVW>WE</PARVW><PARTN>0000001199</PARTN>')],
     'plan-15: ship-to customer 0000001199, which has no entry in {{facilityMap}}'),
    ('samples/plan/getandconfirm/synth_plan-11_get_inbound_plan_response_closed.json', PLAN_R2,
     [('"status":"CONFIRMED"', '"status":"CLOSED"')],
     'plan-11: the recorded confirmed plan with plan status CLOSED (Amazon terminated the plan)'),
    ('samples/plan/getandconfirm/synth_plan-19_get_inbound_plan_response_warnings.json', PLAN_R2,
     [('"constraintViolations":null', '"constraintViolations":[{"code":"TEST_WARNING","message":"Carton count is higher than usual.","severity":"WARNING"}]')],
     'plan-19: the recorded confirmed plan with one WARNING violation (object shape as in the recorded CRITICAL violations)'),
    ('samples/plan/getandconfirm/synth_plan-op-failed_get_inbound_plan_response.json', PLAN_R1,
     [('"operation":{"status":"IN_PROGRESS"}', '"operation":{"status":"FAILED"}')],
     'OP_FAILED: the recorded in-progress plan with operation.status FAILED (the asynchronous operation itself failed)'),
    ('samples/plan/receive/synth_plan-06_bare_orders05.xml', 'samples/postman/actual_push-plan-idoc_request.xml',
     [('<soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/">\n    <soap:Body>\n        ', ''),
      ('\n    </soap:Body>\n</soap:Envelope>', '')],
     'plan-06: the recorded Postman ORDERS05 push without the SOAP envelope, as the IDoc SOAP sender adapter of Flow 6 hands it over'),
    ('samples/shipment/receive/synth_shipment-06_bare_delvry07.xml', 'samples/postman/actual_push-delivery-idoc_request.xml',
     [('<soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/">\n    <soap:Body>\n        ', ''),
      ('\n    </soap:Body>\n</soap:Envelope>', '')],
     'shipment-06: the recorded Postman DELVRY07 push without the SOAP envelope, as the IDoc SOAP sender adapter of Flow 6 hands it over'),
    ('samples/shipment/get/synth_shipment-in-progress_get_inbound_shipment_response.json', SHIP_GET,
     [('"operation":{"status":"COMPLETE"}', '"operation":{"status":"IN_PROGRESS"}')],
     'shipment NOT_READY / TIMEOUT: the recorded shipment with operation.status IN_PROGRESS'),
    ('samples/shipment/get/synth_shipment-op-failed_get_inbound_shipment_response.json', SHIP_GET,
     [('"operation":{"status":"COMPLETE"}', '"operation":{"status":"FAILED"}')],
     'shipment OP_FAILED: the recorded shipment with operation.status FAILED'),
    ('samples/shipment/get/synth_shipment-constraint_get_inbound_shipment_response.json', SHIP_GET,
     [('"constraintViolations":null', '"constraintViolations":[{"code":"TEST_CRITICAL","message":"Carton weight exceeds the limit.","severity":"CRITICAL"},'
                                      '{"code":"TEST_WARNING","message":"Carton count is higher than usual.","severity":"WARNING"}]')],
     'shipment CONSTRAINT: the recorded shipment with one CRITICAL and one WARNING violation (object shape as in the recorded Plan violations)'),
    ('samples/shipment/get/synth_shipment-warnings_get_inbound_shipment_response.json', SHIP_GET,
     [('"constraintViolations":null', '"constraintViolations":[{"code":"TEST_WARNING","message":"Carton count is higher than usual.","severity":"WARNING"}]')],
     'shipment COMPLETE with a warning: the recorded shipment with one WARNING violation'),
] + [('samples/shipment/submit/' + t, SHIP_IDOC, e, w) for t, e, w in SHIP_DERIVED]

# (target, content, source it follows)
WRITTEN = [
    ('samples/common/synth_error_429_request_rate_limited.json',
     '{"errors":[{"code":"RequestRateLimited","message":"Request frequency exceeded the allowed rate."}]}',
     'UIB developer guide, API Errors table (06-errors.md): 429 RequestRateLimited; body shape as in its error example'),
    ('samples/common/synth_error_503_service_unavailable.json',
     '{"errors":[{"code":"ServiceUnavailableError","message":"The server is temporarily overloaded or under maintenance."}]}',
     'UIB developer guide, API Errors table: 503 ServiceUnavailableError'),
    ('samples/common/synth_error_403_access_denied.json',
     '{"errors":[{"code":"AccessDeniedError","message":"Not authorized to access the requested resource."}]}',
     'UIB developer guide, API Errors table: 403 AccessDeniedError (the guide lists no 401 row; 401 and 403 are both class T)'),
    ('samples/common/synth_error_409_resource_locked.json',
     '{"errors":[{"code":"ResourceLocked","message":"The resource is currently being processed."}]}',
     'UIB developer guide, API Errors table: 409 ResourceLocked'),
]


def build_response_from_queue_body(source, ebeln):
    """The Build flow's response for an STO whose IDoc was recorded at Submit: Flow 3 put one '<!--PLANMETA ...-->' line after the
    XML declaration (03_HandIdocToSubmit.addMeta); without that line the text is the idocXml Build returned."""
    text = open(os.path.join(TEST, source), encoding='utf-8').read().rstrip('\n')
    idoc, n = re.subn(r'\n<!--PLANMETA [^\n]*-->', '', text, count=1)
    if n != 1:
        sys.exit('no PLANMETA line in ' + source)
    return json.dumps({'ebeln': ebeln, 'qualifies': True, 'idocXml': idoc})


SYNTH_ADRNR = '0000099001'   # made up: the recorded runs do not show the supplying plant's address number


def sap_tables_from_idoc(source, receiving_t001w, text=None):
    """The SAP table rows BuildInboundPlanIDoc reads for an STO, worked back from the IDoc it built (recorded at Submit).
    Each RFC_READ_TABLE row (WA) has the fields in the order the request builder asks for them, '|'-delimited and padded to
    the SAP field length. The receiving plant comes from the recorded T001W response. Read back from the IDoc:
      EKKO  EBELN, BSART (E1EDK01), AEDAT (E1EDK03 022), EKORG (E1EDK14 008), RESWK (E1EDKA1 LF PARTN), LOEKZ blank
      EKPO  per E1EDP01: EBELP (POSEX), MATNR (E1EDP19 002), WERKS (receiving plant), MENGE, MEINS, ELIKZ/LOEKZ blank, PSTYP
      EKET  first item: ETENR 0001, EINDT (E1EDK03 034), MENGE, WEMNG 0
      texts F01/F02 (E1EDKT2)
      T001W supplying plant: WERKS, NAME1 (E1EDKA1 LF NAME1), ADRNR (made up)
      ADRC  NAME1, STREET and HOUSE_NUM1 (STRAS split at its last space), CITY1, POST_CODE1, REGION, COUNTRY"""
    text = text if text is not None else open(os.path.join(TEST, source), encoding='utf-8').read()
    one = lambda pattern: re.search(pattern, text, re.S).group(1)
    ebeln = one(r'<E1EDK02[^>]*><QUALF>001</QUALF><BELNR>([^<]*)</BELNR>')
    bsart = one(r'<E1EDK01[^>]*>.*?<BSART>([^<]*)</BSART>')
    aedat = one(r'<IDDAT>022</IDDAT><DATUM>([^<]*)</DATUM>')
    eindt = one(r'<IDDAT>034</IDDAT><DATUM>([^<]*)</DATUM>')
    ekorg = one(r'<QUALF>008</QUALF><ORGID>([^<]*)</ORGID>')
    lf = re.search(r'<PARVW>LF</PARVW><PARTN>([^<]*)</PARTN><NAME1>([^<]*)</NAME1>\s*<STRAS>([^<]*)</STRAS><ORT01>([^<]*)</ORT01>'
                   r'<REGIO>([^<]*)</REGIO>\s*<PSTLZ>([^<]*)</PSTLZ><LAND1>([^<]*)</LAND1>', text)
    reswk, name1, stras, city, region, zipc, country = lf.groups()
    street, _, house = stras.rpartition(' ')
    texts = dict(re.findall(r'<E1EDKT1 SEGMENT="\d"><TDID>(F0[12])</TDID><TSSPRAS>E</TSSPRAS></E1EDKT1>\s*'
                            r'<E1EDKT2 SEGMENT="\d"><TDLINE>([^<]*)</TDLINE>', text))
    rcv = open(os.path.join(TEST, receiving_t001w), encoding='utf-8').read()
    werks = re.search(r'<WA>([^|<]*)\|', rcv).group(1)
    qty = lambda q: ('%.3f' % float(q)).rjust(13)
    ekpo, eket = [], []
    for posex, pstyp, menge, meins, matnr in re.findall(
            r'<POSEX>([^<]*)</POSEX><PSTYP>([^<]*)</PSTYP>.*?<MENGE>([^<]*)</MENGE><MENEE>([^<]*)</MENEE>.*?'
            r'<QUALF>002</QUALF><IDTNR>([^<]*)</IDTNR>', text, re.S):
        ekpo.append('|'.join([ebeln, posex, matnr.ljust(18), werks, qty(menge), meins.ljust(3), ' ', ' ', pstyp]))
        if not eket:
            eket.append('|'.join([ebeln, posex, '0001', eindt, qty(menge), qty(0)]))
    return json.dumps({
        'ebeln': ebeln,
        'EKKO': ['|'.join([ebeln, bsart.ljust(4), aedat, ekorg, reswk.ljust(4), ' '])],
        'EKPO': ekpo,
        'EKET': eket,
        'TEXTS': {'F01': texts.get('F01', ''), 'F02': texts.get('F02', '')},
        'T001W': ['|'.join([reswk.ljust(4), name1.ljust(30), SYNTH_ADRNR])],
        'ADRC': ['|'.join([SYNTH_ADRNR, name1.ljust(40), street.ljust(60), house.ljust(10), city.ljust(40), zipc.ljust(10),
                           region.ljust(3), country.ljust(3)])],
        'T001W_RECEIVING': receiving_t001w,
    }, indent=1)


def sap_tables_from_delivery(source, text=None):
    """The SAP data BuildInboundShipmentIDoc reads for a delivery, worked back from the DELVRY07 it built. Field order as each request
    builder asks for it; dates in the BAPI response as yyyy-MM-dd (the parser accepts both forms). Read back from the IDoc:
      texts 0001/0003   E1EDL44 ACT / SID
      GETLIST header    VBELN, VSTEL, VSBED, KODAT, WADAT, LFDAT (E1EDL20), KUNNR (E1ADRM1 WE PARTN)
      GETLIST items     per E1EDL28: POSNR, MATNR, LFIMG, MEINS, WERKS, VGBEL, VGPOS; PSTYV NLC (not HUPM)
      GETLIST doc flow  the shipment (VBTYP_N 8, POSNV 000000) = E1EDL20 TKNUM
      EKPO              EBELN, EBELP (last 5 of VGPOS), WERKS = E1ADRM1 WE LIFNR (receiving plant), MATNR, MENGE
      F01/F02           COMPLETE / E1EDL44 PID
      VEKP              per E1EDL25: VENUM, EXIDV, BRGEW, GEWEI, LAENG, BREIT, HOEHE, MEABM, UEVEL
      VTTK              TKNUM, TDLNR, EXTI1, VSART (E1EDL37), ROUTE blank
      LFA1              LIFNR = TDLNR, NAME1 blank, SCACD (E1EDL37)
      VEPO              per E1EDL26: VENUM, MATNR, VEMNG, VEMEH
      T001W / ADRC      supplying plant = E1EDL28 WERKS, address from E1ADRM1 LF (STRAS split at its last space), ADRNR made up"""
    import xml.etree.ElementTree as ET
    if text is None:
        text = open(os.path.join(TEST, source), encoding='utf-8').read()
    idoc = ET.fromstring(re.sub(r'^\s*<\?xml[^>]*\?>', '', text)).find('IDOC')
    g = lambda el, tag: (el.findtext(tag) or '')
    l20 = idoc.find('E1EDL20')
    adr = {g(a, 'PARVW'): a for a in idoc.findall('E1ADRM1')}
    l44 = {g(e, 'QUALF'): g(e, 'BELNR') for e in idoc.findall('E1EDL44')}
    l37 = idoc.find('E1EDL37')
    iso = lambda d: '%s-%s-%s' % (d[0:4], d[4:6], d[6:8]) if d else ''
    items = idoc.findall('E1EDL28')
    lf = adr['LF']
    street, _, house = g(lf, 'STRAS').rpartition(' ')
    supplying = g(items[0], 'WERKS')
    rcv = g(adr['WE'], 'LIFNR')
    first = items[0]
    return json.dumps({
        'vbeln': g(l20, 'VBELN'),
        'TEXTS_DELIVERY': {'0001': l44.get('ACT', ''), '0003': l44.get('SID', '')},
        'GETLIST': {
            'header': [{'VBELN': g(l20, 'VBELN'), 'VSTEL': g(l20, 'VSTEL'), 'VSBED': g(l20, 'VSBED'), 'KODAT': iso(g(l20, 'KODAT')),
                        'WADAT': iso(g(l20, 'WADAT')), 'LFDAT': iso(g(l20, 'LFDAT')), 'KUNNR': g(adr['WE'], 'PARTN')}],
            'items': [{'VBELN': g(l20, 'VBELN'), 'POSNR': g(i, 'POSNR'), 'MATNR': g(i, 'MATNR'), 'LFIMG': g(i, 'LFIMG'), 'MEINS': g(i, 'MEINS'),
                       'WERKS': g(i, 'WERKS'), 'VGBEL': g(i, 'VGBEL'), 'VGPOS': g(i, 'VGPOS'), 'PSTYV': 'NLC'} for i in items],
            'flow': ([{'VBELV': g(l20, 'VBELN'), 'POSNV': '000000', 'VBELN': g(l20, 'TKNUM'), 'VBTYP_N': '8'}] if g(l20, 'TKNUM') else []),
        },
        'EKPO': ['|'.join([g(first, 'VGBEL'), g(first, 'VGPOS')[-5:], rcv, g(first, 'MATNR').ljust(18), g(first, 'LFIMG').rjust(13)])],
        'TEXTS_PLAN': {'F01': 'COMPLETE', 'F02': l44.get('PID', '')},
        'VEKP': ['|'.join([g(h, 'VENUM'), g(h, 'EXIDV').ljust(20), g(h, 'BRGEW').rjust(15), g(h, 'GEWEI').ljust(3), g(h, 'LAENG').rjust(15),
                           g(h, 'BREIT').rjust(15), g(h, 'HOEHE').rjust(15), g(h, 'MEABM').ljust(3), g(h, 'UEVEL').ljust(10)])
                 for h in idoc.findall('E1EDL25')],
        'VTTK': (['|'.join([g(l37, 'TKNUM'), g(l37, 'TDLNR').ljust(10), g(l37, 'EXTI1').ljust(20), g(l37, 'VSART'), ' ' * 6])]
                 if g(l20, 'TKNUM') else []),
        'LFA1': (['|'.join([g(l37, 'TDLNR').ljust(10), ' ' * 35, g(l37, 'SCACD').ljust(4)])] if g(l37, 'TDLNR') else []),
        'VEPO': ['|'.join([g(u, 'VENUM'), g(u, 'MATNR').ljust(18), g(u, 'VEMNG').rjust(15), g(u, 'VEMEH').ljust(3)]) for u in idoc.findall('E1EDL26')],
        'T001W': ['|'.join([supplying.ljust(4), g(lf, 'NAME1').ljust(30), SYNTH_ADRNR])],
        'ADRC': ['|'.join([SYNTH_ADRNR, g(lf, 'NAME1').ljust(40), street.ljust(60), house.ljust(10), g(lf, 'ORT01').ljust(40),
                           g(lf, 'PSTLZ').ljust(10), g(lf, 'REGIO').ljust(3), g(lf, 'LAND1').ljust(3)])],
    }, indent=1)


# (target, function, why)
BUILT = [
    ('samples/shipment/build/synth_shipment-01_sap_tables.json',
     lambda: sap_tables_from_delivery('expected/shipment/build/actual_shipment-01_delivery_idoc.xml'),
     'shipment-01: the SAP data BuildInboundShipmentIDoc reads for delivery 0080018970 (texts 0001/0003, BAPI_DELIVERY_GETLIST, EKPO, F01/F02, '
     'VEKP, VTTK, LFA1, VEPO, T001W, ADRC), worked back from the recorded Build IDoc; ADRNR ' + SYNTH_ADRNR + ' is made up, LFA1 NAME1 is blank'),
    ('samples/shipment/build/synth_shipment-01b_sap_tables.json',
     lambda: sap_tables_from_delivery(None, json.load(open(os.path.join(TEST, 'expected/shipment/build/actual_shipment-01b_build_response.json')))['idocXml']),
     'shipment-01b: the same for delivery 0080018971, worked back from the idocXml of the recorded TestBuildInboundShipment response'),
    ('samples/shipment/build/synth_shipment-03_sap_tables.json',
     lambda: sap_tables_from_delivery(None, json.load(open(os.path.join(TEST, 'expected/shipment/build/actual_shipment-03_build_response.json')))['idocXml']),
     'shipment-03: the same for delivery 0080018974 (STO 4500022899, plan id 0a658a6f-a8d5-47e0-9d55-70391fe99ba9), worked back from the idocXml of the recorded TestBuildInboundShipment response'),
    ('samples/plan/build/synth_plan-01_sap_tables.json',
     lambda: sap_tables_from_idoc(PLAN_IDOC, 'samples/plan/build/actual_plan-01_rfc_t001w_response.xml'),
     'plan-01: the SAP rows BuildInboundPlanIDoc reads for STO 4500022887 (EKKO, EKPO, EKET, F01/F02 texts, T001W, ADRC), '
     'worked back from the recorded IDoc; ADRNR ' + SYNTH_ADRNR + ' is made up; the receiving plant T001W response is the recorded one'),
    ('samples/plan/build/synth_plan-03_sap_tables.json',
     lambda: sap_tables_from_idoc('samples/plan/submit/actual_plan-03_incoming_idoc.xml', 'samples/plan/build/actual_plan-03_rfc_t001w_response.xml'),
     'plan-03: the same for STO 4500022894 at its REPROCESS (F01 = REPROCESS, F02 = the plan id), worked back from the recorded IDoc'),
    ('samples/plan/build/synth_plan-22_sap_tables.json',
     lambda: sap_tables_from_idoc(None, 'samples/plan/build/actual_plan-01_rfc_t001w_response.xml',
                                  json.load(open(os.path.join(TEST, 'expected/plan/build/actual_plan-22_build_response.json')))['idocXml']),
     'plan-22: the same for STO 4500022898, worked back from the idocXml of the recorded TestBuildInboundPlan response; the receiving plant '
     'T001W response is the recorded one of plan-01 (ship-to 0000001187 in both IDocs)'),
    ('samples/plan/build/synth_plan-23_sap_tables.json',
     lambda: sap_tables_from_idoc(None, 'samples/plan/build/actual_plan-01_rfc_t001w_response.xml',
                                  re.sub(r'>\s+<', '><', re.sub(r'<!--PLANMETA[^\n]*-->\s*', '',
                                         open(os.path.join(TEST, 'samples/plan/create/actual_plan-23_queue_message.xml'), encoding='utf-8').read()))),
     'plan-23: the same for the new STO 4500022899, worked back from the IDoc in the recorded Flow 3 queue message (indentation removed); the SAP '
     'values (UB, org 1000, supplying plant 1300, TG60 5.000 ST on plant 1200, delivery date 2026-12-04, no texts) equal those of its BAPI_PO_CREATE1 response'),
    ('samples/plan/create/synth_plan-01_build_response.json', lambda: build_response_from_queue_body(PLAN_IDOC, '4500022887'),
     'plan-01: BuildInboundPlanIDoc response {ebeln, qualifies, idocXml}; idocXml = the recorded Submit IDoc without its PLANMETA line'),
]


def main():
    rows = []
    for target, fn, why in BUILT:
        path = os.path.join(TEST, target)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        open(path, 'w', encoding='utf-8').write(fn() + '\n')
        rows.append((target, 'built', why))
    for target, source, edits, why in DERIVED:
        text = open(os.path.join(TEST, source), encoding='utf-8').read()
        for old, new in edits:
            n = text.count(old)
            if n != 1:
                sys.exit('%s: edit matches %d times in %s: %s' % (target, n, source, old[:80]))
            text = text.replace(old, new)
        if target.endswith('.xml'):
            note = '<!-- synth: derived from %s; %s -->' % (os.path.basename(source), why.replace('--', '-'))
            m = re.match(r'(\s*<\?xml[^>]*\?>)\s*', text)
            text = (m.group(1) + '\n' + note + '\n' + text[m.end():]) if m else (note + '\n' + text)
        path = os.path.join(TEST, target)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        open(path, 'w', encoding='utf-8').write(text)
        rows.append((target, 'derived from `%s`' % source, why + '; edits: ' + '; '.join('`%s` -> `%s`' % (o[:50], n[:50]) for o, n in edits)))
    for target, content, why in WRITTEN:
        path = os.path.join(TEST, target)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        open(path, 'w', encoding='utf-8').write(content + '\n')
        rows.append((target, 'written', why))
    with open(os.path.join(TEST, 'SOURCES_SYNTH.md'), 'w', encoding='utf-8') as f:
        f.write('# Synthesized fixtures\n\nEvery `synth_` file is written by `tools/derive_synth_fixtures.py`. None came from a tenant run.\n\n')
        f.write('| File | Origin | What and why |\n|---|---|---|\n')
        for r in sorted(rows):
            f.write('| `%s` | %s | %s |\n' % r)
    print('%d synth fixtures written, SOURCES_SYNTH.md updated' % len(rows))


if __name__ == '__main__':
    main()
