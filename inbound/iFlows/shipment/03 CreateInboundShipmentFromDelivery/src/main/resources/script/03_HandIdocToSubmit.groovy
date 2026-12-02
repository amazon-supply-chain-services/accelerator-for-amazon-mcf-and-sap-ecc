/*
 * Flow 3 — CreateInboundShipmentFromDelivery (orchestrator)
 * After the IN_PROGRESS lock is saved, build the message for the shipment queue (design section 4.3): the body is the Delivery IDoc XML
 * (SubmitInboundShipment's contract) with one XML comment in front, <!--PLANMETA {json}-->, holding
 *   idempotencyToken  a new UUID for this submission
 *   vbeln             the delivery number, 10 digits
 * Only the body crosses the queue (a header does not), so ReadInboundShipmentsFromQueue reads the comment (08_QueueReader.groovy) and passes it on.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonOutput

def Message processData(Message message) {
    def idocXml = (message.getProperty('idocXml') ?: '').toString()
    def vbeln = (message.getProperty('vbeln') ?: '').toString().trim()
    if (vbeln.isNumber()) vbeln = vbeln.padLeft(10, '0')
    message.setBody(addMeta(idocXml, JsonOutput.toJson([idempotencyToken: UUID.randomUUID().toString(), vbeln: vbeln])))
    message.setHeader('Content-Type', 'application/xml')
    return message
}

/** The comment goes after an XML declaration when there is one (a declaration must come first), else in front of the document. */
String addMeta(String body, String meta) {
    String comment = '<!--PLANMETA ' + meta + '-->'
    def decl = (body =~ /^\s*<\?xml[^>]*\?>/)
    if (decl.find()) return body.substring(0, decl.end()) + '\n' + comment + body.substring(decl.end())
    return comment + '\n' + body
}
