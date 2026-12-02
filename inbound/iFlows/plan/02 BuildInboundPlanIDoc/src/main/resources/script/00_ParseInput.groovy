/*
 * Flow 2 — BuildInboundPlanIDoc
 * FIRST step: parse the inbound request body { "ebeln": "...", "source": "..." } and set the
 * ebeln property that every downstream builder/parser relies on. Also tolerates ebeln arriving
 * as an HTTP header or query param (?ebeln=). Source: design section 4.1 contract.
 *
 * Without this, message.getProperty('ebeln') is null and the EKPO query renders
 * EBELN EQ 'null' -> 0 rows -> qualifies=false. Entry function: processData.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonSlurper

def Message processData(Message message) {
    def ebeln = ''
    try {
        def body = message.getBody(String)
        if (body?.trim()) ebeln = (new JsonSlurper().parseText(body).ebeln ?: '').toString().trim()
    } catch (e) { /* non-JSON or empty body — fall through to header/property */ }
    if (!ebeln) ebeln = (message.getHeader('ebeln', String) ?: '').toString().trim()
    if (!ebeln) ebeln = (message.getProperty('ebeln') ?: '').toString().trim()
    if (!ebeln) throw new Exception('BuildInboundPlanIDoc: ebeln is required (JSON body {"ebeln":"..."})')
    message.setProperty('ebeln', ebeln)
    return message
}
