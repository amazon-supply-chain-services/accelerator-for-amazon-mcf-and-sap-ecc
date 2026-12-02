/*
 * Flow 8 - ReadInboundShipmentsFromQueue (design Flow 8).
 *   setMonitorReference  reads the PLANMETA comment that Flows 3 and 6 put in front of the IDoc (token, delivery number) and removes it, then sets
 *                        the header SAP_ApplicationID = the delivery number, so the run is found by delivery number in Monitor
 *   setFinalAttempt      finalAttempt = true when SAPJMSRetries (0 on the first delivery, set by the JMS sender in this flow) is at least
 *                        shipmentJmsRetryCount; set as a property (the router in the Exception Subprocess tests it)
 * Total attempts = shipmentJmsRetryCount + 1.
 *
 * Only the body crosses the queue and the ProcessDirect call, never a header or a property. So the values travel in the body, as one XML
 * comment in front of the IDoc:  <!--PLANMETA {json}-->
 *   Flows 3 and 6 -> Flow 8 : idempotencyToken, vbeln
 *   Flow 8 -> Flow 4        : idempotencyToken, finalAttempt, retries, vbeln   (read and removed by 01_ParseIdoc.groovy of SubmitInboundShipment)
 * A queue message without the comment gets a new token and no delivery number.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonOutput
import groovy.json.JsonSlurper

/** Moves the values of the comment from Flows 3 and 6 into the properties idempotencyToken and vbeln, and removes the comment from the body. */
def void readQueueMeta(Message message) {
    String body = (message.getBody(String) ?: '').toString()
    def m = (body =~ /(?s)<!--PLANMETA\s*(.*?)\s*-->\r?\n?/)
    if (!m.find()) return
    def meta = [:]
    try { meta = new JsonSlurper().parseText(m.group(1)) } catch (Exception e) { meta = [:] }
    message.setBody(body.substring(0, m.start()) + body.substring(m.end()))
    if (meta.idempotencyToken) message.setProperty('idempotencyToken', meta.idempotencyToken.toString())
    if (meta.vbeln) message.setProperty('vbeln', meta.vbeln.toString())
}

def Message setMonitorReference(Message message) {
    readQueueMeta(message)
    def vbeln = (message.getProperty('vbeln') ?: '').toString().trim()
    if (vbeln) message.setHeader('SAP_ApplicationID', vbeln)
    return message
}

def Message setFinalAttempt(Message message) {
    int retries = 0, count = 3
    try { retries = (message.getHeader('SAPJMSRetries', String) ?: '0').toString().trim() as int } catch (ignored) { }
    try { count = (message.getProperty('shipmentJmsRetryCount') ?: '3').toString().trim() as int } catch (ignored) { }
    String last = (retries >= count) ? 'true' : 'false'
    message.setProperty('finalAttempt', last)

    String token = (message.getProperty('idempotencyToken') ?: UUID.randomUUID().toString()).toString()
    String vbeln = (message.getProperty('vbeln') ?: '').toString().trim()
    String meta = JsonOutput.toJson([idempotencyToken: token, finalAttempt: last, retries: retries.toString(), vbeln: vbeln])
    message.setBody(addMeta((message.getBody(String) ?: '').toString(), meta))
    return message
}

/** The comment goes after an XML declaration when there is one (a declaration must come first), else in front of the document. */
String addMeta(String body, String meta) {
    String comment = '<!--PLANMETA ' + meta + '-->'
    def decl = (body =~ /^\s*<\?xml[^>]*\?>/)
    if (decl.find()) return body.substring(0, decl.end()) + '\n' + comment + body.substring(decl.end())
    return comment + '\n' + body
}
