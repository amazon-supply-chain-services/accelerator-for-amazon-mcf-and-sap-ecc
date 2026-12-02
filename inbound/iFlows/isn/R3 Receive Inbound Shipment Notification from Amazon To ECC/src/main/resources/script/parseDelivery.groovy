import groovy.util.XmlSlurper
import groovy.json.JsonOutput
import com.sap.gateway.ip.core.customdev.util.Message

/**
 * ISN R3 step 10 - Parse Delivery (design Appendix A.1, rule R-DELIVERY).
 *
 * Input body: BAPI_DELIVERY_GETLIST response.
 * Rejected (ISN_Result = 'REJECTED', reason in ISN_ErrorText) when:
 *   - RETURN has a row of type E or A
 *   - no ET_DELIVERY_HEADER row comes back
 *   - the delivery has no items other than packaging items (PSTYV = HUPM)
 * Otherwise sets:
 *   ISN_Plant     - ET_DELIVERY_HEADER.WERKS (receiving plant of the STO delivery)
 *   ISN_ItemsJson - [{posnr, matnr, meins, vgbel, vgpos}] (ET_DELIVERY_ITEM without HUPM items)
 * Router 'Delivery Found?' (step 11): ${property.ISN_Result} = 'REJECTED' -> Park In DLQ.
 */
Message parseDelivery(Message message) {
    def vbeln = (message.getProperty('vbeln') ?: '').toString()
    def xml = new XmlSlurper().parseText(message.getBody(String))

    def bad = xml.RETURN.item.findAll { it.TYPE.text().trim() in ['E', 'A'] }
    def headers = xml.ET_DELIVERY_HEADER.item
    def items = xml.ET_DELIVERY_ITEM.item.findAll { it.PSTYV.text().trim() != 'HUPM' }

    String reason = null
    if (bad.size() > 0) {
        reason = "Delivery ${vbeln} not read: " + bad.collect { r ->
            "${r.TYPE.text()} ${r.ID.text()}/${r.NUMBER.text()} ${r.MESSAGE.text()}".toString() }.join(' | ')
    } else if (headers.size() == 0) {
        reason = "Delivery ${vbeln} not found in SAP"
    } else if (items.size() == 0) {
        reason = "Delivery ${vbeln} has no items"
    }

    if (reason) {
        message.setProperty('ISN_Result', 'REJECTED')
        message.setProperty('ISN_ErrorText', reason.toString())
        println("ISN: " + reason)
        return message
    }

    def list = items.collect { i -> [
        posnr: i.POSNR.text().trim(), matnr: i.MATNR.text().trim(), meins: i.MEINS.text().trim(),
        vgbel: i.VGBEL.text().trim(), vgpos: i.VGPOS.text().trim() ] }
    message.setProperty('ISN_Plant', headers[0].WERKS.text().trim())
    message.setProperty('ISN_ItemsJson', JsonOutput.toJson(list))
    return message
}
