/*
 * Flow 3 - CreateInboundShipmentFromDelivery, step after 'Set Initial Parameters' (design 7.2).
 * Sets the header SAP_ApplicationID to the delivery number, so Monitor shows it as the Application Message ID
 * and the message list filters on it. Nothing in the flows reads this header.
 * Input: body JSON { "vbeln": "...", "source": "..." } (design 4.1) from the scheduler or the test flow.
 * The number is padded to 10 digits, the form of the SAP delivery number (and of the Flow 4 reference).
 * An unreadable body leaves the header unset; the flow carries on.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonSlurper

def Message setMonitorReference(Message message) {
    def vbeln = ''
    try {
        vbeln = (new JsonSlurper().parseText(message.getBody(String) ?: '')?.vbeln ?: '').toString().trim()
    } catch (Exception e) {
        vbeln = ''
    }
    if (vbeln.isNumber()) vbeln = vbeln.padLeft(10, '0')
    if (vbeln) message.setHeader('SAP_ApplicationID', vbeln)
    return message
}
