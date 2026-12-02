/*
 * Flow 2 — BuildInboundShipmentIDoc
 * Parse the EKPO row (design Appendix A.2a). WERKS (field 3) is the STO receiving plant.
 * Verified ED3 row: 4500022817|00010|1200|TG60              |       1.000
 * No row, or a plant other than {{receivingPlant}} -> qualifies='false', reason PLANT_NOT_IN_SCOPE.
 * Keeps an earlier reason (e.g. DELIVERY_NOT_FOUND) when the delivery already failed.
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper

def Message processData(Message message) {
    def xml  = new XmlSlurper().parseText(message.getBody(String))
    def rows = xml.DATA.item
    def werks = ''
    if (rows.size() > 0) {
        def f = rows[0].WA.text().split('\\|', -1)
        werks = f.size() > 2 ? f[2].trim() : ''
    }
    def scope = (message.getProperty('receivingPlant') ?: '').toString().trim()
    message.setProperty('rcvWerks', werks)
    if (message.getProperty('qualifies') == 'true' && werks != scope) {
        message.setProperty('qualifies', 'false')
        message.setProperty('reason', 'PLANT_NOT_IN_SCOPE')
    }
    return message
}
