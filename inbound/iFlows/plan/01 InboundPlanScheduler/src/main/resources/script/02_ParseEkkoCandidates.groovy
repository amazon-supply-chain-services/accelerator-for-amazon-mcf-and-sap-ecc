/*
 * Flow 1 — InboundPlanScheduler
 * Parse the EKKO RFC_READ_TABLE response into a candidate STO list.
 * Source: design Appendix A.1 parser.
 *
 * NOTE on the F01 pickup filter: InboundPlanScheduler must pick ONLY orders whose F01 action
 * marker is blank or REPROCESS, and EXCLUDE IN_PROGRESS / COMPLETE / FAILURE / CLOSED
 * (the pickup lock, design section 5). The F01 texts are PO header texts (RFC_READ_TEXT),
 * not EKKO columns, so the per-order F01 check is done downstream in BuildInboundPlanIDoc's
 * open-check (which already reads F01/F02). This script emits the candidate list; the
 * orchestrator + builder enforce qualifies/lock. An order left IN_PROGRESS with no Data Store entry is recovered by a
 * human (design R-LOCK); there is no automatic sweep.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper

def Message processData(Message message) {
    def body    = message.getBody(String)
    def xml     = new XmlSlurper().parseText(body)
    def stoList = []
    xml.DATA.item.each { item ->
        def fields = item.WA.text().trim().split('\\|', -1)
        if (fields.size() >= 5) {
            stoList << [
                ebeln : fields[0].trim(),  // EBELN
                bsart : fields[1].trim(),  // BSART
                aedat : fields[2].trim(),  // AEDAT (last change date)
                ekorg : fields[3].trim(),  // EKORG (purch org)
                reswk : fields[4].trim()   // RESWK (supplying plant)
            ]
        }
    }
    def ebelnList = stoList.collect { it.ebeln }
    message.setProperty('stoList',     stoList)
    message.setProperty('ebelnList',   ebelnList)
    message.setProperty('orderCount',  ebelnList.size())
    message.setProperty('loopIndex',   0)
    message.setBody("Scheduler — ${ebelnList.size()} candidate STO(s): ${ebelnList.join(', ')}")
    return message
}
