/*
 * Flow 2 — BuildInboundShipmentIDoc
 * FIRST step: parse the request body { "vbeln": "...", "source": "..." } (design §4.1/§4.2) and set
 * the vbeln property every builder/parser relies on, padded to 10 digits (VBBK TDNAME, VPOBJKEY).
 * Also tolerates vbeln as a header or property. Initialises qualifies='true' and reason=''; each
 * later check only downgrades qualifies. Entry function: processData.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonSlurper

def Message processData(Message message) {
    def vbeln = ''
    try {
        def body = message.getBody(String)
        if (body?.trim()) vbeln = (new JsonSlurper().parseText(body).vbeln ?: '').toString().trim()
    } catch (e) { /* non-JSON or empty body — fall through to header/property */ }
    if (!vbeln) vbeln = (message.getHeader('vbeln', String) ?: '').toString().trim()
    if (!vbeln) vbeln = (message.getProperty('vbeln') ?: '').toString().trim()
    if (!vbeln) throw new Exception('BuildInboundShipmentIDoc: vbeln is required (JSON body {"vbeln":"..."})')
    if (vbeln.isNumber()) vbeln = vbeln.padLeft(10, '0')
    message.setProperty('vbeln', vbeln)
    message.setProperty('qualifies', 'true')
    message.setProperty('reason', '')
    return message
}
