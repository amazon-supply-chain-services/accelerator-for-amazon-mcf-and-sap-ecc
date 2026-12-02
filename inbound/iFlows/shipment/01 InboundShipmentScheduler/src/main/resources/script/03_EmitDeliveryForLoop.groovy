/*
 * Flow 1 — InboundShipmentScheduler
 * Inside the Looping Process Call: emit the minimal JSON for the current delivery so it can be
 * handed to CreateInboundShipmentFromDelivery over ProcessDirect.
 * Source: design section 4.1 contract  { "vbeln": "...", "source": "SCHEDULER" }.
 *
 * Loop condition on the Looping Process Call:
 *   ${property.loopIndex} < ${property.deliveryCount}
 * loopIndex is advanced here after each iteration.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonOutput

def Message processData(Message message) {
    def vbelnList = message.getProperty('vbelnList') ?: []
    def idx       = (message.getProperty('loopIndex') ?: 0) as int
    if (idx < vbelnList.size()) {
        def vbeln = vbelnList[idx].toString()
        message.setProperty('currentVbeln', vbeln)
        message.setBody(JsonOutput.toJson([ vbeln: vbeln, source: 'SCHEDULER' ]))
        message.setHeader('Content-Type', 'application/json')
    }
    message.setProperty('loopIndex', idx + 1)   // advance for the next iteration
    return message
}
