import groovy.util.XmlSlurper
import groovy.json.JsonOutput
import com.sap.gateway.ip.core.customdev.util.Message

/**
 * ISN R3 step 17 - Check BAPI Return (design Appendix B.3, rule R-RETURN).
 *
 * Input body: BAPI_GOODSMVT_CREATE response.
 * MATERIALDOCUMENT is the success flag.
 *   POSTED   : MATERIALDOCUMENT filled and no RETURN row of type E or A.
 *              Sets ISN_MaterialDocument, ISN_MaterialDocumentYear and replaces the body with the
 *              dedup entry (Appendix C) for 'Write Dedup Key'.
 *   REJECTED : otherwise. ISN_ErrorText holds the delivery and every RETURN row, for the DLQ.
 * Router 'Posted?' (step 18): ${property.ISN_Result} = 'POSTED' -> Write Dedup Key; default -> Park In DLQ.
 */
Message checkBapiReturn(Message message) {
    def xml = new XmlSlurper().parseText(message.getBody(String))
    def matDoc = xml.MATERIALDOCUMENT.text().trim()
    def rows = xml.RETURN.item.collect { r ->
        "${r.TYPE.text()} ${r.ID.text()}/${r.NUMBER.text()} ${r.MESSAGE.text()}".toString() }
    def bad = xml.RETURN.item.findAll { it.TYPE.text().trim() in ['E', 'A'] }

    if (!matDoc || bad.size() > 0) {
        message.setProperty('ISN_Result', 'REJECTED')
        message.setProperty('ISN_ErrorText', ("Goods receipt not posted for delivery ${p(message, 'vbeln')}: " +
                            (rows ? rows.join(' | ') : 'no material document returned')).toString())
        println("ISN: " + message.getProperty('ISN_ErrorText'))
        return message
    }

    def year = xml.MATDOCUMENTYEAR.text().trim()
    message.setProperty('ISN_Result', 'POSTED')
    message.setProperty('ISN_MaterialDocument', matDoc)
    message.setProperty('ISN_MaterialDocumentYear', year)
    message.setBody(JsonOutput.toJson([
        notificationId      : p(message, 'ISN_NotificationId'),
        updatedTime         : p(message, 'ISN_UpdatedTime'),
        shipmentId          : p(message, 'ISN_ShipmentId'),
        vbeln               : p(message, 'vbeln'),
        materialDocument    : matDoc,
        materialDocumentYear: year
    ]))
    message.setHeader('Content-Type', 'application/json')
    println("ISN: delivery ${p(message, 'vbeln')} goods receipt posted, material document ${matDoc}/${year}")
    return message
}

private String p(Message m, String k) { (m.getProperty(k) ?: '').toString() }
