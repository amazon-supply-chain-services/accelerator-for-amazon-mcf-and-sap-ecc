/*
 * Flow 3 — CreateInboundPlanFromSTO (orchestrator)
 * After the IN_PROGRESS lock is committed, build the message for the plan queue (design section 4.3): the body is the IDoc XML
 * (SubmitInboundPlan's contract) with one XML comment in front, <!--PLANMETA {json}-->, holding
 *   idempotencyToken  a new UUID for this submission
 *   ebeln             the STO number, 10 digits
 * Only the body crosses the queue (a header does not), so ReadInboundPlansFromQueue reads the comment (08_QueueReader.groovy) and passes it on.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonOutput

def Message processData(Message message) {
    def idocXml = (message.getProperty('idocXml') ?: '').toString()
    def ebeln = (message.getProperty('ebeln') ?: '').toString().trim()
    if (ebeln.isNumber()) ebeln = ebeln.padLeft(10, '0')
    message.setBody(addMeta(idocXml, JsonOutput.toJson([idempotencyToken: UUID.randomUUID().toString(), ebeln: ebeln])))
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
