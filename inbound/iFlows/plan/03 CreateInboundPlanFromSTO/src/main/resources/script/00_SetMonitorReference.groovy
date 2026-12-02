/*
 * Flow 3 - CreateInboundPlanFromSTO, step after 'Set Initial Parameters'.
 * Sets the header SAP_ApplicationID to the STO number, so Monitor shows it as the Application Message ID
 * and the message list filters on it. Nothing in the flows reads this header.
 * Input: body JSON { "ebeln": "...", "source": "..." } (design 4.1) from the scheduler or the test flow.
 * The number is padded to 10 digits, the form of the SAP purchase order number (and of the Flow 4 reference).
 * An unreadable body leaves the header unset; the flow carries on.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonSlurper

def Message setMonitorReference(Message message) {
    def ebeln = ''
    try {
        ebeln = (new JsonSlurper().parseText(message.getBody(String) ?: '')?.ebeln ?: '').toString().trim()
    } catch (Exception e) {
        ebeln = ''
    }
    if (ebeln.isNumber()) ebeln = ebeln.padLeft(10, '0')
    if (ebeln) message.setHeader('SAP_ApplicationID', ebeln)
    return message
}
