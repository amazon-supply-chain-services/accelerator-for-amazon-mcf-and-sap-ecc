/*
 * Flow 7 — TestInboundShipment  (test-only HTTPS entry)
 * Source: design §3 Flow 7. A Postman/HTTPS caller posts { "vbeln": "0080018944" } (or sends a
 * vbeln header). This normalizes it to the ProcessDirect contract the scheduler uses (§4.1),
 * { vbeln, source: "TEST" }, so the downstream path is identical to production.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonSlurper
import groovy.json.JsonOutput

def Message processData(Message message) {
    def vbeln = ''
    try {
        def inBody = message.getBody(String)
        if (inBody?.trim()) vbeln = (new JsonSlurper().parseText(inBody).vbeln ?: '').toString().trim()
    } catch (e) { }
    if (!vbeln) vbeln = (message.getHeader('vbeln', String) ?: '').toString().trim()
    if (!vbeln) throw new Exception('TestInboundShipment: vbeln is required (JSON body {"vbeln":"..."} or header)')
    if (vbeln.isNumber()) vbeln = vbeln.padLeft(10, '0')

    message.setBody(JsonOutput.toJson([ vbeln: vbeln, source: 'TEST' ]))
    message.setHeader('Content-Type', 'application/json')
    return message
}
