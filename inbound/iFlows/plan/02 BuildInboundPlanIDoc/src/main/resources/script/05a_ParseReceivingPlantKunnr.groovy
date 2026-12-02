/*
 * Flow 2 - BuildInboundPlanIDoc
 * Parse the T001W row of the RECEIVING plant (EKPO-WERKS): WERKS | KUNNR (fields come back in the order requested).
 * KUNNR is the customer number SAP keeps for the plant, the ship-to of the plan (design 4.5, Appendix A.5a).
 * Sets kunnr, padded to 10 digits. No row or a blank KUNNR leaves kunnr blank; SubmitInboundPlan then refuses the IDoc
 * ("no ship-to customer") before any Amazon call.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper

def Message processData(Message message) {
    def xml = new XmlSlurper().parseText(message.getBody(String))
    def kunnr = ''
    xml.DATA.item.each { item ->
        def f = item.WA.text().split('\\|', -1)
        if (f.size() > 1 && !kunnr) kunnr = f[1].trim()
    }
    message.setProperty('kunnr', kunnr.isNumber() ? kunnr.padLeft(10, '0') : kunnr)
    return message
}
