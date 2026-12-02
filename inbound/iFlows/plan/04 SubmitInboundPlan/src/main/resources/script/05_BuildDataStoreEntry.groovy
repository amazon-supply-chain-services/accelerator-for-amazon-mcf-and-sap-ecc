/*
 * Flow 4 - SubmitInboundPlan
 * Step 5: build the Data Store entry (design 4.4), written AFTER the F02 write on a POST:
 *   <InboundPlanEntry><ebeln/><inboundPlanId/><timestamp/></InboundPlanEntry>
 * XML, because PollInboundPlan reads entries with one Data Store Select.
 * The Write step uses Entry ID = EBELN (header SapDataStoreId) and Visibility = Global.
 * On a POST this step is reached only after the F02 write succeeded; it records that in the property planIdSaved,
 * which 06_PrepareFailure.groovy reads if the Data Store write fails.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.xml.XmlUtil
import java.text.SimpleDateFormat

def Message processData(Message message) {
    def planId = (message.getProperty('inboundPlanId') ?: '').toString()
    def ebeln  = (message.getProperty('ebeln') ?: '').toString()
    def f      = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'"); f.setTimeZone(TimeZone.getTimeZone('UTC'))
    def ts     = f.format(new Date())
    def x = { v -> XmlUtil.escapeXml(v) }
    if ((message.getProperty('operation') ?: '').toString() == 'POST') message.setProperty('planIdSaved', 'true')
    // Plain String (not a GString): CPI stores a GString body as an empty payload.
    String entry = "<InboundPlanEntry><ebeln>${x(ebeln)}</ebeln><inboundPlanId>${x(planId)}</inboundPlanId><timestamp>${ts}</timestamp></InboundPlanEntry>".toString()
    message.setBody(entry)
    message.setHeader('SapDataStoreId', ebeln)   // Entry ID = EBELN
    message.setHeader('Content-Type', 'application/xml')
    return message
}
