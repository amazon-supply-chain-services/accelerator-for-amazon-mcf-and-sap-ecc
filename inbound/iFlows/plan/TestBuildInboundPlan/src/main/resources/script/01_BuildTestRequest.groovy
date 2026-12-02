/*
 * Flow 7 — TestInboundPlan  (test-only HTTPS entry)
 * Source: design section 3 (Flow 7). A Postman/HTTPS caller posts { "ebeln": "4500022811" }.
 * This normalizes it to the same ProcessDirect contract the scheduler uses and forwards to
 * CreateInboundPlanFromSTO — so the downstream path is identical to production.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonSlurper
import groovy.json.JsonOutput

def Message processData(Message message) {
    def ebeln = ''
    try {
        def inBody = message.getBody(String)
        if (inBody?.trim()) ebeln = (new JsonSlurper().parseText(inBody).ebeln ?: '').toString()
    } catch(e) { }
    if (!ebeln) ebeln = (message.getHeader('ebeln', String) ?: '').toString()  // allow ?ebeln= or header
    if (!ebeln) throw new Exception('TestInboundPlan: ebeln is required (JSON body {"ebeln":"..."} or header)')

    message.setBody(JsonOutput.toJson([ ebeln: ebeln, source: 'TEST' ]))
    message.setHeader('Content-Type', 'application/json')
    return message
}
