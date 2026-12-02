/*
 * Flow 3 — CreateInboundPlanFromSTO (orchestrator)
 * Parse the BuildInboundPlanIDoc response and set routing properties.
 * Source: design section 3 (Flow 3) + 4.2.
 *   qualifies=false  -> skip (no lock, no Amazon call); end.
 *   qualifies=true   -> set F01=IN_PROGRESS lock (next step), then call SubmitInboundPlan.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonSlurper

def Message processData(Message message) {
    def r = new JsonSlurper().parseText(message.getBody(String))
    message.setProperty('ebeln',     r.ebeln)
    message.setProperty('qualifies', r.qualifies as boolean)
    message.setProperty('idocXml',   r.idocXml ?: '')
    // Router after this step: ${property.qualifies} = 'true' -> lock + submit; else end.
    return message
}
