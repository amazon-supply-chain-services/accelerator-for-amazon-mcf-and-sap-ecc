/*
 * Flow 2 — BuildInboundPlanIDoc
 * Assemble the Inbound Order IDoc XML from collected properties. Source: design Appendix B.5.
 * Multi-item: emits one item-segment block per itemList entry (keyed by POSEX = EBELP);
 * header segments once. Basic type is {{idocBasicType}} (default ORDERS05).
 * ACTION is a fixed 000 and is not read; SubmitInboundPlan decodes POST or PUT from the F01/F02 texts (design 4.5).
 * Destination: E1EDKA1 WE PARTN = kunnr (customer number of the receiving plant, T001W); Submit maps it to the Amazon
 * facility with {{facilityMap}}.
 */
import com.sap.gateway.ip.core.customdev.util.Message

def Message processData(Message message) {
    def g = { k, d='' -> message.getProperty(k) ?: d }
    def ebeln=g('ebeln'); def bsart=g('bsart','UB'); def aedat=g('aedat'); def ekorg=g('ekorg')
    def reswk=g('reswk'); def eindt=g('eindt')
    def plantName=g('addr_name'); def addrStreet=g('addr_street'); def addrCity=g('addr_city')
    def addrZip=g('addr_zip'); def addrRegion=g('addr_region'); def addrCountry=g('addr_country')
    def addrPhone=g('addr_phone'); def f01Text=g('f01Text'); def f02Text=g('f02Text')
    def basicType = g('idocBasicType','ORDERS05')
    def kunnr = g('kunnr'); def facilityCountry = g('facilityCountry','US')
    def action = '000'   // fixed; SubmitInboundPlan decodes POST or PUT from F01/F02
    def credat = new Date().format('yyyyMMdd'); def cretim = new Date().format('HHmmss')
    def rcvlad = "B2B${ekorg}100"
    def items = (message.getProperty('itemList') ?: [])

    def itemSegs = new StringBuilder()
    items.each { it ->
        itemSegs << """
    <E1EDP01 SEGMENT="1"><POSEX>${it.ebelp}</POSEX><PSTYP>${it.pstyp ?: '7'}</PSTYP><ACTION>${action}</ACTION>
      <MENGE>${it.menge}</MENGE><MENEE>${it.meins}</MENEE><CURCY>EUR</CURCY></E1EDP01>
    <E1EDP19 SEGMENT="1"><QUALF>002</QUALF><IDTNR>${it.matnr}</IDTNR></E1EDP19>
    <E1EDP19 SEGMENT="2"><QUALF>003</QUALF><IDTNR>${it.amazonSku}</IDTNR></E1EDP19>
    <E1EDP03 SEGMENT="1"><IDDAT>010</IDDAT><DATUM>${eindt}</DATUM></E1EDP03>
    <E1EDP20 SEGMENT="1"><WMENG>${it.menge}</WMENG><EDATU>${eindt}</EDATU></E1EDP20>
    <E1EDPT1 SEGMENT="1"><TDID>F01</TDID><TSSPRAS>E</TSSPRAS></E1EDPT1>
    <E1EDPT2 SEGMENT="1"><TDLINE></TDLINE></E1EDPT2>"""
    }
    def totalQty = items.sum { (it.menge as Double) } ?: 0
    def unit = items ? items[0].meins : 'ST'

    def idocXml = """<?xml version="1.0" encoding="UTF-8"?>
<${basicType}>
  <IDOC BEGIN="1">
    <EDI_DC40 SEGMENT="1">
      <TABNAM>EDI_DC40</TABNAM><DOCNUM>SANDBOX_${ebeln}</DOCNUM>
      <IDOCTYP>${basicType}</IDOCTYP><MESTYP>ORDRSP</MESTYP><MESCOD>CNC</MESCOD>
      <MESFCT>INB</MESFCT><DIRECT>1</DIRECT><STATUS>03</STATUS><SNDPRT>KU</SNDPRT>
      <RCVPOR>ESB_PORT</RCVPOR><CREDAT>${credat}</CREDAT><CRETIM>${cretim}</CRETIM><RCVLAD>${rcvlad}</RCVLAD>
    </EDI_DC40>
    <E1EDK01 SEGMENT="1"><ACTION>${action}</ACTION><BSART>${bsart}</BSART><CURCY>EUR</CURCY></E1EDK01>
    <E1EDK14 SEGMENT="1"><QUALF>008</QUALF><ORGID>${ekorg}</ORGID></E1EDK14>
    <E1EDK14 SEGMENT="2"><QUALF>012</QUALF><ORGID>${bsart}</ORGID></E1EDK14>
    <E1EDK03 SEGMENT="1"><IDDAT>022</IDDAT><DATUM>${aedat}</DATUM></E1EDK03>
    <E1EDK03 SEGMENT="2"><IDDAT>034</IDDAT><DATUM>${eindt}</DATUM></E1EDK03>
    <E1EDKA1 SEGMENT="1"><PARVW>LF</PARVW><PARTN>${reswk}</PARTN><NAME1>${plantName}</NAME1>
      <STRAS>${addrStreet}</STRAS><ORT01>${addrCity}</ORT01><REGIO>${addrRegion}</REGIO>
      <PSTLZ>${addrZip}</PSTLZ><LAND1>${addrCountry}</LAND1><TELF1>${addrPhone}</TELF1></E1EDKA1>
    <E1EDKA1 SEGMENT="2"><PARVW>WE</PARVW><PARTN>${kunnr}</PARTN><LAND1>${facilityCountry}</LAND1></E1EDKA1>
    <E1EDK02 SEGMENT="1"><QUALF>001</QUALF><BELNR>${ebeln}</BELNR><DATUM>${aedat}</DATUM></E1EDK02>
    <E1EDKT1 SEGMENT="1"><TDID>F01</TDID><TSSPRAS>E</TSSPRAS></E1EDKT1>
    <E1EDKT2 SEGMENT="1"><TDLINE>${f01Text}</TDLINE></E1EDKT2>
    <E1EDKT1 SEGMENT="2"><TDID>F02</TDID><TSSPRAS>E</TSSPRAS></E1EDKT1>
    <E1EDKT2 SEGMENT="2"><TDLINE>${f02Text}</TDLINE></E1EDKT2>${itemSegs}
    <E1EDS01 SEGMENT="1"><SUMID>001</SUMID><SUMME>${items.size()}</SUMME></E1EDS01>
    <E1EDS01 SEGMENT="2"><SUMID>002</SUMID><SUMME>${totalQty}</SUMME><SUNIT>${unit}</SUNIT></E1EDS01>
  </IDOC>
</${basicType}>"""

    message.setProperty('idocXml', idocXml)
    return message
}
