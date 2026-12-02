/*
 * Flow 3 — CreateInboundShipmentFromDelivery (orchestrator)
 * Parse the BuildInboundShipmentIDoc response (design §4.2) and set routing properties:
 *   { vbeln, qualifies, reason, idocXml }
 * Router after this step: ${property.qualifies} = 'true' -> lock + submit; default -> log + end.
 * qualifies is set as the String 'true' / 'false'.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonSlurper

def Message processData(Message message) {
    def r = new JsonSlurper().parseText(message.getBody(String))
    message.setProperty('vbeln',     (r.vbeln ?: '').toString())
    message.setProperty('qualifies', (r.qualifies == true).toString())
    message.setProperty('reason',    (r.reason ?: '').toString())
    message.setProperty('idocXml',   (r.idocXml ?: '').toString())
    return message
}
