#!/usr/bin/env python3
"""Write the synth_ fixtures and SOURCES_SYNTH.md.

Usage: python3 tools/derive_synth_fixtures.py            (run from inventory/test/)

A synth_ fixture is derived from an actual_ fixture with the edits listed below (each edit must match exactly once, so a changed
capture fails here), or written from the shape the flow's own script produces. SOURCES_SYNTH.md is the record for all of them.
"""
import json, os, sys

TEST = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def read(rel):
    return open(os.path.join(TEST, rel), encoding='utf-8').read()


def write(rel, text):
    p = os.path.join(TEST, rel)
    os.makedirs(os.path.dirname(p), exist_ok=True)
    open(p, 'w', encoding='utf-8').write(text)


def edit(text, edits, what):
    for old, new in edits:
        assert text.count(old) == 1, '%s: edit must match exactly once: %r (%d)' % (what, old[:60], text.count(old))
        text = text.replace(old, new)
    return text


def event(rel):
    return json.loads(read(rel))


def tx(e):
    return e['data']['InventoryLevelChangeTransaction']


EV01 = 'samples/ice/process/actual_ice-01_incoming_event.json'
RESP01 = 'samples/ice/process/actual_ice-01_goods_movement_response.xml'
RESP04 = 'samples/ice/process/actual_ice-04_goods_movement_response_rejected.xml'

MANIFEST = []   # (file, derived from, what is different, why)


def synth_json(rel, obj, source, diff, why):
    write(rel, json.dumps(obj, indent=2) + '\n')
    MANIFEST.append((rel, source, diff, why))


def synth_text(rel, text, source, diff, why):
    write(rel, text)
    MANIFEST.append((rel, source, diff, why))


# ---- ice-02: the dedup entry the first (happy path) run wrote. checkBapiReturn.groovy builds it as compact JSON in this key order.
t = tx(event(EV01))
entry = '{"changeId":"%s","eventId":"%s","occurredAt":"%s","materialDocument":"4900000121","materialDocumentYear":"2026"}\n' % (
    t['ChangeId'], t['Items'][0]['EventId'], t['OccurredAt'])
synth_text('samples/ice/process/synth_ice-02_dedup_entry.json', entry, 'actual_ice-01_incoming_event.json, actual_ice-01_goods_movement_response.xml',
           'the entry body checkBapiReturn.groovy writes: changeId, eventId, occurredAt from the event; materialDocument 4900000121 and year 2026 from the response',
           'ice-02 (duplicate): the ISN_DEDUP-style entry of the first run was not pasted; the duplicate run\'s log says "already posted as material document 4900000121/2026", which this entry reproduces')

# ---- ice-05: two items, both mapped by the shipped Value Mapping
e = event(EV01)
second = json.loads(json.dumps(tx(e)['Items'][0]))
second.update({'EventId': 'a0c5ce82d66e0d32079fbc321db8fde05ad5', 'TransactionType': 'LOST', 'Reason': 'FC_PROCESS', 'Disposition': 'SELLABLE'})
second['Amount']['Value'] = -3
second['Product']['Skus'] = ['TG70']
tx(e)['Items'].append(second)
synth_json('samples/ice/process/synth_ice-05_incoming_event_two_items.json', e, 'actual_ice-01_incoming_event.json',
           'a second item: EventId ...ad5, LOST|FC_PROCESS|FC|SELLABLE, amount -3, SKU TG70 (shipped Value Mapping: 905); the first item is the recorded one',
           'multi-item transaction: one BAPI call with two items, the application id is the first item\'s first SKU (TG60), the dedup key uses the first item\'s EventId')

# ---- ice-06: first item unmapped, second item mapped
e = event(EV01)
first = json.loads(json.dumps(tx(e)['Items'][0]))
first.update({'EventId': 'a0c5ce82d66e0d32079fbc321db8fde05ad9', 'TransactionType': 'RECEIPT', 'Reason': 'RETURN', 'Disposition': 'SELLABLE'})
first['Product']['Skus'] = ['TG80']
tx(e)['Items'].insert(0, first)
synth_json('samples/ice/process/synth_ice-06_incoming_event_first_item_unmapped.json', e, 'actual_ice-01_incoming_event.json',
           'a new first item: EventId ...ad9, RECEIPT|RETURN|FC|SELLABLE (no Value Mapping entry), SKU TG80; the recorded item is now the second',
           'an unmapped item is ignored without a retry or an error and the mapped one still posts; the dedup key and the application id come from the FIRST item, which is the unmapped one')

# ---- ice-07: no SKU
e = event(EV01)
tx(e)['Items'][0]['Product']['Skus'] = []
synth_json('samples/ice/process/synth_ice-07_incoming_event_no_sku.json', e, 'actual_ice-01_incoming_event.json',
           'Product.Skus is an empty list', 'no SKU: no SAP_ApplicationID header and no error in R1, R2 and R3 (the transform then posts an item without MATERIAL: SAP decides)')

# ---- ice-08, ice-09: other BAPI answers
silent = edit(read(RESP04), [('<RETURN><item><TYPE>E</TYPE><ID>M3</ID><NUMBER>351</NUMBER><MESSAGE>Material TG602 not maintained in plant 1200</MESSAGE><LOG_NO/><LOG_MSG_NO>000000</LOG_MSG_NO><MESSAGE_V1>TG602</MESSAGE_V1><MESSAGE_V2>1200</MESSAGE_V2><MESSAGE_V3/><MESSAGE_V4/><PARAMETER>GOODSMVT_ITEM</PARAMETER><ROW>1</ROW><FIELD/><SYSTEM>T90CLNT090</SYSTEM></item></RETURN>', '<RETURN/>')], 'ice-08')
synth_text('samples/ice/process/synth_ice-08_goods_movement_response_no_material_document.xml', silent, 'actual_ice-04_goods_movement_response_rejected.xml',
           'the E row removed: RETURN is empty and MATERIALDOCUMENT is empty', 'SAP answers without a material document and without an error row: checkBapiReturn must still reject it (R-RETURN: the material document is the success flag)')
warn = edit(read(RESP01), [('<RETURN/>', '<RETURN><item><TYPE>W</TYPE><ID>M7</ID><NUMBER>001</NUMBER><MESSAGE>made-up warning row</MESSAGE><LOG_NO/><LOG_MSG_NO>000000</LOG_MSG_NO><MESSAGE_V1/><MESSAGE_V2/><MESSAGE_V3/><MESSAGE_V4/><PARAMETER/><ROW>0</ROW><FIELD/><SYSTEM>T90CLNT090</SYSTEM></item></RETURN>')], 'ice-09')
synth_text('samples/ice/process/synth_ice-09_goods_movement_response_warning_only.xml', warn, 'actual_ice-01_goods_movement_response.xml',
           'one RETURN row of type W (the message text is made up)', 'a posted goods movement with a warning row is posted: only rows of type E or A reject')
silent_e = edit(read(RESP04), [('<TYPE>E</TYPE><ID>M3</ID><NUMBER>351</NUMBER><MESSAGE>Material TG602 not maintained in plant 1200</MESSAGE><LOG_NO/><LOG_MSG_NO>000000</LOG_MSG_NO><MESSAGE_V1>TG602</MESSAGE_V1><MESSAGE_V2>1200</MESSAGE_V2>',
                                 '<TYPE>A</TYPE><ID>M7</ID><NUMBER>022</NUMBER><MESSAGE>made-up abort row</MESSAGE><LOG_NO/><LOG_MSG_NO>000000</LOG_MSG_NO><MESSAGE_V1/><MESSAGE_V2/>')], 'ice-10')
synth_text('samples/ice/process/synth_ice-10_goods_movement_response_abort_row.xml', silent_e, 'actual_ice-04_goods_movement_response_rejected.xml',
           'the E row replaced by a row of type A (M7/022, made-up text)', 'a row of type A rejects like a row of type E')

# ---- SOURCES_SYNTH.md
with open(os.path.join(TEST, 'SOURCES_SYNTH.md'), 'w', encoding='utf-8') as f:
    f.write('# Made-up fixtures (`synth_`)\n\n')
    f.write('Written by `tools/derive_synth_fixtures.py` from the recorded `actual_` files. Nothing here was captured from a tenant. '
            'Tests that use a variant of a recorded text built inside the test (a changed field, one more RETURN row) say so in their name and do not store a file.\n\n')
    f.write('| File | Derived from | What is different | Why |\n|---|---|---|---|\n')
    for rel, src, diff, why in sorted(MANIFEST):
        f.write('| `%s` | `%s` | %s | %s |\n' % (rel, src, diff, why))
print('%d synth fixtures written, SOURCES_SYNTH.md updated' % len(MANIFEST))
