package com.amazon.mcf.inbound.test.plan

import groovy.json.JsonSlurper
import groovy.xml.XmlUtil

import static com.amazon.mcf.inbound.test.TestSupport.sample

/**
 * Stand-in for the SAP RFC receiver of BuildInboundPlanIDoc: answers each read from a table of rows (samples/plan/build/synth_*_sap_tables.json,
 * written by tools/derive_synth_fixtures.py). SAP filters by the WHERE clause; this stand-in returns every row it holds for the table,
 * so a test states the rows SAP would return. The tests check the WHERE clauses separately (FlowResult.sapReads).
 *
 * Response shapes (synth): RFC_READ_TABLE.Response with DATA/item/WA, as in the recorded T001W response; RFC_READ_TEXT.Response with one
 * TEXT_LINES item per text that exists. A blank text is sent as no item (assumption: SAP returns no line for a text that was never saved).
 */
class SapTables {

    Map<String, Object> tables

    /** Rows from a fixture; returns a copy the test may change. */
    static SapTables of(String fixture) {
        def t = (Map) new JsonSlurper().parseText(sample(fixture))
        def copy = [:]
        t.each { k, v -> copy[k] = (v instanceof List) ? new ArrayList(v) : (v instanceof Map) ? new LinkedHashMap(v) : v }
        return new SapTables(tables: copy)
    }

    /** The table a request reads: the QUERY_TABLE, T001W_RECEIVING for the T001W read that asks for KUNNR, TEXTS for RFC_READ_TEXT. */
    static String tableOf(String request) {
        if (request.contains('RFC_READ_TEXT')) return 'TEXTS'
        def t = (request =~ /<QUERY_TABLE>([^<]*)<\/QUERY_TABLE>/)[0][1]
        return (t == 'T001W' && request.contains('<FIELDNAME>KUNNR</FIELDNAME>')) ? 'T001W_RECEIVING' : t
    }

    /** All seven Plan Build reads of the pasted plan-24 run (STO 4500022901), recorded SAP responses as they came back. */
    static SapTables recorded24() {
        def d = 'samples/plan/build/actual_plan-24_rfc_'
        return new SapTables(tables: [EKKO: d + 'ekko_response.xml', EKPO: d + 'ekpo_response.xml', EKET: d + 'eket_response.xml',
                                      TEXTS: d + 'read_text_response.xml', T001W: d + 't001w_supplying_response.xml', ADRC: d + 'adrc_response.xml',
                                      T001W_RECEIVING: d + 't001w_receiving_response.xml'])
    }

    String respond(String table, String request) {
        if (tables[table] instanceof String) return sample(tables[table].toString().replaceFirst('^samples/', ''))   // a recorded response
        if (table == 'TEXTS') {
            // As SAP answers (plan-24 recording): a text that was never saved still comes back as an item with an empty TDLINE, plus an E message
            def ebeln = (request =~ /<TDNAME>([^<]*)<\/TDNAME>/)[0][1]
            def texts = (Map) tables.TEXTS
            def items = texts.collect { id, line ->
                "<item><MANDT>800</MANDT><TDOBJECT>EKKO</TDOBJECT><TDNAME>${ebeln}</TDNAME><TDID>${id}</TDID><TDSPRAS>E</TDSPRAS>" +
                (line ? "<COUNTER>001</COUNTER><TDFORMAT>*</TDFORMAT><TDLINE>${XmlUtil.escapeXml(line.toString())}</TDLINE></item>"
                      : '<COUNTER>000</COUNTER><TDFORMAT/><TDLINE/></item>')
            }.join('')
            def messages = texts.findAll { id, line -> !line }.collect { id, line ->
                "<item><TYPE>E</TYPE><ID>TD</ID><NUMBER>600</NUMBER><MESSAGE>Text ${ebeln} ID ${id} language EN not found</MESSAGE></item>"
            }.join('')
            return '<rfc:RFC_READ_TEXT.Response xmlns:rfc="urn:sap-com:document:sap:rfc:functions"><MESSAGES>' + messages +
                   '</MESSAGES><OBJECTLINKS/><TEXT_LINES>' + items + '</TEXT_LINES></rfc:RFC_READ_TEXT.Response>'
        }
        def rows = tables[table]
        def data = ((List) (rows ?: [])).collect { "<item><WA>${XmlUtil.escapeXml(it.toString())}</WA></item>" }.join('')
        return '<rfc:RFC_READ_TABLE.Response xmlns:rfc="urn:sap-com:document:sap:rfc:functions"><DATA>' + data +
               '</DATA></rfc:RFC_READ_TABLE.Response>'
    }
}
