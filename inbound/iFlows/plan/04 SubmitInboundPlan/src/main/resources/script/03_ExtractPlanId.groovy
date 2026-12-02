/*
 * Flow 4 - SubmitInboundPlan
 * Step 3: capture the plan id from the create / update response { "id": "..." } (design C.5).
 * POST: the id comes from the response and is required. PUT: the response id when present,
 * otherwise the id already carried by the IDoc (F02).
 * The router after this step sends POST to the F02 write (E.1a), PUT straight to the Data Store entry.
 * The Data Store entry itself is built by 05_BuildDataStoreEntry.groovy, after the F02 write.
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
    if (!id && operation == 'PUT') id = (message.getProperty('f02Text') ?: '').toString().trim()
    if (!id) throw new Exception("SubmitInboundPlan ${message.getProperty('ebeln')}: no plan id in the ${operation} response")
    message.setProperty('inboundPlanId', id)
    return message
}
