/*
 * Flow 2 — BuildInboundShipmentIDoc
 * Parse LFA1 for the carrier SCAC (design Appendix A.4):  0 LIFNR | 1 NAME1 | 2 SCACD
 * Sample: CEP-CR-02 |UPS|
 * SCAC = SCACD when set; otherwise {{scacMap}}[NAME1 upper-case]; otherwise blank.
 * {{scacMap}} format: UPS=UPSN,FEDEX=FDXE,...
 */
import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper

def Message processData(Message message) {
    def xml = new XmlSlurper().parseText(message.getBody(String))
    def rows = xml.DATA.item
    def f = rows.size() > 0 ? rows[0].WA.text().split('\\|', -1) : [] as String[]
    def g = { int i -> (i < f.size() ? f[i] : '').trim() }
    def name1 = g(1); def scacd = g(2)
    def scacMap = parseMap((message.getProperty('scacMap') ?: '').toString())
    message.setProperty('carrierName', name1)
    message.setProperty('scacd', scacd ?: (scacMap[name1.toUpperCase()] ?: ''))
    return message
}

def Map parseMap(String s) {
    (s ?: '').split(',').findAll { it.contains('=') }.collectEntries { e ->
        def kv = e.split('=', 2); [(kv[0].trim().toUpperCase()): kv[1].trim()] }
}
