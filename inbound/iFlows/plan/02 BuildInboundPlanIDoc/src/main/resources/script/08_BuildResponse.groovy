/*
 * Flow 2 — BuildInboundPlanIDoc
 * Assemble the builder response for the orchestrator. Source: design section 4.2.
 * Read-only flow: no SAP writes, no Amazon calls. idocXml present only when qualifies=true.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonOutput

def Message processData(Message message) {
    def qualifies = (message.getProperty('qualifies') ?: false) as boolean
    // open-check: also require at least one open EKPO item
    def openItems = (message.getProperty('openItemCount') ?: 0) as int
    if (openItems == 0) qualifies = false
    // a plan has one destination: open items on more than one receiving plant do not qualify
    if ((message.getProperty('multiPlant') ?: 'false').toString() == 'true') qualifies = false

    def resp = [
        ebeln     : message.getProperty('ebeln'),
        qualifies : qualifies,
        idocXml   : qualifies ? (message.getProperty('idocXml') ?: '') : ''
    ]
    message.setBody(JsonOutput.toJson(resp))
    message.setHeader('Content-Type', 'application/json')
    return message
}
