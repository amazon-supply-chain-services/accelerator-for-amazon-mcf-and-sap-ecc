/*
 * Flow 2 — BuildInboundShipmentIDoc (copied unchanged from BuildInboundPlanIDoc)
 * Parse T001W response: plant name + ADRNR (address number for the ADRC read).
 * Source: design Appendix A.5. TELF1 does NOT exist on T001W.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper

def Message processData(Message message) {
    def xml = new XmlSlurper().parseText(message.getBody(String))
    xml.DATA.item.each { item ->
        def fields = item.WA.text().trim().split('\\|')
        if (fields.size() >= 3) {
            message.setProperty('plantName', fields[1].trim())
            message.setProperty('adrnr',     fields[2].trim())
        }
    }
    return message
}
