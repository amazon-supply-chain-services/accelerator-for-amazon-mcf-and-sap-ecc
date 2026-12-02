/*
 * Flow 2 — BuildInboundShipmentIDoc
 * Assemble the canonical Delivery IDoc (DELVRY07 / DESADV) from the collected properties.
 * Source: design Appendix B.2 (segments), B.3 (example), B.4 (operation), A.5 (HU classification).
 * groovy.xml.MarkupBuilder escapes every value. Sets property idocXml AND the body (for logging).
 *
 * Ship mode: {{shipModeMap}}[VSBED] (e.g. 01=FULL_TRUCK_LOAD,02=SMALL_PARCEL,03=LESS_THAN_TRUCK_LOAD),
 * carried in E1EDL20-SHIPMODE so Submit uses it as is.
 * An unmapped VSBED throws (design C.2) because a wrong ship mode changes which fields are valid.
 * HUTYP: SMALL_PARCEL -> every HU is a CARTON with no parent. Otherwise a top-level HU (UEVEL
 * blank) with child HUs is a PALLET; every other HU is a CARTON and keeps UEVEL as its parent.
 * Destination: E1ADRM1 WE PARTN = the ship-to customer number KUNNR (delivery header). Submit maps it to the Amazon
 * facility with {{facilityMap}}. LIFNR carries the STO receiving plant (EKPO WERKS) for information only.
 * Action and ids: E1EDL44 ACT = delivery text 0001 and SID = delivery text 0003, both as they are in SAP
 * (blank allowed). Submit decodes POST or PUT from them; this builder does not.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonSlurper
import groovy.xml.MarkupBuilder
import java.text.SimpleDateFormat

def Message processData(Message message) {
    def p = { String k, String d = '' -> (message.getProperty(k) ?: d).toString().trim() }
    def vbeln = p('vbeln')

    def shipMode = parseMap(p('shipModeMap'))[p('vsbed')]
    if (!shipMode) throw new Exception("BuildInboundShipmentIDoc ${vbeln}: VSBED '${p('vsbed')}' has no entry in shipModeMap")

    def items = new JsonSlurper().parseText(p('itemsJson') ?: '[]')
    def hus   = new JsonSlurper().parseText(p('husJson') ?: '[]')
    def hupos = new JsonSlurper().parseText(p('huposJson') ?: '[]')
    def spd = (shipMode == 'SMALL_PARCEL')
    def parents = hus.findAll { it.uevel }.collect { it.uevel } as Set
    def now = new Date()

    def w = new StringWriter()
    def x = new MarkupBuilder(w)
    x.setDoubleQuotes(true)
    x.DELVRY07 {
        IDOC(BEGIN: '1') {
            EDI_DC40(SEGMENT: '1') {
                TABNAM('EDI_DC40'); DOCNUM("BTP_${vbeln}"); IDOCTYP('DELVRY07'); MESTYP('DESADV')
                DIRECT('1'); CREDAT(new SimpleDateFormat('yyyyMMdd').format(now)); CRETIM(new SimpleDateFormat('HHmmss').format(now))
            }
            E1EDL20(SEGMENT: '1') {
                VBELN(vbeln); VSTEL(p('vstel')); VSBED(p('vsbed')); SHIPMODE(shipMode); KODAT(p('kodat'))
                WADAT(p('wadat')); LFDAT(p('lfdat')); TKNUM(p('tknum'))
            }
            E1ADRM1(SEGMENT: '1') {
                PARVW('LF'); NAME1(p('addr_name')); STRAS(p('addr_street')); ORT01(p('addr_city'))
                PSTLZ(p('addr_zip')); REGIO(p('addr_region')); LAND1(p('addr_country')); TELF1(p('addr_phone'))
            }
            E1ADRM1(SEGMENT: '2') {
                PARVW('WE'); PARTN(p('kunnr')); LIFNR(p('rcvWerks')); LAND1(p('facilityCountry', 'US')); KNREF(p('marketplaceId'))
            }
            if (p('tknum')) E1EDL41(SEGMENT: '1') { QUALF('15'); BELNR(p('tknum')) }
            E1EDL41(SEGMENT: '2') { QUALF('02'); BELNR(p('ebeln')) }
            E1EDL44(SEGMENT: '1') { QUALF('PID'); BELNR(p('planId')) }
            E1EDL44(SEGMENT: '2') { QUALF('ACT'); BELNR(p('action')) }
            E1EDL44(SEGMENT: '3') { QUALF('SID'); BELNR(p('shipmentIdText')) }
            E1EDL37(SEGMENT: '1') {
                TKNUM(p('tknum')); VSART(p('vsart')); TDLNR(p('tdlnr')); EXTI1(p('exti1'))
                BOLNR(p('bolnr')); SIGNN(p('signn')); SCACD(p('scacd'))
            }
            items.eachWithIndex { li, i ->
                E1EDL28(SEGMENT: "${i + 1}") {
                    POSNR(li.posnr); MATNR(li.matnr); LFIMG(li.lfimg); MEINS(li.meins)
                    WERKS(li.werks); VGBEL(li.vgbel); VGPOS(li.vgpos)
                }
            }
            hus.eachWithIndex { h, i ->
                def pallet = !spd && !h.uevel && parents.contains(h.venum)
                E1EDL25(SEGMENT: "${i + 1}") {
                    VENUM(h.venum); EXIDV(h.exidv); BRGEW(h.brgew); GEWEI(h.gewei)
                    LAENG(h.laeng); BREIT(h.breit); HOEHE(h.hoehe); MEABM(h.meabm)
                    UEVEL(spd ? '' : (h.uevel ?: '')); HUTYP(pallet ? 'PALLET' : 'CARTON')
                }
            }
            hupos.eachWithIndex { u, i ->
                E1EDL26(SEGMENT: "${i + 1}") { VENUM(u.venum); MATNR(u.matnr); VEMNG(u.vemng); VEMEH(u.vemeh) }
            }
        }
    }
    def idocXml = '<?xml version="1.0" encoding="UTF-8"?>\n' + w.toString()
    message.setProperty('shipMode', shipMode)
    message.setProperty('idocXml', idocXml)
    message.setBody(idocXml)
    return message
}

def Map parseMap(String s) {
    (s ?: '').split(',').findAll { it.contains('=') }.collectEntries { e ->
        def kv = e.split('=', 2); [(kv[0].trim()): kv[1].trim()] }
}
