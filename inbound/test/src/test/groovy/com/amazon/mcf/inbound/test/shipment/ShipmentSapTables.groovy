package com.amazon.mcf.inbound.test.shipment

import groovy.json.JsonSlurper
import groovy.xml.XmlUtil

import static com.amazon.mcf.inbound.test.TestSupport.sample

/**
 * Stand-in for the SAP RFC receiver of BuildInboundShipmentIDoc: answers each read from samples/shipment/build/synth_*_sap_tables.json
 * (tools/derive_synth_fixtures.py). Like SapTables (Plan) it returns every row it holds; the tests state the rows SAP would return.
 * Response shapes (synth): RFC_READ_TABLE.Response DATA/item/WA; RFC_READ_TEXT.Response with one TEXT_LINES item per non-blank text;
 * BAPI_DELIVERY_GETLIST.Response with ET_DELIVERY_HEADER, ET_DELIVERY_ITEM and ET_DOCUMENT_FLOW items (the tables the parser reads).
 */
class ShipmentSapTables {

    Map tables

    static ShipmentSapTables of(String fixture) {
        def t = (Map) new JsonSlurper().parseText(sample(fixture))
        return new ShipmentSapTables(tables: deepCopy(t))
    }

    private static Object deepCopy(Object o) {
        if (o instanceof Map) return o.collectEntries { k, v -> [(k): deepCopy(v)] }
        if (o instanceof List) return o.collect { deepCopy(it) }
        return o
    }

    /** VBBK texts, EKKO texts, GETLIST, or the RFC_READ_TABLE QUERY_TABLE. */
    static String tableOf(String request) {
        if (request.contains('RFC_READ_TEXT')) return request.contains('<TDOBJECT>VBBK</TDOBJECT>') ? 'TEXTS_DELIVERY' : 'TEXTS_PLAN'
        if (request.contains('BAPI_DELIVERY_GETLIST')) return 'GETLIST'
        return (request =~ /<QUERY_TABLE>([^<]*)<\/QUERY_TABLE>/)[0][1]
    }

    /** All ten Shipment Build reads of the pasted shipment-04 run (delivery 0080018975), recorded SAP responses as they came back. */
    static ShipmentSapTables recorded04() {
        def d = 'samples/shipment/build/actual_shipment-04_rfc_'
        return new ShipmentSapTables(tables: [TEXTS_DELIVERY: d + 'read_text_delivery_response.xml', GETLIST: d + 'getlist_response.xml',
                                              EKPO: d + 'ekpo_response.xml', TEXTS_PLAN: d + 'read_text_plan_response.xml', VEKP: d + 'vekp_response.xml',
                                              VTTK: d + 'vttk_response.xml', LFA1: d + 'lfa1_response.xml', VEPO: d + 'vepo_response.xml',
                                              T001W: d + 't001w_response.xml', ADRC: d + 'adrc_response.xml'])
    }

    String respond(String table, String request) {
        if (tables[table] instanceof String) return sample(tables[table].toString().replaceFirst('^samples/', ''))   // a recorded response
        def x = { v -> XmlUtil.escapeXml((v ?: '').toString()) }
        if (table.startsWith('TEXTS_')) {
            // As SAP answers (shipment-04 and plan-24 recordings): an unsaved text is still an item with an empty TDLINE, plus an E message
            def obj = table == 'TEXTS_DELIVERY' ? 'VBBK' : 'EKKO'
            def name = (request =~ /<TDNAME>([^<]*)<\/TDNAME>/)[0][1]
            def texts = (Map) tables[table]
            def items = texts.collect { id, line ->
                "<item><MANDT>800</MANDT><TDOBJECT>${obj}</TDOBJECT><TDNAME>${name}</TDNAME><TDID>${id}</TDID><TDSPRAS>E</TDSPRAS>" +
                (line ? "<COUNTER>001</COUNTER><TDFORMAT>*</TDFORMAT><TDLINE>${x(line)}</TDLINE></item>" : '<COUNTER>000</COUNTER><TDFORMAT/><TDLINE/></item>')
            }.join('')
            def messages = texts.findAll { id, line -> !line }.collect { id, line ->
                "<item><TYPE>E</TYPE><ID>TD</ID><NUMBER>600</NUMBER><MESSAGE>Text ${name} ID ${id} language EN not found</MESSAGE></item>"
            }.join('')
            return '<rfc:RFC_READ_TEXT.Response xmlns:rfc="urn:sap-com:document:sap:rfc:functions"><MESSAGES>' + messages +
                   '</MESSAGES><OBJECTLINKS/><TEXT_LINES>' + items + '</TEXT_LINES></rfc:RFC_READ_TEXT.Response>'
        }
        if (table == 'GETLIST') {
            def g = (Map) tables.GETLIST
            def items = { List rows -> rows.collect { r -> '<item>' + r.collect { k, v -> "<${k}>${x(v)}</${k}>" }.join('') + '</item>' }.join('') }
            return '<rfc:BAPI_DELIVERY_GETLIST.Response xmlns:rfc="urn:sap-com:document:sap:rfc:functions">' +
                   "<ET_DELIVERY_HEADER>${items(g.header)}</ET_DELIVERY_HEADER><ET_DELIVERY_ITEM>${items(g.items)}</ET_DELIVERY_ITEM>" +
                   "<ET_DOCUMENT_FLOW>${items(g.flow)}</ET_DOCUMENT_FLOW><RETURN/></rfc:BAPI_DELIVERY_GETLIST.Response>"
        }
        def data = ((List) (tables[table] ?: [])).collect { "<item><WA>${x(it)}</WA></item>" }.join('')
        return '<rfc:RFC_READ_TABLE.Response xmlns:rfc="urn:sap-com:document:sap:rfc:functions"><DATA>' + data + '</DATA></rfc:RFC_READ_TABLE.Response>'
    }
}
