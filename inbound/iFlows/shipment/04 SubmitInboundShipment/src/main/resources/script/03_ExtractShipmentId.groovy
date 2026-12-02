/*
 * Flow 4 — SubmitInboundShipment
 * Step 5: capture the shipment id from the 202 response { "id": "..." } (design C.5).
 * POST: the id comes from the response and is required. PUT: the response id when present,
 * otherwise the id already carried by the IDoc (E1EDL44 SID).
 * The router after this step sends POST to the 0003 write (E.2), PUT straight to the Data Store.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonSlurper

def Message processData(Message message) {
    def body = message.getBody(String)
    def id = ''
    if (body?.trim()) {
        try { id = (new JsonSlurper().parseText(body).id ?: '').toString().trim() } catch (e) { id = '' }
    }
    def operation = (message.getProperty('operation') ?: '').toString()
    if (!id && operation == 'PUT') id = (message.getProperty('shipmentId') ?: '').toString().trim()
    if (!id) throw new Exception("SubmitInboundShipment ${message.getProperty('vbeln')}: no shipment id in the ${operation} response")
    message.setProperty('shipmentId', id)
    return message
}
