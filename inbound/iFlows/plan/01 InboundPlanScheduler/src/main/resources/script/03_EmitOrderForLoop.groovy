/*
 * Flow 1 — InboundPlanScheduler
 * Inside the Looping Process Call: emit the minimal JSON for the current STO so it can be
 * handed to CreateInboundPlanFromSTO over ProcessDirect.
 * Source: design section 4.1 contract  { "ebeln": "...", "source": "SCHEDULER" }.
 *
 * Loop condition on the Looping Process Call (router expression, single quotes):
 *   ${property.loopIndex} < ${property.orderCount}
 * Increment loopIndex after each iteration (Content Modifier or this script).
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonOutput

def Message processData(Message message) {
    def ebelnList = message.getProperty('ebelnList') ?: []
    def idx       = (message.getProperty('loopIndex') ?: 0) as int
    if (idx < ebelnList.size()) {
        def ebeln = ebelnList[idx].toString()
        message.setProperty('currentEbeln', ebeln)
        message.setBody(JsonOutput.toJson([ ebeln: ebeln, source: 'SCHEDULER' ]))
        message.setHeader('Content-Type', 'application/json')
    }
    message.setProperty('loopIndex', idx + 1)   // advance for the next iteration
    return message
}
