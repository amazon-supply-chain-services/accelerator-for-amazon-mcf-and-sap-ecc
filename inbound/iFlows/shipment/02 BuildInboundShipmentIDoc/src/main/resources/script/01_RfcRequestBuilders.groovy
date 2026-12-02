/*
 * Flow 2 — BuildInboundShipmentIDoc
 * RFC request builders. Each Script step that precedes a Request-Reply (RFC receiver) references
 * this file and sets its Script Function to ONE of the functions below (same pattern as the
 * Inbound Plan Flow 2 01_RfcRequestBuilders.groovy). Source: design Appendix A.2-A.8.
 * Inputs are exchange properties set by Set Initial Parameters and the prior parse steps.
 */
import com.sap.gateway.ip.core.customdev.util.Message

def String p(Message m, String k, String d = '') { (m.getProperty(k) ?: d).toString().trim() }

def Message setRfc(Message message, String body) {
    message.setBody(body)
    message.setHeader('Content-Type', 'application/xml')
    return message
}

def String readTable(String table, List<String> fields, List<String> options) {
    def f = fields.collect { "    <item><FIELDNAME>${it}</FIELDNAME></item>" }.join('\n')
    def o = options.collect { "    <item><TEXT>${it}</TEXT></item>" }.join('\n')
    return """<rfc:RFC_READ_TABLE xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <QUERY_TABLE>${table}</QUERY_TABLE>
  <DELIMITER>|</DELIMITER>
  <FIELDS>
${f}
  </FIELDS>
  <OPTIONS>
${o}
  </OPTIONS>
</rfc:RFC_READ_TABLE>""".toString()
}

// 1) RFC_READ_TEXT — delivery texts 0001 (action) and 0003 (shipment id) in one call (A.7)
def Message buildDeliveryTexts(Message message) {
    def vbeln = p(message, 'vbeln')
    def tAct  = p(message, 'textIdAction', '0001')
    def tSid  = p(message, 'textIdShipmentId', '0003')
    return setRfc(message, """<rfc:RFC_READ_TEXT xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <TEXT_LINES>
    <item><TDOBJECT>VBBK</TDOBJECT><TDNAME>${vbeln}</TDNAME><TDID>${tAct}</TDID><TDSPRAS>E</TDSPRAS></item>
    <item><TDOBJECT>VBBK</TDOBJECT><TDNAME>${vbeln}</TDNAME><TDID>${tSid}</TDID><TDSPRAS>E</TDSPRAS></item>
  </TEXT_LINES>
</rfc:RFC_READ_TEXT>""".toString())
}

// 2) BAPI_DELIVERY_GETLIST — header, items, document flow (A.2)
def Message buildDeliveryGetList(Message message) {
    def vbeln = p(message, 'vbeln')
    return setRfc(message, """<rfc:BAPI_DELIVERY_GETLIST xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <IS_DLV_DATA_CONTROL>
    <HEAD_STATUS>X</HEAD_STATUS>
    <HEAD_PARTNER>X</HEAD_PARTNER>
    <ITEM>X</ITEM>
    <ITEM_STATUS>X</ITEM_STATUS>
    <DOC_FLOW>X</DOC_FLOW>
  </IS_DLV_DATA_CONTROL>
  <IT_VBELN>
    <item><SIGN>I</SIGN><OPTION>EQ</OPTION><DELIV_NUMB_LOW>${vbeln}</DELIV_NUMB_LOW></item>
  </IT_VBELN>
</rfc:BAPI_DELIVERY_GETLIST>""".toString())
}

// 3) EKPO — receiving plant of the STO item the delivery references (A.2a)
def Message buildEkpo(Message message) {
    def ebeln = p(message, 'ebeln')
    def vgpos = p(message, 'vgpos')
    def ebelp = vgpos.length() > 5 ? vgpos.substring(vgpos.length() - 5) : vgpos
    return setRfc(message, readTable('EKPO', ['EBELN', 'EBELP', 'WERKS', 'MATNR', 'MENGE'],
        ["EBELN EQ '${ebeln}'", "AND EBELP EQ '${ebelp}'"]))
}

// 4) RFC_READ_TEXT — STO plan texts F01 (action) and F02 (plan id) in one call (A.7)
def Message buildPlanTexts(Message message) {
    def ebeln = p(message, 'ebeln')
    def f01 = p(message, 'textIdPlanAction', 'F01')
    def f02 = p(message, 'textIdPlanId', 'F02')
    return setRfc(message, """<rfc:RFC_READ_TEXT xmlns:rfc="urn:sap-com:document:sap:rfc:functions">
  <TEXT_LINES>
    <item><TDOBJECT>EKKO</TDOBJECT><TDNAME>${ebeln}</TDNAME><TDID>${f01}</TDID><TDSPRAS>E</TDSPRAS></item>
    <item><TDOBJECT>EKKO</TDOBJECT><TDNAME>${ebeln}</TDNAME><TDID>${f02}</TDID><TDSPRAS>E</TDSPRAS></item>
  </TEXT_LINES>
</rfc:RFC_READ_TEXT>""".toString())
}

// 5) VEKP — handling units of the delivery (A.5)
def Message buildVekp(Message message) {
    return setRfc(message, readTable('VEKP',
        ['VENUM', 'EXIDV', 'BRGEW', 'GEWEI', 'LAENG', 'BREIT', 'HOEHE', 'MEABM', 'UEVEL'],
        ["VPOBJKEY EQ '${p(message, 'vbeln')}'"]))
}

// 6) VTTK — shipment document (A.3); blank tknum returns no row
def Message buildVttk(Message message) {
    return setRfc(message, readTable('VTTK', ['TKNUM', 'TDLNR', 'EXTI1', 'VSART', 'ROUTE'],
        ["TKNUM EQ '${p(message, 'tknum')}'"]))
}

// 7) LFA1 — carrier SCAC (A.4); blank tdlnr returns no row
def Message buildLfa1(Message message) {
    return setRfc(message, readTable('LFA1', ['LIFNR', 'NAME1', 'SCACD'],
        ["LIFNR EQ '${p(message, 'tdlnr')}'"]))
}

// 8) VEPO — units in each HU (A.6); one OPTIONS row per HU joined with OR
def Message buildVepo(Message message) {
    def venums = p(message, 'venumList').split(',').findAll { it.trim() }.collect { it.trim() }
    def opts = []
    venums.eachWithIndex { v, i -> opts << ((i == 0 ? '' : 'OR ') + "VENUM EQ '${v}'") }
    if (!opts) opts << "VENUM EQ ''"
    return setRfc(message, readTable('VEPO', ['VENUM', 'MATNR', 'VEMNG', 'VEMEH'], opts))
}

// 9) T001W — supplying plant name + ADRNR (A.8, as in the Inbound Plan Flow 2)
def Message buildT001w(Message message) {
    return setRfc(message, readTable('T001W', ['WERKS', 'NAME1', 'ADRNR'],
        ["WERKS EQ '${p(message, 'werks')}'"]))
}

// 10) ADRC — supplying plant address (A.8, as in the Inbound Plan Flow 2)
def Message buildAdrc(Message message) {
    return setRfc(message, readTable('ADRC',
        ['ADDRNUMBER', 'NAME1', 'STREET', 'HOUSE_NUM1', 'CITY1', 'POST_CODE1', 'REGION', 'COUNTRY'],
        ["ADDRNUMBER EQ '${p(message, 'adrnr')}'"]))
}
