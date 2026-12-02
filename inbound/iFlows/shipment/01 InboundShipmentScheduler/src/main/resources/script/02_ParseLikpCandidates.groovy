/*
 * Flow 1 — InboundShipmentScheduler
 * Parse the LIKP RFC_READ_TABLE response into a candidate delivery list.
 * Source: design Appendix A.1. Rows look like "0080018944|NL  |20261023"; LFART comes back
 * padded to 4 chars, so split on '|' with -1 and trim every value.
 *
 * The 0001 action check is NOT done here: 0001 is a delivery header text (RFC_READ_TEXT),
 * not a LIKP column. BuildInboundShipmentIDoc (Flow 2) reads it and sets qualifies; the
 * orchestrator (Flow 3) ends deliveries that do not qualify.
 *
 * Sets: deliveryList, vbelnList, deliveryCount (int, loop bound), loopIndex = 0,
 *       hasDeliveries ('true'/'false', read by the Router).
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper

def Message processData(Message message) {
    def body = message.getBody(String)
    def xml  = new XmlSlurper().parseText(body)
    def deliveryList = []
    xml.DATA.item.each { item ->
        def fields = item.WA.text().split('\\|', -1)
        if (fields.size() >= 3 && fields[0].trim()) {
            deliveryList << [
                vbeln : fields[0].trim(),  // VBELN
                lfart : fields[1].trim(),  // LFART
                aedat : fields[2].trim()   // AEDAT (last change date)
            ]
        }
    }
    def vbelnList = deliveryList.collect { it.vbeln }.unique()
    message.setProperty('deliveryList',  deliveryList)
    message.setProperty('vbelnList',     vbelnList)
    message.setProperty('deliveryCount', vbelnList.size())
    message.setProperty('loopIndex',     0)
    message.setProperty('hasDeliveries', vbelnList.isEmpty() ? 'false' : 'true')
    message.setBody("Scheduler — ${vbelnList.size()} candidate delivery(ies): ${vbelnList.join(', ')}")
    return message
}
