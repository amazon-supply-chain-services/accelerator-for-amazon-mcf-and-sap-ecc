/*
 * Flow 2 — BuildInboundPlanIDoc
 * RFC request builders for the five reads. Each is a separate Groovy step placed before its
 * Request-Reply (RFC receiver) call. Source: design Appendix A.1-A.6.
 * ebeln / ebelp / werks / adrnr are exchange properties set by the orchestrator + prior parsers.
 *
 * This single file contains all five builders as separate functions for reference; in CPI put
 * each function body into its own Groovy script step (processData) in the order below.
 */
import com.sap.gateway.ip.core.customdev.util.Message

// 1) EKPO — confirm open items for this EBELN
def Message buildEkpo(Message message) {
    def ebeln = message.getProperty('ebeln')
    message.setBody("""<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>EKPO</QUERY_TABLE><DELIMITER>|</DELIMITER>
  <FIELDS>
    <item><FIELDNAME>EBELN</FIELDNAME></item><item><FIELDNAME>EBELP</FIELDNAME></item>
    <item><FIELDNAME>MATNR</FIELDNAME></item><item><FIELDNAME>WERKS</FIELDNAME></item>
    <item><FIELDNAME>MENGE</FIELDNAME></item><item><FIELDNAME>MEINS</FIELDNAME></item>
    <item><FIELDNAME>ELIKZ</FIELDNAME></item><item><FIELDNAME>LOEKZ</FIELDNAME></item>
    <item><FIELDNAME>PSTYP</FIELDNAME></item>
  </FIELDS>
  <OPTIONS>
    <item><TEXT>EBELN EQ '${ebeln}'</TEXT></item>
    <item><TEXT>AND ELIKZ EQ ' '</TEXT></item>
    <item><TEXT>AND LOEKZ EQ ' '</TEXT></item>
  </OPTIONS>
</rfc:RFC_READ_TABLE>""")
    message.setHeader('Content-Type','application/xml'); return message
}

// 2) EKET — delivery dates for the first item (or loop per item as needed)
def Message buildEket(Message message) {
    def ebeln = message.getProperty('ebeln'); def ebelp = message.getProperty('ebelp')
    message.setBody("""<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>EKET</QUERY_TABLE><DELIMITER>|</DELIMITER>
  <FIELDS>
    <item><FIELDNAME>EBELN</FIELDNAME></item><item><FIELDNAME>EBELP</FIELDNAME></item>
    <item><FIELDNAME>ETENR</FIELDNAME></item><item><FIELDNAME>EINDT</FIELDNAME></item>
    <item><FIELDNAME>MENGE</FIELDNAME></item><item><FIELDNAME>WEMNG</FIELDNAME></item>
  </FIELDS>
  <OPTIONS>
    <item><TEXT>EBELN EQ '${ebeln}'</TEXT></item>
    <item><TEXT>AND EBELP EQ '${ebelp}'</TEXT></item>
  </OPTIONS>
</rfc:RFC_READ_TABLE>""")
    message.setHeader('Content-Type','application/xml'); return message
}

// 3) RFC_READ_TEXT — F01 then F02 (call twice, or combine TEXT_LINES items)
def Message buildReadText(Message message) {
    def ebeln = message.getProperty('ebeln')
    def f01 = (message.getProperty('textIdAction') ?: 'F01').toString()
    def f02 = (message.getProperty('textIdPlanId') ?: 'F02').toString()
    message.setBody("""<rfc:RFC_READ_TEXT xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <TEXT_LINES>
    <item><TDOBJECT>EKKO</TDOBJECT><TDNAME>${ebeln}</TDNAME><TDID>${f01}</TDID><TDSPRAS>E</TDSPRAS></item>
    <item><TDOBJECT>EKKO</TDOBJECT><TDNAME>${ebeln}</TDNAME><TDID>${f02}</TDID><TDSPRAS>E</TDSPRAS></item>
  </TEXT_LINES>
</rfc:RFC_READ_TEXT>""")
    message.setHeader('Content-Type','application/xml'); return message
}

// 4) T001W — supplying plant (EKKO-RESWK): plant name + ADRNR for the origin (ship-from) address
def Message buildT001w(Message message) {
    def werks = message.getProperty('reswk')
    if (!werks && (message.getProperty('openItemCount') ?: 0) > 0)
        throw new Exception("BuildInboundPlanIDoc ${message.getProperty('ebeln')}: no supplying plant (EKKO-RESWK) on the PO")
    werks = werks ?: ''
    message.setBody("""<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>T001W</QUERY_TABLE><DELIMITER>|</DELIMITER>
  <FIELDS>
    <item><FIELDNAME>WERKS</FIELDNAME></item><item><FIELDNAME>NAME1</FIELDNAME></item>
    <item><FIELDNAME>ADRNR</FIELDNAME></item>
  </FIELDS>
  <OPTIONS><item><TEXT>WERKS EQ '${werks}'</TEXT></item></OPTIONS>
</rfc:RFC_READ_TABLE>""")
    message.setHeader('Content-Type','application/xml'); return message
}

// 4a) T001W — receiving plant (EKPO-WERKS of the first open item): its customer number KUNNR = the ship-to of the plan
def Message buildT001wReceiving(Message message) {
    def werks = message.getProperty('werks')
    if (!werks && (message.getProperty('openItemCount') ?: 0) > 0)
        throw new Exception("BuildInboundPlanIDoc ${message.getProperty('ebeln')}: no receiving plant (EKPO-WERKS) on the open items")
    werks = werks ?: ''
    message.setBody("""<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>T001W</QUERY_TABLE><DELIMITER>|</DELIMITER>
  <FIELDS>
    <item><FIELDNAME>WERKS</FIELDNAME></item><item><FIELDNAME>KUNNR</FIELDNAME></item>
  </FIELDS>
  <OPTIONS><item><TEXT>WERKS EQ '${werks}'</TEXT></item></OPTIONS>
</rfc:RFC_READ_TABLE>""")
    message.setHeader('Content-Type','application/xml'); return message
}

// 5) ADRC — full origin address by ADRNR
def Message buildAdrc(Message message) {
    def adrnr = message.getProperty('adrnr')
    message.setBody("""<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>ADRC</QUERY_TABLE><DELIMITER>|</DELIMITER>
  <FIELDS>
    <item><FIELDNAME>ADDRNUMBER</FIELDNAME></item><item><FIELDNAME>NAME1</FIELDNAME></item>
    <item><FIELDNAME>STREET</FIELDNAME></item><item><FIELDNAME>HOUSE_NUM1</FIELDNAME></item>
    <item><FIELDNAME>CITY1</FIELDNAME></item><item><FIELDNAME>POST_CODE1</FIELDNAME></item>
    <item><FIELDNAME>REGION</FIELDNAME></item><item><FIELDNAME>COUNTRY</FIELDNAME></item>
  </FIELDS>
  <OPTIONS><item><TEXT>ADDRNUMBER EQ '${adrnr}'</TEXT></item></OPTIONS>
</rfc:RFC_READ_TABLE>""")
    message.setHeader('Content-Type','application/xml'); return message
}

// 6) EKKO — PO header (proven structure, same fields as the Scheduler's EKKO read) filtered to ONE
//    PO by EBELN. Field order (pipe-delimited): EBELN | BSART | AEDAT | EKORG | RESWK | LOEKZ.
//    Fills ekorg/reswk/bsart/aedat. (LAEDA/LAEZEIT are NOT valid EKKO fields here — do not use.)
def Message buildEkko(Message message) {
    def ebeln = message.getProperty('ebeln')
    message.setBody("""<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>EKKO</QUERY_TABLE><DELIMITER>|</DELIMITER>
  <FIELDS>
    <item><FIELDNAME>EBELN</FIELDNAME></item><item><FIELDNAME>BSART</FIELDNAME></item>
    <item><FIELDNAME>AEDAT</FIELDNAME></item><item><FIELDNAME>EKORG</FIELDNAME></item>
    <item><FIELDNAME>RESWK</FIELDNAME></item><item><FIELDNAME>LOEKZ</FIELDNAME></item>
  </FIELDS>
  <OPTIONS>
    <item><TEXT>EBELN EQ '${ebeln}'</TEXT></item>
    <item><TEXT>AND LOEKZ EQ ' '</TEXT></item>
  </OPTIONS>
</rfc:RFC_READ_TABLE>""")
    message.setHeader('Content-Type','application/xml'); return message
}
