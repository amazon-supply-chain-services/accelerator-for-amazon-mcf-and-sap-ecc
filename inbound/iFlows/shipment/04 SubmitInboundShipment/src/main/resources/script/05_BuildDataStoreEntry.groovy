/*
 * Flow 4 — SubmitInboundShipment
 * Step 7: build the Data Store entry (design §4.4), written AFTER the 0003 write on a POST:
 *   <InboundShipmentEntry><vbeln/><shipmentId/><timestamp/></InboundShipmentEntry>
 * XML, because PollInboundShipment reads entries with one Data Store Select.
 * The Write step uses Entry ID = ${property.vbeln}, Visibility = Global.
 * On a POST this step is reached only after the 0003 write succeeded; it records that in the property shipmentIdSaved,
 * which 06_PrepareFailure.groovy reads if the Data Store write fails.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.xml.XmlUtil
import java.text.SimpleDateFormat

def Message processData(Message message) {
    def vbeln = (message.getProperty('vbeln') ?: '').toString()
    def shipmentId = (message.getProperty('shipmentId') ?: '').toString()
    def f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'"); f.setTimeZone(TimeZone.getTimeZone('UTC'))
    def ts = f.format(new Date())
    def x = { v -> XmlUtil.escapeXml(v) }
    if ((message.getProperty('operation') ?: '').toString() == 'POST') message.setProperty('shipmentIdSaved', 'true')
    String entry = ("<InboundShipmentEntry><vbeln>${x(vbeln)}</vbeln><shipmentId>${x(shipmentId)}</shipmentId>" +
                    "<timestamp>${ts}</timestamp></InboundShipmentEntry>").toString()
    message.setBody(entry)
    message.setHeader('SapDataStoreId', vbeln)
    message.setHeader('Content-Type', 'application/xml')
    return message
}
