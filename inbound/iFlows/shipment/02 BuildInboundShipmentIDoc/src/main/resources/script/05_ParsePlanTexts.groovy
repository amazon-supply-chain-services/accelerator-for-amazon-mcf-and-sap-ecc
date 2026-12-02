/*
 * Flow 2 — BuildInboundShipmentIDoc
 * Parse the STO plan texts F01 (plan action) and F02 (plan id) (design Appendix A.7).
 * The STO's plan must be complete: F01 = COMPLETE (written by PollInboundPlan) and F02 not blank, otherwise
 * qualifies='false', reason NO_CONFIRMED_PLAN. Sets planId for E1EDL44 PID.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper

def Message processData(Message message) {
    def tF01 = (message.getProperty('textIdPlanAction') ?: 'F01').toString().trim()
    def tF02 = (message.getProperty('textIdPlanId') ?: 'F02').toString().trim()
    def xml = new XmlSlurper().parseText(message.getBody(String))
    def f01 = ''; def f02 = ''
    xml.TEXT_LINES.item.each { it ->
        def id = it.TDID.text().trim()
        def ln = it.TDLINE.text().trim()
        if (id == tF01 && ln && !f01) f01 = ln
        if (id == tF02 && ln && !f02) f02 = ln
    }
    message.setProperty('planAction', f01)
    message.setProperty('planId', f02)
    if (f01 != 'COMPLETE' || !f02) {
        message.setProperty('qualifies', 'false')
        message.setProperty('reason', 'NO_CONFIRMED_PLAN')
    }
    return message
}
