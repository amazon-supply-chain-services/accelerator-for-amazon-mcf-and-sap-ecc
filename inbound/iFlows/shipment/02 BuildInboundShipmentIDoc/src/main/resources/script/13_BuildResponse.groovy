/*
 * Flow 2 — BuildInboundShipmentIDoc
 * Assemble the builder response for the orchestrator (design §4.2):
 *   { vbeln, qualifies, reason, idocXml }
 * Read-only flow: no SAP writes, no Amazon calls. idocXml only when qualifies=true.
 * Every exit route (qualified or not) ends here.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonOutput

def Message processData(Message message) {
    def qualifies = (message.getProperty('qualifies') ?: 'false').toString() == 'true'
    def resp = [
        vbeln     : message.getProperty('vbeln'),
        qualifies : qualifies,
        reason    : qualifies ? '' : (message.getProperty('reason') ?: ''),
        idocXml   : qualifies ? (message.getProperty('idocXml') ?: '') : ''
    ]
    message.setBody(JsonOutput.toJson(resp))
    message.setHeader('Content-Type', 'application/json')
    return message
}
