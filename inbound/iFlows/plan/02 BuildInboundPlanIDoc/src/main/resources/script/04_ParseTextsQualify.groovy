/*
 * Flow 2 - BuildInboundPlanIDoc
 * Parse the F01 + F02 header texts (RFC_READ_TEXT) and decide whether the order qualifies. The two values are passed on
 * in the IDoc as they are (E1EDKT1/E1EDKT2); this step does NOT decide POST or PUT. SubmitInboundPlan decodes the
 * operation (design 4.5): F01 blank = POST, REPROCESS = PUT, ids as needed.
 * Source: design Appendix A.4, reconciled to the section-5 state machine.
 *
 *   F01 blank,     F02 blank   -> qualifies (Submit decodes a POST)
 *   F01 blank,     F02 filled  -> does not qualify (a plan already exists)
 *   F01 REPROCESS, any F02     -> qualifies (Submit decodes a PUT; with no plan id it refuses it and Report Failure
 *                                 writes FAILURE)
 *   IN_PROGRESS / COMPLETE / FAILURE / CLOSED / anything else -> does not qualify
 * The orchestrator (Flow 3) sets the IN_PROGRESS lock only when qualifies=true.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper

def Message processData(Message message) {
    def xml = new XmlSlurper().parseText(message.getBody(String))
    def f01 = ''; def f02 = ''
    xml.TEXT_LINES.item.each { it ->
        def id = it.TDID.text().trim()
        def ln = it.TDLINE.text().trim()
        if (id == 'F01') f01 = ln
        if (id == 'F02') f02 = ln
    }
    message.setProperty('f01Text', f01)
    message.setProperty('f02Text', f02)

    def qualifies
    if (f01.isEmpty())              qualifies = f02.isEmpty()
    else if (f01 == 'REPROCESS')    qualifies = true
    else                            qualifies = false

    message.setProperty('qualifies', qualifies)
    return message
}
