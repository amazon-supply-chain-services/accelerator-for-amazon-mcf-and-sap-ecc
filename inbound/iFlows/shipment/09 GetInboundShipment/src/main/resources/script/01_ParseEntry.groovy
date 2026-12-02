/*
 * Flow 5 — PollInboundShipment
 * Parse one Data Store entry (one split part of the Select) and compute its age (design §4.4):
 *   <message id="VBELN"><InboundShipmentEntry><vbeln/><shipmentId/><timestamp/></InboundShipmentEntry></message>
 * Sets vbeln, shipmentId (used in the GET address), entryTimestamp, ageHours, and an empty
 * spApiRequestBody so setAccessToken.groovy leaves an empty body for the GET.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper

def Message processData(Message message) {
    def root = new XmlSlurper().parseText(message.getBody(String))
    def e = root.name() == 'InboundShipmentEntry' ? root : root.depthFirst().find { it.name() == 'InboundShipmentEntry' }
    if (e == null) throw new IllegalStateException('Data Store entry has no InboundShipmentEntry element')
    def vbeln = e.vbeln.text().trim()
    if (vbeln) message.setHeader('SAP_ApplicationID', vbeln)   // Monitor reference (delivery number), set before any check that can fail
    def shipmentId = e.shipmentId.text().trim()
    if (!vbeln || !shipmentId) throw new IllegalStateException("Data Store entry is missing vbeln or shipmentId (vbeln='${vbeln}')")
    def ts = e.timestamp.text().trim()
    long ageHours = 0
    try {
        ageHours = java.time.Duration.between(java.time.Instant.parse(ts), java.time.Instant.now()).toHours()
    } catch (ex) { }
    message.setProperty('vbeln', vbeln)
    message.setProperty('shipmentId', shipmentId)
    message.setProperty('entryTimestamp', ts)
    message.setProperty('ageHours', ageHours)
    message.setProperty('spApiRequestBody', '')
    return message
}
