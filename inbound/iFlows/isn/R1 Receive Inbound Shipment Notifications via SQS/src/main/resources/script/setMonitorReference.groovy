import groovy.json.JsonSlurper
import com.sap.gateway.ip.core.customdev.util.Message

/**
 * ISN R1 and R2 - Set Monitor Reference (the same file in both flows).
 *
 * Sets the header SAP_ApplicationID to the delivery number of the notification: Payload.inboundShipmentReceiptNotification.externalReferenceId,
 * zero-padded to 10 digits when numeric (the rule R3 uses for the delivery number). Monitor shows the header as the Application Message ID, so
 * one search finds every run of a delivery in R1, R2 and R3. The step runs right after Set Initial Parameters, before anything that can fail,
 * so a failed or retried run carries it too. The body is not changed.
 *
 * No externalReferenceId, a body that is not one JSON notification, or an empty body: no header, no error (R3 decides what to do with such a message).
 * Headers do not cross the JMS queue between R1 and R2, so each flow sets its own.
 */
Message setMonitorReference(Message message) {
    try {
        def json = new JsonSlurper().parseText(message.getBody(String) ?: '')
        if (json instanceof Map) {
            String ref = (json.Payload?.inboundShipmentReceiptNotification?.externalReferenceId ?: '').toString().trim()
            String applicationId = (ref ==~ /\d{1,10}/) ? ref.padLeft(10, '0') : ref
            if (applicationId) message.setHeader('SAP_ApplicationID', applicationId)
        }
    } catch (Exception e) {
        println('ISN: setMonitorReference could not read the body - ' + e.getMessage())
    }
    return message
}
