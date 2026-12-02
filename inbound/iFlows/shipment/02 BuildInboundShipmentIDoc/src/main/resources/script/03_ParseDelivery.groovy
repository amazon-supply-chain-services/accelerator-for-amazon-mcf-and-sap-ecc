/*
 * Flow 2 — BuildInboundShipmentIDoc
 * Parse BAPI_DELIVERY_GETLIST (design Appendix A.2): header, items (packaging items PSTYV=HUPM
 * excluded), and the shipment number from the document flow (VBTYP_N=8, POSNV=000000).
 * Sets: vstel, vsbed, kodat, wadat, lfdat (yyyyMMdd), kunnr (header KUNNR = Ship-To Party, padded to 10 digits),
 * tknum, ebeln (= VGBEL), vgpos, werks (supplying plant), itemsJson. No delivery data -> qualifies='false', reason DELIVERY_NOT_FOUND.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper
import groovy.json.JsonOutput

def Message processData(Message message) {
    def xml = new XmlSlurper().parseText(message.getBody(String))
    def d = { String v -> (v ?: '').trim().replace('-', '') }   // yyyy-MM-dd or yyyyMMdd -> yyyyMMdd
    def headers = xml.ET_DELIVERY_HEADER.item
    def items = xml.ET_DELIVERY_ITEM.item.findAll { it.PSTYV.text().trim() != 'HUPM' }

    if (headers.size() == 0 || items.size() == 0) {
        message.setProperty('qualifies', 'false')
        message.setProperty('reason', 'DELIVERY_NOT_FOUND')
        message.setProperty('itemsJson', '[]')
        return message
    }
    def h = headers[0]
    def tknum = ''
    xml.ET_DOCUMENT_FLOW.item.each { f ->
        if (f.VBTYP_N.text().trim() == '8' && f.POSNV.text().trim() == '000000') tknum = f.VBELN.text().trim()
    }
    def itemList = items.collect { i -> [
        posnr: i.POSNR.text().trim(), matnr: i.MATNR.text().trim(), lfimg: i.LFIMG.text().trim(),
        meins: i.MEINS.text().trim(), werks: i.WERKS.text().trim(),
        vgbel: i.VGBEL.text().trim(), vgpos: i.VGPOS.text().trim() ] }

    message.setProperty('vstel', h.VSTEL.text().trim())
    message.setProperty('vsbed', h.VSBED.text().trim())
    message.setProperty('kodat', d(h.KODAT.text()))
    message.setProperty('wadat', d(h.WADAT.text()))
    message.setProperty('lfdat', d(h.LFDAT.text()))
    def kunnr = h.KUNNR.text().trim()
    message.setProperty('kunnr', kunnr.isNumber() ? kunnr.padLeft(10, '0') : kunnr)
    message.setProperty('tknum', tknum)
    message.setProperty('ebeln', itemList[0].vgbel)
    message.setProperty('vgpos', itemList[0].vgpos)
    message.setProperty('werks', itemList[0].werks)
    message.setProperty('itemsJson', JsonOutput.toJson(itemList))
    return message
}
