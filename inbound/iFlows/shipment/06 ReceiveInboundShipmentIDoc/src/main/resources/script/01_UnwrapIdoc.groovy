/*
 * Flow 6 — ReceiveInboundShipmentIDoc  (SAP-push entry; transport shim)
 * Source: design §3 Flow 6. On this path SAP sets the 0001 IN_PROGRESS lock when it emits the IDoc,
 * so this flow makes no SAP writes. It sends the Delivery IDoc (DELVRY07) to the shipment queue (design 4.3).
 * The IDoc must carry E1EDL20 SHIPMODE, E1ADRM1 WE PARTN (ship-to customer KUNNR) and E1EDL44 PID/ACT/SID
 * as defined in Appendix B and design 4.5; Submit decodes POST or PUT from ACT/SID and validates the rest.
 * The queue message carries one XML comment in front of the IDoc, <!--PLANMETA {json}-->, with
 *   idempotencyToken  a new UUID for this submission; SubmitInboundShipment sends it unchanged on every attempt
 *   vbeln             the delivery number (E1EDL20 VBELN)
 * Only the body crosses the queue (a header does not), so ReadInboundShipmentsFromQueue reads the comment (08_QueueReader.groovy) and passes it on.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper
import groovy.json.JsonOutput

def Message processData(Message message) {
    def body = message.getBody(String) ?: ''
    if (body.contains('<IDOC') && body.contains('E1EDL20')) {
        message.setBody(addMeta(body, JsonOutput.toJson([idempotencyToken: UUID.randomUUID().toString(), vbeln: vbeln(body)])))
        message.setHeader('Content-Type', 'application/xml')
        return message
    }
    throw new Exception('ReceiveInboundShipmentIDoc: no Delivery IDoc (IDOC with E1EDL20) found in inbound payload')
}

// The delivery number, 10 digits; blank when the IDoc cannot be read (SubmitInboundShipment reports that case).
def String vbeln(String xml) {
    try {
        def idoc = new XmlSlurper().parseText(xml)
        def root = (idoc.name() == 'IDOC') ? idoc : idoc.depthFirst().find { it.name() == 'IDOC' }
        def v = (root?.E1EDL20?.VBELN?.text() ?: '').trim()
        return v.isNumber() ? v.padLeft(10, '0') : v
    } catch (Exception e) {
        return ''
    }
}

/** The comment goes after an XML declaration when there is one (a declaration must come first), else in front of the document. */
String addMeta(String body, String meta) {
    String comment = '<!--PLANMETA ' + meta + '-->'
    def decl = (body =~ /^\s*<\?xml[^>]*\?>/)
    if (decl.find()) return body.substring(0, decl.end()) + '\n' + comment + body.substring(decl.end())
    return comment + '\n' + body
}
