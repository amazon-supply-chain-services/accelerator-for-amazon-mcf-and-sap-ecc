/*
 * Flow 5 — PollInboundPlan
 * Step 2a: parse one Data Store entry and set properties. Also evaluate the max-age guard.
 * Source: design section 5 + 4.4. Entry (XML, one split part from Data Store Select):
 *   <message id="EBELN"><InboundPlanEntry><ebeln/><inboundPlanId/><timestamp/></InboundPlanEntry></message>
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper

def Message processData(Message message) {
    def root = new XmlSlurper().parseText(message.getBody(String))
    def e = root.name() == 'InboundPlanEntry' ? root : root.depthFirst().find { it.name() == 'InboundPlanEntry' }
    if (e == null) throw new IllegalStateException('Data Store entry has no InboundPlanEntry element')
    def ts = e.timestamp.text().trim()
    def ebeln = e.ebeln.text().trim()
    if (ebeln) message.setHeader('SAP_ApplicationID', ebeln)   // Monitor reference (STO number), matches Flow 3/4
    message.setProperty('ebeln',          ebeln)
    message.setProperty('inboundPlanId',  e.inboundPlanId.text().trim())
    message.setProperty('entryTimestamp', ts)

    // Max-age guard (R3/F9): if the entry is older than {{maxPlanAgeHours}} the evaluator may
    // emit TIMEOUT. Compute age in hours for the evaluator to use.
    def maxAge = (message.getProperty('maxPlanAgeHours') ?: 6) as int
    def ageHours = 0
    try {
        def created = java.time.Instant.parse(ts)
        ageHours = java.time.Duration.between(created, java.time.Instant.now()).toHours()
    } catch(ex) { }
    message.setProperty('planAgeHours', ageHours)
    message.setProperty('maxPlanAgeHours', maxAge)
    return message
}
