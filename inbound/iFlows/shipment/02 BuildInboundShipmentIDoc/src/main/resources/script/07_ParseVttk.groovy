/*
 * Flow 2 — BuildInboundShipmentIDoc
 * Parse the VTTK shipment document (design Appendix A.3):
 *   0 TKNUM | 1 TDLNR | 2 EXTI1 | 3 VSART | 4 ROUTE
 * No shipment document -> all blank; Amazon then returns the matching WARNING.
 * BOL and seal number have no VTTK source; bolnr and signn stay blank.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper

def Message processData(Message message) {
    def xml = new XmlSlurper().parseText(message.getBody(String))
    def rows = xml.DATA.item
    def f = rows.size() > 0 ? rows[0].WA.text().split('\\|', -1) : [] as String[]
    def g = { int i -> (i < f.size() ? f[i] : '').trim() }
    message.setProperty('tdlnr', g(1))
    message.setProperty('exti1', g(2))
    message.setProperty('vsart', g(3))
    message.setProperty('route', g(4))
    message.setProperty('bolnr', '')
    message.setProperty('signn', '')
    return message
}
