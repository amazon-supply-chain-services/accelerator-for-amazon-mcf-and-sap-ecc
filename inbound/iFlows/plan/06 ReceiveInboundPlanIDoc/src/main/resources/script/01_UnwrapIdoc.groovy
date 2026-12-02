/*
 * Flow 6 — ReceiveInboundPlanIDoc  (SAP-push entry; PURE transport shim)
 * Source: design section 3 (Flow 6). SAP sets the F01 IN_PROGRESS lock when it fires the IDoc
 * event, so this flow makes NO SAP writes. It unwraps the inbound envelope to the bare Inbound
 * Order IDoc XML and sends it to the plan queue (design section 4.3). The next step is the JMS send.
 *
 * If the sender adapter already delivers the bare IDoc XML, the IDoc stays as it is.
 * The queue message carries one XML comment in front of the IDoc, <!--PLANMETA {json}-->, with
 *   idempotencyToken  a new UUID for this submission; SubmitInboundPlan sends it unchanged on every attempt
 *   ebeln             the order number (E1EDK02 BELNR, QUALF 001)
 * Only the body crosses the queue (a header does not), so ReadInboundPlansFromQueue reads the comment (08_QueueReader.groovy) and passes it on.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper
import groovy.json.JsonOutput

def Message processData(Message message) {
    def body = message.getBody(String)
    if (body.contains('<IDOC') || body.contains('ORDERS05') || body.contains('FSHORD03')) {
        message.setBody(addMeta(body, JsonOutput.toJson([idempotencyToken: UUID.randomUUID().toString(), ebeln: belnr(body)])))
        message.setHeader('Content-Type', 'application/xml')
        return message
    }
    throw new Exception('ReceiveInboundPlanIDoc: no IDoc document found in inbound payload')
}

// The order number; blank when the IDoc cannot be read (SubmitInboundPlan reports that case).
def String belnr(String xml) {
    try {
        def idoc = new XmlSlurper().parseText(xml)
        def root = (idoc.name() == 'IDOC') ? idoc : idoc.depthFirst().find { it.name() == 'IDOC' }
        return (root?.E1EDK02?.find { it.QUALF.text().trim() == '001' }?.BELNR?.text() ?: '').trim()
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
