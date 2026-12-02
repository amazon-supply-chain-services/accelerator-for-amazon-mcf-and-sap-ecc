/*
 * Flow 2 - BuildInboundShipmentIDoc
 * Parse the delivery texts 0001 (action) and 0003 (shipment id). The two values are passed on as they are
 * (properties action and shipmentIdText -> E1EDL44 ACT and SID); this step does NOT decide POST or PUT.
 * SubmitInboundShipment decodes the operation (design 4.5): blank = POST, REPROCESS = PUT, ids as needed.
 * Source: design section 3 Flow 2 qualify rules + Appendix B.4.
 *   action blank, 0003 blank             -> qualifies (Submit decodes a POST)
 *   action blank, 0003 has an id         -> qualifies='false', reason SHIPMENT_EXISTS (a shipment is already recorded)
 *   action REPROCESS (0003 id or blank)  -> qualifies (Submit decodes a PUT; with no id it refuses it and Report
 *                                           Failure writes FAILURE)
 *   anything else                        -> qualifies='false', reason ALREADY_<action>
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper

def Message processData(Message message) {
    def tAct = (message.getProperty('textIdAction') ?: '0001').toString().trim()
    def tSid = (message.getProperty('textIdShipmentId') ?: '0003').toString().trim()
    def xml = new XmlSlurper().parseText(message.getBody(String))
    def action = ''; def shipmentId = ''
    xml.TEXT_LINES.item.each { it ->
        def id = it.TDID.text().trim()
        def ln = it.TDLINE.text().trim()
        if (id == tAct && ln && !action)     action = ln
        if (id == tSid && ln && !shipmentId) shipmentId = ln
    }
    message.setProperty('action', action)
    message.setProperty('shipmentIdText', shipmentId)

    if (action == '') {
        if (shipmentId) {
            message.setProperty('qualifies', 'false')
            message.setProperty('reason', 'SHIPMENT_EXISTS')
        }
    } else if (action != 'REPROCESS') {
        message.setProperty('qualifies', 'false')
        message.setProperty('reason', "ALREADY_${action}".toString())
    }
    return message
}
